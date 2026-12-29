package com.jpyrust.spring.ai;

import com.jpyrust.NDArray;
import com.jpyrust.TaskCalls;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * A Spring AI {@link EmbeddingModel} backed by the {@code embedding} extra: the model set with
 * {@code jpyrust.embedding-model} runs in the Python workers and returns one float vector per text.
 */
public class JPyRustEmbeddingModel implements EmbeddingModel {

    /**
     * The task the {@code embedding} extra adds.
     */
    public static final String TASK = "EMBED";

    private final TaskCalls calls;

    /**
     * Creates the model.
     *
     * @param calls where the {@code EMBED} calls go, usually the {@link com.jpyrust.spring.JPyRustTemplate} bean
     */
    public JPyRustEmbeddingModel(TaskCalls calls) {
        this.calls = calls;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> texts = request.getInstructions();
        String json = texts.stream().map(JPyRustChatModel::quote).collect(Collectors.joining(", ", "[", "]"));
        NDArray vectors = NDArray.fromNpy(calls.call(TASK, json.getBytes(StandardCharsets.UTF_8), ""));
        int dimensions = vectors.shape()[1];
        float[] values = vectors.toFloatArray();
        return new EmbeddingResponse(IntStream.range(0, texts.size())
                .mapToObj(i -> new Embedding(Arrays.copyOfRange(values, i * dimensions, (i + 1) * dimensions), i))
                .toList());
    }

    @Override
    public float[] embed(Document document) {
        return call(new EmbeddingRequest(List.of(getEmbeddingContent(document)), EmbeddingOptions.builder().build()))
                .getResult().getOutput();
    }
}
