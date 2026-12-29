package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class ProvisionLockTest {

    private final List<String> logged = new CopyOnWriteArrayList<>();
    private final PythonProvisioner provisioner = new PythonProvisioner(null, null, "3.12", "auto", List.of(), List.of(),
            null, null, null, 1, (level, msg) -> logged.add(level + " " + msg));

    @Test
    @Timeout(60)
    void waitsForAnotherProcessHoldingTheLock(@TempDir Path dir) throws Exception {
        Path locker = Files.writeString(dir.resolve("Locker.java"), String.join("\n",
                "import java.nio.channels.FileChannel;",
                "import java.nio.file.Path;",
                "import java.nio.file.StandardOpenOption;",
                "public class Locker {",
                "    public static void main(String[] a) throws Exception {",
                "        try (FileChannel c = FileChannel.open(Path.of(a[0]), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {",
                "            c.lock();",
                "            System.out.println(\"locked\");",
                "            Thread.sleep(Long.parseLong(a[1]));",
                "        }",
                "    }",
                "}"));
        Path instance = Files.createDirectories(dir.resolve("instance"));
        String java = ProcessHandle.current().info().command().orElse("java");
        Process child = new ProcessBuilder(java, locker.toString(), instance.resolve(".lock").toString(), "1500")
                .redirectErrorStream(true).start();
        try (BufferedReader out = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
            assertEquals("locked", out.readLine());
            long start = System.nanoTime();
            provisioner.locked(instance, "testing", () -> null);
            long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(waitedMs >= 1000, "waited only " + waitedMs + " ms for a lock held 1500 ms");
        } finally {
            child.destroyForcibly();
        }
        assertTrue(logged.contains("INFO Waiting for another process that is testing"), logged.toString());
    }

    @Test
    @Timeout(30)
    void bridgesInOneJvmTakeTurns(@TempDir Path dir) throws Exception {
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CountDownLatch firstIn = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = pool.submit(() -> provisioner.locked(dir, "testing", () -> {
                most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                firstIn.countDown();
                Thread.sleep(300);
                inside.decrementAndGet();
                return null;
            }));
            firstIn.await();
            Future<?> second = pool.submit(() -> provisioner.locked(dir, "testing", () -> {
                most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                inside.decrementAndGet();
                return null;
            }));
            first.get();
            second.get();
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, most.get());
        assertTrue(logged.contains("INFO Waiting for another bridge that is testing"), logged.toString());
    }
}
