import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * W1: Idle workload.
 * Measures base JVM footprint (RSS, NMT, startup time, GC selection) while sleeping.
 *
 * Env vars:
 *   BENCH_DURATION_SEC: seconds to sleep before exit (default: 30; 0 = sleep until SIGTERM)
 */
public final class W1Idle {
    public static void main(String[] args) throws InterruptedException {
        long durationSec = Long.parseLong(System.getenv().getOrDefault("BENCH_DURATION_SEC", "30"));
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        long pid = ProcessHandle.current().pid();

        List<String> gcs = ManagementFactory.getGarbageCollectorMXBeans()
                .stream()
                .map(GarbageCollectorMXBean::getName)
                .collect(Collectors.toList());

        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        MemoryUsage nonHeap = mem.getNonHeapMemoryUsage();

        System.out.printf(
                "READY_MS=%d PID=%d GCs=%s HEAP_INIT=%d HEAP_USED=%d HEAP_COMMITTED=%d HEAP_MAX=%d NONHEAP_USED=%d NONHEAP_COMMITTED=%d%n",
                uptimeMs,
                pid,
                String.join(";", gcs),
                heap.getInit(),
                heap.getUsed(),
                heap.getCommitted(),
                heap.getMax(),
                nonHeap.getUsed(),
                nonHeap.getCommitted()
        );
        System.out.flush();

        CountDownLatch shutdown = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(shutdown::countDown, "w1-shutdown"));

        if (durationSec <= 0) {
            shutdown.await();
        } else {
            shutdown.await(durationSec, TimeUnit.SECONDS);
        }
    }
}
