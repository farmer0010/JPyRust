package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
@EnabledOnOs({OS.LINUX, OS.MAC})
public class SpinWaitTest {

    private static final String TASKS = String.join("\n",
            "from jpyrust import task",
            "",
            "",
            "@task(\"ECHO\")",
            "def echo(data, args):",
            "    return data",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("spin_tasks.py"), TASKS);
        bridge = new JPyRustBridge("spin_wait").moduleDir(modules).workers(2).spinWait(Duration.ofNanos(50_000));
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    public void callsReturnTheirOwnBytes() throws Exception {
        Random random = new Random(7);
        for (int size : new int[] {0, 16, 65_536, 1 << 20}) {
            byte[] input = new byte[size];
            random.nextBytes(input);
            assertArrayEquals(input, bridge.call("ECHO", input, ""));
        }
        List<CompletableFuture<Void>> callers = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int seed = t;
            callers.add(CompletableFuture.runAsync(() -> {
                Random own = new Random(seed);
                for (int i = 0; i < 300; i++) {
                    byte[] input = new byte[1 + own.nextInt(4096)];
                    own.nextBytes(input);
                    assertArrayEquals(input, bridge.call("ECHO", input, ""));
                }
            }));
        }
        CompletableFuture.allOf(callers.toArray(CompletableFuture[]::new)).get();
    }

    @Test
    public void idleBridgeDoesNotSpin() throws Exception {
        for (int i = 0; i < 1000; i++) {
            bridge.call("ECHO", new byte[16], "");
        }
        Thread.sleep(200);
        long jvmBefore = jvmCpuNanos();
        Optional<Duration> workersBefore = workerCpu();
        assumeTrue(workersBefore.isPresent());
        Thread.sleep(1000);
        long jvmUsed = jvmCpuNanos() - jvmBefore;
        Duration workersUsed = workerCpu().orElseThrow().minus(workersBefore.get());
        assertTrue(jvmUsed < 300_000_000L, "JVM used " + jvmUsed / 1_000_000 + " ms of CPU while idle");
        assertTrue(workersUsed.toMillis() < 100, "workers used " + workersUsed.toMillis() + " ms of CPU while idle");
    }

    @Test
    public void spinWaitIsBounded() {
        assertThrows(IllegalArgumentException.class, () -> new JPyRustBridge("spin_check").spinWait(Duration.ofMillis(11)));
        assertThrows(IllegalArgumentException.class, () -> new JPyRustBridge("spin_check").spinWait(Duration.ofNanos(-1)));
    }

    private static long jvmCpuNanos() {
        return ((OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
    }

    private static Optional<Duration> workerCpu() throws Exception {
        List<ProcessHandle> workers = ProcessHandle.current().descendants().toList();
        if (workers.isEmpty()) {
            return Optional.empty();
        }
        Duration total = Duration.ZERO;
        for (ProcessHandle worker : workers) {
            Optional<Duration> used = worker.info().totalCpuDuration();
            total = total.plus(used.isPresent() ? used.get() : psCpu(worker.pid()));
        }
        return Optional.of(total);
    }

    private static Duration psCpu(long pid) throws Exception {
        Process ps = new ProcessBuilder("ps", "-o", "time=", "-p", Long.toString(pid)).start();
        String out = new String(ps.getInputStream().readAllBytes()).trim();
        ps.waitFor();
        double seconds = 0;
        for (String part : out.split(":")) {
            seconds = seconds * 60 + Double.parseDouble(part);
        }
        return Duration.ofNanos((long) (seconds * 1e9));
    }
}
