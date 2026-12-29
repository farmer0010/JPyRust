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

public final class FakeTaskCalls implements TaskCalls {

    public record Call(String task, byte[] input, String args) {

        public String inputText() {
            return new String(input, StandardCharsets.UTF_8);
        }
    }

    private final Map<String, BiFunction<byte[], String, Stream<byte[]>>> handlers = new ConcurrentHashMap<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    public FakeTaskCalls on(String task, BiFunction<byte[], String, byte[]> handler) {
        handlers.put(key(task), (input, args) -> Stream.of(handler.apply(input, args)));
        return this;
    }

    public FakeTaskCalls onText(String task, BiFunction<String, String, String> handler) {
        return on(task, (input, args) -> handler.apply(new String(input, StandardCharsets.UTF_8), args)
                .getBytes(StandardCharsets.UTF_8));
    }

    public FakeTaskCalls onStream(String task, BiFunction<byte[], String, Stream<byte[]>> handler) {
        handlers.put(key(task), handler);
        return this;
    }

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
