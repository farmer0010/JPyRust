package com.jpyrust;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

final class RemoteProtocol {

    static final int MAGIC = 0x4A505241;
    static final int VERSION = 1;
    static final int VERSION_WITH_FLAGS = 2;
    static final byte FLAG_COMPRESSION = 1;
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

    static final byte RAW = 0;
    static final byte DEFLATED = 1;
    private static final int MIN_COMPRESSED_BYTES = 1024;
    private static final int SAMPLE_BYTES = 1 << 16;

    private RemoteProtocol() {
    }

    static void writeData(DataOutputStream out, byte[] bytes, boolean compressed) throws IOException {
        if (!compressed) {
            out.writeInt(bytes.length);
            out.write(bytes);
            return;
        }
        byte[] deflated = null;
        int sample = Math.min(bytes.length, SAMPLE_BYTES);
        if (bytes.length >= MIN_COMPRESSED_BYTES && deflate(bytes, sample, sample / 10 * 9) != null) {
            deflated = deflate(bytes, bytes.length, bytes.length / 10 * 9);
        }
        if (deflated == null) {
            out.writeByte(RAW);
            out.writeInt(bytes.length);
            out.write(bytes);
            return;
        }
        out.writeByte(DEFLATED);
        out.writeInt(bytes.length);
        out.writeInt(deflated.length);
        out.write(deflated);
    }

    static byte[] readData(DataInputStream in, int limit, boolean compressed) throws IOException {
        if (!compressed) {
            return readBytes(in, limit);
        }
        byte mode = in.readByte();
        if (mode == RAW) {
            return readBytes(in, limit);
        }
        if (mode != DEFLATED) {
            throw new IOException("Unknown data encoding " + mode);
        }
        int length = in.readInt();
        if (length < 0 || length > limit) {
            throw new IOException("Frame of " + length + " bytes is over the limit of " + limit);
        }
        byte[] deflated = readBytes(in, limit);
        byte[] bytes = new byte[length];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(deflated);
            int filled = 0;
            while (filled < length && !inflater.finished()) {
                int n = inflater.inflate(bytes, filled, length - filled);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                filled += n;
            }
            if (filled != length || !inflater.finished() || inflater.getRemaining() != 0) {
                throw new IOException("Compressed frame does not hold the " + length + " bytes it announced");
            }
        } catch (DataFormatException e) {
            throw new IOException("Compressed frame is corrupt", e);
        } finally {
            inflater.end();
        }
        return bytes;
    }

    private static byte[] deflate(byte[] bytes, int length, int limit) {
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(bytes, 0, length);
            deflater.finish();
            byte[] out = new byte[limit];
            int filled = 0;
            while (!deflater.finished()) {
                if (filled == limit) {
                    return null;
                }
                filled += deflater.deflate(out, filled, limit - filled);
            }
            return Arrays.copyOf(out, filled);
        } finally {
            deflater.end();
        }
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

    static void writeBytes(DataOutputStream out, byte kind, byte[] bytes, boolean compressed) throws IOException {
        out.writeByte(kind);
        writeData(out, bytes, compressed);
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
