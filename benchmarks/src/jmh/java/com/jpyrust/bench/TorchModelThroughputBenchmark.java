package com.jpyrust.bench;

import com.jpyrust.JPyRustBridge;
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
import org.openjdk.jmh.annotations.Threads;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Threads(4)
public class TorchModelThroughputBenchmark {

    @Param({"3.11:workers", "3.11:threads", "3.14t:threads"})
    String setup;

    JPyRustBridge bridge;

    @Setup
    public void setup() throws Exception {
        String[] parts = setup.split(":");
        boolean workers = parts[1].equals("workers");
        bridge = BenchEnv.torchBridge(parts[0], workers ? 4 : 1, workers ? 1 : 4);
        for (int i = 0; i < 8; i++) {
            bridge.call("MLP", ParallelThroughputBenchmark.EMPTY, "");
        }
        System.out.printf("%n%s: Python processes use %d MB RSS%n", setup, BenchEnv.pythonRssMb());
    }

    @TearDown
    public void tearDown() {
        bridge.close();
    }

    @Benchmark
    public byte[] mlp() {
        return bridge.call("MLP", ParallelThroughputBenchmark.EMPTY, "");
    }
}
