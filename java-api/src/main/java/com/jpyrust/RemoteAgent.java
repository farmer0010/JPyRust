package com.jpyrust;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

public final class RemoteAgent implements AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(RemoteAgent.class.getName());
    private static final int HELLO_TIMEOUT_MS = 10_000;

    private final JPyRustBridge bridge;
    private final byte[] token;
    private final ServerSocket server;
    private final Set<Socket> connections = ConcurrentHashMap.newKeySet();

    private RemoteAgent(JPyRustBridge bridge, byte[] token, ServerSocket server) {
        this.bridge = bridge;
        this.token = token;
        this.server = server;
    }

    public static RemoteAgent start(JPyRustBridge bridge, InetSocketAddress address, String token) throws IOException {
        if (token == null || token.length() < 16) {
            throw new IllegalArgumentException("The agent token must be at least 16 characters");
        }
        ServerSocket server = new ServerSocket();
        server.bind(address);
        RemoteAgent agent = new RemoteAgent(bridge, token.getBytes(StandardCharsets.UTF_8), server);
        Thread acceptor = new Thread(agent::acceptLoop, "jpyrust-agent-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        return agent;
    }

    public InetSocketAddress address() {
        return (InetSocketAddress) server.getLocalSocketAddress();
    }

    @Override
    public void close() throws IOException {
        server.close();
        for (Socket socket : connections) {
            socket.close();
        }
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                connections.add(socket);
                Thread handler = new Thread(() -> serve(socket), "jpyrust-agent-" + socket.getPort());
                handler.setDaemon(true);
                handler.start();
            } catch (IOException e) {
                if (!server.isClosed()) {
                    LOGGER.log(System.Logger.Level.WARNING, "Agent accept failed: " + e.getMessage());
                }
            }
        }
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(HELLO_TIMEOUT_MS);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));
            if (!accepted(in, out)) {
                return;
            }
            socket.setSoTimeout(0);
            while (true) {
                int op = in.read();
                if (op < 0) {
                    return;
                }
                if (op != RemoteProtocol.CALL && op != RemoteProtocol.STREAM) {
                    throw new IOException("Unknown request " + op);
                }
                String task = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
                String metadata = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
                byte[] input = RemoteProtocol.readBytes(in, Integer.MAX_VALUE - 8);
                if (op == RemoteProtocol.STREAM) {
                    stream(task, metadata, input, out);
                    continue;
                }
                byte[] output;
                try {
                    output = bridge.invokeTask(task, java.util.UUID.randomUUID().toString(), metadata, input);
                } catch (RuntimeException e) {
                    RemoteProtocol.writeError(out, e);
                    continue;
                }
                RemoteProtocol.writeBytes(out, RemoteProtocol.OK, output);
            }
        } catch (SocketException e) {
            if (!server.isClosed()) {
                LOGGER.log(System.Logger.Level.DEBUG, "Agent connection closed: " + e.getMessage());
            }
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Agent connection failed: " + e.getMessage());
        } finally {
            connections.remove(socket);
        }
    }

    private void stream(String task, String metadata, byte[] input, DataOutputStream out) throws IOException {
        Stream<byte[]> chunks;
        try {
            chunks = bridge.callStream(task, input, metadata);
        } catch (RuntimeException e) {
            RemoteProtocol.writeError(out, e);
            return;
        }
        try (chunks) {
            Iterator<byte[]> iterator = chunks.iterator();
            while (true) {
                byte[] chunk;
                try {
                    if (!iterator.hasNext()) {
                        break;
                    }
                    chunk = iterator.next();
                } catch (RuntimeException e) {
                    RemoteProtocol.writeError(out, e);
                    return;
                }
                RemoteProtocol.writeBytes(out, RemoteProtocol.CHUNK, chunk);
            }
        }
        out.writeByte(RemoteProtocol.END);
        out.flush();
    }

    private boolean accepted(DataInputStream in, DataOutputStream out) throws IOException {
        int magic = in.readInt();
        int version = in.readInt();
        byte[] offered = RemoteProtocol.readBytes(in, RemoteProtocol.MAX_TOKEN_BYTES);
        String refusal = magic != RemoteProtocol.MAGIC ? "not a JPyRust client"
                : version != RemoteProtocol.VERSION ? "protocol version " + version + " is not supported, the agent speaks "
                        + RemoteProtocol.VERSION
                : !MessageDigest.isEqual(offered, token) ? "wrong token"
                : null;
        if (refusal != null) {
            out.writeByte(RemoteProtocol.FAILED);
            RemoteProtocol.writeText(out, "Agent refused the connection: " + refusal);
            out.flush();
            LOGGER.log(System.Logger.Level.WARNING, "Agent refused a connection: " + refusal);
            return false;
        }
        out.writeByte(RemoteProtocol.OK);
        out.flush();
        return true;
    }
}
