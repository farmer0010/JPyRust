package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class FreeThreadedPythonTest {

    private static final String TASKS = String.join("\n",
            "import sys",
            "from jpyrust import task",
            "",
            "",
            "@task(\"GIL\")",
            "def gil(data, args):",
            "    return str(sys._is_gil_enabled())",
            "",
            "",
            "@task(\"SPIN\")",
            "def spin(data, args):",
            "    total = 0",
            "    for i in range(int(args)):",
            "        total += i * i",
            "    return str(total)",
            "");

    private static final int THREADS = 3;
    private static final String LOOPS = "3000000";

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("free_threaded_tasks.py"), TASKS);
        bridge = new JPyRustBridge("free_threaded")
                .pythonVersion("3.14t")
                .moduleDir(modules)
                .timeouts(Duration.ofSeconds(600), Duration.ofSeconds(60))
                .threads(THREADS);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    public void runsWithoutTheGil() {
        assertEquals("False", bridge.call("GIL", ""));
    }

    @Test
    @Timeout(300)
    public void pureCodeRunsInParallelOnThreads() {
        bridge.call("SPIN", new byte[0], LOOPS);
        double best = Double.MAX_VALUE;
        List<CompletableFuture<byte[]>> calls = List.of();
        for (int attempt = 0; attempt < 3 && best >= 2.5; attempt++) {
            long started = System.nanoTime();
            bridge.call("SPIN", new byte[0], LOOPS);
            long one = System.nanoTime() - started;

            started = System.nanoTime();
            calls = IntStream.range(0, THREADS)
                    .mapToObj(i -> bridge.callAsync("SPIN", new byte[0], LOOPS))
                    .toList();
            calls.forEach(CompletableFuture::join);
            long all = System.nanoTime() - started;

            System.out.printf("free-threaded: one call %d ms, %d calls at once %d ms%n",
                    one / 1_000_000, THREADS, all / 1_000_000);
            best = Math.min(best, (double) all / one);
        }
        assertTrue(best < 2.5, THREADS + " calls at once took " + best + "x one call at best");
        assertEquals(new String(calls.get(0).join(), StandardCharsets.UTF_8),
                new String(calls.get(THREADS - 1).join(), StandardCharsets.UTF_8));
    }
}
