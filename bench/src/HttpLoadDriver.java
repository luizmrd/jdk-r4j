import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zero-dependency HTTP load driver (fallback when wrk/hey/k6 are absent).
 * Usage: java HttpLoadDriver <url> <concurrency> <durationSec>
 */
public final class HttpLoadDriver {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("Usage: HttpLoadDriver <url> <concurrency> <durationSec>");
            System.exit(2);
        }

        URI uri = URI.create(args[0]);
        int concurrency = Math.max(1, Integer.parseInt(args[1]));
        int durationSec = Integer.parseInt(args[2]);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        if (durationSec <= 0) {
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                System.out.printf("status=%d bytes=%d%n", resp.statusCode(), resp.body().length);
                return;
            }
            System.err.printf("Unexpected status=%d%n", resp.statusCode());
            System.exit(1);
        }

        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong okCount = new AtomicLong(0);
        AtomicLong errCount = new AtomicLong(0);
        List<Long> latenciesNs = Collections.synchronizedList(new ArrayList<>(4096));
        CountDownLatch done = new CountDownLatch(concurrency);

        long startNs = System.nanoTime();
        for (int i = 0; i < concurrency; i++) {
            Thread worker = new Thread(() -> {
                HttpRequest req = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
                while (running.get()) {
                    long t0 = System.nanoTime();
                    try {
                        HttpResponse<byte[]> resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
                        long t1 = System.nanoTime();
                        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                            okCount.incrementAndGet();
                            latenciesNs.add(t1 - t0);
                        } else {
                            errCount.incrementAndGet();
                        }
                    } catch (Exception e) {
                        errCount.incrementAndGet();
                    }
                }
                done.countDown();
            }, "load-worker-" + i);
            worker.start();
        }

        Thread.sleep(durationSec * 1000L);
        running.set(false);
        done.await();
        double elapsedSec = (System.nanoTime() - startNs) / 1e9;

        long[] sorted = latenciesNs.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(sorted);

        double rps = okCount.get() / Math.max(1e-9, elapsedSec);
        double p50 = percentileMs(sorted, 0.50);
        double p95 = percentileMs(sorted, 0.95);
        double p99 = percentileMs(sorted, 0.99);
        double max = sorted.length == 0 ? 0.0 : sorted[sorted.length - 1] / 1e6;

        System.out.printf(Locale.ROOT,
                "requests=%d errors=%d elapsed_s=%.2f rps=%.2f p50_ms=%.2f p95_ms=%.2f p99_ms=%.2f max_ms=%.2f%n",
                okCount.get(), errCount.get(), elapsedSec, rps, p50, p95, p99, max
        );
    }

    private static double percentileMs(long[] sortedNs, double q) {
        if (sortedNs.length == 0) {
            return 0.0;
        }
        int idx = (int) Math.ceil(q * sortedNs.length) - 1;
        idx = Math.max(0, Math.min(idx, sortedNs.length - 1));
        return sortedNs[idx] / 1e6;
    }
}
