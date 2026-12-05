package com.jpyrust.bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import jep.JepConfig;
import jep.MainInterpreter;
import jep.NDArray;
import jep.PyConfig;
import jep.SharedInterpreter;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

/**
 * The same echo as {@link CallLatencyBenchmark}, with CPython embedded in the JVM by Jep: the in-process lower bound.
 * Jep has no wheels, so it is built by hand (with numpy, for its fast array path) and passed in; see
 * docs/BENCHMARKS.md ({@code -PjepSitePackages}). A plain {@code byte[]} reaches Python as a Java array that
 * {@code bytes()} copies one element at a time, so the input goes in as a {@link NDArray}: a numpy array in Python.
 * Jep interpreters belong to the thread that made them, hence one state per thread.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class JepLatencyBenchmark {

    private static boolean initialized;

    @Param({"16", "65536", "1048576"})
    int size;

    SharedInterpreter python;
    byte[] payload;

    @Setup
    public void setup() throws Exception {
        Path sitePackages = Path.of(System.getProperty("jpyrust.bench.jepSitePackages"));
        Path pythonHome = Path.of(System.getProperty("jpyrust.bench.pythonHome"));
        if (!initialized) {
            // libjep links @rpath/libpython; loading it first lets the dynamic linker reuse it.
            try (var libs = Files.list(pythonHome.resolve("lib"))) {
                libs.filter(f -> f.getFileName().toString().matches("libpython3\\.\\d+\\.(dylib|so)(\\.1\\.0)?"))
                        .findFirst().ifPresent(lib -> System.load(lib.toString()));
            }
            Path jep = sitePackages.resolve("jep");
            Path library = Files.exists(jep.resolve("libjep.jnilib")) ? jep.resolve("libjep.jnilib") : jep.resolve("libjep.so");
            MainInterpreter.setJepLibraryPath(library.toString());
            MainInterpreter.setInitParams(new PyConfig().setPythonHome(pythonHome.toString()));
            SharedInterpreter.setConfig(new JepConfig().addIncludePaths(sitePackages.toString()));
            initialized = true;
        }
        python = new SharedInterpreter();
        // tobytes() so the result is a Python bytes object, as a JPyRust task returns.
        python.exec("def echo(data):\n    return data.tobytes()\n");
        payload = new byte[size];
    }

    @TearDown
    public void tearDown() throws Exception {
        python.close();
    }

    @Benchmark
    public byte[] jep() throws Exception {
        return (byte[]) python.invoke("echo", new NDArray<>(payload));
    }
}
