package com.jpyrust;

/**
 * A task ran out of GPU memory (CUDA or MPS). It is a {@link TaskFailedException}: the worker keeps running,
 * so the caller can retry with a smaller batch.
 */
public class GpuOutOfMemoryException extends TaskFailedException {

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public GpuOutOfMemoryException(String message) {
        super(message);
    }

    /**
     * Creates the exception with the failure that caused it.
     *
     * @param message what went wrong
     * @param cause the underlying failure
     */
    public GpuOutOfMemoryException(String message, Throwable cause) {
        super(message, cause);
    }
}
