package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@EnabledIfEnvironmentVariable(named = "JPYRUST_FULL_STACK_TEST", matches = "true")
public class ExtrasOnNewPythonTest {

    private static final Path FIXTURES = Path.of("..", "test-fixtures");

    @ParameterizedTest
    @ValueSource(strings = {"3.11", "3.12", "3.13", "3.14"})
    public void everyExtraRunsItsTask(String pythonVersion, @TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("version_task.py"),
                "import sys\nfrom jpyrust import task\n\n\n@task(\"PYVER\")\ndef pyver(data, args):\n"
                        + "    return f\"{sys.version_info.major}.{sys.version_info.minor}\"\n");
        try (JPyRustBridge bridge = new JPyRustBridge("extras_py" + pythonVersion.replace(".", ""))
                .pythonVersion(pythonVersion)
                .moduleDir(modules)
                .extras("vision", "audio", "ml", "llm")
                .whisperModel("tiny")
                .llmModel("HuggingFaceTB/SmolLM2-135M-Instruct")) {
            bridge.initialize(dir.resolve("work").toString());
            assertEquals(pythonVersion, bridge.call("PYVER", ""));

            String detections = new String(bridge.call("YOLO", Files.readAllBytes(FIXTURES.resolve("bus.jpg")), ""),
                    StandardCharsets.UTF_8);
            assertTrue(detections.contains("\"bus\"") && detections.contains("\"person\""), detections);

            String speech = new String(bridge.call("WHISPER", Files.readAllBytes(FIXTURES.resolve("baseline.wav")), ""),
                    StandardCharsets.UTF_8);
            assertTrue(speech.toLowerCase(Locale.ROOT).contains("quick brown fox"), speech);

            assertTrue(bridge.call("NLP_TEXTBLOB", "This is a great product").startsWith("POSITIVE"));
            assertTrue(bridge.call("REGRESSION", "[[1, 2], [2, 4], [3, 6]]").startsWith("Slope: 2.0000"));

            try (Stream<String> answer = bridge.callStream("LLM",
                    "{\"messages\": [{\"role\": \"user\", \"content\": \"What is the capital of France?\"}], \"max_tokens\": 30}")) {
                String text = answer.collect(Collectors.joining());
                assertTrue(text.contains("Paris"), text);
            }

            boolean appleSilicon = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac")
                    && System.getProperty("os.arch").equals("aarch64");
            String status = bridge.sendTask("STATUS", "NONE");
            assertEquals(appleSilicon, status.contains("\"device\": \"mps\""), status);
        }
    }
}
