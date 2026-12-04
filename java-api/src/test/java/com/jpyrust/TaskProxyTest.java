package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

@SuppressWarnings("removal")
public class TaskProxyTest {

    interface Scorer {
        double score(String text);

        @Task("SCORE")
        CompletableFuture<Double> scoreAsync(String text, String args);

        boolean flagged(byte[] data);

        long count();

        NDArray normalize(NDArray image);

        Stream<String> sentences(String text);

        void warmUp();

        default String describe(String text) {
            return "score " + score(text);
        }
    }

    static class FakeCalls implements TaskProxy.Calls {
        final List<String> calls = new ArrayList<>();
        final Map<String, byte[]> answers = new HashMap<>();

        FakeCalls answer(String task, String text) {
            answers.put(task, text.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        @Override
        public byte[] call(String task, byte[] input, String args) {
            calls.add(task + " " + new String(input, StandardCharsets.UTF_8) + " [" + args + "]");
            return answers.getOrDefault(task, new byte[0]);
        }

        @Override
        public CompletableFuture<byte[]> callAsync(String task, byte[] input, String args) {
            return CompletableFuture.completedFuture(call(task, input, args));
        }

        @Override
        public Stream<byte[]> callStream(String task, byte[] input, String args) {
            call(task, input, args);
            return Stream.of("a", "b").map(s -> s.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    public void methodsCallTheTaskNamedAfterThemAndConvertTheResult() throws Exception {
        FakeCalls calls = new FakeCalls().answer("SCORE", "0.93").answer("FLAGGED", "true").answer("COUNT", "42");
        Scorer scorer = TaskProxy.create(Scorer.class, calls);

        assertEquals(0.93, scorer.score("great"));
        assertEquals(0.93, scorer.scoreAsync("great", "v2").get());
        assertTrue(scorer.flagged(new byte[] {'x'}));
        assertEquals(42L, scorer.count());
        assertEquals(List.of("a", "b"), scorer.sentences("A. B.").toList());
        scorer.warmUp();
        assertEquals("score 0.93", scorer.describe("great"));
        assertEquals(List.of("SCORE great []", "SCORE great [v2]", "FLAGGED x []", "COUNT  []", "SENTENCES A. B. []",
                "WARMUP  []", "SCORE great []"), calls.calls);
    }

    @Test
    public void arraysTravelAsNpy() {
        NDArray result = NDArray.of(new float[] {0.5f}, 1);
        TaskProxy.Calls calls = new FakeCalls() {
            @Override
            public byte[] call(String task, byte[] input, String args) {
                assertEquals(NDArray.of(new float[] {1f}, 1), NDArray.fromNpy(input));
                return result.toNpy();
            }
        };
        assertEquals(result, TaskProxy.create(Scorer.class, calls).normalize(NDArray.of(new float[] {1f}, 1)));
    }

    @Test
    public void resultsThatDoNotParseNameTheTask() {
        Scorer scorer = TaskProxy.create(Scorer.class, new FakeCalls().answer("SCORE", "{\"score\": 1}"));
        JPyRustException error = assertThrows(JPyRustException.class, () -> scorer.score("x"));
        assertEquals("Task SCORE returned '{\"score\": 1}', not a double", error.getMessage());
    }

    @Test
    public void objectMethodsDoNotCallPython() {
        FakeCalls calls = new FakeCalls();
        Scorer scorer = TaskProxy.create(Scorer.class, calls);
        assertTrue(scorer.toString().contains("Scorer"));
        assertEquals(scorer, scorer);
        assertNotEquals(scorer, TaskProxy.create(Scorer.class, calls));
        assertEquals(System.identityHashCode(scorer), scorer.hashCode());
        assertTrue(calls.calls.isEmpty());
    }

    interface TooManyArgs {
        String run(String input, String args, String extra);
    }

    interface ObjectInput {
        String run(Object input);
    }

    interface RawFuture {
        @SuppressWarnings("rawtypes")
        CompletableFuture run();
    }

    interface ArrayStream {
        Stream<NDArray> run();
    }

    interface MapResult {
        Map<String, Object> run();
    }

    @Test
    public void unsupportedSignaturesFailWhenTheProxyIsCreated() {
        FakeCalls calls = new FakeCalls();
        assertArrayEquals(new String[] {
                "TooManyArgs.run: parameters must be (), (input) or (input, String args), with input a byte[], String or NDArray",
                "ObjectInput.run: parameters must be (), (input) or (input, String args), with input a byte[], String or NDArray",
                "RawFuture.run: give CompletableFuture an element type",
                "ArrayStream.run: streams carry byte[] or String",
                "MapResult.run: unsupported return type Map (use void, byte[], String, NDArray, int, long, double, "
                        + "boolean, or a CompletableFuture or Stream of them)",
        }, Stream.of(TooManyArgs.class, ObjectInput.class, RawFuture.class, ArrayStream.class, MapResult.class)
                .map(type -> assertThrows(IllegalArgumentException.class, () -> TaskProxy.create(type, calls)).getMessage())
                .toArray(String[]::new));
        assertThrows(IllegalArgumentException.class, () -> TaskProxy.create(String.class, calls));
    }

    @Test
    public void taskCallsProxyRoutesThroughAnyTaskCalls() throws Exception {
        FakeCalls fake = new FakeCalls().answer("SCORE", "0.5");
        List<String> routed = new ArrayList<>();
        TaskCalls calls = new TaskCalls() {
            @Override
            public byte[] call(String task, byte[] input, String args) {
                routed.add("call " + task);
                return fake.call(task, input, args);
            }

            @Override
            public CompletableFuture<byte[]> callAsync(String task, byte[] input, String args) {
                routed.add("callAsync " + task);
                return fake.callAsync(task, input, args);
            }

            @Override
            public Stream<byte[]> callStream(String task, byte[] input, String args) {
                routed.add("callStream " + task);
                return fake.callStream(task, input, args);
            }
        };
        Scorer scorer = TaskCalls.proxy(Scorer.class, calls);

        assertEquals(0.5, scorer.score("great"));
        assertEquals(0.5, scorer.scoreAsync("great", "").get());
        assertEquals(List.of("a", "b"), scorer.sentences("one. two.").toList());
        assertEquals(List.of("call SCORE", "callAsync SCORE", "callStream SENTENCES"), routed);
    }
}
