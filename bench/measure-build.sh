#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1

# Measures clean and incremental OpenJDK build timings inside Docker (builder-base).
# Never modifies host src/ or make/ files; incremental touch happens only inside container copy.
#
# Usage:
#   ./bench/measure-build.sh
#   RUNS=5 JOBS=8 EXTRA_CONF_FLAGS="" EXTRA_LDFLAGS="" ./bench/measure-build.sh

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

RUNS="${RUNS:-5}"
JOBS="${JOBS:-}"
EXTRA_CONF_FLAGS="${EXTRA_CONF_FLAGS:-}"
EXTRA_LDFLAGS="${EXTRA_LDFLAGS:-}"
BUILDER_IMAGE="${BUILDER_IMAGE:-jdk-r4j:builder}"
LABEL="${LABEL:-baseline}"
OUT_DIR="${OUT_DIR:-${REPO_ROOT}/experiments/results/build-${LABEL}}"

to_host_path() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$1"
  else
    printf '%s\n' "$1"
  fi
}

mkdir -p "${OUT_DIR}"
HOST_REPO_ROOT="$(to_host_path "${REPO_ROOT}")"

echo "==> Ensuring builder image ${BUILDER_IMAGE} is built"
DOCKER_BUILDKIT=1 docker build \
  -f "${REPO_ROOT}/docker/Dockerfile.build" \
  --target builder-base \
  -t "${BUILDER_IMAGE}" \
  "${HOST_REPO_ROOT}"

RAW_CSV="${OUT_DIR}/build_timings.csv"
echo "label,run,phase,real_s,user_s,sys_s,nproc,mem_mb,libjvm_bytes" > "${RAW_CSV}"

for run in $(seq 1 "${RUNS}"); do
  cname="jdkr4j-build-bench-${LABEL}-r${run}-$$"
  echo "==> [${LABEL}] Build benchmark run ${run}/${RUNS}"

  docker run --name "${cname}" \
    -e JOBS="${JOBS}" \
    -e EXTRA_CONF_FLAGS="${EXTRA_CONF_FLAGS}" \
    -e EXTRA_LDFLAGS="${EXTRA_LDFLAGS}" \
    -v "${HOST_REPO_ROOT}:/host-src:ro" \
    "${BUILDER_IMAGE}" \
    bash -ceu '
      mkdir -p /work
      tar --exclude=.git --exclude=build --exclude=build-artifacts -C /host-src -cf - . | tar -C /work -xf -
      cd /work
      jobs_val="${JOBS:-$(nproc)}"
      nproc_val="$(nproc)"
      mem_mb="$(free -m | awk "/^Mem:/{print \$2}")"

      extra_args=()
      if uname -r | grep -qi microsoft; then
        triplet="$(uname -m)-unknown-linux-gnu"
        extra_args+=("--build=${triplet}" "--openjdk-target=${triplet}")
      fi
      if [ -n "${EXTRA_CONF_FLAGS}" ]; then
        read -r -a user_args <<< "${EXTRA_CONF_FLAGS}"
        extra_args+=("${user_args[@]}")
      fi
      if [ -n "${EXTRA_LDFLAGS}" ]; then
        extra_args+=("--with-extra-ldflags=${EXTRA_LDFLAGS}")
      fi

      bash configure --with-boot-jdk=/opt/bootjdk --with-conf-name=bench ${extra_args[@]+"${extra_args[@]}"}
      /usr/bin/time -p -o /tmp/clean.time make CONF=bench JOBS="${jobs_val}" images

      # Incremental HotSpot C++ edit inside container copy only
      echo "// incremental-bench-touch" >> /work/src/hotspot/share/runtime/arguments.cpp
      /usr/bin/time -p -o /tmp/inc.time make CONF=bench JOBS="${jobs_val}" images

      libjvm_bytes=$(stat -c %s /work/build/bench/images/jdk/lib/server/libjvm.so)
      clean_r=$(awk "/^real /{print \$2}" /tmp/clean.time)
      clean_u=$(awk "/^user /{print \$2}" /tmp/clean.time)
      clean_s=$(awk "/^sys /{print \$2}" /tmp/clean.time)
      inc_r=$(awk "/^real /{print \$2}" /tmp/inc.time)
      inc_u=$(awk "/^user /{print \$2}" /tmp/inc.time)
      inc_s=$(awk "/^sys /{print \$2}" /tmp/inc.time)

      echo "CLEAN,${clean_r},${clean_u},${clean_s},${nproc_val},${mem_mb},${libjvm_bytes}"
      echo "INCREMENTAL,${inc_r},${inc_u},${inc_s},${nproc_val},${mem_mb},${libjvm_bytes}"
    ' > "${OUT_DIR}/run_${run}.log" 2>&1

  docker rm -f "${cname}" >/dev/null 2>&1 || true

  grep -E '^(CLEAN|INCREMENTAL),' "${OUT_DIR}/run_${run}.log" | while IFS=, read -r phase r u s np mm lj; do
    echo "${LABEL},${run},${phase},${r},${u},${s},${np},${mm},${lj}" >> "${RAW_CSV}"
  done
done

python3 - "${RAW_CSV}" "${OUT_DIR}/summary.md" "${LABEL}" "${RUNS}" <<'PY'
import csv, statistics, sys
from collections import defaultdict

raw_csv, out_md, label, runs = sys.argv[1:]
groups = defaultdict(list)
with open(raw_csv, newline="", encoding="utf-8") as f:
    for row in csv.DictReader(f):
        groups[row["phase"]].append(row)

with open(out_md, "w", encoding="utf-8") as mf:
    mf.write(f"# Build Timing Summary: `{label}` ({runs} runs)\n\n")
    mf.write("| Phase | real (s) median +/- sd | user (s) median +/- sd | sys (s) median +/- sd | Cores | Builder RAM (MB) | `libjvm.so` (bytes) |\n")
    mf.write("|---|---:|---:|---:|---:|---:|---:|\n")
    for phase in ("CLEAN", "INCREMENTAL"):
        rows = groups.get(phase, [])
        if not rows:
            continue
        def ms(col):
            vals = [float(r[col]) for r in rows]
            return statistics.median(vals), (statistics.stdev(vals) if len(vals) > 1 else 0.0)
        rm, rs = ms("real_s")
        um, us = ms("user_s")
        sm, ss = ms("sys_s")
        mf.write(
            f"| {phase} | {rm:.2f} +/- {rs:.2f} | {um:.2f} +/- {us:.2f} | {sm:.2f} +/- {ss:.2f} | "
            f"{rows[0]['nproc']} | {rows[0]['mem_mb']} | {rows[0]['libjvm_bytes']} |\n"
        )
PY

echo "==> Build timing complete: ${OUT_DIR}/summary.md"
