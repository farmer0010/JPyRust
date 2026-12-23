package com.jpyrust.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.jpyrust.NDArray;
import com.jpyrust.TaskCalls;
import com.jpyrust.spring.ai.JPyRustEmbeddingModel;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingResponse;

class JPyRustEmbeddingModelTest {

    static final class FakeCalls implements TaskCalls {

        final NDArray vectors;
        String task;
        String request;

        FakeCalls(NDArray vectors) {
            this.vectors = vectors;
        }

        @Override
        public byte[] call(String task, byte[] input, String args) {
            this.task = task;
            this.request = new String(input, StandardCharsets.UTF_8);
            return vectors.toNpy();
        }

        @Override
        public CompletableFuture<byte[]> callAsync(String task, byte[] input, String args) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Stream<byte[]> callStream(String task, byte[] input, String args) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void sendsTheTextsAsJsonAndSplitsTheMatrixIntoOneVectorPerText() {
        FakeCalls calls = new FakeCalls(NDArray.of(new float[] {1, 2, 3, 4, 5, 6}, 2, 3));
        EmbeddingResponse response = new JPyRustEmbeddingModel(calls).embedForResponse(List.of("a \"quoted\"\ntext", "b"));

        assertThat(calls.task).isEqualTo("EMBED");
        assertThat(calls.request).isEqualTo("[\"a \\\"quoted\\\"\\ntext\", \"b\"]");
        assertThat(response.getResults()).hasSize(2);
        assertThat(response.getResults().get(0).getOutput()).containsExactly(1, 2, 3);
        assertThat(response.getResults().get(1).getOutput()).containsExactly(4, 5, 6);
        assertThat(response.getResults().get(1).getIndex()).isEqualTo(1);
    }

    @Test
    void embedsADocumentByItsText() {
        FakeCalls calls = new FakeCalls(NDArray.of(new float[] {0.6f, 0.8f}, 1, 2));
        float[] vector = new JPyRustEmbeddingModel(calls).embed(new Document("hello"));

        assertThat(calls.request).isEqualTo("[\"hello\"]");
        assertThat(vector).containsExactly(0.6f, 0.8f);
    }

    @Test
    void reportsTheModelsDimensions() {
        assertThat(new JPyRustEmbeddingModel(new FakeCalls(NDArray.of(new float[384], 1, 384))).dimensions())
                .isEqualTo(384);
    }
}
