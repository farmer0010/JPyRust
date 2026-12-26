package com.jpyrust;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedDeque;

final class RemoteWorkers implements AutoCloseable {

    private static final int CONNECT_TIMEOUT_MS = 10_000;

    private final InetSocketAddress address;
    private final byte[] token;
    private final ConcurrentLinkedDeque<Connection> idle = new ConcurrentLinkedDeque<>();
    private volatile boolean closed;

    private RemoteWorkers(InetSocketAddress address, byte[] token) {
        this.address = address;
        this.token = token;
    }

    static RemoteWorkers connect(String hostAndPort, String token) {
        int colon = hostAndPort.lastIndexOf(':');
        InetSocketAddress address = new InetSocketAddress(hostAndPort.substring(0, colon),
                Integer.parseInt(hostAndPort.substring(colon + 1)));
        RemoteWorkers workers = new RemoteWorkers(address, token.getBytes(StandardCharsets.UTF_8));
        workers.idle.add(workers.open());
        return workers;
    }

    byte[] call(String task, String metadata, byte[] input) {
        Connection connection = idle.pollFirst();
        if (connection == null) {
            connection = open();
        }
        byte kind;
        byte[] payload;
        try {
            RemoteProtocol.writeText(connection.out, task);
            RemoteProtocol.writeText(connection.out, metadata);
            connection.out.writeInt(input.length);
            connection.out.write(input);
            connection.out.flush();
            kind = connection.in.readByte();
            payload = RemoteProtocol.readBytes(connection.in, Integer.MAX_VALUE - 8);
        } catch (IOException e) {
            connection.close();
            throw new WorkerCrashedException("Lost the connection to the agent at " + address + " during " + task, e);
        }
        if (closed) {
            connection.close();
        } else {
            idle.addFirst(connection);
        }
        if (kind != RemoteProtocol.OK) {
            throw RemoteProtocol.exceptionOf(kind, new String(payload, StandardCharsets.UTF_8));
        }
        return payload;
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
            socket.connect(address, CONNECT_TIMEOUT_MS);
            Connection connection = new Connection(socket);
            connection.out.writeInt(RemoteProtocol.MAGIC);
            connection.out.writeInt(RemoteProtocol.VERSION);
            connection.out.writeInt(token.length);
            connection.out.write(token);
            connection.out.flush();
            socket.setSoTimeout(CONNECT_TIMEOUT_MS);
            byte reply = connection.in.readByte();
            if (reply != RemoteProtocol.OK) {
                String message = RemoteProtocol.readText(connection.in, RemoteProtocol.MAX_TEXT_BYTES);
                connection.close();
                throw new JPyRustException(message);
            }
            socket.setSoTimeout(0);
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
