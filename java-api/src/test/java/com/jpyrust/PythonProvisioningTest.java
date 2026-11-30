package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class PythonProvisioningTest {

    @TempDir(cleanup = CleanupMode.NEVER)
    Path workDir;

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_FULL_STACK_TEST", matches = "true")
    public void firstInitializeProvisionsPythonAndAnswersStatus() throws Exception {
        JPyRustBridge bridge = new JPyRustBridge("provision_test").extras("vision", "audio", "ml");
        try {
            bridge.initialize(workDir.toString());
            String status = bridge.sendTask("STATUS", "NONE");
            assertTrue(status.contains("\"status\": \"UP\""), status);
            String sentiment = bridge.processNlp("This is great");
            assertTrue(sentiment.startsWith("POSITIVE"), sentiment);
        } finally {
            bridge.close();
        }

        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path python = workDir.resolve(isWindows ? "venv/Scripts/python.exe" : "venv/bin/python3");
        assertTrue(Files.exists(python), python.toString());

        Process imports = new ProcessBuilder(python.toString(), "-c", "import torch, ultralytics, whisper, sklearn, textblob")
                .inheritIO()
                .start();
        assertEquals(0, imports.waitFor());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_FULL_STACK_TEST", matches = "true")
    public void torchBuildIsInstalledFromThePytorchIndex(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "torch==2.2.0\n");
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("torch_tasks.py"),
                "import torch\nfrom jpyrust import task\n\n\n@task(\"TORCH\")\ndef version(data, args):\n"
                        + "    return torch.__version__\n");
        try (JPyRustBridge bridge = new JPyRustBridge("provision_torch_cpu")
                .requirements(requirements)
                .moduleDir(modules)
                .torch("cpu")) {
            bridge.initialize(dir.resolve("work").toString());
            boolean mac = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
            assertEquals(mac ? "2.2.0" : "2.2.0+cpu", bridge.call("TORCH", ""));
            assertEquals("cpu", bridge.torchBuild());
        }
    }

    @Test
    @EnabledOnOs(value = OS.MAC, architectures = "aarch64")
    @EnabledIfEnvironmentVariable(named = "JPYRUST_FULL_STACK_TEST", matches = "true")
    public void appleGpuRunsTasksAndReportsOutOfMemory(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "torch==2.2.0\nnumpy==1.26.4\n");
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("mps_tasks.py"), String.join("\n",
                "import os",
                "import torch",
                "import warnings",
                "from jpyrust import task, to_device",
                "",
                "",
                "@task(\"MATMUL\")",
                "def matmul(data, args):",
                "    with warnings.catch_warnings():",
                "        warnings.simplefilter(\"error\")",
                "        x = to_device(data)",
                "    return f\"{(x @ x).device.type} {int((x @ x)[0, 0].item())}\"",
                "",
                "",
                "@task(\"PID\")",
                "def pid(data, args):",
                "    return str(os.getpid())",
                "",
                "",
                "@task(\"GPU_OOM\")",
                "def gpu_oom(data, args):",
                "    torch.mps.set_per_process_memory_fraction(0.05)",
                "    torch.empty(4 * 1024 ** 3, dtype=torch.uint8, device=\"mps\").fill_(1)",
                ""));
        try (JPyRustBridge bridge = new JPyRustBridge("provision_mps")
                .requirements(requirements)
                .moduleDir(modules)
                .devices("mps")) {
            bridge.initialize(dir.resolve("work").toString());
            float[] ones = new float[512 * 512];
            java.util.Arrays.fill(ones, 1f);
            NDArray input = NDArray.of(ones, 512, 512);
            assertEquals("mps 512", new String(bridge.call("MATMUL", input.toNpy(), ""), StandardCharsets.UTF_8));
            String status = bridge.sendTask("STATUS", "NONE");
            assertTrue(status.contains("\"device\": \"mps\"") && status.contains("\"name\": \"Apple"), status);
            String before = bridge.call("PID", "");
            GpuOutOfMemoryException error = assertThrows(GpuOutOfMemoryException.class, () -> bridge.call("GPU_OOM", ""));
            assertTrue(error.getMessage().contains("MPS backend out of memory"), error.getMessage());
            assertNotEquals(before, bridge.call("PID", ""));
        }
    }

    @Test
    public void pythonVersionSwitchRebuildsTheVenv(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("version_tasks.py"),
                "import sys\nimport numpy\nfrom jpyrust import task\n\n\n@task(\"VERSIONS\")\ndef versions(data, args):\n"
                        + "    return f\"{sys.version_info.major}.{sys.version_info.minor} {numpy.__version__}\"\n");
        Path work = dir.resolve("work");

        for (String[] expected : new String[][] {{"3.12", "1.26.4"}, {"3.13", "2.3.5"}, {"3.14", "2.3.5"}}) {
            try (JPyRustBridge bridge = new JPyRustBridge("provision_versions")
                    .pythonVersion(expected[0])
                    .moduleDir(modules)) {
                bridge.initialize(work.toString());
                assertEquals(expected[0] + " " + expected[1], bridge.call("VERSIONS", ""));
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_TEST_PYTHON", matches = ".+")
    public void customInterpreterBuildsTheVenv(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "");
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("version_tasks.py"),
                "import sys\nfrom jpyrust import task\n\n\n@task(\"PREFIX\")\ndef prefix(data, args):\n"
                        + "    return sys.prefix\n");
        Path work = dir.resolve("work");

        try (JPyRustBridge bridge = new JPyRustBridge("provision_custom_python")
                .python(Path.of(System.getenv("JPYRUST_TEST_PYTHON")))
                .requirements(requirements)
                .moduleDir(modules)) {
            bridge.initialize(work.toString());
            String prefix = bridge.call("PREFIX", "");
            assertEquals(work.resolve("venv").toRealPath(), Path.of(prefix).toRealPath());
        }
        assertTrue(Files.notExists(work.resolve("python_dist")));
    }

    @Test
    public void userModuleRunsWithUserRequirements(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "");
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("echo_tasks.py"),
                "from jpyrust import task\n\n\n@task(\"ECHO\")\ndef echo(data, args):\n"
                        + "    return {\"text\": data.decode(\"utf-8\"), \"args\": args}\n");

        JPyRustBridge bridge = new JPyRustBridge("provision_user_module").requirements(requirements).moduleDir(modules);
        try {
            bridge.initialize(dir.resolve("work").toString());
            String echoed = new String(bridge.call("ECHO", "안녕".getBytes(StandardCharsets.UTF_8), "x y"),
                    StandardCharsets.UTF_8);
            assertEquals("{\"text\": \"\uc548\ub155\", \"args\": \"x y\"}", echoed);
            RuntimeException error = assertThrows(RuntimeException.class, () -> bridge.call("REGRESSION", "[]"));
            assertTrue(error.getMessage().contains("requires extras(\"ml\")"), error.getMessage());
        } finally {
            bridge.close();
        }
    }
}
