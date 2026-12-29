package com.jpyrust.spring;

/**
 * Told about every call a {@link JPyRustTemplate} makes. Declare a bean of this type to record calls your own way;
 * without one the starter uses Micrometer when a {@code MeterRegistry} is present, and {@link #NONE} otherwise.
 */
@FunctionalInterface
public interface CallObserver {

    /**
     * Records nothing.
     */
    CallObserver NONE = (task, nanos, error) -> {
    };

    /**
     * Called when a call returns or fails; for streams, when the stream is closed.
     *
     * @param task the task name as the caller wrote it
     * @param nanos how long the call took
     * @param error the failure, or {@code null} if it succeeded
     */
    void completed(String task, long nanos, Throwable error);
}
