# `bench/` — Reproducible Container & Build Benchmark Suite

Pure-JDK workloads (no external Maven/Gradle dependencies) and shell harnesses for measuring `jdk-r4j` variants (`V0`–`V3`) across the 4 container profiles:

- `256 MB / 1 vCPU` (`--memory=256m --cpus=1`)
- `512 MB / 1 vCPU` (`--memory=512m --cpus=1`)
- `512 MB / 2 vCPU` (`--memory=512m --cpus=2`)
- `1 GB / 2 vCPU` (`--memory=1g --cpus=2`)

## Workloads (`bench/src/`)

| Workload | Class | Purpose |
|---|---|---|
| **W1** | `W1Idle` | Sleeps after reporting `READY_MS`, PID, active GCs, and heap/non-heap stats. Measures base JVM footprint. |
| **W2** | `W2HttpServer` + `HttpLoadDriver` | `jdk.httpserver` endpoint (`/work?kb=32`, `/clear`, `/stats`, `/health`) under concurrent load followed by 30s cooldown to measure memory return to the OS. |
| **W3** | `W3ThreadsAndClasses` | Generates and executes `N` distinct `v52.0` bytecode classes across `M` child `ClassLoader`s and parks `T` threads at recursion depth `D` to measure Metaspace and demand-paged thread stack commit. |
| **W4** | `W4Compression` | Lossless round-trip `Deflater`/`Inflater`, `GZIP`, and `JAR` compression across JSON, logs, and mixed payloads (`4 KB`–`8 MB`, levels `1/6/9`) with SHA-256 verification (for Phase 5 `zlib` vs `zlib-rs`). |

## Scripts

- `bench/run-phase0-validation.sh`: Executes the pending Phase 0 live checks (`-Xlog:gc+init` across all 4 profiles + NMT summary on `512m/1c`).
- `bench/run-baseline.sh [image_tag] [runs] [out_dir]`: Compiles `bench/src/*.java`, runs `W1`–`W4` × `4 profiles` × `5 runs`, records `/proc/<pid>/status`, `/proc/<pid>/smaps_rollup`, `docker stats`, NMT (Reserved vs Committed), `GC.heap_info`, GC pauses, latency percentiles, cooldown RSS, `OOMKilled`, and computes median & standard deviation.
- `bench/measure-build.sh`: Times clean `make images` and single-`.cpp` incremental HotSpot rebuilds (`5 runs`, median & stddev) inside `builder-base` without altering host `src/` or `make/`.
