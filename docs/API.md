# API Reference

Everything public lives in the `com.jpyrust` package. The Python side is the `jpyrust` module, which is on the worker's import path automatically.

## Lifecycle

```java
try (JPyRustBridge bridge = new JPyRustBridge("orders")   // instance id: names ~/.jpyrust/<id>
        .requirements(Path.of("python/requirements.txt"))
        .moduleDir(Path.of("python/tasks"))
        .workers(4)) {
    bridge.initialize();
    byte[] out = bridge.call("SCORE", payload, "v2");
}
```

1. Construct with an instance id.
2. Configure with the methods below. They return the bridge, throw `IllegalStateException` after `initialize()`, and can be called in any order.
3. `initialize()` provisions Python (first run only), starts the workers and blocks until they report ready.
4. Call tasks from any thread.
5. `close()` stops the workers. It is idempotent, and `JPyRustBridge` is `AutoCloseable`. A bridge that becomes unreachable without `close()` stops its workers when it is garbage-collected and logs a warning; that is a safety net, not a substitute, because collection may come late or never.

## Configuration

| Method | Default | Effect |
| --- | --- | --- |
| `requirements(Path file)` | bundled `requirements.txt` (`numpy`) | pip requirements for the worker environment. A change re-runs `pip install` on the next `initialize()`. |
| `extras(String... names)` | none | Adds built-in task bundles: `vision` (YOLO, EDGE_DETECT), `audio` (WHISPER), `ml` (NLP_TEXTBLOB, REGRESSION), `llm` (LLM). Their requirements are appended. Unknown names throw `IllegalArgumentException`. |
| `moduleDir(Path dir)` | none | Every `*.py` in the directory is imported at worker start. Can be called more than once. |
| `pythonVersion(String version)` | `"3.12"` | CPython to download: `"3.11"`, `"3.12"`, `"3.13"`, `"3.14"`, or `"3.14t"` (free-threaded, no GIL; see [Threads in a worker](#threads-in-a-worker)). A change rebuilds the venv on the next `initialize()`. The built-in extras install on 3.11–3.14 with the same pins (torch 2.14); they are not tested on 3.14t. |
| `python(Path interpreter)` | downloaded CPython | Builds the venv from an existing interpreter (`--system-site-packages`) instead of downloading one. Overrides `pythonVersion`. |
| `workers(int count)` | 1 | Number of Python processes. Calls from different threads run in parallel, one per process. |
| `threads(int count)` | 1 | Calls each worker process runs at the same time, on that many Python threads sharing the process's modules and models. `workers(2).threads(4)` takes up to 8 calls at once in 2 processes. See [Threads in a worker](#threads-in-a-worker). |
| `spinWait(Duration window)` | 0 (off) | How long the caller, the bridge's reader thread and the worker keep checking for the next message before they sleep, up to 10 ms. Cuts a small call from about 12 to 7.5 µs on an Apple M5 when calls follow each other closely. Linux and macOS only, and only with `threads(1)`. See [Spin waiting](#spin-waiting). |
| `remote(String hostAndPort, String token)` | none | Runs calls on the workers of a `java -jar jpyrust.jar agent` on another machine instead of starting Python here. Experimental. See [Remote workers](#remote-workers-experimental). |
| `remoteCompression(boolean enabled)` | `false` | Compresses the data of `remote(...)` calls in both directions, skipping data that does not shrink. Worth it on links slower than about 50 Mbit/s with text, JSON or images; slower on a fast link. Needs an agent of this version or later. See [Remote workers](#remote-workers-experimental). |
| `devices(String... devices)` | none | One worker per entry, each pinned to a device: `"cuda:N"` sets `CUDA_VISIBLE_DEVICES=N` for that worker (the task always sees `cuda:0`), `"mps"` runs on the Apple Silicon GPU (repeat it for several workers sharing that GPU), `"cpu"` hides every GPU. Replaces `workers(n)`; the later of the two calls wins. |
| `torch(String build)` | `"default"` | Which torch build pip installs when the requirements include `torch`: `"default"` (PyPI), `"cpu"`, a CUDA build such as `"cu121"`, a ROCm build such as `"rocm6.2"`, or `"auto"` (the newest CUDA build the NVIDIA driver supports and that is published for the pinned torch version; `cpu` without an NVIDIA GPU; `default` on macOS). A change rebuilds the venv. |
| `timeouts(Duration startup, Duration task)` | 600 s, 300 s | Startup covers interpreter start and module import (model loading). A task that exceeds its timeout kills the worker. |
| `queueTimeout(Duration)` | none: wait | How long a call waits for a free worker when all are busy; past it the call fails with `WorkerBusyException`, so a server can answer 503 instead of piling up requests. `workerStats()` reports the slots, idle slots, waiting calls and worker crashes and timeouts so far, and `statusIfIdle()` sends `STATUS` only when a worker is free, without waiting. |
| `model(String path, float confidence)` | `yolov8n.pt`, 0.5 | YOLO model and threshold for the `vision` extra. |
| `whisperModel(String path)` | none | Whisper model name or checkpoint for the `audio` extra. |
| `llmModel(String nameOrPath)` | none | Hugging Face model id or local directory for the `llm` extra. Each worker loads it at startup, in float16 on a GPU and float32 on CPU. |
| `embeddingModel(String nameOrPath)` | none | Hugging Face model id or local directory for the `embedding` extra. Each worker loads it at startup. |
| `llmBackend(String backend)` | `transformers` | How the `llm` extra runs the model: `transformers` (PyTorch on CUDA, MPS or CPU) or `mlx` (Apple's mlx-lm, Apple Silicon only; `initialize()` throws elsewhere). See [MLX on Apple Silicon](#mlx-on-apple-silicon). |

`initialize(String workDirectory)` uses a different directory than `~/.jpyrust/<id>`. The longer `initialize(workDir, modelPath, confidence[, memoryKey[, whisperModelPath]])` overloads are deprecated since 4.6.0 and removed in 5.0; use `model(...)` and `whisperModel(...)`.

Bridges that set up the same instance directory, or download the same CPython into `~/.jpyrust/cache`, at the same time take turns, in one JVM or across processes (for example several pods or test JVMs on one shared home): the later one logs `Waiting for another process that is ...` and then reuses what the first one installed. The lock is a `.lock` file in that directory, released when the process exits, so a killed process does not leave it held.

## Threads in a worker

`threads(n)` lets one Python process take n calls at once, each on its own Python thread, so a model loaded at startup is in memory once instead of once per process.

* Work in C extensions that release the GIL (numpy, PyTorch, most of the scientific stack) runs in parallel on the threads. On an Apple M5 four threads of a numpy task gave 2.4× the calls of one thread, and a 100 MB PyTorch model on CPU served 634 calls/s from one 3.11 process with `threads(4)` in 318 MB, against 528 calls/s and 1,269 MB for `workers(4)` ([benchmarks](BENCHMARKS.md)).
* Pure Python code runs one thread at a time, unless the interpreter has no GIL: with `pythonVersion("3.14t")` (free-threaded CPython 3.14) it runs in parallel too. On an Apple M5, one 3.14t process with `threads(4)` served 820 CPU-bound calls/s, against 922 for four 3.11 processes with `workers(4)` ([benchmarks](BENCHMARKS.md)). Packages need free-threaded (`cp314t`) wheels; numpy and torch publish them.
* Task code runs concurrently, so module-level state it changes needs a lock.
* A crash or timeout restarts the whole process: calls running on its other threads fail with `WorkerCrashedException`, and the next calls start a new process.
* Each thread has its own shared-memory buffers, and streams on different threads are independent.

## Spin waiting

Without it, about half of a 16-byte call is the operating system putting threads to sleep and waking them: the worker waiting for the request, the bridge's thread reading the worker's reply, and the calling thread waiting for that ([breakdown](BENCHMARKS.md#where-a-16-byte-call-spends-its-time)). `spinWait(Duration.ofNanos(50_000))` makes all three keep checking for 50 µs before they sleep:

| Payload | p50 off | p50 50 µs | p99 off | p99 50 µs |
| --- | --- | --- | --- | --- |
| 16 B | 11.9 µs | 7.5 µs | 20.8 µs | 13.0 µs |
| 64 KB | 18.4 µs | 12.9 µs | 25.8 µs | 21.4 µs |
| 1 MB | 82.9 µs | 80.4 µs | 108.9 µs | 98–173 µs |

* It helps only when the next call arrives within the window, as in a loop of small calls. A task that takes milliseconds gains nothing worth measuring, and the threads sleep as before once the window passes, so an idle bridge uses no CPU.
* While a call is running, the caller and the reader thread each keep a core busy for up to the window, and the worker does after each reply.
* All three have to spin. Spinning only in the caller or only in the worker made a 16-byte call slower (14.2 and 13.7 µs), because a sleeping thread then wakes a spinning one, which costs more than waking a sleeping one.
* It does nothing on Windows or with `threads(n)` above 1, where requests pass through a queue inside the worker.

## Remote workers (experimental)

Workers can run on another machine, such as a GPU server, while the application calls them as before. On the server, `agent` prepares Python like `setup` and then serves its workers:

```bash
# GPU server
export JPYRUST_AGENT_TOKEN=$(openssl rand -hex 24)
java -jar jpyrust-<version>.jar agent --instance detector --extras vision --torch auto --workers 2 --module-dir tasks

# your machine: forward the port over SSH, then connect to it locally
ssh -N -L 7070:127.0.0.1:7070 user@gpu-server
```

```java
try (JPyRustBridge bridge = new JPyRustBridge("detector").remote("127.0.0.1:7070", System.getenv("JPYRUST_REMOTE_TOKEN"))) {
    bridge.initialize();
    byte[] result = bridge.call("DETECT", image, "");
}
```

* The agent listens on 127.0.0.1 unless `--bind` says otherwise, and the connection is not encrypted: SSH does the encryption and the login, and the token keeps other users of the server out of the port. The agent compares the token in constant time, reads nothing larger than 1 KB before it, and checks task names and arguments again itself.
* `call` and `callStream` work, with bytes, text, `NDArray` and typed calls. Closing a stream before its end stops it on the agent, as locally. Settings such as `workers` or `extras` belong on the agent.
* `callAll` sends many inputs to the agent in one round trip ([Batching](#batching)); `callAsync` and `Batcher` work remotely too.
* `put` and `callRef` keep arrays on the agent's machine: a chain of calls sends only the first input and whatever `fetch` reads back, so a model's intermediate results never cross the network. An `ArrayRef` from a remote bridge works only with that bridge. When all of the bridge's connections to the agent are gone (it closed, or the network dropped), the agent frees its arrays and their `ArrayRef`s stop working.
* Errors arrive as the same exceptions: a Python error is a `TaskFailedException` with the same message, and a crashed or timed-out worker on the server is a `WorkerCrashedException` or `WorkerTimeoutException`. A lost connection fails the call in progress with `WorkerCrashedException`; the next call connects again. If the agent sends nothing for the bridge's task timeout plus 5 s (a server that went away without closing the connection, or a tunnel that stalled), the call fails with `WorkerTimeoutException` instead of waiting forever; give the client the same `timeouts(...)` as the agent when tasks run long.
* `remoteCompression(true)` compresses each payload of 1 KB or more with Deflater's fastest level, unless its first 64 KB keep more than 90% of their size; error messages and small payloads go as they are. Through an SSH tunnel limited to 10 Mbit/s, 1 MB of JSON came back 3.2× faster and an 8-bit image 1.3×, while float32 arrays from computations do not shrink and stayed within 1–5%; without a limit every kind was slower ([E3](BENCHMARKS.md#compressing-remote-calls-on-a-slow-link-experiment-e3)). An agent older than this version refuses a compressing client with `protocol version 2 is not supported`.
* Over loopback on an Apple M5, through the agent and back: 16 bytes 34.8 µs, 64 KB 62.3 µs and 1 MB 293.8 µs at p50, against 11.9, 18.4 and 82.9 µs for a local bridge. A real network adds its round trip and the time to send the bytes (1 MB is about 0.8 ms each way at 10 Gb/s), so send the GPU server small inputs where you can.

## Calling tasks

| Method | Returns | Notes |
| --- | --- | --- |
| `byte[] call(String task, byte[] input, String args)` | the task's output | `args` is a single line; line breaks throw `IllegalArgumentException`. |
| `String call(String task, String input)` | UTF-8 output | Input is sent as UTF-8 bytes, `args` is empty. |
| `CompletableFuture<byte[]> callAsync(String task, byte[] input, String args)` | future | Runs on a daemon thread pool sized to `workers`. |
| `String sendTask(String task, String metadata)` | UTF-8 output | Deprecated since 4.6.0, removed in 5.0: use `call(task, new byte[0], metadata)`, or `statusIfIdle()` for `STATUS`. |
| `processImage`, `processAudio`, `processEdgeDetection`, `processNlp`, `processRegression` | output | Deprecated since 4.6.0, removed in 5.0: use `call("YOLO" / "WHISPER" / "EDGE_DETECT" / "NLP_TEXTBLOB" / "REGRESSION", input, args)` ([Deprecated in 4.6.0](COMPATIBILITY.md#deprecated-in-460)). |

Task names are case-insensitive. Input and output have no fixed size limit: data goes through shared memory up to 256 MB (less on Linux if `/dev/shm` is small) and through files beyond that.

All calls can be made from virtual threads (Java 21+). A call from a virtual thread waits for Python on a platform thread, so it does not hold its carrier thread while the task runs; with `spring.threads.virtual.enabled=true`, slow tasks do not stall other requests.

## Streaming

A task that `yield`s produces a stream. `callStream` returns a `java.util.stream.Stream` whose elements are the yielded values, delivered as the task produces them.

```python
@task("TOKENS")
def tokens(prompt, args):
    for token in model.generate(prompt.decode()):
        yield token
```

```java
try (Stream<String> tokens = bridge.callStream("TOKENS", "Once upon a time")) {
    tokens.forEach(System.out::print);
}
```

| Method | Elements |
| --- | --- |
| `Stream<byte[]> callStream(String task, byte[] input, String args)` | each yielded value, converted like a `call` result |
| `Stream<String> callStream(String task, String input)` | UTF-8 text |

* The worker produces the next value only after Java asks for it, so a slow consumer never builds up a backlog in memory. Each value may be any size; large ones go through a file.
* A stream holds one worker until it ends or is closed. **Always close it** (try-with-resources): closing early tells Python to stop, which runs the generator's `finally` blocks. A stream read to the end returns its worker by itself. A stream dropped without closing is cancelled when it is garbage-collected, with a warning, so the worker eventually comes back, but only as soon as the garbage collector runs.
* `task-timeout` applies to each value, not to the whole stream. An exception raised in the generator surfaces from `hasNext()`/`next()` as `TaskFailedException`; a timeout or crash as `WorkerTimeoutException` / `WorkerCrashedException`.
* Yielded values follow the `call` rules: `bytes`, `str`, `numpy.ndarray` (map with `NDArray::fromNpy`), a DataFrame (an Arrow IPC stream) or JSON. A task that returns instead of yielding gives a stream of one element. Calling a generator task with `call` throws `TaskFailedException`.
* `JPyRustTemplate.callStream` records one `jpyrust.calls` timer per stream, when it is closed. In Spring MVC, send each element as a Server-Sent Event with a `ResponseBodyEmitter` or `SseEmitter` (see `examples/spring-boot`). Do not use `StreamingResponseBody`: Spring Framework 7 ignores its `flush()`, so the whole stream would arrive at once.

## Tracing (OpenTelemetry)

When `opentelemetry-api` is on the classpath, `call`, `callAsync` and `callStream` (and everything built on them: proxies, batchers, `JPyRustTemplate`) are traced, and the trace continues into Python.

```
request (your span)
└── jpyrust SCORE        Java, kind CLIENT, attribute jpyrust.task
    └── SCORE            Python, kind SERVER
        └── model.predict   a span your task creates
```

* JPyRust uses `GlobalOpenTelemetry`, which the OpenTelemetry Java agent or `OpenTelemetrySdk...buildAndRegisterGlobal()` sets. Spring Boot creates an `OpenTelemetry` bean without registering it globally, so pass it once: `JPyRustTracing.use(openTelemetry)`, for example from a `@Bean` method or an `ApplicationRunner`.
* Without an SDK, the caller's trace is still propagated, so Python spans join a trace started elsewhere (for example by Micrometer Tracing with its OpenTelemetry bridge); JPyRust's own client spans are then not recorded. Without `opentelemetry-api` on the classpath nothing is traced and calls are unchanged.
* A failed call records the exception and sets the span status to `ERROR` on both sides. A stream is one span from the call until it ends or is closed; `callAsync` keeps the caller's context on the worker thread.
* The worker reads the W3C `traceparent` that Java sends with each call and removes it before the task sees `args`. With the `opentelemetry` package installed in the worker's environment, the task runs in a server span under it; configure exporting in a task module as for any Python service:

```python
# python/tasks/tracing.py, with opentelemetry-sdk and opentelemetry-exporter-otlp in requirements.txt
from opentelemetry import trace
from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter
from opentelemetry.sdk.resources import Resource
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import BatchSpanProcessor

provider = TracerProvider(resource=Resource.create({"service.name": "orders-python"}))
provider.add_span_processor(BatchSpanProcessor(OTLPSpanExporter()))   # OTEL_EXPORTER_OTLP_ENDPOINT
trace.set_tracer_provider(provider)
```

* Built-in convenience methods that predate `call` (`processImage`, `processAudio`, `sendTask`, ...) are not traced.

## Typed calls

`proxy(Class<T>)` returns an implementation of a Java interface whose methods call tasks, so call sites use Java types instead of task names and byte arrays.

```java
interface TextModel {
    double score(String text);                       // task SCORE
    String label(String text, String args);          // task LABEL with args
    @Task("EMBED") CompletableFuture<NDArray> embedAsync(NDArray batch);
    Stream<String> sentences(String text);           // generator task, read with callStream
}

TextModel model = bridge.proxy(TextModel.class);
double score = model.score("a good day");
```

* The task is the method name upper-cased, the same default as `@task` in Python, or the name in `@Task("NAME")`.
* Parameters are `()`, `(input)` or `(input, String args)`, where the input is a `byte[]`, a `String` (UTF-8) or an `NDArray`.
* Return types are `void`, `byte[]`, `String`, `NDArray`, or `int`, `long`, `double`, `boolean` (and their boxed types), parsed from the text the task returns: a Python number or `bool` is sent as JSON, so `return 0.93` and `return True` work. `CompletableFuture<...>` of those runs through `callAsync`, `Stream<String>` or `Stream<byte[]>` through `callStream`.
* Unsupported signatures throw `IllegalArgumentException` from `proxy(...)`, naming the method, not on the first call. A result that does not parse throws `JPyRustException` naming the task. Task failures arrive as the usual exceptions, unwrapped.
* Default methods run as written, so they can combine tasks. `JPyRustTemplate.proxy(...)` in the Spring starter does the same through the template, so each call is recorded in `jpyrust.calls`.
* `TaskCalls.proxy(type, calls)` builds the same proxy over any `TaskCalls` (`call`, `callAsync` and `callStream` with `byte[]` input), for routing calls through your own wrapper such as retries or metrics. `JPyRustBridge` and `JPyRustTemplate` implement `TaskCalls`; `bridge.proxy(type)` is `TaskCalls.proxy(type, bridge)`.
* JSON objects are not mapped to Java classes; return a `String` and parse it with the JSON library the application already uses.

### Testing without Python

Code that takes a `TaskCalls` (or a proxy interface built over one) can be unit-tested with `FakeTaskCalls`, which answers from Java handlers without starting a Python worker:

```java
FakeTaskCalls fake = new FakeTaskCalls()
        .onText("SCORE", (text, args) -> "0.75")
        .onStream("TOKENS", (input, args) -> Stream.of("a".getBytes(UTF_8), "b".getBytes(UTF_8)));

TextModel model = TaskCalls.proxy(TextModel.class, fake);
assertEquals(0.75, model.score("a good day"));
assertEquals("a good day", fake.calls().get(0).inputText());
```

* `on(task, (byte[] input, String args) -> byte[])`, `onText(task, (String input, String args) -> String)` and `onStream(task, (input, args) -> Stream<byte[]>)` register handlers. Task names are case-insensitive, as in the worker.
* An unregistered task throws `TaskFailedException`, as the worker does; a handler can throw any `JPyRustException` (`WorkerTimeoutException`, `WorkerBusyException`, ...) to test failure paths. `callAsync` returns a completed or failed future.
* `calls()` lists every call in order as `Call(task, input, args)`, with `inputText()` for UTF-8 input.
* To test the Python side, call the function directly with pytest: `@task` returns the function unchanged.

## Arrays

`NDArray` carries a typed, shaped array to and from a task without JSON or custom encoding. On the wire it is a standard NumPy `.npy` buffer, so the task receives a `numpy.ndarray` and can return one.

```java
NDArray image = NDArray.ofUInt8(pixels, 480, 640, 3);           // shape (480, 640, 3), dtype uint8
NDArray mask = bridge.call("SEGMENT", image, "");                // whatever array the task returns
float[] scores = bridge.call("SCORE", NDArray.of(features, 32, 128), "").toFloatArray();
```

```python
@task("SEGMENT")
def segment(image, args):          # numpy.ndarray, shape (480, 640, 3), read-only
    return (image.mean(axis=2) > 128).astype("uint8")
```

| Java | dtype |
| --- | --- |
| `NDArray.of(float[], shape...)` / `toFloatArray()` | `float32` |
| `NDArray.of(double[], shape...)` / `toDoubleArray()` | `float64` |
| `NDArray.of(short[] / int[] / long[], shape...)` / `toShortArray()`, `toIntArray()`, `toLongArray()` | `int16`, `int32`, `int64` |
| `NDArray.ofUInt8(byte[], shape...)`, `ofInt8(...)` / `toByteArray()` | `uint8`, `int8` |
| `NDArray.of(boolean[], shape...)` / `toBooleanArray()` | `bool` |
| `NDArray.wrap(DType, ByteBuffer, shape...)` | any of the above, from little-endian bytes |

* Without a shape the array is one-dimensional. A shape whose product differs from the number of values throws `IllegalArgumentException`.
* `call(task, NDArray, args)` and `callAsync(task, NDArray, args)` expect the task to return an array; any other result throws `JPyRustException`. To send an array and get bytes, text or JSON back, call `call(task, array.toNpy(), args)`.
* The task's input array is read-only because it is a view over the received bytes; call `.copy()` to modify it. Returned arrays may be any supported dtype, byte order or memory layout; they are converted to little-endian, C-ordered data.
* `shape()`, `dtype()`, `size()` and the read-only `data()` buffer describe the array; `toNpy()` / `NDArray.fromNpy(byte[])` convert to and from `.npy` bytes, which `numpy.load` reads.
* Any `bytes` input that starts with the `.npy` magic `\x93NUMPY` reaches the task as an array.

### Arrays kept in shared memory (experimental)

`put` copies an array into shared memory once and returns an `ArrayRef`. `callRef` runs a task on it and keeps the task's result there too, so a chain of calls passes small handles instead of sending the array each time. This API may change.

```java
try (ArrayRef image = bridge.put(NDArray.ofUInt8(pixels, 480, 640, 3));
     ArrayRef features = bridge.callRef("FEATURES", image, "");
     ArrayRef scores = bridge.callRef("SCORE", features, "")) {
    float[] top = scores.fetch(0, 10).toFloatArray();   // copies only these 10 values to Java
}
```

* The task receives the array as a read-only `numpy.ndarray`, as with `call`, and must return a NumPy array; anything else throws `JPyRustException`.
* An `ArrayRef` never changes after it is created. Java owns it, not a worker, so every worker of the bridge reads the same memory and it survives a worker crash or restart.
* `fetch()` copies the whole array to Java and `fetch(start, count)` a range of elements in row-major order; `shape()`, `dtype()` and `size()` read only the header.
* `close()` frees the memory once calls that use it have returned; afterwards it can no longer be used. An `ArrayRef` that is never closed is freed when it is garbage-collected.
* One array can be up to 2 GB (on Linux, at most half of the free space in `/dev/shm`), since `put` and `fetch()` go through a Java `byte[]`; `fetch(start, count)` reads parts of a larger result. The first call whose result is over 256 MB passes it through a file, and the worker's later calls get shared memory of that size, made for each call. On Linux and macOS, memory left behind by a JVM that was killed is removed the next time a bridge starts.

## Batching

`callAll(task, inputs, args)` runs one task on many inputs and returns the results in the same order. The task is unchanged: locally the calls spread over the workers like `callAsync`, and with `remote(...)` they travel to the agent and back in one round trip instead of one per input. When an item fails, `callAll` waits for the rest and throws the first failure's exception with `item <index>: ` before its message.

```java
List<byte[]> results = bridge.callAll("ECHO", inputs, "");   // inputs: List<byte[]>; arrays via toNpy() / NDArray.fromNpy(...)
```

Through an SSH tunnel to a Linux container with 5 ms of added delay, 100 calls of 16 bytes took 757–775 ms one by one and 13–18 ms with `callAll`; 100 calls of 64 KB took 830–915 ms and 87–97 ms.

A GPU handles 32 inputs in about the time it takes for one, but each `call` sends one input. `Batcher` collects single-item calls, sends them to the task as one array stacked along a new first axis, and splits the returned array along its first axis back to each caller.

```java
try (Batcher scorer = bridge.batcher("SCORE").maxBatch(32).maxWait(Duration.ofMillis(5)).build()) {
    CompletableFuture<NDArray> score = scorer.submit(NDArray.of(features, 1024));   // one input of shape (1024,)
}
```

```python
@task("SCORE")
def score(batch, args):                  # batch has shape (n, 1024), n <= 32
    return model(batch)                  # shape (n, ...): row i goes back to the i-th caller
```

| Builder method | Default | Effect |
| :--- | :--- | :--- |
| `maxBatch(int)` | 32 | A batch is sent as soon as it holds this many items. |
| `maxWait(Duration)` | 5 ms | A batch that is not full is sent this long after its first item arrived. |
| `args(String)` | `""` | The `args` every batch is called with. |

* Items with a different dtype or shape than the waiting batch close that batch and start a new one, so inputs of mixed sizes are safe but batch less.
* Batches run through `callAsync`, so up to `workers` batches run at once.
* If the task fails, every caller in that batch gets the same exception. If the result is not an array whose first axis has one row per item, every caller gets `JPyRustException`.
* `close()` sends what is waiting and refuses new items; it does not close the bridge. A batcher dropped without `close()` stops its timer thread when it is garbage-collected.
* On an Apple M5 GPU (MPS), a 1024→4096→4096→1000 MLP served 512 concurrent requests at about 850 per second one by one and 13,000–16,000 per second through `maxBatch(32)`, with 2 workers.

## Exceptions

All are unchecked.

| Exception | When | Worker state |
| --- | --- | --- |
| `IllegalStateException` | Call before `initialize()` or after `close()` | — |
| `TaskFailedException` | The Python task raised; the message carries `ExceptionType: message` and the last frames that raised it, such as `(score_tasks.py:14 in score > features.py:30 in parse)` | Keeps running |
| `WorkerTimeoutException` | The task exceeded the task timeout, or startup exceeded the startup timeout | Killed; respawned on the next call |
| `WorkerCrashedException` | The process exited or died (segfault, `os._exit`, OOM kill) | Respawned on the next call |
| `WorkerBusyException` | No worker became free within `queueTimeout(...)` | Untouched; the call never reached Python |
| `GpuOutOfMemoryException` | The task raised CUDA `OutOfMemoryError` or MPS `out of memory`; a subclass of `TaskFailedException` | Restarted, so the next call starts with free GPU memory |
| `JPyRustException` | Base class; also thrown for provisioning failures (`Failed to initialize JPyRustBridge`) and invalid buffers | — |

## LLM extra

`extras("llm")` with `llmModel("HuggingFaceTB/SmolLM2-360M-Instruct")` (or any Hugging Face causal language model) adds the streaming task `LLM`.

```java
try (Stream<String> pieces = bridge.callStream("LLM",
        "{\"messages\": [{\"role\": \"user\", \"content\": \"Hi!\"}], \"max_tokens\": 128, \"temperature\": 0.7}")) {
    pieces.forEach(System.out::print);
}
```

* The input is a prompt, or JSON with `messages` (chat roles, rendered by the model's chat template) or `prompt`, plus `max_tokens` (default 256) and `temperature` (default 0, greedy).
* Pieces arrive as the model produces them. Closing the stream stops generation at the next token, so a client that disconnects frees the GPU.
* Each worker holds its own copy of the model and answers one request at a time; `workers(n)` or `devices(...)` serve requests in parallel at n times the memory. The task timeout applies to the time between pieces.
* If the model is not set or fails to load, `LLM` throws `TaskFailedException` with the reason. Models download into the Hugging Face cache (`HF_HOME`) on first use, within the startup timeout.
* It runs on `transformers` 5.27 with the extras' torch 2.14. Engines with continuous batching such as vLLM are not included.

### MLX on Apple Silicon

`llmBackend("mlx")` (or `jpyrust.llm-backend: mlx`) runs the same model with [mlx-lm](https://github.com/ml-explore/mlx-lm) 0.32 instead of PyTorch's MPS backend. The `LLM` task, its input and its streaming behave the same, and closing the stream still stops generation. mlx-lm is installed only when this backend is chosen.

Measured on an Apple M5 with the same Hugging Face weights, 256 new tokens, greedy:

| Model | Backend | First token | Generation |
| --- | --- | --- | --- |
| SmolLM2-360M-Instruct | transformers (MPS, float16) | 33 ms | 75 tokens/s |
| SmolLM2-360M-Instruct | mlx | 37 ms | 153 tokens/s |
| Qwen2.5-1.5B-Instruct | transformers (MPS, float16) | 78 ms | 31 tokens/s |
| Qwen2.5-1.5B-Instruct | mlx | 135 ms | 40 tokens/s |

MLX generates 1.3–2× faster, but the first token of the larger model comes later, so `transformers` stays the default. mlx-lm also loads the quantized models published under [mlx-community](https://huggingface.co/mlx-community) (for example `mlx-community/Qwen2.5-1.5B-Instruct-4bit`), which use less memory.

## Embedding extra

`extras("embedding")` with `embeddingModel("sentence-transformers/all-MiniLM-L6-v2")` (or another Hugging Face encoder) adds the task `EMBED`. It takes a JSON array of texts, or one plain text, and returns a float32 `NDArray` with one row per text.

```java
NDArray vectors = NDArray.fromNpy(bridge.call("EMBED",
        "[\"A cat sits on the mat.\", \"Stock prices fell.\"]".getBytes(StandardCharsets.UTF_8), ""));
vectors.shape();   // [2, 384]
```

* Each vector pools the model's last hidden states the way the model's sentence-transformers config (`1_Pooling/config.json`) says: the mean over the text's tokens (`all-MiniLM-L6-v2`, `e5`), the first token (`bge`) or the last token (`Qwen3-Embedding`). Without that file it takes the mean. The vector is scaled to length 1, so a dot product is the cosine similarity; for these three models it matched sentence-transformers' output to a cosine of 1.0000.
* Models that expect an instruction prefix (`query: `, `passage: `) get the text as sent, so add the prefix to the text yourself.
* Texts longer than the model's limit are truncated. All texts of one call go to the model as one padded batch.
* If the model is not set or fails to load, `EMBED` throws `TaskFailedException` with the reason.

## Python side

```python
from jpyrust import task, config

@task("SCORE")              # name is optional; defaults to the function name, upper-cased
def score(data: bytes, args: str):
    return {"score": 0.93}   # bytes are returned as-is, str as UTF-8, anything else as JSON
```

* A returned `numpy.ndarray` is sent as `.npy` (see [Arrays](#arrays)). A returned pandas or Polars DataFrame, or a pyarrow `Table` (anything with `__arrow_c_stream__`), is sent as an [Arrow IPC stream](https://arrow.apache.org/docs/format/Columnar.html#ipc-streaming-format), which needs `pyarrow` in the requirements. For 100,000 rows of three columns pyarrow writes it in about 1 ms and 3.3 MB, where `DataFrame.to_json` takes 26 ms and 4.4 MB (Apple M5). Read it in Java with [Arrow Java](https://arrow.apache.org/docs/java/), or send one the other way and open it with `pyarrow.ipc.open_stream(data)`:

```java
byte[] stream = bridge.call("REPORT", new byte[0], "");
try (BufferAllocator allocator = new RootAllocator();
     ArrowStreamReader reader = new ArrowStreamReader(new ByteArrayInputStream(stream), allocator)) {
    while (reader.loadNextBatch()) {
        VectorSchemaRoot rows = reader.getVectorSchemaRoot();
        System.out.println(rows.getRowCount() + " rows, first id " + rows.getVector("id").getObject(0));
    }
}
```

Arrow Java is not a JPyRust dependency, so add `org.apache.arrow:arrow-vector` and a memory module such as `org.apache.arrow:arrow-memory-unsafe` (20.0.0 is what the tests use). It also needs `--add-opens=java.base/java.nio=org.apache.arrow.memory.core,ALL-UNNAMED` on the `java` command line (or in `JDK_JAVA_OPTIONS`); without it the reader fails with `UnsupportedOperationException: sun.misc.Unsafe or java.nio.DirectByteBuffer.<init>(long, int) not available`.

* `data` is the input as `bytes`, `args` is the string passed from Java.
* An exception becomes a `TaskFailedException` in Java with `ExceptionType: message`.
* Module-level code runs once per worker process at startup, so load models there.
* `config` is a dict with `model`, `conf`, `whisper_model` and `device` (`cuda`, `mps` or `cpu`, detected when `torch` is installed).
* A module that fails to import is logged as a warning and skipped; the other modules still load.
* Everything the worker writes to stderr (`print(..., file=sys.stderr)`, `logging`'s default handler, warnings, tracebacks) is logged by the `com.jpyrust` `System.Logger` at WARNING, as `[<instanceId>] [python] <line>`, so it reaches SLF4J, Logback or JSON logs with the rest of the application. If the bridge has been garbage-collected, lines go to the JVM's stderr as before.
* `to_device(array, dtype=None, device=None)` returns a `torch` tensor on `config["device"]` (or `device`). An input array is a read-only view, so `torch.from_numpy` warns on it and the usual workaround, `torch.from_numpy(x.copy()).to(device)`, copies it on the host first; `to_device` sends it to the GPU without that copy (on an Apple M5, 256 MB went up in about 7 ms instead of 13 ms, the same as `torch.tensor(x, device=device)`). On `cpu` it returns a writable copy of a read-only input. Pass `dtype`, for example `torch.float32`, to convert on the way, which MPS needs for `float64` input.

```python
import torch
from jpyrust import task, to_device

@task("EMBED")
def embed(batch, args):
    with torch.no_grad():
        return model(to_device(batch)).cpu().numpy()
```

## Choosing versions per environment

Every setting that depends on the machine can be set when the application starts, without changing code. A system property wins over an environment variable, and both win over the builder.

| System property | Environment variable | Same as |
| --- | --- | --- |
| `jpyrust.python-version` | `JPYRUST_PYTHON_VERSION` | `pythonVersion(...)` |
| `jpyrust.torch` | `JPYRUST_TORCH` | `torch(...)` |
| `jpyrust.devices` (comma-separated) | `JPYRUST_DEVICES` | `devices(...)` |
| `jpyrust.workers` | `JPYRUST_WORKERS` | `workers(...)` |
| `jpyrust.threads` | `JPYRUST_THREADS` | `threads(...)` |
| `jpyrust.spin-wait-micros` | `JPYRUST_SPIN_WAIT_MICROS` | `spinWait(...)`, in microseconds |
| `jpyrust.remote`, `jpyrust.remote-token` | `JPYRUST_REMOTE`, `JPYRUST_REMOTE_TOKEN` | `remote(...)` |
| `jpyrust.remote-compression` (`true`/`false`) | `JPYRUST_REMOTE_COMPRESSION` | `remoteCompression(...)` |
| `jpyrust.llm-backend` | `JPYRUST_LLM_BACKEND` | `llmBackend(...)` |
| `jpyrust.python-mirror` | `JPYRUST_PYTHON_MIRROR` | No builder method. Downloads CPython from `<mirror>/<release>/<file>` instead of `https://github.com/astral-sh/python-build-standalone/releases/download`, for example an Artifactory or Nexus remote repository of those releases. The SHA-256 is still checked. |

```bash
java -Djpyrust.torch=auto -Djpyrust.devices=cuda:0,cuda:1 -jar app.jar     # GPU server
JPYRUST_TORCH=cpu java -jar app.jar                                         # CPU server, no CUDA libraries
```

The override applies to every bridge in the JVM. `torchBuild()` returns the build that was installed, after `auto` is resolved.

## GraalVM native image

The JAR carries native-image metadata (`META-INF/native-image/io.github.farmer0010/jpyrust/`), so an application using JPyRust builds with GraalVM's `native-image` (or the GraalVM Gradle and Maven plugins) without extra flags: the bundled natives and the Python worker files are registered as resources, and a build-time feature registers the JNI calls from the Rust bridge into Java. The native executable still downloads CPython and runs Python workers as separate processes, as on the JVM.

This needs GraalVM for JDK 23 or later. GraalVM for JDK 21 loads the feature but does not read `reachability-metadata.json`, so the natives and Python worker files are left out of the image and the executable fails at startup with a "Native library ... is not in this JAR" error. The GraalVM Gradle plugin (`org.graalvm.buildtools.native` 1.1) refuses a GraalVM that is not the latest release of its line while its metadata repository is on; JPyRust needs nothing from that repository, so the examples turn it off:

```kotlin
graalvmNative {
    metadataRepository {
        enabled.set(false)
    }
}
```

The same feature registers interfaces passed to `proxy(...)` for reflection and as dynamic proxies when they are reachable in the application and have at least one `@Task` method. An interface whose methods all map to tasks by name, without `@Task`, is not found, so register it yourself, for example in `src/main/resources/META-INF/native-image/<group>/<artifact>/reachability-metadata.json`:

```json
{
  "reflection": [
    { "type": "com.example.TextModel" },
    { "type": { "proxy": ["com.example.TextModel"] } }
  ]
}
```

`examples/quickstart` builds with `./gradlew :examples:quickstart:nativeCompile`, and CI builds and runs it with GraalVM 25 on Linux and macOS and with GraalVM 23 on Linux.

## Command line

The JPyRust JAR is runnable. Download `jpyrust-<version>.jar` from Maven Central or a GitHub Release.

```bash
java -jar jpyrust-4.5.0.jar doctor
java -jar jpyrust-4.5.0.jar setup --instance detector --torch auto --extras vision --python-version 3.12
```

| Command | Does |
| --- | --- |
| `doctor` | Prints the OS, Java, NVIDIA GPUs and driver CUDA version (or the Apple chip on macOS), the cached Python builds, and the recommended `torch` build and `devices` with the matching `-D` flags |
| `setup [options]` | Runs the same provisioning as `initialize()` into `~/.jpyrust/<instance>` (or `--work-dir`), starts a worker once and prints its status. Options: `--instance`, `--work-dir`, `--python-version`, `--python`, `--torch`, `--extras a,b`, `--requirements`, `--module-dir` (repeatable) |
| `agent [options]` | Prepares Python like `setup`, then serves the workers to `remote(...)` clients until stopped. Extra options: `--port` (7070), `--bind` (127.0.0.1), `--workers`. The token comes from `JPYRUST_AGENT_TOKEN`; without it the agent makes one and prints it. See [Remote workers](#remote-workers-experimental). Experimental |
| `version` | Prints the version |

Run `setup` in a Docker build step with the same instance id and options as the application, and the application starts without downloading anything.

## Spring Boot starter

`io.github.farmer0010:jpyrust-spring-boot-starter` creates the bridge from `jpyrust.*` properties, calls `initialize()` at startup and `close()` at shutdown. It backs off when the application defines its own `JPyRustBridge` bean. Spring Boot 3.2+ and 4.x are supported.

```yaml
jpyrust:
  instance-id: orders
  requirements: python/requirements.txt
  module-dirs: python/tasks
  python-version: "3.12"
  workers: 4
  task-timeout: 30s
```

| Property | Default | Same as |
| --- | --- | --- |
| `jpyrust.instance-id` | `default` | constructor argument |
| `jpyrust.work-dir` | `~/.jpyrust/<instance-id>` | `initialize(String)` |
| `jpyrust.requirements` | bundled | `requirements(Path)` |
| `jpyrust.module-dirs` | none | `moduleDir(Path)`, a list |
| `jpyrust.extras` | none | `extras(...)`, a list |
| `jpyrust.python-version` | `3.12` | `pythonVersion(String)` |
| `jpyrust.python` | none | `python(Path)` |
| `jpyrust.workers` | `1` | `workers(int)` |
| `jpyrust.threads` | `1` | `threads(int)` |
| `jpyrust.devices` | none | `devices(...)`, a list |
| `jpyrust.torch` | `default` | `torch(String)` |
| `jpyrust.startup-timeout`, `jpyrust.task-timeout` | `600s`, `300s` | `timeouts(...)` |
| `jpyrust.queue-timeout` | none | `queueTimeout(Duration)` |
| `jpyrust.model`, `jpyrust.confidence` | `yolov8n.pt`, `0.5` | `model(...)` |
| `jpyrust.whisper-model` | none | `whisperModel(...)` |
| `jpyrust.llm-model` | none | `llmModel(...)` |
| `jpyrust.llm-backend` | `transformers` | `llmBackend(...)` |
| `jpyrust.embedding-model` | none | `embeddingModel(...)` |
| `jpyrust.spin-wait` | `0` | `spinWait(Duration)` |
| `jpyrust.remote`, `jpyrust.remote-token` | none | `remote(...)` |
| `jpyrust.remote-compression` | `false` | `remoteCompression(boolean)` |

Inject `JPyRustTemplate` for `call(...)` and `callAsync(...)`. With Micrometer on the classpath every call records the timer `jpyrust.calls` (tags `task`, `outcome`), and the gauges `jpyrust.workers` (tag `state`: `idle`, `busy`) and `jpyrust.calls.waiting` and the counter `jpyrust.worker.failures` (crashes and timeouts) follow the pool. With Actuator `/actuator/health` gets a `jpyRust` component with the same numbers that sends `STATUS` to a free worker; when every worker is busy it reports `all workers busy` and stays UP instead of waiting, so a liveness probe does not restart a pod that is only loaded.

### Spring AI

With [Spring AI](https://docs.spring.io/spring-ai/reference/) 2.x on the classpath (Spring Boot 4) and `jpyrust.llm-model` set, the starter adds a `ChatModel` backed by the `llm` extra, so `ChatClient` and everything else in Spring AI talk to the Hugging Face model in the workers. It backs off when the application has another `ChatModel`.

```kotlin
implementation("io.github.farmer0010:jpyrust-spring-boot-starter:<version>")
// ChatClient and its auto-configuration; the starter supplies the ChatModel
implementation(platform("org.springframework.ai:spring-ai-bom:2.1.0"))
implementation("org.springframework.ai:spring-ai-client-chat")
implementation("org.springframework.ai:spring-ai-autoconfigure-model-chat-client")
implementation("org.springframework.ai:spring-ai-autoconfigure-model-tool")
```

```yaml
jpyrust:
  extras: llm
  llm-model: HuggingFaceTB/SmolLM2-360M-Instruct
```

```java
@RestController
class Chat {
    private final ChatClient chat;

    Chat(ChatClient.Builder builder) {
        this.chat = builder.build();
    }

    @GetMapping("/chat")
    Flux<String> chat(@RequestParam String q) {
        return chat.prompt(q).stream().content();   // one element per generated piece
    }
}
```

* `call` waits for the whole answer; `stream` emits each piece as the model produces it, and cancelling it (a client that disconnects) stops generation.
* System, user and assistant messages go to the model's chat template in order. Of the `ChatOptions`, `maxTokens` (default 256) and `temperature` (default 0, greedy) are used; tool calls and media are not supported.
* Calls go through `JPyRustTemplate`, so they record `jpyrust.calls` and are traced like any other task. To set other defaults, define `new JPyRustChatModel(template, ChatOptions.builder()...build())` as a bean.
* [`examples/llm-chat`](../examples/llm-chat) serves the same model both ways: `GET /ask?q=...` through `ChatClient` and `POST /chat` on the task directly.

With `jpyrust.embedding-model` set, the starter also adds an `EmbeddingModel` over the [embedding extra](#embedding-extra), so a Spring AI `VectorStore` can index and search documents with a local model. It backs off when the application has another `EmbeddingModel`. [`examples/rag`](../examples/rag) answers questions from its own notes with both models.

```yaml
jpyrust:
  extras: embedding
  embedding-model: sentence-transformers/all-MiniLM-L6-v2
```
