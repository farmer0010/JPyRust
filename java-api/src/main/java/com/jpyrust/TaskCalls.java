package com.jpyrust;

import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

public interface TaskCalls {

    byte[] call(String task, byte[] input, String args);

    CompletableFuture<byte[]> callAsync(String task, byte[] input, String args);

    Stream<byte[]> callStream(String task, byte[] input, String args);

    @SuppressWarnings("removal")
    static <T> T proxy(Class<T> type, TaskCalls calls) {
        return TaskProxy.build(type, calls);
    }
}
