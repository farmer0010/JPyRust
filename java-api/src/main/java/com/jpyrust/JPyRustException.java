package com.jpyrust;

/**
 * Base class of every exception JPyRust throws: setup and provisioning failures, task failures,
 * worker crashes, timeouts and busy pools. It is unchecked, so calls need no {@code throws} clause.
 */
public class JPyRustException extends RuntimeException {

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public JPyRustException(String message) {
        super(message);
    }

    /**
     * Creates the exception with the failure that caused it.
     *
     * @param message what went wrong
     * @param cause the underlying failure
     */
    public JPyRustException(String message, Throwable cause) {
        super(message, cause);
    }
}
