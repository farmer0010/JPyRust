package com.jpyrust;

/**
 * A call took longer than the task timeout set with {@link JPyRustBridge#timeouts(java.time.Duration, java.time.Duration)},
 * or a remote agent stopped answering. The worker is killed and restarted before the next call.
 */
public class WorkerTimeoutException extends JPyRustException {

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public WorkerTimeoutException(String message) {
        super(message);
    }

    /**
     * Creates the exception with the failure that caused it.
     *
     * @param message what went wrong
     * @param cause the underlying failure
     */
    public WorkerTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
