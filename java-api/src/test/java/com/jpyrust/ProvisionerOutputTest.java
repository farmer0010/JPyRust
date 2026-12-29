package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@DisabledOnOs(OS.WINDOWS)
class ProvisionerOutputTest {

    @Test
    void failureMessageCarriesTheLastLinesOfOutput(@TempDir Path dir) {
        List<String> logged = new ArrayList<>();
        PythonProvisioner provisioner = new PythonProvisioner(null, null, "3.12", "auto", List.of(), List.of(),
                null, null, null, 1, (level, msg) -> logged.add(level + " " + msg));

        RuntimeException e = assertThrows(RuntimeException.class, () -> provisioner.runOrFail("pip install failed", dir,
                "sh", "-c", "echo 'Collecting numpy'; for i in $(seq 1 25); do echo line$i; done; exit 3"));

        String message = e.getMessage();
        assertTrue(message.startsWith("pip install failed\nLast output:\n"), message);
        assertTrue(message.contains("line6\n"), message);
        assertTrue(message.endsWith("line25"), message);
        assertFalse(message.contains("line5\n"), message);
        assertTrue(logged.contains("INFO Collecting numpy"), logged.toString());
        assertTrue(logged.contains("DEBUG line1"), logged.toString());
    }
}
