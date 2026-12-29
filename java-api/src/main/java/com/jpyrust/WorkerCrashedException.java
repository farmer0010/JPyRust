package com.jpyrust;

/**
 * The Python worker process exited during a call, for example from a segmentation fault or {@code os._exit}.
 * The worker is restarted before the next call.
 */
public class WorkerCrashedException extends JPyRustException {

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public WorkerCrashedException(String message) {
        super(message);
    }

    /**
     * Creates the exception with the failure that caused it.
     *
     * @param message what went wrong
     * @param cause the underlying failure
     */
    public WorkerCrashedException(String message, Throwable cause) {
        super(message, cause);
    }
}
