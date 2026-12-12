#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1

# Reproducible benchmark runner for jdk-r4j container variants (V0-V3).
# Runs W1-W4 across 4 container profiles x N runs (default 5), recording:
#   - /proc/<pid>/status (VmRSS, VmHWM, Threads)
#   - /proc/<pid>/smaps_rollup (Rss, Pss, Anonymous, Private_Dirty)
#   - docker stats --no-stream
#   - NMT (Reserved vs Committed per category via jcmd or -XX:+PrintNMTStatistics)
#   - GC.heap_info & GC pauses (-Xlog:gc*)
#   - Startup (READY_MS), HTTP throughput & p50/p95/p99, W4 compression throughput, OOMKilled
#
# Usage:
#   ./bench/run-baseline.sh jdk-r4j:v0
#   EXTRA_JVM_FLAGS="-XX:+UseSerialGC" ./bench/run-baseline.sh jdk-r4j:v1 5 experiments/results/v1-serial

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

IMAGE_TAG="${1:-jdk-r4j:v0}"
RUNS="${2:-5}"
OUT_DIR="${3:-${REPO_ROOT}/experiments/results/$(echo "${IMAGE_TAG}" | tr ':/' '__')}"
COMPILER_IMAGE="${COMPILER_IMAGE:-jdk-r4j:v0}"
EXTRA_JVM_FLAGS="${EXTRA_JVM_FLAGS:-}"

PROFILES=("256m:1" "512m:1" "512m:2" "1g:2")
WORKLOADS=("W1" "W2" "W3" "W4")

to_host_path() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1"
  else
    printf '%s\n' "$1"
  fi
}

mkdir -p "${OUT_DIR}/logs"
CLASSES_DIR="$(mktemp -d)"
trap 'rm -rf "${CLASSES_DIR}"' EXIT

HOST_SRC_DIR="$(to_host_path "${REPO_ROOT}/bench/src")"
HOST_CLASSES_DIR="$(to_host_path "${CLASSES_DIR}")"

echo "==> Compiling bench/src/*.java using ${COMPILER_IMAGE}"
compile_user_args=()
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) ;;
  *) compile_user_args=(--user "$(id -u):$(id -g)") ;;
esac
docker run --rm --user 0:0 \
  -v "${HOST_SRC_DIR}:/src:ro" \
  -v "${HOST_CLASSES_DIR}:/out" \
  "${COMPILER_IMAGE}" \
  sh -ceu 'javac -d /out /src/W1Idle.java /src/W2HttpServer.java /src/W3ThreadsAndClasses.java /src/W4Compression.java /src/HttpLoadDriver.java && chmod -R a+rX /out'
if [[ "${#compile_user_args[@]}" -gt 0 ]]; then
  chown -R "$(id -u):$(id -g)" "${CLASSES_DIR}" 2>/dev/null || true
fi

IMAGE_SIZE_BYTES="$(docker image inspect "${IMAGE_TAG}" --format '{{.Size}}')"
RAW_CSV="${OUT_DIR}/raw_runs.csv"

echo "image,image_size_bytes,profile,workload,run,ready_ms,vm_rss_kb,vm_hwm_kb,smaps_rss_kb,smaps_pss_kb,smaps_anon_kb,docker_mem_str,nmt_total_reserved_kb,nmt_total_committed_kb,nmt_heap_committed_kb,nmt_class_committed_kb,nmt_thread_committed_kb,nmt_code_committed_kb,nmt_gc_committed_kb,threads,gc_pauses,gc_pause_ms_sum,throughput,p50_ms,p95_ms,p99_ms,cooldown_rss_kb,oom_killed" > "${RAW_CSV}"

parse_status_kb() {
  local file="$1" key="$2"
  awk -v k="${key}:" '$1 == k { print $2; found=1; exit } END { if (!found) print 0 }' "${file}"
}

parse_smaps_kb() {
  local file="$1" key="$2"
  awk -v k="${key}:" '$1 == k { print $2; found=1; exit } END { if (!found) print 0 }' "${file}"
}

parse_nmt_kb() {
  local file="$1" category="$2" col="$3"
  # col=1 -> reserved KB, col=2 -> committed KB
  python3 - "$file" "$category" "$col" <<'PY'
import re, sys
path, cat, col = sys.argv[1], sys.argv[2], int(sys.argv[3])
try:
    text = open(path, encoding="utf-8", errors="replace").read()
except FileNotFoundError:
    print(0)
    sys.exit(0)
if cat == "Total":
    m = re.search(r"Total:\s+reserved=(\d+)KB,\s+committed=(\d+)KB", text)
    print(m.group(col) if m else 0)
else:
    pat = re.compile(r"-\s+" + re.escape(cat) + r"\s+\(reserved=(\d+)KB,\s+committed=(\d+)KB")
    m = pat.search(text)
    print(m.group(col) if m else 0)
PY
}

parse_gc_pauses() {
  local file="$1"
  python3 - "$file" <<'PY'
import re, sys
try:
    text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
except FileNotFoundError:
    print("0,0.00")
    sys.exit(0)
pauses = [float(m.group(1)) for m in re.finditer(r"Pause\s+[^\n]*?\s(\d+(?:\.\d+)?)ms", text)]
print(f"{len(pauses)},{sum(pauses):.2f}")
PY
}

wait_for_ready() {
  local cname="$1" timeout_s="${2:-30}"
  local elapsed=0
  while (( elapsed < timeout_s * 10 )); do
    if grep -q "READY_MS=" < <(docker logs "${cname}" 2>&1); then
      return 0
    fi
    sleep 0.1
    elapsed=$((elapsed + 1))
  done
  return 1
}

collect_proc_and_nmt() {
  local cname="$1" prefix="$2"
  docker stats --no-stream --format "{{.MemUsage}}" "${cname}" > "${prefix}.docker_stats" 2>/dev/null || echo "N/A" > "${prefix}.docker_stats"
  docker exec "${cname}" sh -c '
    pid=$(pgrep -n -x java || true)
    if [ -n "$pid" ]; then
      cat "/proc/${pid}/status" > /tmp/proc_status 2>/dev/null || true
      cat "/proc/${pid}/smaps_rollup" > /tmp/smaps_rollup 2>/dev/null || true
      if command -v jcmd >/dev/null 2>&1; then
        jcmd "${pid}" VM.native_memory summary > /tmp/jcmd_nmt 2>/dev/null || true
        jcmd "${pid}" GC.heap_info > /tmp/jcmd_heap 2>/dev/null || true
      fi
    fi
  ' >/dev/null 2>&1 || true

  docker cp "${cname}:/tmp/proc_status" "${prefix}.status" 2>/dev/null || touch "${prefix}.status"
  docker cp "${cname}:/tmp/smaps_rollup" "${prefix}.smaps" 2>/dev/null || touch "${prefix}.smaps"
  docker cp "${cname}:/tmp/jcmd_nmt" "${prefix}.nmt" 2>/dev/null || touch "${prefix}.nmt"
  docker cp "${cname}:/tmp/jcmd_heap" "${prefix}.heap" 2>/dev/null || touch "${prefix}.heap"
}

for profile in "${PROFILES[@]}"; do
  mem="${profile%%:*}"
  cpus="${profile##*:}"

  for workload in "${WORKLOADS[@]}"; do
    for run in $(seq 1 "${RUNS}"); do
      cname="jdkr4j-bench-${workload}-${mem}-${cpus}c-r${run}-$$"
      prefix="${OUT_DIR}/logs/${workload}_${mem}_${cpus}c_r${run}"
      nmt_flags=(-XX:NativeMemoryTracking=summary -XX:+UnlockDiagnosticVMOptions -XX:+PrintNMTStatistics "-Xlog:gc*:file=/tmp/gc.log:time,uptime,level,tags")
      extra_flags=()
      if [[ -n "${EXTRA_JVM_FLAGS}" ]]; then
        read -r -a extra_flags <<< "${EXTRA_JVM_FLAGS}"
      fi

      echo "==> [${IMAGE_TAG}] profile=${mem}/${cpus}c workload=${workload} run=${run}/${RUNS}"

      throughput="0" p50="0" p95="0" p99="0" cooldown_rss="0"

      case "${workload}" in
        W1)
          docker run -d --name "${cname}" --cpus="${cpus}" --memory="${mem}" \
            -e BENCH_DURATION_SEC=12 \
            -v "${HOST_CLASSES_DIR}:/bench:ro" \
            "${IMAGE_TAG}" \
            java "${nmt_flags[@]}" ${extra_flags[@]+"${extra_flags[@]}"} -cp /bench W1Idle >/dev/null
          wait_for_ready "${cname}" 30 || true
          sleep 3
          collect_proc_and_nmt "${cname}" "${prefix}"
          docker wait "${cname}" >/dev/null 2>&1 || true
          ;;
        W2)
          docker run -d --name "${cname}" --cpus="${cpus}" --memory="${mem}" \
            -e BENCH_PORT=8080 -e BENCH_THREADS=16 -e BENCH_CACHE_ENTRIES=256 \
            -v "${HOST_CLASSES_DIR}:/bench:ro" \
            "${IMAGE_TAG}" \
            java "${nmt_flags[@]}" ${extra_flags[@]+"${extra_flags[@]}"} -cp /bench W2HttpServer >/dev/null
          wait_for_ready "${cname}" 30 || true

          # Run HTTP load against container network namespace using HttpLoadDriver
          load_out="$(docker run --rm --network="container:${cname}" \
            -v "${HOST_CLASSES_DIR}:/bench:ro" \
            "${COMPILER_IMAGE}" \
            java -cp /bench HttpLoadDriver "http://127.0.0.1:8080/work?kb=32" 8 10 2>&1 || true)"
          echo "${load_out}" > "${prefix}.load"
          throughput="$(echo "${load_out}" | sed -n 's/.*rps=\([0-9.]*\).*/\1/p' | head -n1)"
          p50="$(echo "${load_out}" | sed -n 's/.*p50_ms=\([0-9.]*\).*/\1/p' | head -n1)"
          p95="$(echo "${load_out}" | sed -n 's/.*p95_ms=\([0-9.]*\).*/\1/p' | head -n1)"
          p99="$(echo "${load_out}" | sed -n 's/.*p99_ms=\([0-9.]*\).*/\1/p' | head -n1)"

          collect_proc_and_nmt "${cname}" "${prefix}"

          # Clear cache and wait 30s cooldown to observe OS memory return
          docker run --rm --network="container:${cname}" \
            -v "${HOST_CLASSES_DIR}:/bench:ro" \
            "${COMPILER_IMAGE}" \
            java -cp /bench HttpLoadDriver "http://127.0.0.1:8080/clear" 1 0 >/dev/null 2>&1 || true
          sleep 30
          docker exec "${cname}" sh -c 'pid=$(pgrep -n -x java || true); [ -n "$pid" ] && cat "/proc/${pid}/status" > /tmp/proc_status_cool' >/dev/null 2>&1 || true
          docker cp "${cname}:/tmp/proc_status_cool" "${prefix}.status_cool" 2>/dev/null || touch "${prefix}.status_cool"
          cooldown_rss="$(parse_status_kb "${prefix}.status_cool" "VmRSS")"
          docker stop -t 5 "${cname}" >/dev/null 2>&1 || true
          ;;
        W3)
          docker run -d --name "${cname}" --cpus="${cpus}" --memory="${mem}" \
            -e BENCH_CLASSES=500 -e BENCH_LOADERS=10 -e BENCH_THREADS=128 -e BENCH_STACK_DEPTH=32 -e BENCH_HOLD_SEC=10 \
            -v "${HOST_CLASSES_DIR}:/bench:ro" \
            "${IMAGE_TAG}" \
            java "${nmt_flags[@]}" ${extra_flags[@]+"${extra_flags[@]}"} -cp /bench W3ThreadsAndClasses >/dev/null
          wait_for_ready "${cname}" 30 || true
          sleep 2
          collect_proc_and_nmt "${cname}" "${prefix}"
          docker wait "${cname}" >/dev/null 2>&1 || true
          ;;
        W4)
          docker run -d --name "${cname}" --cpus="${cpus}" --memory="${mem}" \
            -e BENCH_ITERS=3 -e BENCH_WARMUP=1 -e BENCH_MAX_KB=1024 \
            -v "${HOST_CLASSES_DIR}:/bench:ro" \
            "${IMAGE_TAG}" \
            java "${nmt_flags[@]}" ${extra_flags[@]+"${extra_flags[@]}"} -cp /bench W4Compression >/dev/null
          wait_for_ready "${cname}" 30 || true
          sleep 2
          collect_proc_and_nmt "${cname}" "${prefix}"
          docker wait "${cname}" >/dev/null 2>&1 || true
          ;;
      esac

      docker logs "${cname}" > "${prefix}.stdout" 2>&1 || true
      docker cp "${cname}:/tmp/gc.log" "${prefix}.gc.log" 2>/dev/null || touch "${prefix}.gc.log"
      oom_killed="$(docker inspect --format '{{.State.OOMKilled}}' "${cname}" 2>/dev/null || echo "unknown")"
      docker rm -f "${cname}" >/dev/null 2>&1 || true

      # Fall back to exit PrintNMTStatistics output if jcmd was unavailable (e.g. V2 jlink runtime)
      if [[ ! -s "${prefix}.nmt" ]]; then
        cp "${prefix}.stdout" "${prefix}.nmt"
      fi

      ready_ms="$(sed -n 's/.*READY_MS=\([0-9]*\).*/\1/p' "${prefix}.stdout" | head -n1)"
      ready_ms="${ready_ms:-0}"
      vm_rss="$(parse_status_kb "${prefix}.status" "VmRSS")"
      vm_hwm="$(parse_status_kb "${prefix}.status" "VmHWM")"
      threads="$(parse_status_kb "${prefix}.status" "Threads")"
      smaps_rss="$(parse_smaps_kb "${prefix}.smaps" "Rss")"
      smaps_pss="$(parse_smaps_kb "${prefix}.smaps" "Pss")"
      smaps_anon="$(parse_smaps_kb "${prefix}.smaps" "Anonymous")"
      docker_mem="$(tr ',' ';' < "${prefix}.docker_stats" | tr -d '\r\n')"
      nmt_tot_res="$(parse_nmt_kb "${prefix}.nmt" "Total" 1)"
      nmt_tot_com="$(parse_nmt_kb "${prefix}.nmt" "Total" 2)"
      nmt_heap_com="$(parse_nmt_kb "${prefix}.nmt" "Java Heap" 2)"
      nmt_cls_com="$(parse_nmt_kb "${prefix}.nmt" "Class" 2)"
      nmt_thr_com="$(parse_nmt_kb "${prefix}.nmt" "Thread" 2)"
      nmt_code_com="$(parse_nmt_kb "${prefix}.nmt" "Code" 2)"
      nmt_gc_com="$(parse_nmt_kb "${prefix}.nmt" "GC" 2)"
      gc_stats="$(parse_gc_pauses "${prefix}.gc.log")"
      gc_pauses="${gc_stats%%,*}"
      gc_pause_sum="${gc_stats##*,}"

      if [[ "${workload}" == "W4" ]]; then
        throughput="$(python3 - "${prefix}.stdout" <<'PY'
import csv, sys
vals = []
with open(sys.argv[1], encoding="utf-8", errors="replace") as f:
    for line in f:
        if line.startswith(("deflate,", "gzip,", "jar,")):
            parts = line.strip().split(",")
            if len(parts) >= 8:
                vals.append(float(parts[7]))
print(f"{sum(vals)/len(vals):.2f}" if vals else "0")
PY
)"
      fi

      echo "${IMAGE_TAG},${IMAGE_SIZE_BYTES},${mem}/${cpus}c,${workload},${run},${ready_ms},${vm_rss},${vm_hwm},${smaps_rss},${smaps_pss},${smaps_anon},${docker_mem},${nmt_tot_res},${nmt_tot_com},${nmt_heap_com},${nmt_cls_com},${nmt_thr_com},${nmt_code_com},${nmt_gc_com},${threads},${gc_pauses},${gc_pause_sum},${throughput:-0},${p50:-0},${p95:-0},${p99:-0},${cooldown_rss:-0},${oom_killed}" >> "${RAW_CSV}"
    done
  done
done

python3 - "${RAW_CSV}" "${OUT_DIR}/summary.csv" "${OUT_DIR}/summary.md" "${IMAGE_TAG}" "${RUNS}" <<'PY'
import csv, math, statistics, sys
from collections import defaultdict

raw_path, sum_csv, sum_md, image_tag, runs = sys.argv[1:]
groups = defaultdict(list)
with open(raw_path, newline="", encoding="utf-8") as f:
    for row in csv.DictReader(f):
        groups[(row["profile"], row["workload"])].append(row)

metrics = [
    "ready_ms", "vm_rss_kb", "vm_hwm_kb", "smaps_rss_kb", "smaps_pss_kb",
    "nmt_total_reserved_kb", "nmt_total_committed_kb",
    "nmt_heap_committed_kb", "nmt_class_committed_kb", "nmt_thread_committed_kb",
    "nmt_code_committed_kb", "nmt_gc_committed_kb", "threads",
    "gc_pauses", "gc_pause_ms_sum", "throughput", "p50_ms", "p95_ms", "p99_ms", "cooldown_rss_kb"
]

def med_sd(vals):
    nums = [float(v) for v in vals]
    med = statistics.median(nums)
    sd = statistics.stdev(nums) if len(nums) > 1 else 0.0
    return med, sd

with open(sum_csv, "w", newline="", encoding="utf-8") as cf, open(sum_md, "w", encoding="utf-8") as mf:
    fieldnames = ["profile", "workload", "runs", "oom_count"] + [f"{m}_{s}" for m in metrics for s in ("median", "stddev")]
    writer = csv.DictWriter(cf, fieldnames=fieldnames)
    writer.writeheader()

    mf.write(f"# Benchmark Summary: `{image_tag}` ({runs} runs per cell)\n\n")
    mf.write("| Profile | Workload | Startup (ms) | VmRSS (KB) | smaps PSS (KB) | NMT Reserved (KB) | NMT Committed (KB) | Throughput | p95 (ms) | Cooldown RSS (KB) | OOMKilled |\n")
    mf.write("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n")

    for (profile, workload), rows in sorted(groups.items()):
        out_row = {
            "profile": profile,
            "workload": workload,
            "runs": len(rows),
            "oom_count": sum(1 for r in rows if r["oom_killed"].lower() == "true"),
        }
        for m in metrics:
            med, sd = med_sd([r[m] for r in rows])
            out_row[f"{m}_median"] = f"{med:.2f}"
            out_row[f"{m}_stddev"] = f"{sd:.2f}"
        writer.writerow(out_row)

        mf.write(
            f"| {profile} | {workload} | "
            f"{out_row['ready_ms_median']} +/- {out_row['ready_ms_stddev']} | "
            f"{out_row['vm_rss_kb_median']} +/- {out_row['vm_rss_kb_stddev']} | "
            f"{out_row['smaps_pss_kb_median']} +/- {out_row['smaps_pss_kb_stddev']} | "
            f"{out_row['nmt_total_reserved_kb_median']} | "
            f"{out_row['nmt_total_committed_kb_median']} +/- {out_row['nmt_total_committed_kb_stddev']} | "
            f"{out_row['throughput_median']} | "
            f"{out_row['p95_ms_median']} | "
            f"{out_row['cooldown_rss_kb_median']} | "
            f"{out_row['oom_count']} |\n"
        )
PY

echo "==> Baseline complete: ${OUT_DIR}/summary.md"
