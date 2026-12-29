package com.jpyrust.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class NativeLoaderTest {

    @Test
    public void normalizesX86Aliases() {
        assertEquals("x86_64", NativeLoader.normalizeArch("amd64"));
        assertEquals("x86_64", NativeLoader.normalizeArch("x86_64"));
        assertEquals("x86_64", NativeLoader.normalizeArch("X64"));
    }

    @Test
    public void normalizesArmAliases() {
        assertEquals("aarch64", NativeLoader.normalizeArch("aarch64"));
        assertEquals("aarch64", NativeLoader.normalizeArch("arm64"));
    }

    @Test
    public void keepsUnknownArchitectures() {
        assertEquals("ppc64le", NativeLoader.normalizeArch("ppc64le"));
    }

    @Test
    public void currentPlatformLibraryIsBundled() {
        String os = System.getProperty("os.name").toLowerCase();
        String osDir = os.contains("win") ? "windows" : os.contains("mac") ? "darwin" : "linux";
        String ext = os.contains("win") ? ".dll" : os.contains("mac") ? ".dylib" : ".so";
        String path = "/natives/" + NativeLoader.platformDir(osDir) + "/jpyrust" + ext;
        assertNotNull(NativeLoader.class.getResource(path), "missing bundled native: " + path);
    }

    @Test
    public void unsupportedPlatformMessageListsSupportedPlatforms() {
        String message = NativeLoader.notFoundMessage("linux-riscv64", "jpyrust.so", new String[] {"/natives/linux-riscv64/jpyrust.so"});
        assertTrue(message.contains("no native library for linux-riscv64"), message);
        assertTrue(message.contains("os.arch="), message);
        assertTrue(message.contains("linux-aarch64-musl"), message);
    }

    @Test
    public void supportedPlatformMissingFromJarPointsToMavenCentral() {
        String message = NativeLoader.notFoundMessage("linux-aarch64", "jpyrust.so", new String[] {"/natives/linux-aarch64/jpyrust.so"});
        assertTrue(message.contains("io.github.farmer0010:jpyrust"), message);
        assertTrue(message.contains("/natives/linux-aarch64/jpyrust.so"), message);
    }
}
