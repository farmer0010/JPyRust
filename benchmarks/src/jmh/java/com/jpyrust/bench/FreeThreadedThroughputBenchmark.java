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
public class FreeThreadedThroughputBenchmark {

    @Param({"1", "4"})
    int threads;

    JPyRustBridge bridge;

    @Setup
    public void setup() throws Exception {
        bridge = BenchEnv.freeThreadedBridge(threads);
    }

    @TearDown
    public void tearDown() {
        bridge.close();
    }

    @Benchmark
    public byte[] jpyrust314t() {
        return bridge.call("SPIN", ParallelThroughputBenchmark.EMPTY, ParallelThroughputBenchmark.LOOPS);
    }
}
