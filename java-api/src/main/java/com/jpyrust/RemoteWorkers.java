package com.jpyrust;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Consumer;

final class RemoteWorkers implements AutoCloseable {

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final Duration REPLY_MARGIN = Duration.ofSeconds(5);

    private final InetSocketAddress address;
    private final byte[] token;
    private final int replyTimeoutMs;
    private final boolean compressed;
    private final long session = new SecureRandom().nextLong();
    private final ConcurrentLinkedDeque<Connection> idle = new ConcurrentLinkedDeque<>();
    private volatile boolean closed;

    private RemoteWorkers(InetSocketAddress address, byte[] token, Duration taskTimeout, boolean compressed) {
        this.address = address;
        this.token = token;
        this.compressed = compressed;
        this.replyTimeoutMs = (int) Math.min(Integer.MAX_VALUE, taskTimeout.plus(REPLY_MARGIN).toMillis());
    }

    static RemoteWorkers connect(String hostAndPort, String token, Duration taskTimeout, boolean compressed) {
        int colon = hostAndPort.lastIndexOf(':');
        InetSocketAddress address = new InetSocketAddress(hostAndPort.substring(0, colon),
                Integer.parseInt(hostAndPort.substring(colon + 1)));
        RemoteWorkers workers = new RemoteWorkers(address, token.getBytes(StandardCharsets.UTF_8), taskTimeout,
                compressed);
        workers.idle.add(workers.open());
        return workers;
    }

    byte[] call(String task, String metadata, byte[] input) {
        Connection connection = borrow();
        byte kind;
        byte[] payload;
        try {
            send(connection, RemoteProtocol.CALL, task, metadata, input);
            kind = connection.in.readByte();
            payload = readPayload(connection.in, kind);
        } catch (IOException e) {
            connection.close();
            throw lost(task, e);
        }
        giveBack(connection);
        if (kind != RemoteProtocol.OK) {
            throw RemoteProtocol.exceptionOf(kind, new String(payload, StandardCharsets.UTF_8));
        }
        return payload;
    }

    Chunks stream(String task, String metadata, byte[] input, Consumer<RuntimeException> done) {
        Connection connection = borrow();
        try {
            send(connection, RemoteProtocol.STREAM, task, metadata, input);
        } catch (IOException e) {
            connection.close();
            throw lost(task, e);
        }
        return new Chunks(connection, task, done);
    }

    List<Object> callAll(String task, String metadata, List<byte[]> inputs) {
        List<Object> outcomes = new ArrayList<>(inputs.size());
        for (int start = 0; start < inputs.size(); start += RemoteProtocol.MAX_BATCH) {
            List<byte[]> part = inputs.subList(start, Math.min(inputs.size(), start + RemoteProtocol.MAX_BATCH));
            outcomes.addAll(exchange(task, out -> {
                out.writeByte(RemoteProtocol.CALL_MANY);
                RemoteProtocol.writeText(out, task);
                RemoteProtocol.writeText(out, metadata);
                out.writeInt(part.size());
                for (byte[] input : part) {
                    RemoteProtocol.writeData(out, input, compressed);
                }
            }, in -> {
                int count = in.readInt();
                List<Object> results = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    byte kind = in.readByte();
                    byte[] payload = readPayload(in, kind);
                    results.add(kind == RemoteProtocol.OK ? payload
                            : RemoteProtocol.exceptionOf(kind, new String(payload, StandardCharsets.UTF_8)));
                }
                return results;
            }));
        }
        return outcomes;
    }

    ArrayRef put(byte[] npy) {
        return exchange("put", out -> {
            out.writeByte(RemoteProtocol.PUT);
            RemoteProtocol.writeData(out, npy, compressed);
        }, this::readRef);
    }

    ArrayRef callRef(String task, String metadata, long input) {
        return exchange(task, out -> {
            out.writeByte(RemoteProtocol.REF_CALL);
            RemoteProtocol.writeText(out, task);
            RemoteProtocol.writeText(out, metadata);
            out.writeLong(input);
        }, this::readRef);
    }

    byte[] read(long id, long offset, int length) {
        return exchange("fetch", out -> {
            out.writeByte(RemoteProtocol.READ);
            out.writeLong(id);
            out.writeLong(offset);
            out.writeInt(length);
        }, in -> RemoteProtocol.readData(in, Integer.MAX_VALUE - 8, compressed));
    }

    void free(long id) {
        if (closed) {
            return;
        }
        try {
            exchange("close", out -> {
                out.writeByte(RemoteProtocol.FREE);
                out.writeLong(id);
            }, in -> null);
        } catch (RuntimeException ignored) {
        }
    }

    private byte[] readPayload(DataInputStream in, byte kind) throws IOException {
        return kind == RemoteProtocol.OK || kind == RemoteProtocol.CHUNK
                ? RemoteProtocol.readData(in, Integer.MAX_VALUE - 8, compressed)
                : RemoteProtocol.readBytes(in, Integer.MAX_VALUE - 8);
    }

    private ArrayRef readRef(DataInputStream in) throws IOException {
        long id = in.readLong();
        long length = in.readLong();
        byte[] header = RemoteProtocol.readBytes(in, RemoteProtocol.MAX_TEXT_BYTES);
        return ArrayRef.remote(this, id, length, header);
    }

    private interface Request {
        void write(DataOutputStream out) throws IOException;
    }

    private interface Reply<T> {
        T read(DataInputStream in) throws IOException;
    }

    private <T> T exchange(String what, Request request, Reply<T> reply) {
        Connection connection = borrow();
        T result;
        try {
            request.write(connection.out);
            connection.out.flush();
            byte kind = connection.in.readByte();
            if (kind != RemoteProtocol.OK) {
                String message = RemoteProtocol.readText(connection.in, RemoteProtocol.MAX_TEXT_BYTES);
                giveBack(connection);
                throw RemoteProtocol.exceptionOf(kind, message);
            }
            result = reply.read(connection.in);
        } catch (IOException e) {
            connection.close();
            throw lost(what, e);
        }
        giveBack(connection);
        return result;
    }

    private RuntimeException lost(String what, IOException e) {
        if (e instanceof SocketTimeoutException) {
            return new WorkerTimeoutException("No reply from the agent at " + address + " within "
                    + replyTimeoutMs / 1000 + " s during " + what, e);
        }
        return new WorkerCrashedException("Lost the connection to the agent at " + address + " during " + what, e);
    }

    private Connection borrow() {
        Connection connection = idle.pollFirst();
        return connection != null ? connection : open();
    }

    private void giveBack(Connection connection) {
        if (closed) {
            connection.close();
        } else {
            idle.addFirst(connection);
        }
    }

    private void send(Connection connection, byte op, String task, String metadata, byte[] input)
            throws IOException {
        connection.out.writeByte(op);
        RemoteProtocol.writeText(connection.out, task);
        RemoteProtocol.writeText(connection.out, metadata);
        RemoteProtocol.writeData(connection.out, input, compressed);
        connection.out.flush();
    }

    final class Chunks implements Iterator<byte[]> {
        private final Connection connection;
        private final String task;
        private final Consumer<RuntimeException> done;
        private byte[] pending;
        private boolean finished;

        private Chunks(Connection connection, String task, Consumer<RuntimeException> done) {
            this.connection = connection;
            this.task = task;
            this.done = done;
        }

        @Override
        public synchronized boolean hasNext() {
            if (pending != null || finished) {
                return pending != null;
            }
            byte kind;
            byte[] payload;
            try {
                kind = connection.in.readByte();
                payload = kind == RemoteProtocol.END ? null : readPayload(connection.in, kind);
            } catch (IOException e) {
                connection.close();
                throw finish(lost(task, e));
            }
            if (kind == RemoteProtocol.CHUNK) {
                pending = payload;
                return true;
            }
            giveBack(connection);
            if (kind == RemoteProtocol.END) {
                finish(null);
                return false;
            }
            throw finish(RemoteProtocol.exceptionOf(kind, new String(payload, StandardCharsets.UTF_8)));
        }

        @Override
        public synchronized byte[] next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            byte[] chunk = pending;
            pending = null;
            return chunk;
        }

        synchronized void cancel() {
            if (!finished) {
                connection.close();
                finish(null);
            }
        }

        private RuntimeException finish(RuntimeException error) {
            finished = true;
            done.accept(error);
            return error;
        }
    }

    @Override
    public void close() {
        closed = true;
        Connection connection;
        while ((connection = idle.pollFirst()) != null) {
            connection.close();
        }
    }

    private Connection open() {
        if (closed) {
            throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
        }
        Socket socket = new Socket();
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.connect(address, CONNECT_TIMEOUT_MS);
            Connection connection = new Connection(socket);
            connection.out.writeInt(RemoteProtocol.MAGIC);
            connection.out.writeInt(compressed ? RemoteProtocol.VERSION_WITH_FLAGS : RemoteProtocol.VERSION);
            connection.out.writeInt(token.length);
            connection.out.write(token);
            connection.out.writeLong(session);
            if (compressed) {
                connection.out.writeByte(RemoteProtocol.FLAG_COMPRESSION);
            }
            connection.out.flush();
            socket.setSoTimeout(CONNECT_TIMEOUT_MS);
            byte reply = connection.in.readByte();
            if (reply != RemoteProtocol.OK) {
                String message = RemoteProtocol.readText(connection.in, RemoteProtocol.MAX_TEXT_BYTES);
                connection.close();
                throw new JPyRustException(message);
            }
            socket.setSoTimeout(replyTimeoutMs);
            return connection;
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw new JPyRustException("Could not reach the agent at " + address, e);
        }
    }

    private static final class Connection {
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;

        Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
            this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));
        }

        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
