# Phase 0 Live Verification Summary (`jdk-r4j:v0`)

Generated: 2026-12-12T12:57:32Z

## 1. GC Selected by Container Profile (`java -Xlog:gc+init -version`)

| Profile | `--cpus` | `--memory` | Selected GC / Key Log Line |
|---|---:|---:|---|
| 256m / 1 vCPU | 1 | 256m | `[0.006s][info][gc,init] Periodic GC: Disabled` |
| 512m / 1 vCPU | 1 | 512m | `[0.005s][info][gc,init] Periodic GC: Disabled` |
| 512m / 2 vCPU | 2 | 512m | `[0.007s][info][gc,init] Periodic GC: Disabled` |
| 1g / 2 vCPU | 2 | 1g | `[0.004s][info][gc,init] Periodic GC: Disabled` |

## 2. NMT Reserved vs Committed (`512m / 1 vCPU`, `-version`)

```text
Native Memory Tracking:

Total: reserved=1565454397, committed=37863485
       malloc: 3412029 #4379, peak=3341583 #4397
       mmap:   reserved=1562042368, committed=34451456

-                 Java Heap (reserved=134217728, committed=10485760)
                            (mmap: reserved=134217728, committed=10485760, at peak)

-                     Class (reserved=1073799478, committed=123190)
                            (classes #585)
                            (  instance classes #433, array classes #152)
                            (malloc=57654 tag=Class #539) (peak=57750 #537)
                            (mmap: reserved=1073741824, committed=65536, at peak)
                            (  Metadata:   )
                            (    reserved=67108864, committed=131072)
                            (    used=86184)
                            (    waste=44888 =34.25%)
                            (  Class space:)
                            (    reserved=1073741824, committed=65536)
                            (    used=12848)
                            (    waste=52688 =80.40%)

-                    Thread (reserved=13680458, committed=433994)
                            (threads #11)
                            (stack: reserved=13631488, committed=385024, peak=385024)
                            (malloc=33370 tag=Thread #94) (peak=42242 #112)
                            (arena=15600 #26) (peak=72656 #12)

-                      Code (reserved=253723136, committed=7815680)
                            (malloc=52816 tag=Code #1342) (peak=52840 #1343)
                            (mmap: reserved=253636608, committed=7729152, at peak)
                            (arena=33712 #1) (peak=34696 #2)

-                        GC (reserved=3969122, committed=1310818)
                            (malloc=1085538 tag=GC #219) (peak=1085746 #225)
                            (mmap: reserved=2883584, committed=225280, at peak)

-                 GCCardSet (reserved=296, committed=296)
                            (malloc=296 tag=GCCardSet #4) (at peak)

-                  Compiler (reserved=236442, committed=236442)
                            (malloc=2978 tag=Compiler #30) (peak=3346 #32)
                            (arena=233464 #6) (peak=642304 #14)

-                  Internal (reserved=59340, committed=59340)
                            (malloc=22476 tag=Internal #416) (peak=22572 #420)
                            (mmap: reserved=36864, committed=36864, at peak)

-                    Symbol (reserved=1160286, committed=1160286)
                            (malloc=791646 tag=Symbol #171) (at peak)
                            (arena=368640 #1) (at peak)

-    Native Memory Tracking (reserved=82798, committed=82798)
                            (malloc=3976 tag=Native Memory Tracking #71) (peak=4152 #75)
                            (tracking overhead=78822)

-        Shared class space (reserved=16777312, committed=15384672, readonly=0)
                            (malloc=96 tag=Shared class space #2) (at peak)
                            (mmap: reserved=16777216, committed=15384576, peak=15622144)

-               Arena Chunk (reserved=410304, committed=410304)
                            (malloc=410304 tag=Arena Chunk #60) (peak=1061720 #61)

-                   Tracing (reserved=4205, committed=4205)
                            (malloc=4205 tag=Tracing #25) (at peak)

-                   Logging (reserved=110720, committed=110720)
                            (malloc=110720 tag=Logging #26) (at peak)

-                Statistics (reserved=128, committed=128)
                            (malloc=128 tag=Statistics #2) (at peak)

-                 Arguments (reserved=78, committed=78)
                            (malloc=78 tag=Arguments #4) (at peak)

-                    Module (reserved=33280, committed=33280)
                            (malloc=33280 tag=Module #881) (at peak)

-                 Safepoint (reserved=8192, committed=8192)
                            (mmap: reserved=8192, committed=8192, at peak)

-           Synchronization (reserved=17273, committed=17273)
                            (malloc=17273 tag=Synchronization #321) (at peak)

-            Serviceability (reserved=26748, committed=26748)
                            (malloc=26748 tag=Serviceability #121) (at peak)

-                 Metaspace (reserved=67121440, committed=143648)
                            (malloc=12576 tag=Metaspace #9) (at peak)
                            (mmap: reserved=67108864, committed=131072, at peak)

-      String Deduplication (reserved=757, committed=757)
                            (malloc=757 tag=String Deduplication #11) (at peak)

-           Object Monitors (reserved=1536, committed=1536)
                            (malloc=1536 tag=Object Monitors #4) (at peak)

-                       JNI (reserved=13340, committed=13340)
                            (malloc=13340 tag=JNI #27) (peak=14524 #31)

```
