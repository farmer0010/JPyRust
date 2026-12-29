package com.jpyrust.spring;

import com.jpyrust.JPyRustBridge;
import com.jpyrust.NDArray;
import com.jpyrust.TaskCalls;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * The auto-configured way to call tasks from a Spring application. It calls the {@link JPyRustBridge} bean and reports
 * each call's task, duration and failure to the {@link CallObserver} bean, which the starter backs with Micrometer timers
 * when a {@code MeterRegistry} is present.
 */
public class JPyRustTemplate implements TaskCalls {

    private final JPyRustBridge bridge;
    private final CallObserver observer;

    /**
     * Creates a template.
     *
     * @param bridge an initialized bridge
     * @param observer told about every call; {@link CallObserver#NONE} for none
     */
    public JPyRustTemplate(JPyRustBridge bridge, CallObserver observer) {
        this.bridge = bridge;
        this.observer = observer;
    }

    public byte[] call(String task, byte[] input, String args) {
        return observe(task, () -> bridge.call(task, input, args));
    }

    /**
     * Runs a task on an array.
     *
     * @param task the task name, case-insensitive
     * @param input the array
     * @param args a single line of text the task receives as {@code args}
     * @return the array the task returned
     * @see JPyRustBridge#call(String, NDArray, String)
     */
    public NDArray call(String task, NDArray input, String args) {
        return observe(task, () -> bridge.call(task, input, args));
    }

    /**
     * Runs a task on UTF-8 text with empty {@code args}.
     *
     * @param task the task name, case-insensitive
     * @param input the text
     * @return the result decoded as UTF-8
     */
    public String call(String task, String input) {
        return new String(call(task, input.getBytes(StandardCharsets.UTF_8), ""), StandardCharsets.UTF_8);
    }

    public CompletableFuture<byte[]> callAsync(String task, byte[] input, String args) {
        long started = System.nanoTime();
        return bridge.callAsync(task, input, args)
                .whenComplete((result, error) -> observer.completed(task, System.nanoTime() - started,
                        error instanceof java.util.concurrent.CompletionException ? error.getCause() : error));
    }

    public Stream<byte[]> callStream(String task, byte[] input, String args) {
        long started = System.nanoTime();
        Stream<byte[]> chunks;
        try {
            chunks = bridge.callStream(task, input, args);
        } catch (RuntimeException e) {
            observer.completed(task, System.nanoTime() - started, e);
            throw e;
        }
        Iterator<byte[]> source = chunks.iterator();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean recorded = new AtomicBoolean();
        Iterator<byte[]> observed = new Iterator<>() {
            @Override
            public boolean hasNext() {
                try {
                    return source.hasNext();
                } catch (RuntimeException e) {
                    failure.set(e);
                    throw e;
                }
            }

            @Override
            public byte[] next() {
                try {
                    return source.next();
                } catch (RuntimeException e) {
                    failure.set(e);
                    throw e;
                }
            }
        };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(observed, Spliterator.ORDERED | Spliterator.NONNULL),
                false).onClose(() -> {
                    try {
                        chunks.close();
                    } finally {
                        if (recorded.compareAndSet(false, true)) {
                            observer.completed(task, System.nanoTime() - started, failure.get());
                        }
                    }
                });
    }

    /**
     * Runs a task that {@code yield}s, on UTF-8 text with empty {@code args}. Close the stream to stop the task early.
     *
     * @param task the task name, case-insensitive
     * @param input the text
     * @return the values the task yields, decoded as UTF-8
     */
    public Stream<String> callStream(String task, String input) {
        return callStream(task, input.getBytes(StandardCharsets.UTF_8), "")
                .map(chunk -> new String(chunk, StandardCharsets.UTF_8));
    }

    /**
     * Builds a typed interface whose calls go through this template; see {@link TaskCalls#proxy(Class, TaskCalls)}.
     *
     * @param type the interface
     * @param <T> the interface
     * @return the proxy
     */
    public <T> T proxy(Class<T> type) {
        return TaskCalls.proxy(type, this);
    }

    /**
     * The bridge this template calls, for what the template does not offer, such as {@code workerStats()} or
     * {@code callRef}. Calls made on it directly are not observed.
     *
     * @return the bridge
     */
    public JPyRustBridge bridge() {
        return bridge;
    }

    private <T> T observe(String task, Supplier<T> call) {
        long started = System.nanoTime();
        try {
            T result = call.get();
            observer.completed(task, System.nanoTime() - started, null);
            return result;
        } catch (RuntimeException e) {
            observer.completed(task, System.nanoTime() - started, e);
            throw e;
        }
    }
}
