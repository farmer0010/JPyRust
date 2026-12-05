# Benchmarks

JPyRust is compared with the alternative most teams would otherwise run: a persistent Python HTTP server on the same machine, called with `java.net.http.HttpClient`. Both sides run the same trivial Python function, so the numbers measure the bridge, not the work.

## Results

Apple M5 (10 cores), macOS, OpenJDK 17.0.18, CPython 3.11.18, JMH 1.36, 2026-12-05.

**Round-trip latency, one caller** (`CallLatencyBenchmark`, echo of `size` bytes, sample mode)

| Payload | JPyRust p50 / p99 | Python HTTP server p50 / p99 | JPyRust is |
| --- | --- | --- | --- |
| 16 B | 10.7 / 17.4 µs | 65.3 / 77.8 µs | 6.1× faster |
| 64 KB | 16.1 / 21.8 µs | 89.6 / 108.2 µs | 5.6× faster |
| 1 MB | 79.0 / 103.0 µs | 974.9 / 1156.1 µs | 12.3× faster |

**CPU-bound throughput, four Java threads** (`ParallelThroughputBenchmark`, a pure-Python loop of 200,000 iterations per call, about 3.4 ms)

| Setup | Calls per second |
| --- | --- |
| JPyRust, `workers(1)` | 290 ± 62 |
| JPyRust, `workers(4)` | 875 ± 126 |
| Python `ThreadingHTTPServer` (one process, threads) | 287 ± 1 with the `workers=1` run, 288 ± 1 with the `workers=4` run |

The HTTP server has one process, so its threads share one GIL and four callers get about one core of Python. `workers(4)` runs four Python processes and scales 3.0× on four callers.

**Arrays, one caller** (`ArrayBenchmark`, a float32 array multiplied by 2 in numpy and returned, measured from Java `float[]` to Java `float[]`, 2026-12-05)

| Values | JPyRust `NDArray` p50 / p99 | Python HTTP server with JSON p50 / p99 | JPyRust is |
| --- | --- | --- | --- |
| 1,000 | 25.7 / 46.6 µs | 204.8 / 224.3 µs | 8× faster |
| 100,000 | 84.9 / 111.2 µs | 14.5 / 15.0 ms | 171× faster |
| 1,000,000 | 0.65 / 1.12 ms | 151.5 / 154.4 ms | 234× faster |

JSON is how arrays usually cross an HTTP boundary between Java and Python: the Java side writes and parses text, the Python side runs `json.loads`, `numpy.array` and `tolist`. `NDArray` sends the raw little-endian values with a 64-byte `.npy` header, so the cost stays close to copying the bytes.

## What this does and does not show

* **Shown:** for in-machine calls, shared memory plus a pipe beats HTTP over loopback at every payload size measured, and `workers(n)` turns CPU-bound Python into multi-core throughput without a separate service.
* **Not shown:** a binary HTTP encoding such as `.npy` bodies or Arrow would narrow the array gap to the transport difference measured above; JSON was chosen because it is the common default. A production HTTP stack with several worker processes (for example `uvicorn --workers 4`) also scales across cores; JPyRust's advantage there is latency and not having to deploy and operate the service. Jep and GraalPy were not measured.
* JMH ran one fork, three 2-second warm-up iterations and five 2-second measurement iterations per case. Results vary with hardware; run them yourself.

## Running

```bash
make native                     # build the native library for this machine
./gradlew :benchmarks:jmh       # about 7 minutes; results in benchmarks/build/results/jmh/results.json
./gradlew :benchmarks:jmh -PjmhIncludes=ArrayBenchmark   # one benchmark class
```

The first run downloads Python into `~/.jpyrust/cache` and builds a venv in the system temp directory under `jpyrust-bench/`. The HTTP server is started from that venv's interpreter, so both sides use the same Python.

## Regression check

Every pull request that changes `rust-bridge/`, `java-api/src/main/`, `python-core/` or `benchmarks/` runs `.github/workflows/bench.yml`. It builds the base branch and the pull request on one runner, runs the JPyRust benchmarks only (`'Benchmark\.jpyrust'`, short JMH settings) twice per side in alternating order, and keeps each side's best run. `benchmarks/compare.py` then compares latency by p50 and throughput by score, writes the table to the job summary, and fails the check when any case is more than 30% worse. Shared CI runners are noisy, so differences below that are not flagged; the raw JMH files are attached as the `benchmark-results` artifact.

```bash
python benchmarks/compare.py BASE_DIR HEAD_DIR --threshold 0.30   # each directory holds JMH JSON files
```

## Footprint

| Item | Size |
| --- | --- |
| JAR, seven platforms | 2.2 MB |
| Core venv | 20 MB, plus the 26 MB downloaded interpreter shared by all instances |
| Idle Python worker (RSS) | 22 MB |
| First `initialize()`, empty requirements, interpreter already cached | about 1.1 s |
