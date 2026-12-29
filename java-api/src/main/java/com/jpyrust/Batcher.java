package com.jpyrust;

import java.lang.ref.Cleaner;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Collects arrays submitted one at a time into a batch and runs the task once per batch, from
 * {@link JPyRustBridge#batcher(String)}. A batch is sent when it reaches {@link Builder#maxBatch(int)} items or
 * {@link Builder#maxWait(Duration)} after its first item, whichever comes first; an array with a different shape or dtype
 * starts a new batch. The task receives the arrays stacked along a new first axis and must return one row per input.
 */
public final class Batcher implements AutoCloseable {

    private final JPyRustBridge bridge;
    private final String taskName;
    private final String args;
    private final int maxBatch;
    private final long maxWaitNanos;
    private final ScheduledExecutorService timer;
    private final Cleaner.Cleanable cleanable;

    private List<NDArray> items = new ArrayList<>();
    private List<CompletableFuture<NDArray>> waiting = new ArrayList<>();
    private ScheduledFuture<?> deadline;
    private boolean closed;

    private Batcher(Builder builder) {
        this.bridge = builder.bridge;
        this.taskName = builder.taskName;
        this.args = builder.args;
        this.maxBatch = builder.maxBatch;
        this.maxWaitNanos = builder.maxWait.toNanos();
        String threadName = "jpyrust-batcher-" + taskName;
        this.timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, threadName);
            thread.setDaemon(true);
            return thread;
        });
        this.cleanable = JPyRustBridge.CLEANER.register(this, timer::shutdown);
    }

    /**
     * Adds an array to the current batch.
     *
     * @param item the input
     * @return a future completed with this input's row of the task's result
     * @throws IllegalStateException if the batcher is closed
     */
    public synchronized CompletableFuture<NDArray> submit(NDArray item) {
        if (closed) {
            throw new IllegalStateException("Batcher for " + taskName + " is closed");
        }
        if (!items.isEmpty() && !items.get(0).sameLayout(item)) {
            flush();
        }
        CompletableFuture<NDArray> result = new CompletableFuture<>();
        items.add(item);
        waiting.add(result);
        if (items.size() >= maxBatch) {
            flush();
        } else if (deadline == null) {
            List<NDArray> batch = items;
            deadline = timer.schedule(() -> flushIfStill(batch), maxWaitNanos, TimeUnit.NANOSECONDS);
        }
        return result;
    }

    /**
     * Sends the batch that is still collecting and stops the timer. Later {@link #submit(NDArray)} calls throw.
     */
    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            flush();
            cleanable.clean();
        }
    }

    private synchronized void flushIfStill(List<NDArray> batch) {
        if (items == batch) {
            flush();
        }
    }

    private void flush() {
        if (deadline != null) {
            deadline.cancel(false);
            deadline = null;
        }
        if (items.isEmpty()) {
            return;
        }
        List<NDArray> batch = items;
        List<CompletableFuture<NDArray>> callers = waiting;
        items = new ArrayList<>();
        waiting = new ArrayList<>();
        CompletableFuture<NDArray> call;
        try {
            call = bridge.callAsync(taskName, NDArray.stack(batch), args);
        } catch (RuntimeException e) {
            callers.forEach(caller -> caller.completeExceptionally(e));
            return;
        }
        call.whenComplete((result, error) -> {
            if (error != null) {
                Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                callers.forEach(caller -> caller.completeExceptionally(cause));
                return;
            }
            List<NDArray> parts;
            try {
                parts = result.unstack();
            } catch (RuntimeException e) {
                callers.forEach(caller -> caller.completeExceptionally(e));
                return;
            }
            if (parts.size() != callers.size()) {
                JPyRustException mismatch = new JPyRustException("Task " + taskName + " returned " + parts.size()
                        + " rows for a batch of " + callers.size() + "; return one row per input along the first axis");
                callers.forEach(caller -> caller.completeExceptionally(mismatch));
                return;
            }
            for (int i = 0; i < parts.size(); i++) {
                callers.get(i).complete(parts.get(i));
            }
        });
    }

    /**
     * Settings for a {@link Batcher}.
     */
    public static final class Builder {
        private final JPyRustBridge bridge;
        private final String taskName;
        private String args = "";
        private int maxBatch = 32;
        private Duration maxWait = Duration.ofMillis(5);

        Builder(JPyRustBridge bridge, String taskName) {
            this.bridge = bridge;
            this.taskName = taskName;
        }

        /**
         * The most arrays in one batch. Default 32.
         *
         * @param size at least 1
         * @return this builder
         */
        public Builder maxBatch(int size) {
            if (size < 1) {
                throw new IllegalArgumentException("maxBatch must be at least 1");
            }
            this.maxBatch = size;
            return this;
        }

        /**
         * How long the first array of a batch waits for more. Default 5 ms.
         *
         * @param wait not negative
         * @return this builder
         */
        public Builder maxWait(Duration wait) {
            if (wait.isNegative()) {
                throw new IllegalArgumentException("maxWait must not be negative");
            }
            this.maxWait = wait;
            return this;
        }

        /**
         * The {@code args} every batch call gets. Default empty.
         *
         * @param args a single line of text
         * @return this builder
         */
        public Builder args(String args) {
            JPyRustBridge.requireSingleLine(args);
            this.args = args;
            return this;
        }

        /**
         * Creates the batcher.
         *
         * @return a new batcher; close it when done
         */
        public Batcher build() {
            return new Batcher(this);
        }
    }
}
