#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1

# Build helper for jdk-r4j Docker images (V0, V1, V2, V3) and optional artifact export.
# Usage:
#   ./docker/build.sh v0
#   ./docker/build.sh v2 --export
#   JOBS=8 EXTRA_CONFIGURE_ARGS="--with-extra-ldflags=-fuse-ld=mold" ./docker/build.sh all

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

VARIANT="${1:-v0}"
EXPORT_FLAG="${2:-}"
DOCKERFILE="docker/Dockerfile.build"
GIT_COMMIT="$(git -C "${REPO_ROOT}" rev-parse --short=12 HEAD 2>/dev/null || echo unknown)"
JOBS="${JOBS:-}"
EXTRA_CONFIGURE_ARGS="${EXTRA_CONFIGURE_ARGS:-}"
V1_JAVA_TOOL_OPTIONS="${V1_JAVA_TOOL_OPTIONS:-}"

export DOCKER_BUILDKIT=1

build_target() {
  local target="$1"
  local tag="$2"
  echo "==> Building ${tag} (target=${target}, commit=${GIT_COMMIT})"
  docker build \
    -f "${DOCKERFILE}" \
    --target "${target}" \
    --build-arg "GIT_COMMIT=${GIT_COMMIT}" \
    --build-arg "JOBS=${JOBS}" \
    --build-arg "EXTRA_CONFIGURE_ARGS=${EXTRA_CONFIGURE_ARGS}" \
    --build-arg "V1_JAVA_TOOL_OPTIONS=${V1_JAVA_TOOL_OPTIONS}" \
    -t "${tag}" \
    .

  echo "==> Image size for ${tag}:"
  docker image inspect "${tag}" --format '  Size: {{.Size}} bytes'
  echo "==> Build metadata for ${tag}:"
  docker run --rm "${tag}" cat /opt/jdk/BUILD_META.txt
}

export_target() {
  local target="$1"
  local dest="$2"
  mkdir -p "${dest}"
  echo "==> Exporting ${target} to ${dest}"
  docker build \
    -f "${DOCKERFILE}" \
    --target "${target}" \
    --build-arg "GIT_COMMIT=${GIT_COMMIT}" \
    --build-arg "JOBS=${JOBS}" \
    --build-arg "EXTRA_CONFIGURE_ARGS=${EXTRA_CONFIGURE_ARGS}" \
    --output "type=local,dest=${dest}" \
    .
}

case "${VARIANT}" in
  v0)
    build_target "runtime-v0" "jdk-r4j:v0"
    if [[ "${EXPORT_FLAG}" == "--export" ]]; then
      export_target "export-v0" "${REPO_ROOT}/build-artifacts/v0"
    fi
    ;;
  v1)
    build_target "runtime-v1" "jdk-r4j:v1"
    ;;
  v2)
    build_target "runtime-v2" "jdk-r4j:v2"
    if [[ "${EXPORT_FLAG}" == "--export" ]]; then
      export_target "export-v2" "${REPO_ROOT}/build-artifacts/v2"
    fi
    ;;
  v3)
    build_target "runtime-v3" "jdk-r4j:v3"
    ;;
  all)
    build_target "runtime-v0" "jdk-r4j:v0"
    build_target "runtime-v1" "jdk-r4j:v1"
    build_target "runtime-v2" "jdk-r4j:v2"
    build_target "runtime-v3" "jdk-r4j:v3"
    if [[ "${EXPORT_FLAG}" == "--export" ]]; then
      export_target "export-v0" "${REPO_ROOT}/build-artifacts/v0"
      export_target "export-v2" "${REPO_ROOT}/build-artifacts/v2"
    fi
    ;;
  *)
    echo "Usage: $0 [v0|v1|v2|v3|all] [--export]" >&2
    exit 1
    ;;
esac
