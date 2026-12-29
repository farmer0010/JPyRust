package com.jpyrust;

import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * The three ways to call a task. {@link JPyRustBridge}, the Spring starter's {@code JPyRustTemplate} and
 * {@link FakeTaskCalls} implement it, so code that takes a {@code TaskCalls} can run against a real worker or a test double,
 * and {@link #proxy(Class, TaskCalls)} can build a typed interface over any of them.
 */
public interface TaskCalls {

    /**
     * Runs a task and waits for its result.
     *
     * @param task the task name, case-insensitive
     * @param input the bytes the task receives as {@code data}
     * @param args a single line of text the task receives as {@code args}
     * @return the bytes the task returned
     * @throws TaskFailedException if the task raised an exception
     * @throws WorkerCrashedException if the worker exited during the call
     * @throws WorkerTimeoutException if the call ran past the task timeout
     */
    byte[] call(String task, byte[] input, String args);

    /**
     * Runs a task without blocking the caller.
     *
     * @param task the task name, case-insensitive
     * @param input the bytes the task receives as {@code data}
     * @param args a single line of text the task receives as {@code args}
     * @return a future completed with the result, or completed exceptionally with the exception {@link #call} would throw
     */
    CompletableFuture<byte[]> callAsync(String task, byte[] input, String args);

    /**
     * Runs a task that {@code yield}s and reads its values as they arrive. Close the stream (try-with-resources) to
     * stop the task early and free the worker.
     *
     * @param task the task name, case-insensitive
     * @param input the bytes the task receives as {@code data}
     * @param args a single line of text the task receives as {@code args}
     * @return the values the task yields, in order
     */
    Stream<byte[]> callStream(String task, byte[] input, String args);

    /**
     * Builds an implementation of {@code type} whose methods call tasks through {@code calls}. Each method calls the
     * task named after it upper-cased, or the name in {@link Task}, and converts the result to its return type.
     *
     * @param type an interface whose methods take {@code ()}, {@code (input)} or {@code (input, String args)}
     * @param calls where the calls go
     * @param <T> the interface
     * @return the proxy
     * @throws IllegalArgumentException if a method has an unsupported signature
     */
    static <T> T proxy(Class<T> type, TaskCalls calls) {
        return TaskProxy.build(type, calls);
    }
}
