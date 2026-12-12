# Docker Build & Runtime Variants (`jdk-r4j`)

All images are compiled directly from this OpenJDK 29-ea repository using BuildKit multi-stage builds without modifying `src/` or `make/`.

## Build Environment

- **Builder base**: `ubuntu:24.04` (glibc 2.39)
- **Compiler**: `gcc-14` / `g++-14` (default `GCC_MAJOR=14`)
- **BootJDK**: OpenJDK 27 GA (`linux-x64` / `linux-aarch64`), exact URLs and SHA-256 checksums taken from `make/conf/github-actions.conf`.
- **Runtime base**: `ubuntu:24.04` minimal (`ca-certificates`, `procps`, `zlib1g`), non-root user `javauser` (`10001:10001`).
- **Context isolation**: `docker/Dockerfile.build.dockerignore` excludes `.git`, `test/`, `doc/`, `bench/`, `experiments/`, and `tools/` without touching root `.gitignore`.

## Variants

| Variant | Target | Description |
|---|---|---|
| **V0** | `runtime-v0` (`jdk-r4j:v0`) | Baseline: default `configure`, full JDK image. |
| **V1** | `runtime-v1` (`jdk-r4j:v1`) | V0 + JVM flags only (`V1_JAVA_TOOL_OPTIONS`) for Phase 3 isolation. |
| **V2** | `runtime-v2` (`jdk-r4j:v2`) | Stripped headless build + `jlink` custom runtime (`--strip-debug --no-header-files --no-man-pages --compress=zip-6`, including `jdk.jcmd` and `jdk.attach` for live NMT/diagnostics) + `strip --strip-unneeded` + `java -Xshare:dump` (CDS). |
| **V2-slim** | `runtime-v2` (override `JLINK_MODULES` without `jdk.jcmd,jdk.attach`) | Pure runtime footprint comparison variant without live `jcmd`/`attach` diagnostic modules (must be included in the final image-size comparison). |
| **V3** | `runtime-v3` (`jdk-r4j:v3`) | V2 + `jvm-tuner` static Rust launcher (Phase 4). |

## V2 `configure` & Removed JVM Features Justification

V2 configures the JDK with:
- `--enable-headless-only`: removes X11/GUI dependencies for server containers.
- `--enable-linkable-runtime`: omits `jmods/` from the built JDK image (JEP 493), so `jlink` links directly from the runtime image without `--module-path`.
- `--with-jvm-variants=server`
- `--with-jvm-features=-dtrace,-epsilongc,-jfr,-jni-check,-jvmti,-parallelgc,-shenandoahgc,-vm-structs,-zgc,opt-size`
- `--with-native-debug-symbols=none`
- `--with-zlib=system`
- `--disable-cds-archive-nocoh --disable-cds-archive-nocoops`: avoids generating extra CDS archives for non-default header/compressed-oops configurations.

### What is removed in V2 and what is lost

| Feature Removed / Flag | Reason | What is Lost / Trade-off |
|---|---|---|
| `-dtrace` | Not used in standard Linux container workloads | No USDT/DTrace probes in `libjvm.so`. |
| `-epsilongc` | Experimental no-op GC only for allocation benchmarks | `-XX:+UseEpsilonGC` cannot be selected. |
| `-jfr` | Reduces `libjvm.so` size and recording buffers/metadata | No JDK Flight Recorder continuous profiling (`-XX:StartFlightRecording`, JFR events). |
| `-jni-check` | Diagnostic-only validation overhead | `-Xcheck:jni` is unavailable. |
| `-jvmti` | Shrinks HotSpot agent/instrumentation surface | No Java agents (`-javaagent`), JDWP remote debugging, or JVMTI profilers (e.g., async-profiler JVMTI mode). |
| `-parallelgc` | Keeps focus on `serialgc` and `g1gc` | `-XX:+UseParallelGC` cannot be selected. |
| `-shenandoahgc` | Avoids extra GC code in `libjvm.so` | `-XX:+UseShenandoahGC` cannot be selected. |
| `-vm-structs` | Removes Serviceability Agent struct metadata | `jhsdb` / Serviceability Agent (`jdk.hotspot.agent`) cannot inspect VM internals. |
| `-zgc` | Avoids ZGC barriers/runtime code in `libjvm.so` | `-XX:+UseZGC` cannot be selected. |
| `opt-size` | Optimizes `libjvm.so` for smaller binary size (`-Os`) | Potential minor throughput trade-off on hot VM C++ paths compared to `-O3`; must be measured against V0. |

**Retained features in V2**: `serialgc`, `g1gc`, `cds`, `compiler1`, `compiler2`, `management`, `services` (keeps `jcmd`, NMT, `GC.heap_info`, and `java.lang.management`). By default, `JLINK_MODULES` also includes `jdk.jcmd` and `jdk.attach` so live `jcmd <pid> VM.native_memory` can run inside `V2` containers; for the final image-size comparison, also build **`V2-slim`** by omitting `jdk.jcmd,jdk.attach` from `JLINK_MODULES`.

## Quick Commands

```bash
# Build V0 baseline
./docker/build.sh v0

# Build V2 stripped runtime
./docker/build.sh v2

# Build and export compiled JDK/JRE artifacts to ./build-artifacts/
./docker/build.sh v0 --export
```
