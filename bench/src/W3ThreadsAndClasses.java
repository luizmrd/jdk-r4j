import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * W3: Metaspace + Thread Stack pressure workload.
 * Emits valid Java 8 (classfile v52.0) bytecode for N distinct classes across M child ClassLoaders,
 * verifies & executes each class, then holds T active threads at recursion depth D so demand-paged
 * stack commit and Metaspace usage can be measured with NMT and smaps_rollup.
 *
 * Env vars:
 *   BENCH_CLASSES: number of generated classes (default: 500)
 *   BENCH_LOADERS: number of distinct ClassLoaders (default: 10)
 *   BENCH_THREADS: number of concurrent blocked threads (default: 128)
 *   BENCH_STACK_DEPTH: recursion depth per thread before parking (default: 32)
 *   BENCH_HOLD_SEC: seconds to hold classes and threads alive (default: 20)
 *   BENCH_VIRTUAL_THREADS: "true" to use virtual threads on JDK 21+ (default: false)
 */
public final class W3ThreadsAndClasses {
    private static final List<Class<?>> RETAINED_CLASSES = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        int numClasses = Integer.parseInt(System.getenv().getOrDefault("BENCH_CLASSES", "500"));
        int numLoaders = Math.max(1, Integer.parseInt(System.getenv().getOrDefault("BENCH_LOADERS", "10")));
        int numThreads = Integer.parseInt(System.getenv().getOrDefault("BENCH_THREADS", "128"));
        int stackDepth = Integer.parseInt(System.getenv().getOrDefault("BENCH_STACK_DEPTH", "32"));
        long holdSec = Long.parseLong(System.getenv().getOrDefault("BENCH_HOLD_SEC", "20"));
        boolean useVirtual = Boolean.parseBoolean(System.getenv().getOrDefault("BENCH_VIRTUAL_THREADS", "false"));

        List<DynClassLoader> loaders = new ArrayList<>(numLoaders);
        for (int i = 0; i < numLoaders; i++) {
            loaders.add(new DynClassLoader(W3ThreadsAndClasses.class.getClassLoader()));
        }

        long checksum = 0;
        for (int i = 0; i < numClasses; i++) {
            String binaryName = "bench.dyn.DynClass_" + i;
            String internalName = "bench/dyn/DynClass_" + i;
            byte[] bytecode = buildClassBytes(internalName);
            DynClassLoader loader = loaders.get(i % numLoaders);
            Class<?> cls = loader.define(binaryName, bytecode);
            RETAINED_CLASSES.add(cls);
            Method probe = cls.getMethod("probe", int.class);
            checksum += (int) probe.invoke(null, 4);
        }

        CountDownLatch allReady = new CountDownLatch(numThreads);
        CountDownLatch release = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>(numThreads);

        Class<?> probeClass = RETAINED_CLASSES.isEmpty() ? null : RETAINED_CLASSES.get(0);
        Method probeMethod = probeClass == null ? null : probeClass.getMethod("probe", int.class);

        for (int i = 0; i < numThreads; i++) {
            final int id = i;
            Runnable task = () -> {
                try {
                    if (probeMethod != null) {
                        probeMethod.invoke(null, Math.min(8, stackDepth));
                    }
                    recurseAndWait(stackDepth, allReady, release);
                } catch (Throwable t) {
                    System.err.println("Worker " + id + " failed: " + t);
                    allReady.countDown();
                }
            };
            Thread t = startThread(task, "w3-worker-" + i, useVirtual);
            threads.add(t);
        }

        allReady.await(30, TimeUnit.SECONDS);

        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        long pid = ProcessHandle.current().pid();
        MemoryUsage metaspace = findMetaspaceUsage();

        System.out.printf(
                "READY_MS=%d PID=%d CLASSES=%d THREADS=%d VIRTUAL=%s STACK_DEPTH=%d CHECKSUM=%d METASPACE_USED=%d METASPACE_COMMITTED=%d%n",
                uptimeMs,
                pid,
                RETAINED_CLASSES.size(),
                numThreads,
                useVirtual,
                stackDepth,
                checksum,
                metaspace != null ? metaspace.getUsed() : -1L,
                metaspace != null ? metaspace.getCommitted() : -1L
        );
        System.out.flush();

        if (holdSec > 0) {
            Thread.sleep(holdSec * 1000L);
        }

        release.countDown();
        for (Thread t : threads) {
            t.join(5000L);
        }
    }

    private static int recurseAndWait(int depth, CountDownLatch allReady, CountDownLatch release)
            throws InterruptedException {
        if (depth <= 0) {
            allReady.countDown();
            release.await();
            return 1;
        }
        return 1 + recurseAndWait(depth - 1, allReady, release);
    }

    private static Thread startThread(Runnable task, String name, boolean useVirtual) {
        if (useVirtual) {
            try {
                Method ofVirtual = Thread.class.getMethod("ofVirtual");
                Object builder = ofVirtual.invoke(null);
                Method nameMethod = builder.getClass().getMethod("name", String.class);
                nameMethod.invoke(builder, name);
                Method startMethod = builder.getClass().getMethod("start", Runnable.class);
                return (Thread) startMethod.invoke(builder, task);
            } catch (ReflectiveOperationException ignored) {
                // Fall back to platform thread on JDK < 21
            }
        }
        Thread t = new Thread(task, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static MemoryUsage findMetaspaceUsage() {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if ("Metaspace".equals(pool.getName())) {
                return pool.getUsage();
            }
        }
        return null;
    }

    private static final class DynClassLoader extends ClassLoader {
        DynClassLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /**
     * Generates a minimal valid Java 8 (v52.0) class:
     *   public class <internalName> {
     *       public <init>() { super(); }
     *       public static int probe(int depth) {
     *           if (depth <= 0) return 0;
     *           return probe(depth - 1) + 1;
     *       }
     *   }
     */
    private static byte[] buildClassBytes(String internalName) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
        DataOutputStream out = new DataOutputStream(baos);

        out.writeInt(0xCAFEBABE);
        out.writeShort(0);   // minor_version
        out.writeShort(52);  // major_version (Java 8)

        // Constant pool (15 entries -> count = 16)
        out.writeShort(16);
        writeUtf8(out, internalName);                  // #1
        writeClass(out, 1);                            // #2 this_class
        writeUtf8(out, "java/lang/Object");            // #3
        writeClass(out, 3);                            // #4 super_class
        writeUtf8(out, "<init>");                      // #5
        writeUtf8(out, "()V");                         // #6
        writeNameAndType(out, 5, 6);                   // #7
        writeMethodref(out, 4, 7);                     // #8 Object.<init>
        writeUtf8(out, "probe");                       // #9
        writeUtf8(out, "(I)I");                        // #10
        writeNameAndType(out, 9, 10);                  // #11
        writeMethodref(out, 2, 11);                    // #12 this.probe
        writeUtf8(out, "Code");                        // #13
        writeUtf8(out, "StackMapTable");               // #14
        writeUtf8(out, "SourceFile");                  // #15 (unused, reserved slot)

        out.writeShort(0x0021); // ACC_PUBLIC | ACC_SUPER
        out.writeShort(2);      // this_class
        out.writeShort(4);      // super_class
        out.writeShort(0);      // interfaces_count
        out.writeShort(0);      // fields_count

        out.writeShort(2);      // methods_count

        // Method 1: public <init>()V
        out.writeShort(0x0001); // ACC_PUBLIC
        out.writeShort(5);      // <init>
        out.writeShort(6);      // ()V
        out.writeShort(1);      // attributes_count
        out.writeShort(13);     // "Code"
        out.writeInt(17);       // attribute_length
        out.writeShort(1);      // max_stack
        out.writeShort(1);      // max_locals
        out.writeInt(5);        // code_length
        out.writeByte(0x2a);    // aload_0
        out.writeByte(0xb7);    // invokespecial #8
        out.writeShort(8);
        out.writeByte(0xb1);    // return
        out.writeShort(0);      // exception_table_length
        out.writeShort(0);      // code attributes_count

        // Method 2: public static int probe(int)
        out.writeShort(0x0009); // ACC_PUBLIC | ACC_STATIC
        out.writeShort(9);      // "probe"
        out.writeShort(10);     // "(I)I"
        out.writeShort(1);      // attributes_count
        out.writeShort(13);     // "Code"
        // Code attr len = 2(stack)+2(locals)+4(codelen)+15(code)+2(ex)+2(attrs)+6(attrhdr)+3(smt) = 36
        out.writeInt(36);
        out.writeShort(2);      // max_stack
        out.writeShort(1);      // max_locals
        out.writeInt(15);       // code_length
        out.writeByte(0x1a);    // 0: iload_0
        out.writeByte(0x9e);    // 1: ifle +12 (-> 13)
        out.writeShort(12);
        out.writeByte(0x1a);    // 4: iload_0
        out.writeByte(0x04);    // 5: iconst_1
        out.writeByte(0x64);    // 6: isub
        out.writeByte(0xb8);    // 7: invokestatic #12
        out.writeShort(12);
        out.writeByte(0x04);    // 10: iconst_1
        out.writeByte(0x60);    // 11: iadd
        out.writeByte(0xac);    // 12: ireturn
        out.writeByte(0x03);    // 13: iconst_0
        out.writeByte(0xac);    // 14: ireturn
        out.writeShort(0);      // exception_table_length
        out.writeShort(1);      // code attributes_count: StackMapTable
        out.writeShort(14);     // "StackMapTable"
        out.writeInt(3);        // attribute_length
        out.writeShort(1);      // number_of_entries
        out.writeByte(13);      // same_frame (offset_delta = 13)

        out.writeShort(0);      // class attributes_count
        out.flush();
        return baos.toByteArray();
    }

    private static void writeUtf8(DataOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeByte(1);
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static void writeClass(DataOutputStream out, int nameIdx) throws IOException {
        out.writeByte(7);
        out.writeShort(nameIdx);
    }

    private static void writeMethodref(DataOutputStream out, int classIdx, int natIdx) throws IOException {
        out.writeByte(10);
        out.writeShort(classIdx);
        out.writeShort(natIdx);
    }

    private static void writeNameAndType(DataOutputStream out, int nameIdx, int descIdx) throws IOException {
        out.writeByte(12);
        out.writeShort(nameIdx);
        out.writeShort(descIdx);
    }
}
