package com.jpyrust.bench;

import com.jpyrust.JPyRustBridge;
import io.grpc.CallOptions;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.MethodDescriptor;
import io.grpc.stub.ClientCalls;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class CallLatencyBenchmark {

    /** Raw bytes in and out: gRPC without protobuf messages, so no generated code on either side. */
    private static final MethodDescriptor.Marshaller<byte[]> BYTES = new MethodDescriptor.Marshaller<>() {
        @Override
        public InputStream stream(byte[] value) {
            return new ByteArrayInputStream(value);
        }

        @Override
        public byte[] parse(InputStream stream) {
            try {
                return stream.readAllBytes();
            } catch (java.io.IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    };

    private static final MethodDescriptor<byte[], byte[]> ECHO = MethodDescriptor.<byte[], byte[]>newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName("bench.Echo/Echo")
            .setRequestMarshaller(BYTES)
            .setResponseMarshaller(BYTES)
            .build();

    @Param({"16", "65536", "1048576"})
    int size;

    JPyRustBridge bridge;
    Process server;
    HttpClient http;
    URI echo;
    Process socketServer;
    Socket socket;
    DataOutputStream socketOut;
    DataInputStream socketIn;
    Process grpcServer;
    ManagedChannel grpc;
    byte[] payload;

    @Setup
    public void setup() throws Exception {
        bridge = BenchEnv.bridge(1);
        server = BenchEnv.httpServer();
        echo = BenchEnv.baseUri(server).resolve("/echo");
        http = HttpClient.newHttpClient();

        socketServer = BenchEnv.pythonServer("socket_server.py");
        socket = new Socket("127.0.0.1", BenchEnv.port(socketServer));
        socket.setTcpNoDelay(true);
        socketOut = new DataOutputStream(new java.io.BufferedOutputStream(socket.getOutputStream()));
        socketIn = new DataInputStream(new java.io.BufferedInputStream(socket.getInputStream()));

        grpcServer = BenchEnv.pythonServer("grpc_server.py");
        grpc = ManagedChannelBuilder.forAddress("127.0.0.1", BenchEnv.port(grpcServer)).usePlaintext()
                .maxInboundMessageSize(64 * 1024 * 1024).build();

        payload = new byte[size];
    }

    @TearDown
    public void tearDown() throws Exception {
        bridge.close();
        server.destroy();
        socket.close();
        socketServer.destroy();
        grpc.shutdownNow();
        grpcServer.destroy();
    }

    @Benchmark
    public byte[] jpyrust() {
        return bridge.call("ECHO", payload, "");
    }

    @Benchmark
    public byte[] pythonHttpServer() throws Exception {
        return BenchEnv.post(http, echo, payload);
    }

    @Benchmark
    public byte[] pythonSocketServer() throws Exception {
        socketOut.writeInt(payload.length);
        socketOut.write(payload);
        socketOut.flush();
        byte[] result = new byte[socketIn.readInt()];
        socketIn.readFully(result);
        return result;
    }

    @Benchmark
    public byte[] pythonGrpcServer() {
        return ClientCalls.blockingUnaryCall(grpc, ECHO, CallOptions.DEFAULT, payload);
    }
}
