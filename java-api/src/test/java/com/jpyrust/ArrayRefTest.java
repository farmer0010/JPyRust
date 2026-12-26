package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class ArrayRefTest {

    private static final String TASKS = String.join("\n",
            "import os",
            "import time",
            "import numpy",
            "from jpyrust import task",
            "",
            "KEPT = []",
            "",
            "",
            "@task(\"DOUBLE\")",
            "def double(x, args):",
            "    return x * 2",
            "",
            "",
            "@task(\"PID\")",
            "def pid(x, args):",
            "    time.sleep(0.02)",
            "    return numpy.array([os.getpid(), int(x[0])], dtype=numpy.int64)",
            "",
            "",
            "@task(\"DIE\")",
            "def die(x, args):",
            "    os._exit(9)",
            "",
            "",
            "@task(\"SLOW\")",
            "def slow(x, args):",
            "    time.sleep(0.5)",
            "    return x + 1",
            "",
            "",
            "@task(\"KEEP\")",
            "def keep(x, args):",
            "    KEPT.append(x)",
            "    return numpy.array([sum(float(k[0]) for k in KEPT)], dtype=numpy.float64)",
            "",
            "",
            "@task(\"WRITE\")",
            "def write(x, args):",
            "    x[0] = 1",
            "    return x",
            "",
            "",
            "@task(\"JSON\")",
            "def as_json(x, args):",
            "    return {\"a\": 1}",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static Path modules;
    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("ref_tasks.py"), TASKS);
        bridge = new JPyRustBridge("array_ref").moduleDir(modules).workers(4);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    private static float[] filled(int length, float value) {
        float[] values = new float[length];
        Arrays.fill(values, value);
        return values;
    }

    @Test
    public void arraysOver256MbStayInSharedMemory() throws Exception {
        Path shm = Path.of("/dev/shm");
        assumeTrue(!Files.isDirectory(shm) || Files.getFileStore(shm).getUsableSpace() > (2L << 30));
        int length = 300 * 1024 * 1024;
        byte[] values = new byte[length];
        values[0] = 1;
        values[length - 1] = 3;
        try (ArrayRef input = bridge.put(NDArray.ofUInt8(values, length))) {
            values = null;
            for (int round = 0; round < 2; round++) {
                try (ArrayRef doubled = bridge.callRef("DOUBLE", input, "")) {
                    assertEquals(length, doubled.size());
                    assertArrayEquals(new byte[] {2, 0}, doubled.fetch(0, 2).toByteArray());
                    assertArrayEquals(new byte[] {0, 6}, doubled.fetch(length - 2, 2).toByteArray());
                }
            }
        }
    }

    @Test
    public void chainedCallsKeepTheirResultsInSharedMemory() {
        float[] values = new float[300_000];
        for (int i = 0; i < values.length; i++) {
            values[i] = i;
        }
        try (ArrayRef input = bridge.put(NDArray.of(values, 300, 1000));
                ArrayRef doubled = bridge.callRef("DOUBLE", input, "");
                ArrayRef quadrupled = bridge.callRef("DOUBLE", doubled, "")) {
            assertArrayEquals(new int[] {300, 1000}, input.shape());
            assertEquals(NDArray.DType.FLOAT32, quadrupled.dtype());
            assertArrayEquals(new float[] {299_998 * 4f, 299_999 * 4f}, quadrupled.fetch(299_998, 2).toFloatArray());
            assertArrayEquals(values, input.fetch().toFloatArray());
            assertThrows(IndexOutOfBoundsException.class, () -> input.fetch(299_999, 2));
        }
    }

    @Test
    public void everyWorkerReadsTheSameReference() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(16);
        try (ArrayRef seven = bridge.put(NDArray.of(new long[] {7}, 1))) {
            List<Future<long[]>> results = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                results.add(threads.submit(() -> {
                    try (ArrayRef result = bridge.callRef("PID", seven, "")) {
                        return result.fetch().toLongArray();
                    }
                }));
            }
            Set<Long> pids = new HashSet<>();
            for (Future<long[]> result : results) {
                pids.add(result.get()[0]);
                assertEquals(7, result.get()[1]);
            }
            assertEquals(4, pids.size());
        } finally {
            threads.shutdown();
        }
    }

    @Test
    public void aReferenceSurvivesWorkerCrashes() {
        try (ArrayRef input = bridge.put(NDArray.of(new float[] {1, 2, 3}, 3));
                ArrayRef doubled = bridge.callRef("DOUBLE", input, "")) {
            for (int i = 0; i < 4; i++) {
                assertThrows(WorkerCrashedException.class, () -> bridge.callRef("DIE", doubled, ""));
            }
            assertArrayEquals(new float[] {2, 4, 6}, doubled.fetch().toFloatArray());
            try (ArrayRef afterRestart = bridge.callRef("DOUBLE", doubled, "")) {
                assertArrayEquals(new float[] {4, 8, 12}, afterRestart.fetch().toFloatArray());
            }
        }
    }

    @Test
    public void closingDuringACallWaitsForItAndRejectsNewUse() throws Exception {
        ExecutorService thread = Executors.newSingleThreadExecutor();
        try {
            ArrayRef input = bridge.put(NDArray.of(filled(500_000, 3f), 500_000));
            Future<Float> running = thread.submit(() -> {
                try (ArrayRef result = bridge.callRef("SLOW", input, "")) {
                    return result.fetch(499_999, 1).toFloatArray()[0];
                }
            });
            Thread.sleep(200);
            input.close();
            assertThrows(IllegalStateException.class, input::fetch);
            assertEquals(4f, running.get());
            input.close();
        } finally {
            thread.shutdown();
        }
    }

    @Test
    public void viewsKeptByATaskAreNotOverwrittenByLaterCalls() {
        try (JPyRustBridge single = new JPyRustBridge("array_ref_views").moduleDir(modules)) {
            single.initialize(dir.resolve("work_views").toString());
            double sum = 0;
            for (int i = 1; i <= 20; i++) {
                try (ArrayRef input = single.put(NDArray.of(filled(1000, i), 1000));
                        ArrayRef result = single.callRef("KEEP", input, "")) {
                    sum = result.fetch().toDoubleArray()[0];
                }
            }
            assertEquals(210.0, sum);
        }
    }

    @Test
    public void inputsAreReadOnlyAndResultsMustBeArrays() {
        try (ArrayRef input = bridge.put(NDArray.of(new float[] {1, 2}, 2))) {
            assertThrows(TaskFailedException.class, () -> bridge.callRef("WRITE", input, ""));
            assertThrows(JPyRustException.class, () -> bridge.callRef("JSON", input, ""));
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    public void closingEverythingLeavesNoSharedMemory() {
        Set<String> before = segments();
        try (JPyRustBridge single = new JPyRustBridge("array_ref_leaks").moduleDir(modules)) {
            single.initialize(dir.resolve("work_leaks").toString());
            for (int i = 0; i < 500; i++) {
                try (ArrayRef input = single.put(NDArray.of(filled(100, 1f), 100));
                        ArrayRef result = single.callRef("DOUBLE", input, "")) {
                    result.fetch();
                }
            }
        }
        Set<String> after = segments();
        after.removeAll(before);
        assertEquals(Set.of(), after);
    }

    private static Set<String> segments() {
        String[] names = new File("/dev/shm").list((parent, name) -> name.startsWith("JR") || name.startsWith("jpr_"));
        return new HashSet<>(names == null ? List.of() : List.of(names));
    }
}
