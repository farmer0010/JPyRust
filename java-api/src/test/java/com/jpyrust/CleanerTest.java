package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class CleanerTest {

    private static final String TASKS = String.join("\n",
            "import numpy",
            "from jpyrust import task",
            "",
            "",
            "@task(\"ECHO\")",
            "def echo(data, args):",
            "    return data",
            "",
            "",
            "@task(\"FOREVER\")",
            "def forever(data, args):",
            "    try:",
            "        i = 0",
            "        while True:",
            "            yield str(i)",
            "            i += 1",
            "    finally:",
            "        open(args, \"w\").close()",
            "",
            "",
            "@task(\"ROWS\")",
            "def rows(batch, args):",
            "    return numpy.zeros(len(batch), dtype=numpy.int32)",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static Path modules;
    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("cleaner_tasks.py"), TASKS);
        bridge = new JPyRustBridge("cleaner_test").moduleDir(modules).workers(1);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    public void unclosedStreamGivesItsWorkerBack() throws Exception {
        Path stopped = dir.resolve("stream-stopped");
        readOneAndDrop(stopped);
        CompletableFuture<byte[]> next = bridge.callAsync("ECHO", "free".getBytes(StandardCharsets.UTF_8), "");
        awaitAfterGc(next::isDone);
        assertEquals("free", new String(next.get(1, TimeUnit.SECONDS), StandardCharsets.UTF_8));
        assertTrue(Files.exists(stopped), "the generator's finally block did not run");
    }

    @Test
    public void unclosedBridgeStopsItsWorkers() throws Exception {
        Set<Long> pids = startAndDropBridge();
        assertEquals(2, pids.size(), pids.toString());
        awaitAfterGc(() -> pids.stream().noneMatch(pid -> ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)));
    }

    @Test
    public void unclosedBatcherStopsItsTimer() throws Exception {
        submitAndDropBatcher();
        awaitAfterGc(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.getName().equals("jpyrust-batcher-ROWS") && thread.isAlive()));
    }

    private static void readOneAndDrop(Path stopped) {
        Iterator<String> values = bridge.callStream("FOREVER", new byte[0], stopped.toString())
                .map(chunk -> new String(chunk, StandardCharsets.UTF_8))
                .iterator();
        assertEquals("0", values.next());
    }

    private static Set<Long> startAndDropBridge() throws Exception {
        Set<Long> before = pythonChildren();
        JPyRustBridge dropped = new JPyRustBridge("cleaner_dropped").moduleDir(modules).workers(2);
        dropped.initialize(dir.resolve("dropped-work").toString());
        assertEquals("x", new String(dropped.callAsync("ECHO", "x".getBytes(StandardCharsets.UTF_8), "")
                .get(30, TimeUnit.SECONDS), StandardCharsets.UTF_8));
        Set<Long> started = pythonChildren();
        started.removeAll(before);
        return started;
    }

    private static void submitAndDropBatcher() throws Exception {
        Batcher batcher = bridge.batcher("ROWS").maxBatch(8).maxWait(Duration.ofMillis(10)).build();
        batcher.submit(NDArray.of(new float[2], 2)).get(30, TimeUnit.SECONDS);
    }

    private static Set<Long> pythonChildren() {
        return ProcessHandle.current().children()
                .filter(child -> child.info().command().map(command -> command.contains("python")).orElse(false))
                .map(ProcessHandle::pid)
                .collect(Collectors.toSet());
    }

    private static void awaitAfterGc(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "not cleaned up within 30 s");
            System.gc();
            Thread.sleep(100);
        }
    }
}
