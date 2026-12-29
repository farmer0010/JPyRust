package com.jpyrust;

/**
 * No Python worker became free within {@link JPyRustBridge#queueTimeout(java.time.Duration)}. The call never reached
 * Python; a server can answer it with HTTP 503 so the client retries elsewhere.
 */
public class WorkerBusyException extends JPyRustException {

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public WorkerBusyException(String message) {
        super(message);
    }
}
