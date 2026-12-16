package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Many calls from many threads with failures, crashes and abandoned streams mixed in, then a close() while calls are
 * in flight. Checks that nothing grows: file descriptors, heap, Python processes, shared memory, temp files.
 * Runs only with JPYRUST_SOAK_TEST=true (the weekly soak workflow); JPYRUST_SOAK_CALLS sets the number of calls.
 */
@EnabledIfEnvironmentVariable(named = "JPYRUST_SOAK_TEST", matches = "true")
public class SoakTest {

    private static final String TASKS = String.join("\n",
            "import os",
            "from jpyrust import task",
            "",
            "",
            "@task(\"ECHO\")",
            "def echo(data, args):",
            "    return data",
            "",
            "",
            "@task(\"FAIL\")",
            "def fail(data, args):",
            "    raise ValueError(\"bad input\")",
            "",
            "",
            "@task(\"EXIT\")",
            "def hard_exit(data, args):",
            "    os._exit(3)",
            "",
            "",
            "@task(\"COUNT\")",
            "def count(data, args):",
            "    for i in range(int(args)):",
            "        yield str(i)",
            "");

    private static final int THREADS = 8;
    private static final int[] SIZES = {16, 4096, 64 * 1024, 1024 * 1024};

    @TempDir(cleanup = CleanupMode.NEVER)
    Path dir;

    @ParameterizedTest(name = "workers({0}).threads({1})")
    @CsvSource({"4, 1", "2, 2"})
    public void nothingLeaksOverManyCalls(int workers, int threadsPerWorker) throws Exception {
        int calls = Integer.parseInt(System.getenv().getOrDefault("JPYRUST_SOAK_CALLS", "20000"));
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("soak_tasks.py"), TASKS);
        Path work = dir.resolve("work");
        JPyRustBridge bridge = new JPyRustBridge("soak")
                .requirements(Files.writeString(dir.resolve("requirements.txt"), ""))
                .moduleDir(modules)
                .timeouts(Duration.ofSeconds(300), Duration.ofSeconds(30))
                .workers(workers)
                .threads(threadsPerWorker);
        bridge.initialize(work.toString());

        boolean sharedProcess = threadsPerWorker > 1;
        run(bridge, calls / 10, sharedProcess); // warm up: buffers grow to their largest size, workers restart once
        Snapshot before = Snapshot.take(work);
        long started = System.nanoTime();
        Tally tally = run(bridge, calls, sharedProcess);
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);
        Snapshot after = Snapshot.take(work);
        System.out.printf("soak: workers(%d).threads(%d), %d calls in %d s, %d worker crashes, %d calls lost with a"
                + " crashed process; before %s; after %s%n", workers, threadsPerWorker, calls, seconds,
                tally.crashes.get(), tally.sharedCrashes.get(), before, after);

        assertTrue(tally.crashes.get() > 0, "the soak should crash and restart workers");
        // A crashed worker comes back on the next call that needs it, so fewer can be alive; more would be orphans.
        assertTrue(after.pythonProcesses <= workers, "Python processes after " + calls + " calls: " + after);
        assertTrue(after.openFiles - before.openFiles <= 16, "open files grew: " + before + " -> " + after);
        assertTrue(after.heapMb - before.heapMb <= 64, "heap grew: " + before + " -> " + after);
        assertTrue(after.largestWorkerMb - before.largestWorkerMb <= 64, "a worker grew: " + before + " -> " + after);
        assertTrue(after.sharedMemory - before.sharedMemory <= 0, "shared memory grew: " + before + " -> " + after);
        assertEquals(0, after.dataFiles, "data files left in " + work);

        closeWhileCallsAreRunning(bridge);
    }

    private record Tally(AtomicInteger crashes, AtomicInteger sharedCrashes) {
    }

    /** Runs {@code calls} calls from {@link #THREADS} threads and counts the crashes. */
    private static Tally run(JPyRustBridge bridge, int calls, boolean sharedProcess) throws Exception {
        AtomicInteger next = new AtomicInteger();
        Tally tally = new Tally(new AtomicInteger(), new AtomicInteger());
        ExecutorService threads = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                int seed = t;
                done.add(threads.submit(() -> {
                    Random random = new Random(seed);
                    for (int i = next.getAndIncrement(); i < calls; i = next.getAndIncrement()) {
                        oneCall(bridge, i, random, tally, sharedProcess);
                    }
                    return null;
                }));
            }
            for (Future<?> future : done) {
                future.get(30, TimeUnit.MINUTES);
            }
        } finally {
            threads.shutdownNow();
        }
        return tally;
    }

    private static void oneCall(JPyRustBridge bridge, int i, Random random, Tally tally, boolean sharedProcess)
            throws Exception {
        if (i % 2000 == 1999) {
            assertThrows(WorkerCrashedException.class, () -> bridge.call("EXIT", new byte[0], ""));
            tally.crashes.incrementAndGet();
            return;
        }
        try {
            otherCall(bridge, i, random);
        } catch (WorkerCrashedException e) {
            if (!sharedProcess) {
                throw e;
            }
            tally.sharedCrashes.incrementAndGet();
        } catch (ExecutionException e) {
            if (!sharedProcess || !(e.getCause() instanceof WorkerCrashedException)) {
                throw e;
            }
            tally.sharedCrashes.incrementAndGet();
        }
    }

    private static void otherCall(JPyRustBridge bridge, int i, Random random) throws Exception {
        if (i % 500 == 499) {
            try {
                bridge.call("FAIL", new byte[0], "");
                fail("FAIL returned");
            } catch (TaskFailedException expected) {
            }
        } else if (i % 50 == 7) {
            try (Stream<byte[]> chunks = bridge.callStream("COUNT", new byte[0], "20")) {
                // Leave most streams early so the worker has to cancel the generator.
                long wanted = i % 100 == 7 ? 20 : 3;
                assertEquals(wanted, chunks.limit(wanted).count());
            }
        } else if (i % 10 == 3) {
            byte[] input = ("async " + i).getBytes(StandardCharsets.UTF_8);
            CompletableFuture<byte[]> result = bridge.callAsync("ECHO", input, "");
            assertArrayEquals(input, result.get(60, TimeUnit.SECONDS));
        } else {
            byte[] input = new byte[SIZES[random.nextInt(SIZES.length)]];
            random.nextBytes(input);
            assertArrayEquals(input, bridge.call("ECHO", input, ""));
        }
    }

    /** Every call running during close() must end, with its result or an exception, and every worker must exit. */
    private static void closeWhileCallsAreRunning(JPyRustBridge bridge) throws Exception {
        CountDownLatch running = new CountDownLatch(THREADS);
        ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
        List<Thread> callers = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            Thread caller = new Thread(() -> {
                running.countDown();
                byte[] input = new byte[64 * 1024];
                try {
                    while (true) {
                        bridge.call("ECHO", input, "");
                    }
                } catch (IllegalStateException | JPyRustException expected) {
                    // closed under it
                } catch (Throwable e) {
                    unexpected.add(e);
                }
            });
            caller.start();
            callers.add(caller);
        }
        running.await();
        Thread.sleep(500);
        bridge.close();
        for (Thread caller : callers) {
            caller.join(TimeUnit.SECONDS.toMillis(30));
            assertTrue(!caller.isAlive(), "a call hung after close()");
        }
        assertTrue(unexpected.isEmpty(), "unexpected failures after close(): " + unexpected);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (Snapshot.countPythonProcesses() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertEquals(0, Snapshot.countPythonProcesses(), "Python processes left after close()");
    }

    private record Snapshot(long openFiles, long heapMb, long pythonProcesses, long largestWorkerMb, long sharedMemory,
            long dataFiles) {

        static Snapshot take(Path work) throws Exception {
            System.gc();
            Thread.sleep(200);
            Runtime runtime = Runtime.getRuntime();
            long heapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024);
            return new Snapshot(countOpenFiles(), heapMb, countPythonProcesses(), measureLargestWorkerMb(), countSharedMemory(),
                    dataFiles(work));
        }

        static long countPythonProcesses() {
            return ProcessHandle.current().children().filter(ProcessHandle::isAlive).count();
        }

        /** Resident memory of the largest Python worker; {@code ps} exists on Linux and macOS. */
        private static long measureLargestWorkerMb() throws Exception {
            long largestKb = 0;
            for (ProcessHandle child : ProcessHandle.current().children().toList()) {
                Process ps;
                try {
                    ps = new ProcessBuilder("ps", "-o", "rss=", "-p", String.valueOf(child.pid())).start();
                } catch (java.io.IOException e) {
                    return 0; // Windows: not measured
                }
                String rss = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                ps.waitFor();
                if (!rss.isEmpty()) {
                    largestKb = Math.max(largestKb, Long.parseLong(rss));
                }
            }
            return largestKb / 1024;
        }

        private static long countOpenFiles() {
            OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
            if (os instanceof com.sun.management.UnixOperatingSystemMXBean unix) {
                return unix.getOpenFileDescriptorCount();
            }
            return 0; // Windows: not measured
        }

        private static long countSharedMemory() throws Exception {
            Path shm = Path.of("/dev/shm");
            if (!Files.isDirectory(shm)) {
                return 0; // macOS and Windows keep POSIX/named shared memory elsewhere
            }
            try (Stream<Path> entries = Files.list(shm)) {
                return entries.count();
            }
        }

        private static long dataFiles(Path work) throws Exception {
            if (!Files.isDirectory(work)) {
                return 0;
            }
            try (Stream<Path> files = Files.walk(work)) {
                return files.filter(f -> {
                    String name = f.getFileName().toString();
                    return name.startsWith("input_") || name.startsWith("output_");
                }).count();
            }
        }
    }
}
