import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;

/**
 * W4: Compression/decompression workload (java.util.zip: Deflater/Inflater, GZIP, JAR).
 * Verifies lossless round-trip equality and emits deterministic SHA-256 + throughput metrics
 * for comparing bundled/system zlib vs zlib-rs in Phase 5.
 *
 * Env vars:
 *   BENCH_ITERS: timed iterations per case (default: 5)
 *   BENCH_WARMUP: warmup iterations per case (default: 2)
 *   BENCH_MAX_KB: maximum payload size in KB (default: 8192)
 */
public final class W4Compression {
    private static final int[] SIZES_KB = {4, 64, 1024, 8192};
    private static final int[] LEVELS = {1, 6, 9};
    private static final String[] PROFILES = {"json", "logs", "mixed"};

    public static void main(String[] args) throws Exception {
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "5"));
        int warmup = Integer.parseInt(System.getenv().getOrDefault("BENCH_WARMUP", "2"));
        int maxKb = Integer.parseInt(System.getenv().getOrDefault("BENCH_MAX_KB", "8192"));

        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
        boolean cpuSupported = threadBean.isCurrentThreadCpuTimeSupported();
        if (cpuSupported && !threadBean.isThreadCpuTimeEnabled()) {
            threadBean.setThreadCpuTimeEnabled(true);
        }

        System.out.printf("PID=%d READY_MS=%d CPU_TIME_SUPPORTED=%s%n",
                ProcessHandle.current().pid(),
                ManagementFactory.getRuntimeMXBean().getUptime(),
                cpuSupported);
        System.out.println("format,profile,size_bytes,level,compressed_bytes,ratio,sha256,compress_mb_s,decompress_mb_s,cpu_ms,wall_ms");

        for (String profile : PROFILES) {
            for (int kb : SIZES_KB) {
                if (kb > maxKb) {
                    continue;
                }
                byte[] input = generateCorpus(profile, kb * 1024);

                for (int level : LEVELS) {
                    runCase("deflate", profile, input, level, warmup, iters, threadBean, cpuSupported);
                    runCase("gzip", profile, input, level, warmup, iters, threadBean, cpuSupported);
                    if (kb >= 64) {
                        runCase("jar", profile, input, level, warmup, iters, threadBean, cpuSupported);
                    }
                }
            }
        }
    }

    private static void runCase(
            String format,
            String profile,
            byte[] input,
            int level,
            int warmup,
            int iters,
            ThreadMXBean threadBean,
            boolean cpuSupported
    ) throws Exception {
        for (int i = 0; i < warmup; i++) {
            byte[] c = compress(format, input, level);
            byte[] d = decompress(format, c, input.length);
            if (!Arrays.equals(input, d)) {
                throw new IllegalStateException("Warmup mismatch for " + format + "/" + profile + "/L" + level);
            }
        }

        long compWallNs = 0;
        long decompWallNs = 0;
        long cpuNs = 0;
        byte[] lastCompressed = null;

        for (int i = 0; i < iters; i++) {
            long cpuStart = cpuSupported ? threadBean.getCurrentThreadCpuTime() : 0L;

            long t0 = System.nanoTime();
            byte[] compressed = compress(format, input, level);
            long t1 = System.nanoTime();
            byte[] restored = decompress(format, compressed, input.length);
            long t2 = System.nanoTime();

            long cpuEnd = cpuSupported ? threadBean.getCurrentThreadCpuTime() : 0L;

            if (!Arrays.equals(input, restored)) {
                throw new IllegalStateException("Round-trip mismatch for " + format + "/" + profile + "/L" + level);
            }
            compWallNs += (t1 - t0);
            decompWallNs += (t2 - t1);
            cpuNs += Math.max(0L, cpuEnd - cpuStart);
            lastCompressed = compressed;
        }

        double totalMb = ((double) input.length * iters) / (1024.0 * 1024.0);
        double compMbS = totalMb / Math.max(1e-9, compWallNs / 1e9);
        double decompMbS = totalMb / Math.max(1e-9, decompWallNs / 1e9);
        double wallMs = (compWallNs + decompWallNs) / 1e6;
        double cpuMs = cpuSupported ? (cpuNs / 1e6) : -1.0;
        double ratio = (double) lastCompressed.length / input.length;
        String sha = sha256Hex(lastCompressed);

        System.out.printf(Locale.ROOT, "%s,%s,%d,%d,%d,%.4f,%s,%.2f,%.2f,%.2f,%.2f%n",
                format, profile, input.length, level, lastCompressed.length, ratio, sha,
                compMbS, decompMbS, cpuMs, wallMs);
    }

    private static byte[] compress(String format, byte[] input, int level) throws IOException {
        switch (format) {
            case "deflate":
                return deflate(input, level);
            case "gzip":
                return gzip(input, level);
            case "jar":
                return jar(input, level);
            default:
                throw new IllegalArgumentException("Unknown format: " + format);
        }
    }

    private static byte[] decompress(String format, byte[] compressed, int expectedSize) throws Exception {
        switch (format) {
            case "deflate":
                return inflate(compressed, expectedSize);
            case "gzip":
                return gunzip(compressed, expectedSize);
            case "jar":
                return unjar(compressed, expectedSize);
            default:
                throw new IllegalArgumentException("Unknown format: " + format);
        }
    }

    private static byte[] deflate(byte[] input, int level) {
        Deflater deflater = new Deflater(level);
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(input.length / 2 + 64);
            byte[] buf = new byte[8192];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(byte[] compressed, int expectedSize) throws Exception {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream out = new ByteArrayOutputStream(expectedSize);
            byte[] buf = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n == 0 && inflater.needsInput()) {
                    break;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            inflater.end();
        }
    }

    private static byte[] gzip(byte[] input, int level) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(input.length / 2 + 64);
        try (GZIPOutputStream gz = new GZIPOutputStream(baos) {
            {
                this.def.setLevel(level);
            }
        }) {
            gz.write(input);
        }
        return baos.toByteArray();
    }

    private static byte[] gunzip(byte[] compressed, int expectedSize) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(expectedSize);
        byte[] buf = new byte[8192];
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            int n;
            while ((n = gz.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static byte[] jar(byte[] input, int level) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(input.length / 2 + 256);
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            jos.setLevel(level);
            int parts = 4;
            int chunk = input.length / parts;
            for (int i = 0; i < parts; i++) {
                int start = i * chunk;
                int len = (i == parts - 1) ? (input.length - start) : chunk;
                JarEntry entry = new JarEntry("data/part-" + i + ".bin");
                entry.setTime(1700000000000L);
                jos.putNextEntry(entry);
                jos.write(input, start, len);
                jos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private static byte[] unjar(byte[] compressed, int expectedSize) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(expectedSize);
        byte[] buf = new byte[8192];
        try (JarInputStream jis = new JarInputStream(new ByteArrayInputStream(compressed))) {
            while (jis.getNextJarEntry() != null) {
                int n;
                while ((n = jis.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
            }
        }
        return out.toByteArray();
    }

    private static byte[] generateCorpus(String profile, int targetBytes) {
        Random rnd = new Random(0x52344A_00L + profile.hashCode() + targetBytes);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(targetBytes + 256);

        if ("json".equals(profile)) {
            int i = 0;
            while (baos.size() < targetBytes) {
                String line = String.format(Locale.ROOT,
                        "{\"id\":%d,\"service\":\"auth-edge\",\"status\":%d,\"latencyMs\":%.2f,\"ok\":%s}\n",
                        i++, 200 + (i % 5) * 100, (rnd.nextInt(5000) / 100.0), (i % 3 != 0)
                );
                baos.writeBytes(line.getBytes(StandardCharsets.UTF_8));
            }
        } else if ("logs".equals(profile)) {
            int i = 0;
            while (baos.size() < targetBytes) {
                String line = String.format(Locale.ROOT,
                        "2026-12-12T10:%02d:%02dZ INFO worker-%d request=%06x duration_ms=%d heap_free=%d\n",
                        (i / 60) % 60, i % 60, i % 16, rnd.nextInt(0xFFFFFF), rnd.nextInt(150), rnd.nextInt(65536)
                );
                baos.writeBytes(line.getBytes(StandardCharsets.UTF_8));
                i++;
            }
        } else {
            byte[] buf = new byte[targetBytes];
            for (int i = 0; i < targetBytes; i++) {
                buf[i] = (i % 4 == 0) ? (byte) rnd.nextInt(256) : (byte) ('A' + (i % 26));
            }
            return buf;
        }
        return Arrays.copyOf(baos.toByteArray(), targetBytes);
    }

    private static String sha256Hex(byte[] data) throws NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
