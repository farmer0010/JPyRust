package com.jpyrust;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class RemoteProtocol {

    static final int MAGIC = 0x4A505241;
    static final int VERSION = 1;
    static final int MAX_TOKEN_BYTES = 1024;
    static final int MAX_TEXT_BYTES = 1 << 20;

    static final byte CALL = 1;
    static final byte STREAM = 2;
    static final byte PUT = 3;
    static final byte REF_CALL = 4;
    static final byte READ = 5;
    static final byte FREE = 6;
    static final byte CALL_MANY = 7;
    static final int MAX_BATCH = 100_000;

    static final byte OK = 0;
    static final byte TASK_FAILED = 1;
    static final byte GPU_OUT_OF_MEMORY = 2;
    static final byte WORKER_CRASHED = 3;
    static final byte WORKER_TIMEOUT = 4;
    static final byte INVALID_ARGUMENT = 5;
    static final byte FAILED = 6;
    static final byte CHUNK = 16;
    static final byte END = 17;

    private RemoteProtocol() {
    }

    static void writeText(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    static String readText(DataInputStream in, int limit) throws IOException {
        return new String(readBytes(in, limit), StandardCharsets.UTF_8);
    }

    static void writeError(DataOutputStream out, RuntimeException e) throws IOException {
        out.writeByte(kindOf(e));
        writeText(out, String.valueOf(e.getMessage()));
        out.flush();
    }

    static void writeBytes(DataOutputStream out, byte kind, byte[] bytes) throws IOException {
        out.writeByte(kind);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    static byte[] readBytes(DataInputStream in, int limit) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > limit) {
            throw new IOException("Frame of " + length + " bytes is over the limit of " + limit);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return bytes;
    }

    static byte kindOf(RuntimeException e) {
        if (e instanceof GpuOutOfMemoryException) {
            return GPU_OUT_OF_MEMORY;
        }
        if (e instanceof TaskFailedException) {
            return TASK_FAILED;
        }
        if (e instanceof WorkerCrashedException) {
            return WORKER_CRASHED;
        }
        if (e instanceof WorkerTimeoutException) {
            return WORKER_TIMEOUT;
        }
        if (e instanceof IllegalArgumentException) {
            return INVALID_ARGUMENT;
        }
        return FAILED;
    }

    static RuntimeException exceptionOf(byte kind, String message) {
        return switch (kind) {
            case TASK_FAILED -> new TaskFailedException(message);
            case GPU_OUT_OF_MEMORY -> new GpuOutOfMemoryException(message);
            case WORKER_CRASHED -> new WorkerCrashedException(message);
            case WORKER_TIMEOUT -> new WorkerTimeoutException(message);
            case INVALID_ARGUMENT -> new IllegalArgumentException(message);
            default -> new JPyRustException(message);
        };
    }
}
