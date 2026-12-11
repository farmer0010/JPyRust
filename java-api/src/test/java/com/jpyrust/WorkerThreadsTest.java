package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class WorkerThreadsTest {

    private static final String TASKS = String.join("\n",
            "import os",
            "import time",
            "from jpyrust import task",
            "",
            "",
            "@task(\"ECHO\")",
            "def echo(data, args):",
            "    return data",
            "",
            "",
            "@task(\"PID\")",
            "def pid(data, args):",
            "    time.sleep(float(args or 0))",
            "    return str(os.getpid())",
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
            "        yield f\"{args}:{i}\"",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("thread_tasks.py"), TASKS);
        bridge = new JPyRustBridge("worker_threads")
                .requirements(Files.writeString(dir.resolve("requirements.txt"), ""))
                .moduleDir(modules)
                .timeouts(Duration.ofSeconds(120), Duration.ofSeconds(20))
                .threads(3);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    private static Set<String> pids(JPyRustBridge bridge, int calls, double sleepSeconds) {
        List<CompletableFuture<byte[]>> results = IntStream.range(0, calls)
                .mapToObj(i -> bridge.callAsync("PID", new byte[0], String.valueOf(sleepSeconds)))
                .toList();
        return results.stream().map(r -> new String(r.join(), StandardCharsets.UTF_8)).collect(Collectors.toSet());
    }

    @Test
    @Timeout(60)
    public void threadsShareOneProcessAndRunAtTheSameTime() {
        long started = System.nanoTime();
        Set<String> pids = pids(bridge, 3, 1.0);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertEquals(1, pids.size(), pids.toString());
        assertTrue(elapsedMs < 1_800, "three 1 s calls took " + elapsedMs + " ms");
    }

    @Test
    @Timeout(60)
    public void eachThreadHasItsOwnSharedMemory() {
        List<CompletableFuture<Void>> callers = new ArrayList<>();
        for (int t = 0; t < 3; t++) {
            int seed = t;
            callers.add(CompletableFuture.runAsync(() -> {
                Random random = new Random(seed);
                for (int i = 0; i < 20; i++) {
                    byte[] input = new byte[random.nextInt(2 * 1024 * 1024)];
                    random.nextBytes(input);
                    assertArrayEquals(input, bridge.call("ECHO", input, ""));
                }
            }));
        }
        callers.forEach(CompletableFuture::join);
    }

    @Test
    @Timeout(60)
    public void streamsOnDifferentThreadsDoNotMix() {
        try (Stream<String> a = bridge.callStream("COUNT", new byte[0], "4").map(String::new);
                Stream<String> b = bridge.callStream("COUNT", new byte[0], "5").map(String::new)) {
            Iterator<String> first = a.iterator();
            Iterator<String> second = b.iterator();
            List<String> seen = new ArrayList<>();
            while (first.hasNext() || second.hasNext()) {
                if (first.hasNext()) {
                    seen.add(first.next());
                }
                if (second.hasNext()) {
                    seen.add(second.next());
                }
            }
            assertEquals(List.of("4:0", "5:0", "4:1", "5:1", "4:2", "5:2", "4:3", "5:3", "5:4"), seen);
        }
    }

    @Test
    @Timeout(120)
    public void aCrashRestartsTheProcessForEveryThread() {
        String before = pids(bridge, 1, 0).iterator().next();
        assertThrows(WorkerCrashedException.class, () -> bridge.call("EXIT", new byte[0], ""));
        Set<String> after = pids(bridge, 3, 0.2);
        assertEquals(1, after.size(), after.toString());
        assertNotEquals(before, after.iterator().next());
    }

    @Test
    @Timeout(120)
    public void workersTimesThreadsLanes() throws Exception {
        Path work = dir.resolve("work2");
        try (JPyRustBridge two = new JPyRustBridge("worker_threads_2x2")
                .requirements(Files.writeString(dir.resolve("requirements2.txt"), ""))
                .moduleDir(dir.resolve("tasks"))
                .timeouts(Duration.ofSeconds(120), Duration.ofSeconds(20))
                .workers(2)
                .threads(2)) {
            two.initialize(work.toString());
            assertEquals(2, pids(two, 4, 1.0).size());
        }
    }

    @Test
    public void threadsMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new JPyRustBridge("threads_check").threads(0));
    }
}
