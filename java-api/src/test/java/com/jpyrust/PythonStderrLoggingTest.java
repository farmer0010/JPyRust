package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class PythonStderrLoggingTest {

    @Test
    @Timeout(120)
    public void workerStderrGoesToTheJavaLogger(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("noisy_tasks.py"), String.join("\n",
                "import sys",
                "from jpyrust import task",
                "",
                "",
                "@task(\"NOISY\")",
                "def noisy(data, args):",
                "    print('hello from python stderr', file=sys.stderr, flush=True)",
                "    return b'ok'",
                ""));
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger logger = Logger.getLogger("com.jpyrust");
        logger.addHandler(handler);
        try (JPyRustBridge bridge = new JPyRustBridge("stderr_logging")
                .requirements(Files.writeString(dir.resolve("requirements.txt"), ""))
                .moduleDir(modules)
                .timeouts(Duration.ofSeconds(120), Duration.ofSeconds(20))) {
            bridge.initialize(dir.resolve("work").toString());
            bridge.call("NOISY", new byte[0], "");
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline && records.stream().noneMatch(PythonStderrLoggingTest::isTheLine)) {
                Thread.sleep(20);
            }
        } finally {
            logger.removeHandler(handler);
        }
        assertTrue(records.stream().anyMatch(PythonStderrLoggingTest::isTheLine),
                records.stream().map(LogRecord::getMessage).toList().toString());
    }

    private static boolean isTheLine(LogRecord record) {
        return record.getLevel() == Level.WARNING
                && record.getMessage().equals("[stderr_logging] [python] hello from python stderr");
    }
}
