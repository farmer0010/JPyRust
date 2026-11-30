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

        public Builder maxBatch(int size) {
            if (size < 1) {
                throw new IllegalArgumentException("maxBatch must be at least 1");
            }
            this.maxBatch = size;
            return this;
        }

        public Builder maxWait(Duration wait) {
            if (wait.isNegative()) {
                throw new IllegalArgumentException("maxWait must not be negative");
            }
            this.maxWait = wait;
            return this;
        }

        public Builder args(String args) {
            JPyRustBridge.requireSingleLine(args);
            this.args = args;
            return this;
        }

        public Batcher build() {
            return new Batcher(this);
        }
    }
}
