package com.jpyrust.spring.ai;

import com.jpyrust.TaskCalls;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/**
 * A Spring AI {@link ChatModel} backed by the {@code llm} extra: the Hugging Face model set with
 * {@code jpyrust.llm-model} runs in the Python workers, and Spring AI's {@code ChatClient} uses it like any other model.
 * {@link #stream(Prompt)} emits one {@link ChatResponse} per generated piece; cancelling it closes the task stream, which
 * stops generation. Only {@code maxTokens} and {@code temperature} of the {@link ChatOptions} are used; tool calls and
 * media are not supported.
 */
public class JPyRustChatModel implements ChatModel {

    /** The streaming task the {@code llm} extra adds. */
    public static final String TASK = "LLM";

    private final TaskCalls calls;
    private final ChatOptions defaults;

    /**
     * Uses the task's own defaults: 256 new tokens, temperature 0 (greedy).
     *
     * @param calls where the {@code LLM} calls go, usually the {@link com.jpyrust.spring.JPyRustTemplate} bean
     */
    public JPyRustChatModel(TaskCalls calls) {
        this(calls, ChatOptions.builder().maxTokens(256).temperature(0.0).build());
    }

    /**
     * Uses {@code defaults} for the options a prompt does not set.
     *
     * @param calls where the {@code LLM} calls go
     * @param defaults the {@code maxTokens} and {@code temperature} to fall back on
     */
    public JPyRustChatModel(TaskCalls calls, ChatOptions defaults) {
        this.calls = calls;
        this.defaults = defaults;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        try (Stream<String> pieces = pieces(prompt)) {
            return response(pieces.collect(Collectors.joining()));
        }
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        // Reading the stream blocks on Python, so it runs on boundedElastic; Flux.using closes it when the subscriber
        // cancels, and closing the task stream stops the model.
        return Flux.using(() -> pieces(prompt), Flux::fromStream, Stream::close)
                .map(JPyRustChatModel::response)
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public ChatOptions getOptions() {
        return defaults;
    }

    private Stream<String> pieces(Prompt prompt) {
        return calls.callStream(TASK, request(prompt).getBytes(StandardCharsets.UTF_8), "")
                .map(piece -> new String(piece, StandardCharsets.UTF_8));
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    /** The task's JSON input: {@code messages} with chat roles, {@code max_tokens} and {@code temperature}. */
    String request(Prompt prompt) {
        ChatOptions options = prompt.getOptions();
        Integer maxTokens = options != null && options.getMaxTokens() != null ? options.getMaxTokens() : defaults.getMaxTokens();
        Double temperature = options != null && options.getTemperature() != null
                ? options.getTemperature() : defaults.getTemperature();
        StringBuilder json = new StringBuilder("{\"messages\": [");
        List<Message> messages = prompt.getInstructions();
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message.getMessageType() == MessageType.TOOL) {
                throw new IllegalArgumentException("JPyRustChatModel does not support tool messages");
            }
            json.append(i == 0 ? "" : ", ")
                    .append("{\"role\": ").append(quote(message.getMessageType().getValue()))
                    .append(", \"content\": ").append(quote(message.getText() == null ? "" : message.getText()))
                    .append('}');
        }
        json.append(']');
        if (maxTokens != null) {
            json.append(", \"max_tokens\": ").append(maxTokens);
        }
        if (temperature != null) {
            json.append(", \"temperature\": ").append(temperature);
        }
        return json.append('}').toString();
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
