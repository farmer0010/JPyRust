package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_LLM_TEST", matches = "true")
public class EmbeddingExtraTest {

    private static final String MODEL = "sentence-transformers/all-MiniLM-L6-v2";

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() {
        bridge = new JPyRustBridge("embedding_test").extras("embedding").embeddingModel(MODEL);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    public void similarTextsGetCloserUnitVectors() {
        NDArray vectors = NDArray.fromNpy(bridge.call("EMBED",
                "[\"A cat sits on the mat.\", \"A kitten rests on a rug.\", \"Stock prices fell sharply today.\"]"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8), ""));
        assertArrayEquals(new int[] {3, 384}, vectors.shape());
        float[] v = vectors.toFloatArray();
        assertEquals(1.0, dot(v, 0, 0), 1e-4);
        assertTrue(dot(v, 0, 1) > dot(v, 0, 2) + 0.2, dot(v, 0, 1) + " vs " + dot(v, 0, 2));
    }

    @Test
    public void paddingDoesNotChangeAVector() {
        float[] alone = NDArray.fromNpy(bridge.call("EMBED", "[\"short\"]".getBytes(), "")).toFloatArray();
        float[] padded = NDArray.fromNpy(bridge.call("EMBED",
                "[\"short\", \"a much longer sentence that forces padding of the first one\"]".getBytes(), ""))
                .toFloatArray();
        for (int i = 0; i < alone.length; i++) {
            assertEquals(alone[i], padded[i], 1e-4);
        }
    }

    private static double dot(float[] v, int a, int b) {
        double sum = 0;
        for (int i = 0; i < 384; i++) {
            sum += v[a * 384 + i] * v[b * 384 + i];
        }
        return sum;
    }
}
