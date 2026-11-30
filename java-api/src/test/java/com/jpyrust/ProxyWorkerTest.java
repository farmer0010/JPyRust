package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class ProxyWorkerTest {

    private static final String TASKS = String.join("\n",
            "from jpyrust import task",
            "",
            "",
            "@task",
            "def score(data, args):",
            "    return len(data.decode('utf-8').split()) / 10",
            "",
            "",
            "@task",
            "def label(data, args):",
            "    return data.decode('utf-8').upper() + (' ' + args if args else '')",
            "",
            "",
            "@task",
            "def positive(data, args):",
            "    return 'good' in data.decode('utf-8')",
            "",
            "",
            "@task(\"DOUBLE\")",
            "def double(array, args):",
            "    return array * 2",
            "",
            "",
            "@task",
            "def words(data, args):",
            "    yield from data.decode('utf-8').split()",
            "",
            "",
            "@task",
            "def fail(data, args):",
            "    raise ValueError('no score for you')",
            "");

    interface TextModel {
        double score(String text);

        String label(String text, String args);

        boolean positive(String text);

        @Task("DOUBLE")
        CompletableFuture<NDArray> doubled(NDArray values);

        Stream<String> words(String text);

        int fail(String text);
    }

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;
    static TextModel model;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("text_tasks.py"), TASKS);
        bridge = new JPyRustBridge("proxy_worker").moduleDir(modules);
        bridge.initialize(dir.resolve("work").toString());
        model = bridge.proxy(TextModel.class);
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    public void scalarsAndTextComeBackTyped() {
        assertEquals(0.3, model.score("a good day"));
        assertEquals("HELLO v2", model.label("hello", "v2"));
        assertTrue(model.positive("a good day"));
    }

    @Test
    public void arraysAsyncAndStreams() throws Exception {
        NDArray doubled = model.doubled(NDArray.of(new float[] {1, 2}, 2)).get(30, TimeUnit.SECONDS);
        assertArrayEquals(new float[] {2, 4}, doubled.toFloatArray());
        try (Stream<String> words = model.words("one two three")) {
            assertEquals(List.of("one", "two", "three"), words.toList());
        }
    }

    @Test
    public void pythonErrorsArriveUnwrapped() {
        TaskFailedException error = assertThrows(TaskFailedException.class, () -> model.fail("x"));
        assertTrue(error.getMessage().contains("ValueError: no score for you"), error.getMessage());
    }
}
