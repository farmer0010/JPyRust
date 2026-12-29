package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class FakeTaskCallsTest {

    interface Scorer {
        double score(String text);

        Stream<String> tokens(String text);
    }

    @Test
    void answersRegisteredTasksAndRecordsCalls() {
        FakeTaskCalls fake = new FakeTaskCalls()
                .onText("word_count", (text, args) -> "{\"words\": " + text.split(" ").length + "}");

        byte[] reply = fake.call("WORD_COUNT", "hello jpyrust".getBytes(StandardCharsets.UTF_8), "x");

        assertEquals("{\"words\": 2}", new String(reply, StandardCharsets.UTF_8));
        assertEquals(1, fake.calls().size());
        assertEquals("WORD_COUNT", fake.calls().get(0).task());
        assertEquals("hello jpyrust", fake.calls().get(0).inputText());
        assertEquals("x", fake.calls().get(0).args());
    }

    @Test
    void unknownTasksFailLikeTheWorker() {
        FakeTaskCalls fake = new FakeTaskCalls();
        assertThrows(TaskFailedException.class, () -> fake.call("MISSING", new byte[0], ""));
        CompletionException e = assertThrows(CompletionException.class,
                () -> fake.callAsync("MISSING", new byte[0], "").join());
        assertInstanceOf(TaskFailedException.class, e.getCause());
    }

    @Test
    void drivesATypedProxy() {
        FakeTaskCalls fake = new FakeTaskCalls()
                .onText("SCORE", (text, args) -> "0.75")
                .onStream("TOKENS", (input, args) -> Stream.of("a".getBytes(StandardCharsets.UTF_8),
                        "b".getBytes(StandardCharsets.UTF_8)));

        Scorer scorer = TaskCalls.proxy(Scorer.class, fake);

        assertEquals(0.75, scorer.score("good"));
        try (Stream<String> tokens = scorer.tokens("a b")) {
            assertEquals(List.of("a", "b"), tokens.toList());
        }
        assertEquals(List.of("SCORE", "TOKENS"), fake.calls().stream().map(FakeTaskCalls.Call::task).toList());
    }
}
