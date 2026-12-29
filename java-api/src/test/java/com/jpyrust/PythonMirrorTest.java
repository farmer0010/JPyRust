package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PythonMirrorTest {

    private static final String NAME = "cpython-3.12.16+" + PythonProvisioner.STANDALONE_RELEASE + "-x86_64-unknown-linux-gnu-install_only";
    private static final String FILE = "/" + PythonProvisioner.STANDALONE_RELEASE + "/cpython-3.12.16%2B"
            + PythonProvisioner.STANDALONE_RELEASE + "-x86_64-unknown-linux-gnu-install_only.tar.gz";

    @Test
    void defaultsToGitHubReleases() {
        assertEquals("https://github.com/astral-sh/python-build-standalone/releases/download" + FILE,
                PythonProvisioner.standaloneUrl(PythonProvisioner.STANDALONE_BASE, NAME));
    }

    @Test
    void mirrorKeepsTheReleaseLayout() {
        assertEquals("https://artifacts.example.com/python-build-standalone" + FILE,
                PythonProvisioner.standaloneUrl("https://artifacts.example.com/python-build-standalone/", NAME));
    }

    @Test
    void systemPropertyChoosesTheMirror() {
        String before = System.getProperty("jpyrust.python-mirror");
        try {
            System.setProperty("jpyrust.python-mirror", " http://mirror.local/pbs ");
            assertEquals("http://mirror.local/pbs", PythonProvisioner.standaloneMirror());
        } finally {
            if (before == null) {
                System.clearProperty("jpyrust.python-mirror");
            } else {
                System.setProperty("jpyrust.python-mirror", before);
            }
        }
    }
}
