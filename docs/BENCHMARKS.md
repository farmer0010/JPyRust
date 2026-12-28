# Benchmarks

JPyRust is compared with the alternative most teams would otherwise run: a persistent Python HTTP server on the same machine, called with `java.net.http.HttpClient`. Both sides run the same trivial Python function, so the numbers measure the bridge, not the work.

## Results

Apple M5 (10 cores), macOS, OpenJDK 17.0.18, CPython 3.11.18, JMH 1.36, JPyRust 3.3.1, 2026-12-22.

**Round-trip latency, one caller** (`CallLatencyBenchmark`, echo of `size` bytes, sample mode)

| Payload | JPyRust p50 / p99 | Python HTTP server p50 / p99 | JPyRust is |
| --- | --- | --- | --- |
| 16 B | 11.4 / 30.3 µs | 66.6 / 94.8 µs | 5.9× faster |
| 64 KB | 18.0 / 36.5 µs | 93.4 / 131.3 µs | 5.2× faster |
| 1 MB | 84.2 / 218.0 µs | 959.5 / 1138.7 µs | 11.4× faster |

**CPU-bound throughput, four Java threads** (`ParallelThroughputBenchmark`, a pure-Python loop of 200,000 iterations per call, about 3.4 ms)

| Setup | Calls per second |
| --- | --- |
| JPyRust, `workers(1)` | 288 ± 7 |
| JPyRust, `workers(4)` | 846 ± 34 |
| Python `ThreadingHTTPServer` (one process, threads) | 277 ± 30 with the `workers=1` run, 283 ± 14 with the `workers=4` run |

The HTTP server has one process, so its threads share one GIL and four callers get about one core of Python. `workers(4)` runs four Python processes and scales 2.9× on four callers.

**The same loop in one free-threaded process** (`FreeThreadedThroughputBenchmark`, `pythonVersion("3.14t")`, four Java threads, 2026-12-11)

| Setup | Python processes | Calls per second |
| --- | --- | --- |
| JPyRust 3.14t, `threads(1)` | 1 | 255 ± 63 |
| JPyRust 3.14t, `threads(4)` | 1 | 820 ± 82 |
| JPyRust 3.11, `workers(4)`, same run | 4 | 922 ± 25 |

Without a GIL, four threads in one process scale 3.2× and reach 89% of four processes, with the modules and any loaded model in memory once.

**A PyTorch model on four threads** (`TorchModelThroughputBenchmark`, a 25M-parameter MLP on CPU, batch of 32, `torch.set_num_threads(1)`, four Java threads, torch 2.14.1, 2026-12-22; RSS is all Python processes after warm-up)

| Setup | Python processes | Calls per second | Python RSS |
| --- | --- | --- | --- |
| JPyRust 3.11, `workers(4)` | 4 | 528 ± 25 | 1,269 MB |
| JPyRust 3.11, `threads(4)` | 1 | 634 ± 141 | 318 MB |
| JPyRust 3.14t, `threads(4)` | 1 | 606 ± 102 | 359 MB |

PyTorch releases the GIL inside its operators, so for model inference `threads(4)` needs no free-threaded interpreter: one ordinary 3.11 process keeps up with four processes and holds the model once, in a quarter of the memory. Free-threading matters when the task itself spends its time in Python code (the table above).

**Arrays, one caller** (`ArrayBenchmark`, a float32 array multiplied by 2 in numpy and returned, measured from Java `float[]` to Java `float[]`, 2026-12-22)

| Values | JPyRust `NDArray` p50 / p99 | Python HTTP server with JSON p50 / p99 | JPyRust is |
| --- | --- | --- | --- |
| 1,000 | 26.5 / 66.0 µs | 211.2 / 385.0 µs | 8× faster |
| 100,000 | 86.1 / 183.2 µs | 14.7 / 17.8 ms | 170× faster |
| 1,000,000 | 0.64 / 1.26 ms | 156.5 / 165.4 ms | 243× faster |

JSON is how arrays usually cross an HTTP boundary between Java and Python: the Java side writes and parses text, the Python side runs `json.loads`, `numpy.array` and `tolist`. `NDArray` sends the raw little-endian values with a 64-byte `.npy` header, so the cost stays close to copying the bytes.

**Other ways to call Python, one caller** (`CallLatencyBenchmark` and `JepLatencyBenchmark`, the same echo, p50, one run on 2026-12-06)

| Payload | JPyRust | Socket server | gRPC | HTTP server | Jep (in-process) |
| --- | --- | --- | --- | --- | --- |
| 16 B | 10.9 µs | 14.5 µs | 81.8 µs | 64.9 µs | 2.2 µs |
| 64 KB | 16.5 µs | 35.4 µs | 107.1 µs | 89.6 µs | 5.6 µs |
| 1 MB | 78.5 µs | 207.9 µs | 397.3 µs | 719.9 µs | 48.6 µs |

* **Socket server**: length-prefixed bytes on one TCP connection, the fastest a separate Python process gets over loopback without shared memory.
* **gRPC**: `grpcio` 1.86 and grpc-java 1.86 with raw-byte messages (no protobuf encoding).
* **Jep**: CPython inside the JVM ([Jep](https://github.com/ninia/jep) 4.4, built with numpy). The input goes in as a `jep.NDArray`; a plain `byte[]` reaches Python as a Java array that `bytes()` copies one element at a time (64 KB: about 490 µs).

Jep is 2–5× faster than JPyRust because nothing leaves the process. That is the trade: a native crash in Jep's Python takes the JVM down, and all Jep threads share one GIL. Every out-of-process option is slower than JPyRust at every size measured.

## Where a 16-byte call spends its time

About half of a 16-byte call is the operating system putting the worker to sleep and waking it again; moving the bytes through the pipe takes 1.4 µs. `benchmarks/latency_breakdown.py` starts the real `ai_worker.py` and calls the same `ECHO` task with the same `EXECUTE … SHMEM …` lines the Rust bridge sends, then times plain pipe echoes to separate the parts. The Java total comes from JMH (`CallLatencyBenchmark.jpyrust`, size 16) on the same machine.

Apple M5, macOS 26.6, OpenJDK 17.0.18, CPython 3.12.16, 20,000 samples after 2,000 warm-up, p50 in µs, two runs on 2026-12-24:

| Part | How it is measured | Run 1 | Run 2 |
| --- | --- | --- | --- |
| Pipe transfer | echo through a pipe with both processes spinning instead of sleeping (S) | 1.4 | 1.4 |
| Sleeping and waking up | ordinary blocking pipe echo (A) minus S | 5.4 | 5.5 |
| Worker parsing, dispatch, shared-memory I/O | worker round trip (B) minus A | 3.2 | 2.0 |
| JNI, Rust bridge, Java side | Java call (J, JMH p50 11.4) minus B | 1.4 | 2.5 |
| **Total** | J | **11.4** | **11.4** |

* The Python driver stands in for the Rust bridge in S, A and B, so its own write and read cost is counted there and the last row is the difference between the two drivers plus JNI. The parts are differences of medians and add up to the measured total by construction.
* The wake-up share is what [`spinWait`](API.md#spin-waiting) removes: with a 50 µs window the same JMH case measured 7.5, 7.5 and 7.8 µs at p50 in three runs on 2026-12-26, against 11.9 µs without it. Spinning in the caller alone or the worker alone made it slower (14.2 and 13.7 µs).

```bash
PY=~/.jpyrust/cache/cpython-3.12.16+20261110-aarch64-apple-darwin-install_only/python/bin/python3
$PY benchmarks/latency_breakdown.py --java-p50 11.4   # J from ./gradlew :benchmarks:jmh -PjmhIncludes='CallLatencyBenchmark.jpyrust'
```

## Calls with gaps between them

Every number above comes from calls made back to back. With 10 ms between calls the same echo through the real worker took ten times longer on the Apple M5, because the cores and the worker sleep between calls:

| Payload | p50, back to back | p50, 10 ms apart | p99, 10 ms apart |
| --- | --- | --- | --- |
| 16 B | 13.9 µs | 144.0 µs | 261.5 µs |
| 64 KB | 17.9 µs | 145.9 µs | 328.0 µs |
| 1 MB | 71.2 µs | 453.0 µs | 692.0 µs |

Measured with `benchmarks/jrm-e1` in `local` mode (a Rust driver writing the `EXECUTE … SHMEM …` lines, no JVM), 20,000 samples back to back and 2,000 apart, on 2026-12-26. An application that calls a worker now and then should expect the right-hand columns.

## Through a TCP agent (remote experiment E1)

`benchmarks/jrm-e1` is the first measurement for running workers on another machine. An agent process receives each request over TCP straight into the shared memory the worker reads, sends the same line to the real `ai_worker.py` as the bridge does, and writes the worker's output back to the socket. Here the agent and the client ran on the same Mac over loopback (`TCP_NODELAY`, one connection), so the table is the cost the TCP layer and the extra process add, without a network:

| Payload | p50 direct | p50 TCP | p99 TCP | p50 TCP, 10 ms apart |
| --- | --- | --- | --- | --- |
| 16 B | 13.9 µs | 27.1 µs | 35.8 µs | 264.6 µs |
| 64 KB | 17.9 µs | 45.3 µs | 54.7 µs | 390.5 µs |
| 1 MB | 71.2 µs | 186.4 µs | 423.2 µs | 1,177.6 µs |

* The targets set for this step (16 B under 40 µs and 1 MB under 300 µs at p50, the same bytes back) are met; every reply was compared with what was sent.
* There is no public API for this yet. It is an experiment: no authentication, one client, `ECHO` only.
* A real network adds its round-trip time and the time to put the bytes on the wire (1 MB is 0.8 ms each way at 10 Gb/s), which is why keeping results on the GPU server and sending fewer bytes matters more than the transport.

```bash
cd benchmarks/jrm-e1 && cargo build --release && cd ../..
PY=~/.jpyrust/cache/cpython-3.12.16+20261110-aarch64-apple-darwin-install_only/python/bin/python3
benchmarks/jrm-e1/target/release/jrm-e1 local --root . --python $PY                 # direct, add --gap-us 10000 for gaps
benchmarks/jrm-e1/target/release/jrm-e1 agent --root . --python $PY --listen 127.0.0.1:7071 &
benchmarks/jrm-e1/target/release/jrm-e1 client --connect 127.0.0.1:7071           # TCP, add --gap-us 10000 for gaps
```

## Through an SSH tunnel to a Linux server (experiment E2)

`benchmarks/jrm-e2` follows the GPU server guide step by step against a Linux container standing in for the server: the 4.1.2 JAR from Maven Central, `agent --workers 2` with its token in a file, the guide's SSH tunnel, and a client on the Mac using `remote(...)`. Every reply was checked against what was sent.

Docker Desktop 29.2.1 on the Apple M5 (Linux 6.12 arm64 VM, 10 CPUs), 2026-12-26; the second column adds 5 ms of delay to every packet the container sends (`tc netem`):

| | No added delay | +5 ms |
| --- | --- | --- |
| ECHO 16 B, p50 | 0.36 ms | 7.9 ms |
| ECHO 64 KB, p50 | 1.0 ms | 8.9 ms |
| ECHO 1 MB, p50 | 11.4 ms | 17.3 ms |
| Five `DOUBLE` calls on a 4 MB array, sending it each time | 215–392 ms | 258–266 ms |
| The same five as `put`, `callRef` ×5, `fetch` | 51–69 ms | 143–156 ms |

* Through the tunnel a call costs about ten times what it does over plain loopback (0.36 ms against 0.035 ms for 16 bytes): the bytes pass SSH's encryption and Docker Desktop's virtual network.
* With delay, the round trips decide: a 16-byte call takes 7.9 ms, more than the 5 ms added, so every call that can be avoided counts.
* Keeping the array on the server was 4–6× faster without delay and 1.7–1.8× with it. The chain still makes seven round trips (one per call), which is what the delay adds to; the bytes version moves 40 MB instead of 8 MB.

## Compressing remote calls on a slow link (experiment E3)

`benchmarks/jrm-e3` sends 1 MB `ECHO` calls through the E2 tunnel with `remoteCompression` off and on, while `tc netem rate` limits what the container sends. Three kinds of data: float32 values from a normal distribution (features, embeddings), an 8-bit image with noise, and JSON detection results. Same machine as E2, 2026-12-28; median of ten calls:

| Link from the server | Data | Off | On | |
| --- | --- | --- | --- | --- |
| No limit | float32 | 13.0 ms | 17.3 ms | 0.75× |
| No limit | 8-bit image | 11.4 ms | 41.4 ms | 0.27× |
| No limit | JSON | 10.9 ms | 16.6 ms | 0.65× |
| 50 Mbit/s | float32 | 181.2 ms | 190.9 ms | 0.95× |
| 50 Mbit/s | 8-bit image | 182.8 ms | 199.5 ms | 0.92× |
| 50 Mbit/s | JSON | 180.4 ms | 82.2 ms | 2.19× |
| 10 Mbit/s | float32 | 857.8 ms | 865.6 ms | 0.99× |
| 10 Mbit/s | 8-bit image | 857.9 ms | 679.8 ms | 1.26× |
| 10 Mbit/s | JSON | 857.8 ms | 265.7 ms | 3.23× |

* Compression pays only when the link is slower than the CPU: JSON shrinks to 27% and comes back 2–3× faster at 50 and 10 Mbit/s, the image shrinks to 71% and gains only at 10 Mbit/s, and without a limit every kind is slower.
* float32 values from real computations barely compress (93% with Deflater's fastest level). Each side compresses the first 64 KB of a payload first and sends it as is when that sample keeps more than 90%, so such arrays lose 1–5% instead of paying for full compression.
* Only the server's direction was limited; a link slow both ways compresses the request too.
* `ssh -C` on the same tunnel, before `remoteCompression` existed, took 541.5 ms for the JSON at 10 Mbit/s and slowed the image at 50 Mbit/s (180.5 to 213.9 ms): it compresses at zlib's default level, packet by packet, with no way to skip data that does not shrink.

## What this does and does not show

* **Shown:** for in-machine calls, shared memory plus a pipe beats HTTP over loopback at every payload size measured, and `workers(n)` turns CPU-bound Python into multi-core throughput without a separate service.
* **Not shown:** a binary HTTP encoding such as `.npy` bodies or Arrow would narrow the array gap to the transport difference measured above; JSON was chosen because it is the common default. A production HTTP stack with several worker processes (for example `uvicorn --workers 4`) also scales across cores; JPyRust's advantage there is latency and not having to deploy and operate the service. GraalPy and Pemja were not measured.
* JMH ran one fork, three 2-second warm-up iterations and five 2-second measurement iterations per case. Results vary with hardware; run them yourself.

## Running

```bash
make native                     # build the native library for this machine
./gradlew :benchmarks:jmh       # about 7 minutes; results in benchmarks/build/results/jmh/results.json
./gradlew :benchmarks:jmh -PjmhIncludes=ArrayBenchmark   # one benchmark class
```

`JepLatencyBenchmark` runs only when Jep is passed in, because Jep has no wheels and builds against a JDK and the Python it runs in. With the interpreter JPyRust downloads (Apple Silicon paths shown):

```bash
PY=~/.jpyrust/cache/cpython-3.11.18+20261110-aarch64-apple-darwin-install_only/python
$PY/bin/python3 -m venv /tmp/jep-venv
/tmp/jep-venv/bin/pip install numpy==1.26.4
JAVA_HOME=$(/usr/libexec/java_home -v 17) LDFLAGS="-L$PY/lib" \
  /tmp/jep-venv/bin/pip install --no-build-isolation --no-cache-dir jep==4.4.0
./gradlew :benchmarks:jmh -PjmhIncludes=JepLatencyBenchmark \
  -PjepSitePackages=/tmp/jep-venv/lib/python3.11/site-packages -PjepPythonHome=$PY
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
