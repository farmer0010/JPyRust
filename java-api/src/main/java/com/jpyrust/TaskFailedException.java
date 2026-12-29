package com.jpyrust;

/**
 * A task raised a Python exception or returned an error. The worker keeps running and takes the next call.
 * The message ends with the Python exception type, its message and where it was raised.
 */
public class TaskFailedException extends JPyRustException {

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public TaskFailedException(String message) {
        super(message);
    }

    /**
     * Creates the exception with the failure that caused it.
     *
     * @param message what went wrong
     * @param cause the underlying failure
     */
    public TaskFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
