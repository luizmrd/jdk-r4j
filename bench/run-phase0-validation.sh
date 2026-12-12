#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1

# Phase 0 live verification against jdk-r4j:v0.
# Runs GC selection checks across all 4 container profiles + NMT reserved vs committed breakdown.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
IMAGE_TAG="${IMAGE_TAG:-jdk-r4j:v0}"
OUT_DIR="${OUT_DIR:-${REPO_ROOT}/experiments/results/phase0}"

mkdir -p "${OUT_DIR}"

PROFILES=("256m:1" "512m:1" "512m:2" "1g:2")
SUMMARY_MD="${OUT_DIR}/phase0-summary.md"

{
  echo "# Phase 0 Live Verification Summary (\`${IMAGE_TAG}\`)"
  echo
  echo "Generated: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo
  echo "## 1. GC Selected by Container Profile (\`java -Xlog:gc+init -version\`)"
  echo
  echo "| Profile | \`--cpus\` | \`--memory\` | Selected GC / Key Log Line |"
  echo "|---|---:|---:|---|"
} > "${SUMMARY_MD}"

for profile in "${PROFILES[@]}"; do
  mem="${profile%%:*}"
  cpus="${profile##*:}"
  log_file="${OUT_DIR}/gc-init-${mem}-${cpus}c.log"

  echo "==> Checking GC selection for ${mem} / ${cpus} vCPU"
  docker run --rm --cpus="${cpus}" --memory="${mem}" "${IMAGE_TAG}" \
    java -Xlog:gc+init -version > "${log_file}" 2>&1

  gc_line="$(grep -E 'Using (G1|Serial|Parallel|Z|Shenandoah|Epsilon)|gc,init.*GC' "${log_file}" | head -n 1 || true)"
  if [[ -z "${gc_line}" ]]; then
    gc_line="$(head -n 3 "${log_file}" | tr '\n' ' ')"
  fi
  echo "| ${mem} / ${cpus} vCPU | ${cpus} | ${mem} | \`${gc_line}\` |" >> "${SUMMARY_MD}"
done

NMT_LOG="${OUT_DIR}/nmt-512m-1c.log"
echo "==> Checking NMT Reserved vs Committed on 512m / 1 vCPU"
docker run --rm --cpus=1 --memory=512m "${IMAGE_TAG}" \
  java -XX:NativeMemoryTracking=summary -XX:+UnlockDiagnosticVMOptions -XX:+PrintNMTStatistics -version \
  > "${NMT_LOG}" 2>&1

{
  echo
  echo "## 2. NMT Reserved vs Committed (\`512m / 1 vCPU\`, \`-version\`)"
  echo
  echo '```text'
  sed -n '/Native Memory Tracking:/,$p' "${NMT_LOG}"
  echo '```'
} >> "${SUMMARY_MD}"

echo "==> Phase 0 validation complete. Report: ${SUMMARY_MD}"
