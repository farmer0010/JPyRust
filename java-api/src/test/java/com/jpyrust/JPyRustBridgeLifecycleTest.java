package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class JPyRustBridgeLifecycleTest {

    @Test
    public void processImageBeforeInitializeThrows() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        ByteBuffer buffer = ByteBuffer.allocateDirect(4);
        assertThrows(IllegalStateException.class, () -> bridge.processImage(buffer, 4, 1, 1, 3));
    }

    @Test
    public void sendTaskBeforeInitializeThrows() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertThrows(IllegalStateException.class, () -> bridge.sendTask("STATUS", "NONE"));
    }

    @Test
    public void closeWithoutInitializeIsNoOp() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertDoesNotThrow(bridge::close);
        assertDoesNotThrow(bridge::close);
    }

    @Test
    public void processImageAfterCloseThrows() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        bridge.close();
        ByteBuffer buffer = ByteBuffer.allocateDirect(4);
        assertThrows(IllegalStateException.class, () -> bridge.processImage(buffer, 4, 1, 1, 3));
    }

    @Test
    public void callBeforeInitializeThrows() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertThrows(IllegalStateException.class, () -> bridge.call("ECHO", "hi"));
    }

    @Test
    public void callRejectsArgsWithLineBreaks() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertThrows(IllegalArgumentException.class, () -> bridge.call("ECHO", new byte[0], "a\nEXIT"));
    }

    @Test
    public void configurationMethodsReturnTheBridge() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertSame(bridge, bridge.requirements(Paths.get("requirements.txt")).moduleDir(Paths.get("tasks"))
                .extras("vision").python(Paths.get("python3")));
    }

    @Test
    public void worksWithTryWithResources() {
        assertDoesNotThrow(() -> {
            try (JPyRustBridge bridge = new JPyRustBridge("lifecycle_test")) {
                assertSame(bridge, bridge.extras("ml"));
            }
        });
    }

    @Test
    public void invalidPoolAndTimeoutsAreRejected() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertThrows(IllegalArgumentException.class, () -> bridge.workers(0));
        assertThrows(IllegalArgumentException.class, () -> bridge.timeouts(Duration.ZERO, Duration.ofSeconds(1)));
        assertSame(bridge, bridge.workers(4).timeouts(Duration.ofSeconds(30), Duration.ofSeconds(5))
                .model("custom.pt", 0.3f).whisperModel("tiny"));
    }

    @Test
    public void callAsyncBeforeInitializeThrows() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertThrows(IllegalStateException.class, () -> bridge.callAsync("ECHO", new byte[0], ""));
    }

    @Test
    public void unknownExtraIsRejected() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertThrows(IllegalArgumentException.class, () -> bridge.extras("vision", "nlp"));
    }

    @Test
    public void unsupportedPythonVersionIsRejected() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test");
        assertThrows(IllegalArgumentException.class, () -> bridge.pythonVersion("3.10"));
        assertSame(bridge, bridge.pythonVersion("3.13"));
    }

    @Test
    public void extrasOnPythonWithoutPinnedWheelsFailBeforeDownloading(@TempDir Path dir) {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test").pythonVersion("3.13").extras("ml");
        JPyRustException error = assertThrows(JPyRustException.class, () -> bridge.initialize(dir.toString()));
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertTrue(error.getCause().getMessage().contains("pythonVersion(\"3.13\")"), error.getCause().getMessage());
        assertFalse(Files.exists(dir.resolve("venv")));
    }

    @Test
    public void devicesSetTheWorkerCountAndAreValidated() {
        JPyRustBridge bridge = new JPyRustBridge("lifecycle_test").devices("cuda:0", "CUDA:1", "cpu");
        assertEquals(List.of("cuda:0", "cuda:1", "cpu"), bridge.devices());
        assertEquals(List.of("mps", "mps"), bridge.devices("MPS", "mps").devices());
        assertThrows(IllegalArgumentException.class, () -> bridge.devices("mps:0"));
        assertThrows(IllegalArgumentException.class, () -> bridge.devices("gpu0"));
        assertThrows(IllegalArgumentException.class, () -> bridge.devices(new String[0]));
        bridge.workers(2);
        assertEquals(List.of(), bridge.devices());
        assertThrows(IllegalArgumentException.class, () -> bridge.torch("cuda12"));
        assertEquals("auto", bridge.torch("AUTO").torchBuild());
    }

    @Test
    public void systemPropertiesOverrideTheBuilder(@TempDir Path dir) {
        System.setProperty("jpyrust.python-version", "3.10");
        try {
            JPyRustBridge bridge = new JPyRustBridge("lifecycle_test").pythonVersion("3.12");
            JPyRustException error = assertThrows(JPyRustException.class, () -> bridge.initialize(dir.toString()));
            assertInstanceOf(IllegalArgumentException.class, error.getCause());
            assertTrue(error.getCause().getMessage().contains("3.10"), error.getCause().getMessage());
        } finally {
            System.clearProperty("jpyrust.python-version");
        }
    }
}
