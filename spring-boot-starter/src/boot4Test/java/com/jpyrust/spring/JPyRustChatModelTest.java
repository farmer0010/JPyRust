package com.jpyrust.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jpyrust.TaskCalls;
import com.jpyrust.spring.ai.JPyRustChatModel;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

class JPyRustChatModelTest {

    /** Answers every LLM call with the given pieces and remembers the request and whether the stream was closed. */
    static final class FakeCalls implements TaskCalls {

        final List<String> pieces;
        String task;
        String request;
        final AtomicBoolean closed = new AtomicBoolean();

        FakeCalls(String... pieces) {
            this.pieces = List.of(pieces);
        }

        @Override
        public byte[] call(String task, byte[] input, String args) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<byte[]> callAsync(String task, byte[] input, String args) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Stream<byte[]> callStream(String task, byte[] input, String args) {
            this.task = task;
            this.request = new String(input, StandardCharsets.UTF_8);
            return pieces.stream().map(p -> p.getBytes(StandardCharsets.UTF_8)).onClose(() -> closed.set(true));
        }
    }

    @Test
    void callJoinsThePiecesIntoOneAnswer() {
        FakeCalls calls = new FakeCalls("Hel", "lo", "!");
        ChatResponse response = new JPyRustChatModel(calls).call(new Prompt("Hi"));

        assertThat(response.getResult().getOutput().getText()).isEqualTo("Hello!");
        assertThat(calls.task).isEqualTo("LLM");
        assertThat(calls.request).isEqualTo(
                "{\"messages\": [{\"role\": \"user\", \"content\": \"Hi\"}], \"max_tokens\": 256, \"temperature\": 0.0}");
        assertThat(calls.closed).isTrue();
    }

    @Test
    void sendsRolesInOrderAndEscapesContent() {
        FakeCalls calls = new FakeCalls("ok");
        new JPyRustChatModel(calls).call(new Prompt(List.of(
                new SystemMessage("Answer in \"one\" line."),
                new UserMessage("a\\b\nc\td"),
                new AssistantMessage("x"),
                new UserMessage("é \u0001"))));

        assertThat(calls.request).startsWith("{\"messages\": ["
                + "{\"role\": \"system\", \"content\": \"Answer in \\\"one\\\" line.\"}, "
                + "{\"role\": \"user\", \"content\": \"a\\\\b\\nc\\td\"}, "
                + "{\"role\": \"assistant\", \"content\": \"x\"}, "
                + "{\"role\": \"user\", \"content\": \"é \\u0001\"}]");
    }

    @Test
    void promptOptionsOverrideTheDefaults() {
        FakeCalls calls = new FakeCalls("ok");
        JPyRustChatModel model = new JPyRustChatModel(calls, ChatOptions.builder().maxTokens(64).temperature(0.2).build());

        model.call(new Prompt("Hi", ChatOptions.builder().temperature(0.7).build()));
        assertThat(calls.request).endsWith("\"max_tokens\": 64, \"temperature\": 0.7}");

        model.call(new Prompt("Hi"));
        assertThat(calls.request).endsWith("\"max_tokens\": 64, \"temperature\": 0.2}");
        assertThat(model.getOptions().getMaxTokens()).isEqualTo(64);
    }

    @Test
    void streamEmitsEachPieceAndClosesTheTaskStream() {
        FakeCalls calls = new FakeCalls("a", "b", "c");
        List<String> pieces = new JPyRustChatModel(calls).stream(new Prompt("Hi"))
                .map(response -> response.getResult().getOutput().getText())
                .collectList()
                .block();

        assertThat(pieces).containsExactly("a", "b", "c");
        assertThat(calls.closed).isTrue();
    }

    @Test
    void cancellingTheStreamClosesTheTaskStream() {
        FakeCalls calls = new FakeCalls("a", "b", "c");
        String first = new JPyRustChatModel(calls).stream(new Prompt("Hi"))
                .map(response -> response.getResult().getOutput().getText())
                .blockFirst();

        assertThat(first).isEqualTo("a");
        assertThat(calls.closed).isTrue();
    }

    @Test
    void rejectsToolMessages() {
        ToolResponseMessage tool = ToolResponseMessage.builder().build();
        assertThatThrownBy(() -> new JPyRustChatModel(new FakeCalls()).call(new Prompt(List.of(tool))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tool messages");
    }
}
