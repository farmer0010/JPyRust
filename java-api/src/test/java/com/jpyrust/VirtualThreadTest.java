package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs with one virtual-thread carrier (see java-api/build.gradle.kts), so a call that pinned its carrier would keep
 * every other virtual thread from running until the Python task finished. Needs Java 21+: {@code -PtestJdk=21}.
 */
@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class VirtualThreadTest {

    private static final String TASKS = String.join("\n",
            "import time",
            "from jpyrust import task",
            "",
            "",
            "@task(\"SLEEP\")",
            "def sleep(data, args):",
            "    time.sleep(float(args))",
            "    return \"slept\"",
            "",
            "",
            "@task(\"SLOW_STREAM\")",
            "def slow_stream(data, args):",
            "    yield \"first\"",
            "    time.sleep(float(args))",
            "    yield \"late\"",
            "");

    private static final long PYTHON_SLEEP_MS = 1500;

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        assumeTrue(Runtime.version().feature() >= 21, "virtual threads need Java 21+");
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("virtual_thread_tasks.py"), TASKS);
        bridge = new JPyRustBridge("virtual_threads")
                .requirements(Files.writeString(dir.resolve("requirements.txt"), ""))
                .moduleDir(modules)
                .timeouts(Duration.ofSeconds(120), Duration.ofSeconds(10))
                .workers(1);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        if (bridge != null) {
            bridge.close();
        }
    }

    @Test
    @Timeout(30)
    public void callDoesNotPinTheCarrier() throws Exception {
        assertOtherVirtualThreadsRun(() -> bridge.call("SLEEP", new byte[0], String.valueOf(PYTHON_SLEEP_MS / 1000.0)),
                "slept".getBytes());
    }

    @Test
    @Timeout(30)
    public void streamDoesNotPinTheCarrier() throws Exception {
        assertOtherVirtualThreadsRun(() -> {
            try (Stream<String> chunks = bridge.callStream("SLOW_STREAM", new byte[0],
                    String.valueOf(PYTHON_SLEEP_MS / 1000.0)).map(String::new)) {
                return chunks.collect(Collectors.toList());
            }
        }, List.of("first", "late"));
    }

    private static void assertOtherVirtualThreadsRun(java.util.concurrent.Callable<Object> pythonCall, Object expected)
            throws Exception {
        CountDownLatch callStarted = new CountDownLatch(1);
        AtomicReference<Object> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread caller = startVirtualThread(() -> {
            callStarted.countDown();
            try {
                assertTrue(PlatformThreads.isVirtual(Thread.currentThread()));
                result.set(pythonCall.call());
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        callStarted.await();
        Thread.sleep(200); // let the caller block in the Python call

        long start = System.nanoTime();
        CountDownLatch otherRan = new CountDownLatch(1);
        startVirtualThread(otherRan::countDown);
        boolean ranWhileCallBlocked = otherRan.await(PYTHON_SLEEP_MS / 2, TimeUnit.MILLISECONDS);
        long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        caller.join();
        if (failure.get() != null) {
            throw new AssertionError("Python call failed", failure.get());
        }
        Object actual = result.get();
        if (actual instanceof byte[] bytes) {
            assertEquals(new String((byte[]) expected), new String(bytes));
        } else {
            assertEquals(expected, actual);
        }
        assertTrue(ranWhileCallBlocked, "another virtual thread waited " + waitedMs + " ms behind the Python call");
        assertFalse(caller.isAlive());
    }

    private static Thread startVirtualThread(Runnable task) throws Exception {
        Method start = Thread.class.getMethod("startVirtualThread", Runnable.class);
        return (Thread) start.invoke(null, task);
    }
}
