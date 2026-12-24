package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
@EnabledOnOs({OS.LINUX, OS.MAC})
public class ShmCleanupTest {

    private static final String TASKS = String.join("\n",
            "from multiprocessing import resource_tracker, shared_memory",
            "from jpyrust import task",
            "",
            "",
            "@task(\"ECHO\")",
            "def echo(data, args):",
            "    return data",
            "",
            "",
            "@task(\"SHM_EXISTS\")",
            "def shm_exists(data, args):",
            "    found = []",
            "    for name in data.decode().split():",
            "        try:",
            "            shm = shared_memory.SharedMemory(name=name)",
            "        except FileNotFoundError:",
            "            continue",
            "        resource_tracker.unregister(shm._name, \"shared_memory\")",
            "        shm.close()",
            "        found.append(name)",
            "    return \" \".join(found)",
            "");

    @Test
    @Timeout(600)
    public void segmentsOfAKilledJvmAreRemovedWhenTheNextBridgeStarts(
            @TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path tasks = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(tasks.resolve("shm_cleanup_tasks.py"), TASKS);
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "");

        try (JPyRustBridge watcher = new JPyRustBridge("shm_cleanup_watcher").requirements(requirements).moduleDir(tasks)) {
            watcher.initialize(dir.resolve("watcher").toString());

            Process child = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"),
                    ShmCleanupChild.class.getName(),
                    dir.resolve("child").toString(), tasks.toString(), requirements.toString())
                    .redirectErrorStream(true)
                    .start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader lines = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = lines.readLine()) != null && !line.equals("READY")) {
                    output.append(line).append('\n');
                }
                assertEquals("READY", line, "child JVM did not start:\n" + output);

                Path registry = Path.of(System.getProperty("user.home"), ".jpyrust", "shm", String.valueOf(child.pid()));
                List<String> names = Files.readAllLines(registry);
                assertFalse(names.isEmpty(), "the child recorded no segments in " + registry);
                String joined = String.join(" ", names);
                assertEquals(joined, watcher.call("SHM_EXISTS", joined), "segments should exist while the child runs");

                child.destroyForcibly();
                child.waitFor();
                assertEquals(joined, watcher.call("SHM_EXISTS", joined), "kill -9 runs no cleanup, so segments remain");

                try (JPyRustBridge next = new JPyRustBridge("shm_cleanup_next").requirements(requirements).moduleDir(tasks)) {
                    next.initialize(dir.resolve("next").toString());
                    assertEquals("", next.call("SHM_EXISTS", joined));
                    assertFalse(Files.exists(registry));
                    assertTrue(Files.exists(Path.of(System.getProperty("user.home"), ".jpyrust", "shm",
                            String.valueOf(ProcessHandle.current().pid()))), "this JVM's own registry must stay");
                }
            } finally {
                child.destroyForcibly();
            }
        }
    }
}
