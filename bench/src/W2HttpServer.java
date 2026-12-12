import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * W2: HTTP server workload (jdk.httpserver).
 * Simulates realistic short-lived + bounded medium-lived allocations under load,
 * plus /clear and cooldown support to measure memory return to the OS.
 *
 * Env vars:
 *   BENCH_PORT: listen port (default: 8080)
 *   BENCH_THREADS: fixed executor pool size (default: 16)
 *   BENCH_CACHE_ENTRIES: bounded ring buffer slots (default: 256)
 */
public final class W2HttpServer {
    private static final int DEFAULT_PORT = 8080;
    private static final int DEFAULT_THREADS = 16;
    private static final int DEFAULT_CACHE_ENTRIES = 256;

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("BENCH_PORT", String.valueOf(DEFAULT_PORT)));
        int threads = Integer.parseInt(System.getenv().getOrDefault("BENCH_THREADS", String.valueOf(DEFAULT_THREADS)));
        int cacheEntries = Integer.parseInt(
                System.getenv().getOrDefault("BENCH_CACHE_ENTRIES", String.valueOf(DEFAULT_CACHE_ENTRIES))
        );

        AtomicReferenceArray<byte[]> ringBuffer = new AtomicReferenceArray<>(Math.max(1, cacheEntries));
        AtomicInteger ringIndex = new AtomicInteger(0);
        AtomicLong requestCounter = new AtomicLong(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 1024);
        server.setExecutor(Executors.newFixedThreadPool(threads));

        server.createContext("/health", exchange -> {
            byte[] body = "{\"status\":\"ok\"}\n".getBytes(StandardCharsets.UTF_8);
            sendJson(exchange, 200, body);
        });

        server.createContext("/work", exchange -> {
            int kb = parseKbParam(exchange.getRequestURI().getQuery(), 64);
            int bytes = Math.max(1024, Math.min(kb, 4096) * 1024);

            // Short-lived allocation mimicking request parsing/serialization
            StringBuilder sb = new StringBuilder(Math.min(bytes, 16384));
            sb.append("{\"seq\":").append(requestCounter.incrementAndGet()).append(",\"data\":\"");
            for (int i = 0; i < 64; i++) {
                sb.append("0123456789abcdef");
            }
            sb.append("\"}");

            // Medium-lived bounded ring buffer allocation
            byte[] retained = new byte[bytes];
            retained[0] = (byte) kb;
            retained[bytes - 1] = (byte) sb.length();
            int idx = Math.floorMod(ringIndex.getAndIncrement(), ringBuffer.length());
            ringBuffer.set(idx, retained);

            byte[] response = String.format(Locale.ROOT,
                    "{\"ok\":true,\"kb\":%d,\"seq\":%d}\n",
                    kb,
                    requestCounter.get()
            ).getBytes(StandardCharsets.UTF_8);
            sendJson(exchange, 200, response);
        });

        server.createContext("/clear", exchange -> {
            for (int i = 0; i < ringBuffer.length(); i++) {
                ringBuffer.set(i, null);
            }
            byte[] response = "{\"cleared\":true}\n".getBytes(StandardCharsets.UTF_8);
            sendJson(exchange, 200, response);
        });

        server.createContext("/stats", exchange -> {
            MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
            MemoryUsage heap = mem.getHeapMemoryUsage();
            List<GarbageCollectorMXBean> gcs = ManagementFactory.getGarbageCollectorMXBeans();
            long gcCount = 0;
            long gcTimeMs = 0;
            StringBuilder gcNames = new StringBuilder();
            for (int i = 0; i < gcs.size(); i++) {
                GarbageCollectorMXBean gc = gcs.get(i);
                if (i > 0) {
                    gcNames.append(";");
                }
                gcNames.append(gc.getName());
                if (gc.getCollectionCount() > 0) {
                    gcCount += gc.getCollectionCount();
                }
                if (gc.getCollectionTime() > 0) {
                    gcTimeMs += gc.getCollectionTime();
                }
            }

            String json = String.format(Locale.ROOT,
                    "{\"pid\":%d,\"uptimeMs\":%d,\"requests\":%d,\"threads\":%d,"
                            + "\"heapUsed\":%d,\"heapCommitted\":%d,\"heapMax\":%d,"
                            + "\"gcNames\":\"%s\",\"gcCount\":%d,\"gcTimeMs\":%d}%n",
                    ProcessHandle.current().pid(),
                    ManagementFactory.getRuntimeMXBean().getUptime(),
                    requestCounter.get(),
                    ManagementFactory.getThreadMXBean().getThreadCount(),
                    heap.getUsed(),
                    heap.getCommitted(),
                    heap.getMax(),
                    gcNames,
                    gcCount,
                    gcTimeMs
            );
            sendJson(exchange, 200, json.getBytes(StandardCharsets.UTF_8));
        });

        server.start();
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        long pid = ProcessHandle.current().pid();
        System.out.printf("READY_MS=%d PID=%d PORT=%d THREADS=%d CACHE_ENTRIES=%d%n",
                uptimeMs, pid, port, threads, cacheEntries);
        System.out.flush();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(1), "w2-shutdown"));
    }

    private static int parseKbParam(String query, int defaultKb) {
        if (query == null || query.isEmpty()) {
            return defaultKb;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && "kb".equals(pair.substring(0, eq))) {
                try {
                    return Integer.parseInt(pair.substring(eq + 1));
                } catch (NumberFormatException ignored) {
                    return defaultKb;
                }
            }
        }
        return defaultKb;
    }

    private static void sendJson(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }
}
