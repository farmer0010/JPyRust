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
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Serves a local bridge's workers to {@link JPyRustBridge#remote(String, String)} clients over TCP (experimental).
 * {@code java -jar jpyrust.jar agent} starts one from the command line. The agent has no TLS: bind it to loopback and
 * reach it through an SSH tunnel.
 */
public final class RemoteAgent implements AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(RemoteAgent.class.getName());
    private static final int HELLO_TIMEOUT_MS = 10_000;

    private final JPyRustBridge bridge;
    private final byte[] token;
    private final ServerSocket server;
    private final Set<Socket> connections = ConcurrentHashMap.newKeySet();
    private final Map<Long, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicLong nextRef = new AtomicLong(1);

    private record Hello(long session, boolean compressed) {
    }

    private static final class Session {
        final Map<Long, ArrayRef> refs = new ConcurrentHashMap<>();
        int connections;
    }

    private RemoteAgent(JPyRustBridge bridge, byte[] token, ServerSocket server) {
        this.bridge = bridge;
        this.token = token;
        this.server = server;
    }

    /**
     * Starts accepting connections on a background thread.
     *
     * @param bridge an initialized bridge whose workers run the calls
     * @param address where to listen; port 0 picks a free port
     * @param token the secret clients must send, at least 16 characters
     * @return the running agent
     * @throws IOException if the address cannot be bound
     * @throws IllegalArgumentException if the token is shorter than 16 characters
     */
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

    /**
     * The address the agent listens on, with the actual port when it was started with port 0.
     *
     * @return the bound address
     */
    public InetSocketAddress address() {
        return (InetSocketAddress) server.getLocalSocketAddress();
    }

    int heldReferences() {
        return sessions.values().stream().mapToInt(session -> session.refs.size()).sum();
    }

    /**
     * Stops accepting connections and closes the open ones. The bridge stays open.
     *
     * @throws IOException if a socket fails to close
     */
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
        Long sessionId = null;
        try (socket) {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(HELLO_TIMEOUT_MS);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));
            Hello hello = accepted(in, out);
            if (hello == null) {
                return;
            }
            sessionId = hello.session();
            boolean compressed = hello.compressed();
            Session session = sessions.compute(sessionId, (id, existing) -> {
                Session joined = existing != null ? existing : new Session();
                joined.connections++;
                return joined;
            });
            socket.setSoTimeout(0);
            while (true) {
                int op = in.read();
                if (op < 0) {
                    return;
                }
                if (op == RemoteProtocol.CALL_MANY) {
                    callMany(in, out, compressed);
                    continue;
                }
                if (op != RemoteProtocol.CALL && op != RemoteProtocol.STREAM) {
                    references(op, in, out, session, compressed);
                    continue;
                }
                String task = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
                String metadata = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
                byte[] input = RemoteProtocol.readData(in, Integer.MAX_VALUE - 8, compressed);
                if (op == RemoteProtocol.STREAM) {
                    stream(task, metadata, input, out, compressed);
                    continue;
                }
                byte[] output;
                try {
                    output = bridge.invokeTask(task, java.util.UUID.randomUUID().toString(), metadata, input);
                } catch (RuntimeException e) {
                    RemoteProtocol.writeError(out, e);
                    continue;
                }
                RemoteProtocol.writeBytes(out, RemoteProtocol.OK, output, compressed);
            }
        } catch (SocketException e) {
            if (!server.isClosed()) {
                LOGGER.log(System.Logger.Level.DEBUG, "Agent connection closed: " + e.getMessage());
            }
        } catch (IOException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Agent connection failed: " + e.getMessage());
        } finally {
            connections.remove(socket);
            if (sessionId != null) {
                sessions.computeIfPresent(sessionId, (id, session) -> {
                    if (--session.connections > 0) {
                        return session;
                    }
                    session.refs.values().forEach(ArrayRef::close);
                    return null;
                });
            }
        }
    }

    private void references(int op, DataInputStream in, DataOutputStream out, Session session, boolean compressed)
            throws IOException {
        switch (op) {
            case RemoteProtocol.PUT -> {
                byte[] npy = RemoteProtocol.readData(in, Integer.MAX_VALUE - 8, compressed);
                try {
                    writeRef(out, session, bridge.put(NDArray.fromNpy(npy)));
                } catch (RuntimeException e) {
                    RemoteProtocol.writeError(out, e);
                }
            }
            case RemoteProtocol.REF_CALL -> {
                String task = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
                String metadata = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
                long input = in.readLong();
                try {
                    writeRef(out, session, bridge.callRef(task, ref(session, input), metadata));
                } catch (RuntimeException e) {
                    RemoteProtocol.writeError(out, e);
                }
            }
            case RemoteProtocol.READ -> {
                long id = in.readLong();
                long offset = in.readLong();
                int length = in.readInt();
                byte[] bytes;
                try {
                    bytes = ref(session, id).read(offset, length);
                } catch (RuntimeException e) {
                    RemoteProtocol.writeError(out, e);
                    return;
                }
                RemoteProtocol.writeBytes(out, RemoteProtocol.OK, bytes, compressed);
            }
            case RemoteProtocol.FREE -> {
                ArrayRef freed = session.refs.remove(in.readLong());
                if (freed != null) {
                    freed.close();
                }
                out.writeByte(RemoteProtocol.OK);
                out.flush();
            }
            default -> throw new IOException("Unknown request " + op);
        }
    }

    private static ArrayRef ref(Session session, long id) {
        ArrayRef ref = session.refs.get(id);
        if (ref == null) {
            throw new IllegalArgumentException("Unknown array reference " + id + "; it was closed or its connection was lost");
        }
        return ref;
    }

    private void writeRef(DataOutputStream out, Session session, ArrayRef ref) throws IOException {
        byte[] header;
        long length;
        try {
            header = ref.headerBytes();
            length = ref.length();
        } catch (RuntimeException e) {
            ref.close();
            throw e;
        }
        long id = nextRef.getAndIncrement();
        session.refs.put(id, ref);
        out.writeByte(RemoteProtocol.OK);
        out.writeLong(id);
        out.writeLong(length);
        out.writeInt(header.length);
        out.write(header);
        out.flush();
    }

    private void callMany(DataInputStream in, DataOutputStream out, boolean compressed) throws IOException {
        String task = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
        String metadata = RemoteProtocol.readText(in, RemoteProtocol.MAX_TEXT_BYTES);
        int count = in.readInt();
        if (count < 0 || count > RemoteProtocol.MAX_BATCH) {
            throw new IOException("Batch of " + count + " calls is over the limit of " + RemoteProtocol.MAX_BATCH);
        }
        List<byte[]> inputs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            inputs.add(RemoteProtocol.readData(in, Integer.MAX_VALUE - 8, compressed));
        }
        List<CompletableFuture<byte[]>> calls = new ArrayList<>(count);
        try {
            for (byte[] input : inputs) {
                calls.add(bridge.callAsync(task, input, metadata));
            }
        } catch (RuntimeException e) {
            RemoteProtocol.writeError(out, e);
            return;
        }
        out.writeByte(RemoteProtocol.OK);
        out.writeInt(count);
        for (CompletableFuture<byte[]> call : calls) {
            byte[] result;
            try {
                result = call.join();
            } catch (CompletionException e) {
                RuntimeException failure = e.getCause() instanceof RuntimeException cause ? cause : e;
                out.writeByte(RemoteProtocol.kindOf(failure));
                RemoteProtocol.writeText(out, String.valueOf(failure.getMessage()));
                continue;
            }
            out.writeByte(RemoteProtocol.OK);
            RemoteProtocol.writeData(out, result, compressed);
        }
        out.flush();
    }

    private void stream(String task, String metadata, byte[] input, DataOutputStream out, boolean compressed)
            throws IOException {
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
                RemoteProtocol.writeBytes(out, RemoteProtocol.CHUNK, chunk, compressed);
            }
        }
        out.writeByte(RemoteProtocol.END);
        out.flush();
    }

    private Hello accepted(DataInputStream in, DataOutputStream out) throws IOException {
        int magic = in.readInt();
        int version = in.readInt();
        byte[] offered = RemoteProtocol.readBytes(in, RemoteProtocol.MAX_TOKEN_BYTES);
        long session = in.readLong();
        boolean known = version == RemoteProtocol.VERSION || version == RemoteProtocol.VERSION_WITH_FLAGS;
        int flags = magic == RemoteProtocol.MAGIC && version == RemoteProtocol.VERSION_WITH_FLAGS ? in.readUnsignedByte() : 0;
        String refusal = magic != RemoteProtocol.MAGIC ? "not a JPyRust client"
                : !known ? "protocol version " + version + " is not supported, the agent speaks "
                        + RemoteProtocol.VERSION + " and " + RemoteProtocol.VERSION_WITH_FLAGS
                : (flags & ~RemoteProtocol.FLAG_COMPRESSION) != 0 ? "unknown connection flags " + flags
                : !MessageDigest.isEqual(offered, token) ? "wrong token"
                : null;
        if (refusal != null) {
            out.writeByte(RemoteProtocol.FAILED);
            RemoteProtocol.writeText(out, "Agent refused the connection: " + refusal);
            out.flush();
            LOGGER.log(System.Logger.Level.WARNING, "Agent refused a connection: " + refusal);
            return null;
        }
        out.writeByte(RemoteProtocol.OK);
        out.flush();
        return new Hello(session, (flags & RemoteProtocol.FLAG_COMPRESSION) != 0);
    }
}
