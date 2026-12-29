package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class WorkerQueueTest {

    private static final String TASKS = String.join("\n",
            "import os",
            "import time",
            "from jpyrust import task",
            "",
            "",
            "@task(\"SLEEP\")",
            "def sleep(data, args):",
            "    time.sleep(float(args))",
            "    return b\"done\"",
            "",
            "",
            "@task(\"EXIT\")",
            "def hard_exit(data, args):",
            "    os._exit(3)",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("queue_tasks.py"), TASKS);
        bridge = new JPyRustBridge("worker_queue")
                .requirements(Files.writeString(dir.resolve("requirements.txt"), ""))
                .moduleDir(modules)
                .timeouts(Duration.ofSeconds(120), Duration.ofSeconds(20))
                .queueTimeout(Duration.ofMillis(300));
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    @Timeout(60)
    public void busyPoolFailsFastAndHealthDoesNotWait() throws Exception {
        assertEquals(new WorkerStats(1, 1, 0, bridge.workerStats().failures()), bridge.workerStats());
        CompletableFuture<byte[]> slow = bridge.callAsync("SLEEP", new byte[0], "2");
        while (bridge.workerStats().busy() == 0) {
            Thread.sleep(10);
        }

        long started = System.nanoTime();
        assertThrows(WorkerBusyException.class, () -> bridge.call("SLEEP", new byte[0], "0"));
        long waitedMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(waitedMs >= 250 && waitedMs < 1_500, "waited " + waitedMs + " ms");
        assertEquals(0, bridge.workerStats().waiting());
        assertTrue(bridge.statusIfIdle().isEmpty());

        assertEquals("done", new String(slow.join()));
        assertTrue(bridge.statusIfIdle().isPresent());
    }

    @Test
    @Timeout(60)
    public void crashesAreCounted() {
        long before = bridge.workerStats().failures();
        assertThrows(WorkerCrashedException.class, () -> bridge.call("EXIT", new byte[0], ""));
        assertEquals(before + 1, bridge.workerStats().failures());
        assertEquals("done", new String(bridge.call("SLEEP", new byte[0], "0")));
    }

    @Test
    public void queueTimeoutMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new JPyRustBridge("q").queueTimeout(Duration.ZERO));
    }
}
