package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class RemoteWorkersTest {

    private static final String TOKEN = "test-token-0123456789abcdef";
    private static final String TASKS = String.join("\n",
            "import time",
            "from jpyrust import task",
            "",
            "",
            "@task(\"ECHO\")",
            "def echo(data, args):",
            "    return data",
            "",
            "",
            "@task(\"DOUBLE\")",
            "def double(x, args):",
            "    return x * 2",
            "",
            "",
            "@task(\"FAIL\")",
            "def fail(data, args):",
            "    raise ValueError(\"bad input\")",
            "",
            "",
            "@task(\"PICKY\")",
            "def picky(data, args):",
            "    if data == b\"\\x00\":",
            "        raise ValueError(\"zero\")",
            "    return data",
            "",
            "",
            "@task(\"WORDS\")",
            "def words(data, args):",
            "    yield from data.decode().split()",
            "",
            "",
            "@task(\"BROKEN\")",
            "def broken(data, args):",
            "    yield \"ok\"",
            "    raise ValueError(\"broken stream\")",
            "",
            "",
            "@task(\"TICK\")",
            "def tick(data, args):",
            "    for i in range(200):",
            "        with open(args, \"a\") as f:",
            "            f.write(\"x\")",
            "        yield str(i)",
            "        time.sleep(0.05)",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge local;
    static RemoteAgent agent;
    static JPyRustBridge client;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("remote_tasks.py"), TASKS);
        local = new JPyRustBridge("remote_agent").moduleDir(modules).workers(2);
        local.initialize(dir.resolve("work").toString());
        agent = RemoteAgent.start(local, new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), TOKEN);
        client = new JPyRustBridge("remote_client").remote(address(), TOKEN);
        client.initialize();
    }

    @AfterAll
    static void stop() throws Exception {
        client.close();
        agent.close();
        local.close();
    }

    private static String address() {
        return "127.0.0.1:" + agent.address().getPort();
    }

    @Test
    public void callsRunOnTheAgentsWorkers() throws Exception {
        Random random = new Random(3);
        for (int size : new int[] {0, 16, 65_536, 1 << 20}) {
            byte[] input = new byte[size];
            random.nextBytes(input);
            assertArrayEquals(input, client.call("ECHO", input, ""));
        }
        assertEquals("héllo", client.call("ECHO", "héllo"));
        assertArrayEquals(new float[] {2, 4, 6}, client.call("DOUBLE", NDArray.of(new float[] {1, 2, 3}, 3), "").toFloatArray());
        List<CompletableFuture<Void>> callers = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int seed = t;
            callers.add(CompletableFuture.runAsync(() -> {
                Random own = new Random(seed);
                for (int i = 0; i < 100; i++) {
                    byte[] input = new byte[1 + own.nextInt(8192)];
                    own.nextBytes(input);
                    assertArrayEquals(input, client.call("ECHO", input, ""));
                }
            }));
        }
        CompletableFuture.allOf(callers.toArray(CompletableFuture[]::new)).get();
    }

    @Test
    public void taskErrorsArriveAsTheSameExceptions() {
        TaskFailedException failure = assertThrows(TaskFailedException.class, () -> client.call("FAIL", new byte[1], ""));
        assertTrue(failure.getMessage().startsWith("ERROR ValueError: bad input"), failure.getMessage());
        assertArrayEquals(new byte[] {7}, client.call("ECHO", new byte[] {7}, ""));
    }

    @Test
    public void wrongTokenIsRefused() {
        try (JPyRustBridge intruder = new JPyRustBridge("remote_intruder").remote(address(), "not-the-token-at-all")) {
            JPyRustException refused = assertThrows(JPyRustException.class, intruder::initialize);
            assertTrue(refused.getCause().getMessage().contains("wrong token"), refused.getCause().getMessage());
        }
    }

    @Test
    public void agentChecksTaskNamesItself() throws Exception {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), agent.address().getPort())) {
            socket.setSoTimeout(10_000);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            out.writeInt(RemoteProtocol.MAGIC);
            out.writeInt(RemoteProtocol.VERSION);
            RemoteProtocol.writeText(out, TOKEN);
            out.writeLong(42);
            out.flush();
            assertEquals(RemoteProtocol.OK, in.readByte());
            out.writeByte(RemoteProtocol.CALL);
            RemoteProtocol.writeText(out, "ECHO r1 SHMEM x");
            RemoteProtocol.writeText(out, "");
            out.writeInt(0);
            out.flush();
            assertEquals(RemoteProtocol.INVALID_ARGUMENT, in.readByte());
            String message = new String(RemoteProtocol.readBytes(in, 1 << 20), StandardCharsets.UTF_8);
            assertTrue(message.contains("task name"), message);
            out.writeByte(99);
            out.flush();
            assertEquals(-1, in.read());
        }
    }

    @Test
    public void oversizedHelloIsDroppedWithoutAllocating() throws Exception {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), agent.address().getPort())) {
            socket.setSoTimeout(10_000);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeInt(RemoteProtocol.MAGIC);
            out.writeInt(RemoteProtocol.VERSION);
            out.writeInt(Integer.MAX_VALUE);
            out.flush();
            assertEquals(-1, socket.getInputStream().read());
        }
        assertArrayEquals(new byte[] {1}, client.call("ECHO", new byte[] {1}, ""));
    }

    @Test
    public void streamsArriveInOrderAndTheConnectionIsReused() {
        List<String> words;
        try (Stream<byte[]> chunks = client.callStream("WORDS", "a bb ccc".getBytes(StandardCharsets.UTF_8), "")) {
            words = chunks.map(chunk -> new String(chunk, StandardCharsets.UTF_8)).toList();
        }
        assertEquals(List.of("a", "bb", "ccc"), words);
        assertArrayEquals(new byte[] {5}, client.call("ECHO", new byte[] {5}, ""));
    }

    @Test
    public void streamErrorsArriveAfterTheChunksBefore() {
        try (Stream<byte[]> chunks = client.callStream("BROKEN", new byte[0], "")) {
            Iterator<byte[]> iterator = chunks.iterator();
            assertEquals("ok", new String(iterator.next(), StandardCharsets.UTF_8));
            TaskFailedException failure = assertThrows(TaskFailedException.class, iterator::hasNext);
            assertTrue(failure.getMessage().startsWith("ERROR ValueError: broken stream"), failure.getMessage());
        }
        assertArrayEquals(new byte[] {6}, client.call("ECHO", new byte[] {6}, ""));
    }

    @Test
    public void closingAStreamEarlyStopsItOnTheAgent() throws Exception {
        Path ticks = dir.resolve("ticks.txt");
        try (Stream<byte[]> chunks = client.callStream("TICK", new byte[0], ticks.toString())) {
            Iterator<byte[]> iterator = chunks.iterator();
            iterator.next();
            iterator.next();
        }
        Thread.sleep(1000);
        long afterClose = Files.size(ticks);
        Thread.sleep(1000);
        assertEquals(afterClose, Files.size(ticks));
        assertTrue(afterClose < 10, afterClose + " chunks were made");
        assertArrayEquals(new byte[] {8}, client.call("ECHO", new byte[] {8}, ""));
    }

    @Test
    public void arrayRefsStayOnTheAgent() {
        try (ArrayRef input = client.put(NDArray.of(new float[] {1, 2, 3, 4, 5, 6}, 2, 3));
                ArrayRef doubled = client.callRef("DOUBLE", input, "");
                ArrayRef quadrupled = client.callRef("DOUBLE", doubled, "")) {
            assertArrayEquals(new int[] {2, 3}, quadrupled.shape());
            assertEquals(NDArray.DType.FLOAT32, quadrupled.dtype());
            assertArrayEquals(new float[] {4, 8, 12, 16, 20, 24}, quadrupled.fetch().toFloatArray());
            assertArrayEquals(new float[] {12, 16}, quadrupled.fetch(2, 2).toFloatArray());
            assertArrayEquals(new float[] {2, 4, 6, 8, 10, 12}, doubled.fetch().toFloatArray());
        }
    }

    @Test
    public void closedAndForeignRefsAreRejected() throws Exception {
        ArrayRef closed = client.put(NDArray.of(new float[] {1}, 1));
        closed.close();
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class, () -> client.callRef("DOUBLE", closed, ""));
        assertTrue(unknown.getMessage().contains("Unknown array reference"), unknown.getMessage());
        try (ArrayRef local = RemoteWorkersTest.local.put(NDArray.of(new float[] {1}, 1));
                ArrayRef remote = client.put(NDArray.of(new float[] {1}, 1))) {
            assertThrows(IllegalArgumentException.class, () -> client.callRef("DOUBLE", local, ""));
            assertThrows(IllegalArgumentException.class, () -> RemoteWorkersTest.local.callRef("DOUBLE", remote, ""));
        }
    }

    @Test
    public void refsOfAClosedClientAreFreed() throws Exception {
        int before = agent.heldReferences();
        JPyRustBridge other = new JPyRustBridge("remote_other").remote(address(), TOKEN);
        other.initialize();
        ArrayRef kept = other.put(NDArray.of(new float[] {1, 2}, 2));
        assertEquals(before + 1, agent.heldReferences());
        other.close();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (agent.heldReferences() != before && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(before, agent.heldReferences());
        assertThrows(RuntimeException.class, kept::fetch);
    }

    @Test
    public void silentAgentTimesOutInsteadOfHanging() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread fake = new Thread(() -> {
                try (Socket socket = silent.accept()) {
                    DataInputStream in = new DataInputStream(socket.getInputStream());
                    DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                    in.readInt();
                    in.readInt();
                    RemoteProtocol.readBytes(in, RemoteProtocol.MAX_TOKEN_BYTES);
                    in.readLong();
                    out.writeByte(RemoteProtocol.OK);
                    out.flush();
                    Thread.sleep(30_000);
                } catch (Exception ignored) {
                }
            });
            fake.setDaemon(true);
            fake.start();
            try (JPyRustBridge stuck = new JPyRustBridge("remote_stuck")
                    .timeouts(Duration.ofSeconds(5), Duration.ofSeconds(1))
                    .remote("127.0.0.1:" + silent.getLocalPort(), TOKEN)) {
                stuck.initialize();
                long started = System.nanoTime();
                WorkerTimeoutException timeout = assertThrows(WorkerTimeoutException.class,
                        () -> stuck.call("ECHO", new byte[1], ""));
                long seconds = (System.nanoTime() - started) / 1_000_000_000L;
                assertTrue(seconds >= 5 && seconds < 15, seconds + " s");
                assertTrue(timeout.getMessage().contains("No reply from the agent"), timeout.getMessage());
            }
        }
    }

    @Test
    public void callAllSendsManyCallsAtOnce() throws Exception {
        List<byte[]> inputs = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            inputs.add(("call " + i).getBytes(StandardCharsets.UTF_8));
        }
        List<byte[]> remoteResults = client.callAll("ECHO", inputs, "");
        List<byte[]> localResults = local.callAll("ECHO", inputs, "");
        assertEquals(50, remoteResults.size());
        for (int i = 0; i < 50; i++) {
            assertArrayEquals(inputs.get(i), remoteResults.get(i));
            assertArrayEquals(inputs.get(i), localResults.get(i));
        }
        assertEquals(List.of(), client.callAll("ECHO", List.of(), ""));
        List<byte[]> mixed = List.of(new byte[] {1}, new byte[] {0}, new byte[] {2});
        for (JPyRustBridge bridge : List.of(client, local)) {
            TaskFailedException failure = assertThrows(TaskFailedException.class, () -> bridge.callAll("PICKY", mixed, ""));
            assertTrue(failure.getMessage().startsWith("item 1: ERROR ValueError: zero"), failure.getMessage());
        }
        assertArrayEquals(new byte[] {9}, client.callAsync("ECHO", new byte[] {9}, "").get());
    }

    @Test
    public void compressedConnectionsCarryEveryKindOfRequest() throws Exception {
        try (JPyRustBridge packed = new JPyRustBridge("remote_packed").remote(address(), TOKEN).remoteCompression(true)) {
            packed.initialize();
            byte[] text = "the quick brown fox jumps over the lazy dog ".repeat(50_000).getBytes(StandardCharsets.UTF_8);
            byte[] noise = new byte[1 << 20];
            new Random(5).nextBytes(noise);
            for (byte[] input : List.of(text, noise, new byte[] {7}, new byte[0])) {
                assertArrayEquals(input, packed.call("ECHO", input, ""));
            }
            List<byte[]> results = packed.callAll("ECHO", List.of(text, noise, new byte[] {1}), "");
            assertArrayEquals(text, results.get(0));
            assertArrayEquals(noise, results.get(1));
            TaskFailedException failure = assertThrows(TaskFailedException.class,
                    () -> packed.callAll("PICKY", List.of(text, new byte[] {0}), ""));
            assertTrue(failure.getMessage().startsWith("item 1: ERROR ValueError: zero"), failure.getMessage());
            byte[] words = "a bb ccc ".repeat(1000).getBytes(StandardCharsets.UTF_8);
            try (Stream<byte[]> chunks = packed.callStream("WORDS", words, "")) {
                assertEquals(3000, chunks.count());
            }
            float[] values = new float[1 << 18];
            for (int i = 0; i < values.length; i++) {
                values[i] = i % 7;
            }
            try (ArrayRef input = packed.put(NDArray.of(values, values.length));
                    ArrayRef doubled = packed.callRef("DOUBLE", input, "")) {
                float[] back = doubled.fetch().toFloatArray();
                assertEquals(12f, back[6]);
                assertEquals(values.length, back.length);
            }
        }
    }

    @Test
    public void localOnlyFeaturesAndBadSettingsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new JPyRustBridge("bad").remote("no-port", TOKEN));
        assertThrows(IllegalArgumentException.class, () -> new JPyRustBridge("bad").remote("127.0.0.1:1", ""));
        assertThrows(IllegalArgumentException.class,
                () -> RemoteAgent.start(local, new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), "short"));
    }
}
