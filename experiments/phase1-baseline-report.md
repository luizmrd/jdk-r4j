# Fase 1 — Infra de Build e Baseline (`jdk-r4j` / OpenJDK 29-ea)

- **Branch base**: `opt/container-memory` (commit base do OpenJDK: `becba0eebd0`; commit do build V0: `6a5f89040beb`)
- **Restrição verificada**: nenhum arquivo em `src/` ou `make/` foi modificado.
- **Status de execução**: Etapas 2(a), 2(b) e 2(c) concluídas e medidas em Docker Desktop (`opt/container-memory`). Etapas 2(d)–2(f) aguardando confirmação do usuário.

---

## 0. Ambiente Docker / WSL2 e Configuração do Compilador

| Recurso / Parâmetro | Valor Medido / Observado |
|---|---|
| **Docker Engine / OS** | Docker `29.7.2` (`OSType=linux`, backend WSL2 `microsoft-standard-WSL2`) |
| **CPUs expostas ao Docker/WSL2** | `4` vCPUs (`NPROC=4`, `JOBS=4` no build) |
| **Memória exposta ao Docker/WSL2** | `8,328,425,472` bytes (`7942 MB` visíveis no container via `free -m`) |
| **Compilador C/C++** | `gcc (Ubuntu 14.2.0-4ubuntu2~24.04.2) 14.2.0` |
| **Linker** | `GNU ld (GNU Binutils for Ubuntu) 2.42` |
| **BootJDK** | OpenJDK `27+35-2325` (`openjdk version "27" 2026-09-15`) |
| **Tamanho da imagem `jdk-r4j:v0`** | `286,902,003` bytes (`~273.6 MiB`) |
| **Tempo do build único inicial V0** | `real 827.02s` (`~13.8 min`) \| `user 2295.89s` \| `sys 408.86s` *(1 execução; baseline de 5 execuções pendente na etapa 2f)* |

---

## 1. Fase 0 — Verificação no Código e Validação Prática (`jdk-r4j:v0`)

| Item | Status (Código + Prática) | Evidência (`arquivo:linha` / log) |
|---|---|---|
| **Compact Object Headers** | `true` por padrão (**JEP 534**) — NÃO reimplementar | `src/hotspot/share/runtime/globals.hpp:135-136`, commit `630b8319b9f` |
| **#1 `MaxMetaspaceSize` + `CompressedClassSpaceSize=1G`** | **CONFIRMADO** (`1G` é reserva virtual; commit `65,536 B`) | `globals.hpp:1407-1416`, `metaspace.cpp:633-666`, `experiments/results/phase0/nmt-512m-1c.log` |
| **#2 `ReservedCodeCacheSize=240M`** | **CONFIRMADO** (`253,723,136 B` reservados vs `7,815,680 B` commitados em `-version`) | `c2_globals_x86.hpp:51-66`, `heap.cpp:195-245`, `experiments/results/phase0/nmt-512m-1c.log` |
| **#3 G1 selecionado em todos os ambientes** | **CONFIRMADO** (**JEP 523** — G1 em todos os 4 perfis) | `gcConfig.cpp:97-113`, `experiments/results/phase0/gc-init-*.log` |
| **#4 `TrimNativeHeapInterval=0` / `malloc_trim`** | `CONFIRMADO` no código (efeito em RSS pendente W2/Fase 3) | `globals.hpp:2006-2011`, `os_linux.inline.hpp:51-56`, `os_linux.cpp:5523-5550` |
| **#5 `G1PeriodicGCInterval=0`** | **CONFIRMADO** (`Periodic GC: Disabled` nos 4 perfis) | `g1_globals.hpp:338-354`, `experiments/results/phase0/gc-init-*.log` |
| **#6 `MaxRAMPercentage=25` / `MinRAMPercentage=50`** | **CONFIRMADO** (`Heap Max Capacity`: `126M` em 256M; `128M` em 512M; `256M` em 1G) | `gc_globals.hpp:259-270`, `gcArguments.cpp:89-103`, `experiments/results/phase0/gc-init-*.log` |
| **#7 `ThreadStackSize=1024K`** | **CONFIRMADO** (11 threads: `13,631,488 B` stack reservado vs `385,024 B` commitado) | `globals_linux_x86.hpp:31-33`, `os_linux.cpp:1088-1104`, `experiments/results/phase0/nmt-512m-1c.log` |
| **#8 Build padrão completo** | **CONFIRMADO** (`jdk-r4j:v0` = `286,902,003` bytes) | `hotspot.m4:56-58`, `jvm-features.m4:44-50`, `docker/build.sh` |
| **#9 `UseStringDeduplication=false`** | `CONFIRMADO` no código (efeito dependente de workload) | `src/hotspot/share/runtime/globals.hpp:1849` |
| **#10 Sem Dockerfile / `MALLOC_ARENA_MAX`** | `CONFIRMADO` (efeito de alocador a medir na Fase 3) | Workflows CI em `.github/workflows/` |

### 1.1 GC Selecionado por Perfil (`java -Xlog:gc+init -version`)

| Perfil | `--cpus` | `--memory` | CPUs / RAM Vistas | GC Selecionado | `Heap Max Capacity` | Workers (Parallel / Conc / Refinement) | Periodic GC | Evidência |
|---|---:|---:|---|---|---|---|---|---|
| `256m / 1 vCPU` | `1` | `256m` | `4 total, 1 available` / `256M` | **G1** (JEP 523) | `126M` (~50%, `MinRAMPercentage`) | `1` / `1` / `1` | `Disabled` | `experiments/results/phase0/gc-init-256m-1c.log` |
| `512m / 1 vCPU` | `1` | `512m` | `4 total, 1 available` / `512M` | **G1** (JEP 523) | `128M` (25%, `MaxRAMPercentage`) | `1` / `1` / `1` | `Disabled` | `experiments/results/phase0/gc-init-512m-1c.log` |
| `512m / 2 vCPU` | `2` | `512m` | `4 total, 2 available` / `512M` | **G1** (JEP 523) | `128M` (25%, `MaxRAMPercentage`) | `2` / `1` / `2` | `Disabled` | `experiments/results/phase0/gc-init-512m-2c.log` |
| `1g / 2 vCPU` | `2` | `1g` | `4 total, 2 available` / `1024M` | **G1** (JEP 523) | `256M` (25%, `MaxRAMPercentage`) | `2` / `1` / `2` | `Disabled` | `experiments/results/phase0/gc-init-1g-2c.log` |

### 1.2 NMT Reservado vs Commitado (`512m / 1 vCPU`, `java -XX:NativeMemoryTracking=summary -XX:+UnlockDiagnosticVMOptions -XX:+PrintNMTStatistics -version`)

| Categoria NMT | Reservado (bytes) | Commitado (bytes) | Razão Commitado / Reservado | Observação |
|---|---:|---:|---:|---|
| **Total** | `1,565,454,397` (`~1492.9 MiB`) | `37,863,485` (`~36.1 MiB`) | `2.42%` | `malloc: 3,412,029 B`, `mmap committed: 34,451,456 B` |
| **Java Heap** | `134,217,728` (`128.0 MiB`) | `10,485,760` (`10.0 MiB`) | `7.81%` | Heap inicial `8M` expandido até `10M` |
| **Class** (incl. Class Space) | `1,073,799,478` (`~1024.1 MiB`) | `123,190` (`~120.3 KiB`) | `0.01%` | `Class space` reserva `1 GiB` virtual, commita `65,536 B` |
| **Code** | `253,723,136` (`~242.0 MiB`) | `7,815,680` (`~7.45 MiB`) | `3.08%` | Reserva de ~240 MiB é virtual; commit sob demanda |
| **Thread** (`11` threads) | `13,680,458` (`~13.05 MiB`) | `433,994` (`~423.8 KiB`) | `3.17%` | Stack: `13,631,488 B` reservado vs `385,024 B` commitado |
| **Shared class space (CDS)** | `16,777,312` (`16.0 MiB`) | `15,384,672` (`~14.67 MiB`) | `91.70%` | Arquivo CDS mapeado |
| **GC** | `3,969,122` (`~3.79 MiB`) | `1,310,818` (`~1.25 MiB`) | `33.03%` | Estruturas iniciais do G1 |
| **Symbol** | `1,160,286` (`~1.11 MiB`) | `1,160,286` (`~1.11 MiB`) | `100.00%` | Tabela de símbolos |
| **Metaspace (non-class)** | `67,121,440` (`~64.0 MiB`) | `143,648` (`~140.3 KiB`) | `0.21%` | Reserva virtual vs commit real |

> **Nota para a etapa 2(d)**: No JDK 29-ea, `-XX:+PrintNMTStatistics` imprime os valores NMT em **bytes sem sufixo `KB`** (ex.: `reserved=1565454397, committed=37863485`), enquanto `jcmd VM.native_memory summary` pode usar escala `KB`. Na etapa 2(d), validar o parser `parse_nmt_kb` de `bench/run-baseline.sh` para suportar ambos os formatos.

---

## 2. Variantes de Imagem (`V0`–`V3`) e Justificativa de Features da V2

| Variante | Target Docker | Configuração | Tamanho da Imagem |
|---|---|---|---|
| **V0** | `runtime-v0` (`jdk-r4j:v0`) | `configure` padrão, JDK completo (`ubuntu:24.04` + non-root `10001:10001`) | `286,902,003` bytes (`~273.6 MiB`) |
| **V1** | `runtime-v1` (`jdk-r4j:v1`) | V0 + apenas `JAVA_TOOL_OPTIONS` (Fase 3) | `PENDENTE (Fase 3)` |
| **V2** | `runtime-v2` (`jdk-r4j:v2`) | `--enable-headless-only --enable-linkable-runtime --with-jvm-variants=server --with-jvm-features=-dtrace,-epsilongc,-jfr,-jni-check,-jvmti,-parallelgc,-shenandoahgc,-vm-structs,-zgc,opt-size --with-native-debug-symbols=none --with-zlib=system` + `jlink` (`--strip-debug --no-header-files --no-man-pages --compress=zip-6`, incluindo `jdk.jcmd,jdk.attach`) + `strip` + `java -Xshare:dump` | `PENDENTE (construção V2)` |
| **V2-slim** | `runtime-v2` (sem `jdk.jcmd,jdk.attach`) | Variante de comparação pura de tamanho de imagem sem módulos de diagnóstico ao vivo | `PENDENTE (comparação final)` |
| **V3** | `runtime-v3` (`jdk-r4j:v3`) | V2 + `jvm-tuner` (Fase 4) | `PENDENTE (Fase 4)` |

---

## 3. Baseline V0 — Runtime em Containers (5 execuções: mediana ± desvio padrão)

*(Aguardando execução das etapas 2d e 2e)*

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

## 4. Baseline de Tempo de Build (`V0` — etapa 2f)

| Fase (`CONF=v0`, `make images`) | `real` (s) | `user` (s) | `sys` (s) | Cores (`JOBS`/`nproc`) | Memória Builder (MB) | Compilador | `libjvm.so` (bytes) |
|---|---:|---:|---:|---:|---:|---|---:|
| Build limpo inicial (1 execução, etapa 2b) | `827.02` | `2295.89` | `408.86` | `4` / `4` | `7942` | `gcc 14.2.0` / `GNU ld 2.42` | `PENDENTE` |
| Build limpo (5 execuções, etapa 2f) | `PENDENTE` | `PENDENTE` | `PENDENTE` | `4` / `4` | `7942` | `gcc 14.2.0` / `GNU ld 2.42` | `PENDENTE` |
| Rebuild incremental (1 `.cpp` do HotSpot, 5 execuções) | `PENDENTE` | `PENDENTE` | `PENDENTE` | `4` / `4` | `7942` | `gcc 14.2.0` / `GNU ld 2.42` | `PENDENTE` |

**Estimativa de duração para etapa 2(f)**: 1 build limpo levou `827.02s` (`~13.8 min`). Para `RUNS=5` completos (`5` limpos + `5` incrementais), o tempo estimado é de **~69 min só nos 5 builds limpos** + ~5–15 min nos incrementais (~75–85 min totais).
