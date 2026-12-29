package com.jpyrust;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.stream.Stream;

/**
 * A {@link TaskCalls} for unit tests that answers from Java handlers instead of Python, so code that takes a
 * {@code TaskCalls}, or a {@link TaskCalls#proxy(Class, TaskCalls) proxy} over one, can be tested without starting a worker.
 * Task names are case-insensitive and an unregistered task throws {@link TaskFailedException}, as with a real worker.
 *
 * <pre>{@code
 * FakeTaskCalls fake = new FakeTaskCalls().onText("SCORE", (text, args) -> "0.75");
 * TextModel model = TaskCalls.proxy(TextModel.class, fake);
 * assertEquals(0.75, model.score("a good day"));
 * }</pre>
 */
public final class FakeTaskCalls implements TaskCalls {

    /**
     * A call the fake received.
     *
     * @param task the task name as the caller wrote it
     * @param input the input bytes
     * @param args the args
     */
    public record Call(String task, byte[] input, String args) {

        /**
         * The input decoded as UTF-8.
         *
         * @return the input text
         */
        public String inputText() {
            return new String(input, StandardCharsets.UTF_8);
        }
    }

    private final Map<String, BiFunction<byte[], String, Stream<byte[]>>> handlers = new ConcurrentHashMap<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    /**
     * Answers {@code task} with a handler on bytes. Registering a task again replaces its handler.
     *
     * @param task the task name, case-insensitive
     * @param handler takes the input and args, returns the result or throws a {@link JPyRustException}
     * @return this fake
     */
    public FakeTaskCalls on(String task, BiFunction<byte[], String, byte[]> handler) {
        handlers.put(key(task), (input, args) -> Stream.of(handler.apply(input, args)));
        return this;
    }

    /**
     * Answers {@code task} with a handler on UTF-8 text.
     *
     * @param task the task name, case-insensitive
     * @param handler takes the input text and args, returns the result text
     * @return this fake
     */
    public FakeTaskCalls onText(String task, BiFunction<String, String, String> handler) {
        return on(task, (input, args) -> handler.apply(new String(input, StandardCharsets.UTF_8), args)
                .getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Answers {@code task} with a stream of values, for {@link #callStream(String, byte[], String)}.
     *
     * @param task the task name, case-insensitive
     * @param handler takes the input and args, returns the values
     * @return this fake
     */
    public FakeTaskCalls onStream(String task, BiFunction<byte[], String, Stream<byte[]>> handler) {
        handlers.put(key(task), handler);
        return this;
    }

    /**
     * Every call received so far, in order.
     *
     * @return an unmodifiable copy
     */
    public List<Call> calls() {
        return List.copyOf(calls);
    }

    @Override
    public byte[] call(String task, byte[] input, String args) {
        try (Stream<byte[]> result = handle(task, input, args)) {
            return result.reduce(new byte[0], FakeTaskCalls::concat);
        }
    }

    @Override
    public CompletableFuture<byte[]> callAsync(String task, byte[] input, String args) {
        try {
            return CompletableFuture.completedFuture(call(task, input, args));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public Stream<byte[]> callStream(String task, byte[] input, String args) {
        return handle(task, input, args);
    }

    private Stream<byte[]> handle(String task, byte[] input, String args) {
        calls.add(new Call(task, input.clone(), args));
        BiFunction<byte[], String, Stream<byte[]>> handler = handlers.get(key(task));
        if (handler == null) {
            throw new TaskFailedException("Unknown task: " + task);
        }
        return handler.apply(input, args);
    }

    private static String key(String task) {
        return task.toUpperCase(Locale.ROOT);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] joined = new byte[a.length + b.length];
        System.arraycopy(a, 0, joined, 0, a.length);
        System.arraycopy(b, 0, joined, a.length, b.length);
        return joined;
    }
}
