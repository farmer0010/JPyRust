package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class BatcherTest {

    private static final String TASKS = String.join("\n",
            "import numpy",
            "from jpyrust import task",
            "",
            "",
            "@task(\"SIZE\")",
            "def size(batch, args):",
            "    return numpy.full(len(batch), len(batch) * int(args or 1), dtype=numpy.int32)",
            "",
            "",
            "@task(\"DOUBLE\")",
            "def double(batch, args):",
            "    return batch * 2",
            "",
            "",
            "@task(\"WRONG\")",
            "def wrong(batch, args):",
            "    return batch[:1]",
            "",
            "",
            "@task(\"FAIL\")",
            "def fail(batch, args):",
            "    raise ValueError(\"bad batch\")",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("batch_tasks.py"), TASKS);
        bridge = new JPyRustBridge("batcher_test").moduleDir(modules).workers(2);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    public void fullBatchIsSentWithoutWaiting() throws Exception {
        try (Batcher batcher = bridge.batcher("SIZE").maxBatch(4).maxWait(Duration.ofMinutes(1)).build()) {
            List<CompletableFuture<NDArray>> results = submit(batcher, 4);
            for (CompletableFuture<NDArray> result : results) {
                assertEquals(4, scalar(result));
            }
        }
    }

    @Test
    public void partialBatchIsSentAfterMaxWait() throws Exception {
        try (Batcher batcher = bridge.batcher("SIZE").maxBatch(100).maxWait(Duration.ofMillis(50)).args("10").build()) {
            for (CompletableFuture<NDArray> result : submit(batcher, 3)) {
                assertEquals(30, scalar(result));
            }
        }
    }

    @Test
    public void eachCallerGetsItsOwnRow() throws Exception {
        try (Batcher batcher = bridge.batcher("DOUBLE").maxBatch(4).maxWait(Duration.ofMillis(20)).build()) {
            List<CompletableFuture<NDArray>> results = IntStream.range(0, 10)
                    .mapToObj(i -> batcher.submit(NDArray.of(new float[] {i, -i}, 2)))
                    .toList();
            for (int i = 0; i < results.size(); i++) {
                NDArray row = results.get(i).get(10, TimeUnit.SECONDS);
                assertArrayEquals(new int[] {2}, row.shape());
                assertArrayEquals(new float[] {2 * i, -2 * i}, row.toFloatArray());
            }
        }
    }

    @Test
    public void differentShapesGoInSeparateBatches() throws Exception {
        try (Batcher batcher = bridge.batcher("SIZE").maxBatch(10).maxWait(Duration.ofMillis(50)).build()) {
            CompletableFuture<NDArray> a = batcher.submit(NDArray.of(new float[2], 2));
            CompletableFuture<NDArray> b = batcher.submit(NDArray.of(new float[2], 2));
            CompletableFuture<NDArray> c = batcher.submit(NDArray.of(new float[3], 3));
            assertEquals(2, scalar(a));
            assertEquals(2, scalar(b));
            assertEquals(1, scalar(c));
        }
    }

    @Test
    public void failuresReachEveryCallerInTheBatch() {
        // A long maxWait so each batch is exactly the two submits: with the 5 ms default a slow runner could flush the
        // first item alone, and WRONG's one row would then be the right answer for a batch of one.
        try (Batcher failing = bridge.batcher("FAIL").maxBatch(2).maxWait(Duration.ofMinutes(1)).build();
                Batcher wrong = bridge.batcher("WRONG").maxBatch(2).maxWait(Duration.ofMinutes(1)).build()) {
            for (CompletableFuture<NDArray> result : submit(failing, 2)) {
                ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
                assertInstanceOf(TaskFailedException.class, error.getCause());
                assertTrue(error.getCause().getMessage().contains("bad batch"), error.getCause().getMessage());
            }
            for (CompletableFuture<NDArray> result : submit(wrong, 2)) {
                ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
                assertInstanceOf(JPyRustException.class, error.getCause());
                assertTrue(error.getCause().getMessage().contains("1 rows for a batch of 2"), error.getCause().getMessage());
            }
        }
    }

    @Test
    public void closeSendsWhatIsWaiting() throws Exception {
        Batcher batcher = bridge.batcher("SIZE").maxBatch(10).maxWait(Duration.ofMinutes(1)).build();
        List<CompletableFuture<NDArray>> results = submit(batcher, 2);
        batcher.close();
        assertEquals(2, scalar(results.get(0)));
        assertThrows(IllegalStateException.class, () -> batcher.submit(NDArray.of(new float[2], 2)));
    }

    private static List<CompletableFuture<NDArray>> submit(Batcher batcher, int count) {
        return IntStream.range(0, count).mapToObj(i -> batcher.submit(NDArray.of(new float[2], 2))).toList();
    }

    private static int scalar(CompletableFuture<NDArray> result) throws Exception {
        NDArray value = result.get(10, TimeUnit.SECONDS);
        assertArrayEquals(new int[0], value.shape());
        return value.toIntArray()[0];
    }
}
