package com.jpyrust;

import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.LongFunction;

/**
 * An array that stays in shared memory between calls. It never changes after it is created, any worker can read it,
 * and it outlives the worker that produced it. Close it to free the memory. Experimental.
 */
public final class ArrayRef implements AutoCloseable {

    private final Buffer buffer;
    private final Cleaner.Cleanable cleanable;
    private final NDArray.Header header;

    private ArrayRef(Buffer buffer, NDArray.Header header) {
        this.buffer = buffer;
        this.header = header;
        this.cleanable = JPyRustBridge.CLEANER.register(this, buffer::close);
    }

    static ArrayRef adopt(long pointer, String source) {
        Buffer buffer = new Buffer(pointer);
        try {
            return new ArrayRef(buffer, readHeader(pointer, source));
        } catch (RuntimeException | Error e) {
            buffer.release();
            throw e;
        }
    }

    private static NDArray.Header readHeader(long pointer, String source) {
        long length = JPyRustBridge.refLength(pointer);
        byte[] start = JPyRustBridge.refRead(pointer, 0, (int) Math.min(length, 12));
        if (!NDArray.isNpy(start) || start.length < 12) {
            throw new JPyRustException("'" + source + "' did not return a numpy array; callRef keeps only arrays");
        }
        ByteBuffer prefix = ByteBuffer.wrap(start).order(ByteOrder.LITTLE_ENDIAN);
        int size = start[6] == 1 ? 10 + Short.toUnsignedInt(prefix.getShort(8)) : 12 + prefix.getInt(8);
        return NDArray.parseHeader(JPyRustBridge.refRead(pointer, 0, size));
    }

    public NDArray.DType dtype() {
        return header.dtype();
    }

    public int[] shape() {
        return header.shape().clone();
    }

    public int size() {
        int size = 1;
        for (int dimension : header.shape()) {
            size = Math.multiplyExact(size, dimension);
        }
        return size;
    }

    /** Copies the whole array to Java. */
    public NDArray fetch() {
        return use(pointer -> NDArray.fromNpy(
                JPyRustBridge.refRead(pointer, 0, Math.toIntExact(JPyRustBridge.refLength(pointer)))));
    }

    /** Copies {@code count} elements, starting at {@code start} in row-major order, as a one-dimensional array. */
    public NDArray fetch(int start, int count) {
        if (start < 0 || count < 0 || count > size() - start) {
            throw new IndexOutOfBoundsException("range " + start + "+" + count + " of " + size() + " elements");
        }
        int itemSize = dtype().itemSize();
        byte[] bytes = use(pointer -> JPyRustBridge.refRead(
                pointer, header.dataOffset() + (long) start * itemSize, Math.multiplyExact(count, itemSize)));
        return NDArray.wrap(dtype(), ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), count);
    }

    /** Frees the memory once calls that are using it have returned. */
    @Override
    public void close() {
        cleanable.clean();
    }

    <T> T use(LongFunction<T> action) {
        long pointer = buffer.acquire();
        try {
            return action.apply(pointer);
        } finally {
            buffer.release();
            java.lang.ref.Reference.reachabilityFence(this);
        }
    }

    // Starts with one owner, the ArrayRef; each running call adds one. The last release frees the memory.
    private static final class Buffer {
        private long pointer;
        private int owners = 1;
        private boolean closed;

        Buffer(long pointer) {
            this.pointer = pointer;
        }

        synchronized long acquire() {
            if (closed) {
                throw new IllegalStateException("The array reference is closed");
            }
            owners++;
            return pointer;
        }

        synchronized void close() {
            closed = true;
            release();
        }

        synchronized void release() {
            if (--owners == 0) {
                JPyRustBridge.refFree(pointer);
                pointer = 0;
            }
        }
    }
}
