# Fase 1 — Infra de Build e Baseline (`jdk-r4j` / OpenJDK 29-ea)

- **Branch base**: `opt/container-memory` (commit base do OpenJDK: `becba0eebd0`)
- **Restrição verificada**: nenhum arquivo em `src/` ou `make/` foi modificado.
- **Status de execução**: infraestrutura criada e workloads Java (`W1`–`W4` + `HttpLoadDriver`) compilados e validados localmente em Amazon Corretto JDK 17.0.14. Execuções em container **pendentes** porque o Docker Desktop está parado neste host Windows (`docker-desktop Stopped`).

---

## 1. Fase 0 — Status de Verificação no Código vs Validação Prática

| Item | Status (Código) | Evidência (`arquivo:linha` / commit) | Validação Prática em Container (`jdk-r4j:v0`) |
|---|---|---|---|
| **Compact Object Headers** | `true` por padrão (**JEP 534**) — NÃO reimplementar | `src/hotspot/share/runtime/globals.hpp:135-136`, commit `630b8319b9f` | `PENDENTE (Docker Desktop parado)` |
| **#1 `MaxMetaspaceSize` + `CompressedClassSpaceSize=1G`** | `PARCIAL` — `1G` é reserva virtual sob demanda | `src/hotspot/share/runtime/globals.hpp:1407-1416`, `metaspace.cpp:633-666` | `PENDENTE (Docker Desktop parado)` |
| **#2 `ReservedCodeCacheSize=240M`** | Reserva virtual (`48M x 5`); commit sob demanda | `c2_globals_x86.hpp:51-66`, `compilerDefinitions.cpp:249-261`, `heap.cpp:195-245` | `PENDENTE (Docker Desktop parado)` |
| **#3 G1 selecionado em todos os ambientes** | `CONFIRMADO` (**JEP 523**, commit `86637704fd0`) | `src/hotspot/share/gc/shared/gcConfig.cpp:97-113` | `PENDENTE (Docker Desktop parado)` |
| **#4 `TrimNativeHeapInterval=0` / `malloc_trim`** | `CONFIRMADO` — só glibc; musl retorna `false` | `globals.hpp:2006-2011`, `os_linux.inline.hpp:51-56`, `os_linux.cpp:5523-5550` | `PENDENTE (Docker Desktop parado)` |
| **#5 `G1PeriodicGCInterval=0`** | `CONFIRMADO` — desabilitado por padrão | `src/hotspot/share/gc/g1/g1_globals.hpp:338-354` | `PENDENTE (Docker Desktop parado)` |
| **#6 `MaxRAMPercentage=25` / `MinRAMPercentage=50`** | `CONFIRMADO` — ergonomia padrão | `gc_globals.hpp:259-270`, `gcArguments.cpp:89-103` | `PENDENTE (Docker Desktop parado)` |
| **#7 `ThreadStackSize=1024K`** | Reserva virtual; RSS por demand paging | `globals_linux_x86.hpp:31-33`, `os_linux.cpp:1088-1104` | `PENDENTE (Docker Desktop parado)` |
| **#8 Build padrão completo** | `CONFIRMADO` — todos GCs, GUI, JMODs, múltiplos CDS | `hotspot.m4:56-58`, `jvm-features.m4:44-50`, `jdk-options.m4:106-109,695-713` | `PENDENTE (Docker Desktop parado)` |
| **#9 `UseStringDeduplication=false`** | `CONFIRMADO` — desabilitado por padrão | `src/hotspot/share/runtime/globals.hpp:1849` | `PENDENTE (Docker Desktop parado)` |
| **#10 Sem Dockerfile / `MALLOC_ARENA_MAX`** | `CONFIRMADO` — sem config de container na raiz | Workflows CI em `.github/workflows/` | `PENDENTE (Docker Desktop parado)` |

### Tabela de Validação Prática Pendente da Fase 0 (`jdk-r4j:v0`)

| Teste | Comando | GC / Resultado Esperado (Hipótese) | Resultado Medido |
|---|---|---|---|
| GC em `256m / 1 vCPU` | `docker run --rm --cpus=1 --memory=256m jdk-r4j:v0 java -Xlog:gc+init -version` | G1 (JEP 523) | `PENDENTE (Docker Desktop parado)` |
| GC em `512m / 1 vCPU` | `docker run --rm --cpus=1 --memory=512m jdk-r4j:v0 java -Xlog:gc+init -version` | G1 (JEP 523) | `PENDENTE (Docker Desktop parado)` |
| GC em `512m / 2 vCPU` | `docker run --rm --cpus=2 --memory=512m jdk-r4j:v0 java -Xlog:gc+init -version` | G1 (JEP 523) | `PENDENTE (Docker Desktop parado)` |
| GC em `1g / 2 vCPU` | `docker run --rm --cpus=2 --memory=1g jdk-r4j:v0 java -Xlog:gc+init -version` | G1 (JEP 523) | `PENDENTE (Docker Desktop parado)` |
| NMT Reserved vs Committed | `docker run --rm --cpus=1 --memory=512m jdk-r4j:v0 java -XX:NativeMemoryTracking=summary -XX:+UnlockDiagnosticVMOptions -XX:+PrintNMTStatistics -version` | Code/Thread/Class reservados > commitados | `PENDENTE (Docker Desktop parado)` |

---

## 2. Variantes de Imagem (`V0`–`V3`) e Justificativa de Features da V2

| Variante | Target Docker | Configuração | Tamanho da Imagem |
|---|---|---|---|
| **V0** | `runtime-v0` (`jdk-r4j:v0`) | `configure` padrão, JDK completo (`ubuntu:24.04` + non-root `10001:10001`) | `PENDENTE (Docker Desktop parado)` |
| **V1** | `runtime-v1` (`jdk-r4j:v1`) | V0 + apenas `JAVA_TOOL_OPTIONS` (Fase 3) | `PENDENTE (Docker Desktop parado)` |
| **V2** | `runtime-v2` (`jdk-r4j:v2`) | `--enable-headless-only --enable-linkable-runtime --with-jvm-variants=server --with-jvm-features=-dtrace,-epsilongc,-jfr,-jni-check,-jvmti,-parallelgc,-shenandoahgc,-vm-structs,-zgc,opt-size --with-native-debug-symbols=none --with-zlib=system` + `jlink` (`--strip-debug --no-header-files --no-man-pages --compress=zip-6`) + `strip` + `java -Xshare:dump` | `PENDENTE (Docker Desktop parado)` |
| **V3** | `runtime-v3` (`jdk-r4j:v3`) | V2 + `jvm-tuner` (Fase 4) | `PENDENTE (Docker Desktop parado)` |

### Features removidas em V2 e impacto funcional

- `-dtrace`: remove sondas USDT/DTrace em `libjvm.so`.
- `-epsilongc`: remove `-XX:+UseEpsilonGC` (GC no-op apenas para benchmarks de alocação).
- `-jfr`: remove JDK Flight Recorder (`-XX:StartFlightRecording`, eventos JFR).
- `-jni-check`: remove `-Xcheck:jni`.
- `-jvmti`: remove suporte a `-javaagent`, debug remoto JDWP e profilers baseados em JVMTI.
- `-parallelgc`: remove `-XX:+UseParallelGC`.
- `-shenandoahgc`: remove `-XX:+UseShenandoahGC`.
- `-vm-structs`: remove metadados do Serviceability Agent (`jhsdb`).
- `-zgc`: remove `-XX:+UseZGC`.
- **Mantidos**: `serialgc`, `g1gc`, `cds`, `compiler1`, `compiler2`, `management`, `services` (preserva `jcmd`, NMT, `GC.heap_info` e `java.lang.management`), além de `opt-size` (`-Os` em `libjvm.so`, cujo eventual impacto de throughput será medido contra V0).

---

## 3. Baseline V0 — Runtime em Containers (5 execuções: mediana ± desvio padrão)

| Perfil | Workload | Startup `READY_MS` (ms) | `VmRSS` (KB) | `smaps_rollup` PSS (KB) | `docker stats` Mem | NMT Total Res / Com (KB) | NMT Heap / Class / Thread / Code / GC Com (KB) | Threads | GC Pausas / Soma (ms) | Throughput | p50 / p95 / p99 (ms) | Cooldown RSS (KB) | OOMKilled |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `256m / 1 vCPU` | `W1` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `256m / 1 vCPU` | `W2` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` |
| `256m / 1 vCPU` | `W3` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `256m / 1 vCPU` | `W4` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `PENDENTE` |
| `512m / 1 vCPU` | `W1` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `512m / 1 vCPU` | `W2` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` |
| `512m / 1 vCPU` | `W3` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `512m / 1 vCPU` | `W4` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `PENDENTE` |
| `512m / 2 vCPU` | `W1` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `512m / 2 vCPU` | `W2` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` |
| `512m / 2 vCPU` | `W3` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `512m / 2 vCPU` | `W4` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `PENDENTE` |
| `1g / 2 vCPU` | `W1` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `1g / 2 vCPU` | `W2` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` |
| `1g / 2 vCPU` | `W3` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `N/A` | `PENDENTE` |
| `1g / 2 vCPU` | `W4` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `N/A` | `N/A` | `PENDENTE` |

---

## 4. Baseline de Tempo de Build (`V0`, 5 execuções: mediana ± desvio padrão)

| Fase (`CONF=v0`, `make images`) | `real` (s) | `user` (s) | `sys` (s) | Cores (`nproc`) | Memória Builder (MB) | `libjvm.so` (bytes) |
|---|---:|---:|---:|---:|---:|---:|
| Build limpo (`make CONF=v0 images`) | `PENDENTE (Docker Desktop parado)` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` |
| Rebuild incremental (1 `.cpp` do HotSpot) | `PENDENTE (Docker Desktop parado)` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` | `PENDENTE` |

---

## 5. Comandos Exatos para Executar (após iniciar o Docker Desktop)

No WSL2 / Git Bash com o Docker Desktop em execução (`docker info` respondendo):

```bash
# 1. Construir V0 (baseline) e V2 (build enxuto + jlink + CDS)
./docker/build.sh v0
./docker/build.sh v2

# 2. Rodar a validação prática pendente da Fase 0
./bench/run-phase0-validation.sh

# 3. Rodar o baseline completo V0 (4 perfis x W1-W4 x 5 execuções)
./bench/run-baseline.sh jdk-r4j:v0 5 experiments/results/v0

# 4. Rodar o baseline de tempo de compilação (5 builds limpos + 5 incrementais)
RUNS=5 ./bench/measure-build.sh
```
