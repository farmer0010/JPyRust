package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

/** The {@code llm} extra on mlx-lm instead of PyTorch; Apple Silicon only. */
@EnabledIfEnvironmentVariable(named = "JPYRUST_LLM_TEST", matches = "true")
public class LlmMlxBackendTest {

    private static final String MODEL = "HuggingFaceTB/SmolLM2-135M-Instruct";

    private static final String BACKEND_TASK = String.join("\n",
            "import sys",
            "from jpyrust import task",
            "",
            "",
            "@task(\"BACKEND\")",
            "def backend(data, args):",
            "    llm = sys.modules[\"jpyrust_extra_llm\"]",
            "    return f\"{llm.backend} {type(llm.model).__module__.split('.')[0]}\"",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        assumeTrue(System.getProperty("os.name").toLowerCase().contains("mac")
                && System.getProperty("os.arch").equals("aarch64"), "mlx needs Apple Silicon");
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("backend_task.py"), BACKEND_TASK);
        bridge = new JPyRustBridge("llm_mlx_test").extras("llm").llmModel(MODEL).llmBackend("mlx").moduleDir(modules);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        if (bridge != null) {
            bridge.close();
        }
    }

    @Test
    public void theModelRunsOnMlx() {
        assertEquals("mlx mlx_lm", bridge.call("BACKEND", ""));
    }

    @Test
    public void answerArrivesAsSeveralPieces() {
        String request = "{\"messages\": [{\"role\": \"user\", \"content\": \"What is the capital of France? "
                + "Answer in one sentence.\"}], \"max_tokens\": 40}";
        List<String> pieces;
        try (Stream<String> stream = bridge.callStream("LLM", request)) {
            pieces = stream.toList();
        }
        String answer = String.join("", pieces);
        assertTrue(pieces.size() > 1, pieces.toString());
        assertTrue(answer.contains("Paris"), answer);
    }

    @Test
    @Timeout(120)
    public void closingTheStreamStopsGeneration() {
        try (Stream<String> stream = bridge.callStream("LLM", "{\"prompt\": \"Count from 1 to 1000.\", \"max_tokens\": 4000}")) {
            Iterator<String> pieces = stream.iterator();
            pieces.next();
            pieces.next();
        }
        long started = System.nanoTime();
        try (Stream<String> stream = bridge.callStream("LLM", "{\"prompt\": \"Say hi.\", \"max_tokens\": 5}")) {
            assertTrue(stream.count() > 0);
        }
        assertTrue(System.nanoTime() - started < 30_000_000_000L, "the cancelled generation kept the worker busy");
    }
}
