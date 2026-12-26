# Changelog

* **Unreleased**
    * **Feature:** `spinWait(Duration)` (`jpyrust.spin-wait-micros`) makes the calling thread, the bridge's reader thread and the worker keep checking for the next message for that long before they sleep. With 50 µs a 16-byte call took 7.5 µs at p50 instead of 11.9 µs on an Apple M5, and an idle bridge still uses no CPU. Off by default; Linux and macOS with `threads(1)` only. See [Spin waiting](API.md#spin-waiting).
    * **Security:** Each GitHub release carries a signed SLSA build provenance (`jpyrust-<version>.intoto.jsonl`) for its JAR, native libraries and SBOMs, made by `actions/attest-build-provenance` in the tag build. `gh attestation verify <file> -R farmer0010/JPyRust` checks a download ([SECURITY.md](SECURITY.md)).

* **v4.0.0**
    * **Breaking:** The default Python is CPython 3.12 instead of 3.11 (`pythonVersion`, `jpyrust.python-version`). Each instance downloads 3.12 and rebuilds its venv on the first `initialize()` after the upgrade, and task code runs on 3.12, which removed `distutils`, `imp`, `asynchat`, `asyncore` and `smtpd`. Set `pythonVersion("3.11")` to keep 3.11, which stays supported with the same pins. See [Migrating to 4.0.0](COMPATIBILITY.md#migrating-to-400).
    * **Feature (experimental):** `put(NDArray)` and `callRef(task, ArrayRef, args)` keep arrays in shared memory between calls and return an `ArrayRef`, so a chain of calls passes handles instead of copying the array each time. Any worker reads the same memory, it survives worker restarts, and `fetch` copies all or part of it to Java. Arrays are limited to 256 MB. The API may change.
    * **Fix:** Shared memory of a JVM killed with `kill -9` or by the OOM killer no longer stays until reboot on Linux and macOS: each bridge start removes the segments of processes that have exited, found through `~/.jpyrust/shm/<pid>` (#175).
    * **Security:** Each GitHub release carries CycloneDX SBOMs of the Java API and of the Rust crates in the bundled native libraries. SECURITY.md states response targets (reply within 7 days, a patch within 30 days for a confirmed high or critical issue), and an OpenSSF Scorecard workflow publishes the repository's score, shown as a README badge.
    * **Docs:** BENCHMARKS.md breaks a 16-byte call down: on an Apple M5, 5.4 of its 11.4 µs is the worker sleeping and waking up, 1.4 µs the pipe transfer, 2–3 µs worker dispatch and 1.4–2.5 µs JNI and the Rust bridge. `benchmarks/latency_breakdown.py` reproduces it.

* **v3.5.1**
    * **Fix:** The `embedding` extra pools the way the model's sentence-transformers config says (first token for `bge`, last token for `Qwen3-Embedding`) instead of always taking the mean. With the mean, `bge-small-en-v1.5` vectors had a cosine similarity of only 0.95 to sentence-transformers' vectors for the same text, and `Qwen3-Embedding-0.6B` 0.75; now all three tested models give the same vectors.
    * **Docs:** The README's "which one to pick" list says when ONNX Runtime for Java fits better: inference of an exportable model whose surrounding code is easy to write in Java.
    * **Docs:** [`examples/rag`](../examples/rag) answers questions from its own notes with retrieval: the `embedding` extra fills a Spring AI `SimpleVectorStore` and the `llm` extra answers through `ChatClient` with a `QuestionAnswerAdvisor`, both models in the workers.

* **v3.5.0**
    * **Feature:** `extras("embedding")` with `embeddingModel(...)` adds the task `EMBED`, which turns a JSON array of texts into a float32 `NDArray` of unit-length sentence embeddings (mean pooling, as sentence-transformers models use). With Spring AI 2.x and `jpyrust.embedding-model` set, the starter registers `JPyRustEmbeddingModel`, a Spring AI `EmbeddingModel`, so a `VectorStore` indexes and searches with a local model. It backs off when another `EmbeddingModel` is defined.
    * **Feature:** `TaskFailedException` names where the Python exception was raised: its message ends with up to five frames, outermost first, such as `ERROR ValueError: bad input (score_tasks.py:14 in score > features.py:30 in parse)`. The `ERROR ExceptionType: message` start is unchanged, so code that compares whole messages needs to compare the start instead.
    * **Dependencies:** The core requirements and the built-in extras pin `numpy` 2.4.6 instead of 2.3.5. It is the last `numpy` release that supports Python 3.11, the default; `numpy` 2.5, scipy 1.18 and scikit-learn 1.10 require 3.12 and stay out until the default moves. The `llm` and `embedding` extras pin huggingface_hub 2.8.0, the `vision` extra ultralytics 8.4.250, and the `mlx` backend mlx 0.33.0.
    * **Docs:** The guide shows how to run `java -jar jpyrust.jar setup` while building a Docker image, so containers start without downloading Python or packages, and how to attach a Python debugger to a worker with debugpy. The CLI help lists the `llm` and `embedding` extras and `3.14t`.

* **v3.4.0**
    * **Security:** The `llm` extra pins transformers 5.27.1 instead of 4.57.1, which had 13 OSV advisories (several of them code execution, most fixed only in 5.x), with tokenizers 0.23.3 and huggingface_hub 2.7.0 as it requires. The `mlx` backend moves to mlx-lm 0.32.2, which supports transformers 5.
    * **Security:** Task names and task metadata are checked before they reach the worker's line protocol. A task name with a space or line break, or metadata with a line break, could make the worker read a different request id (`input_../../x.dat`) or run an extra command whose reply then went to the next call. Such names never worked, so no valid call is affected; they now throw `IllegalArgumentException` in Java and are refused again in the native bridge.
    * **Security:** Each venv gets `setuptools>=84.2.1` when its requirements are installed, instead of `setuptools<70` (69.5.1, CVE-2024-6345 and three more). Requirements are installed with pip's normal isolated builds; openai-whisper 20250625 builds that way. Existing venvs update once on the next `initialize()`.
    * **Security:** A CUDA or ROCm build of torch installs from the PyTorch index alone, without also consulting PyPI, so torch's dependencies cannot come from a higher version on the other index. The PyTorch index carries all of them.
    * **Security:** Input and output data files, used for payloads over 256 MB or when shared memory is unavailable, are created readable by their owner only (0600).

* **v3.3.1**
    * **Fix:** The `llm` extra loads models with `dtype=` instead of `torch_dtype=`, which transformers 4.57 reports as deprecated on every model load.
    * **Tests:** `TokenStreamer` is tested on the real transformers `TextIteratorStreamer` it extends, so a transformers upgrade that changes its internals fails CI. The soak test also runs `workers(2).threads(2)`. A test reads a worker's Arrow output with Arrow Java.
    * **Docs:** For PyTorch inference `threads(4)` in one ordinary 3.11 process matched `workers(4)` (634 vs 528 calls/s on an Apple M5) with a quarter of the memory (318 vs 1,269 MB), because PyTorch releases the GIL; free-threaded 3.14t is needed only when the task's time goes to Python code. The README says when to pick JPyRust, an in-process bridge or a Python service, and API.md lists the dependencies and JVM flag that Arrow Java needs.

* **v3.3.0**
    * **Feature:** `pythonVersion("3.14t")` downloads free-threaded CPython 3.14 (no GIL), so with `threads(n)` pure Python code also runs in parallel inside one worker process. On an Apple M5 one 3.14t process with `threads(4)` served 820 CPU-bound calls/s, against 922 for four processes with `workers(4)`.
    * **Feature:** A task that returns a pandas or Polars DataFrame or a pyarrow `Table` sends it as an Arrow IPC stream, which Java reads with Arrow Java. Before, a DataFrame failed to serialize. For 100,000 rows pyarrow writes it in about 1 ms and 3.3 MB, against 26 ms and 4.4 MB for `DataFrame.to_json`.
    * **Feature:** `threads(n)` (`jpyrust.threads`, `-Djpyrust.threads`) lets each worker process run n calls at once on Python threads that share its modules and loaded models, instead of one process per concurrent call. Work in C extensions that release the GIL runs in parallel (numpy: 2.4× with four threads on an Apple M5). A crash or timeout restarts the process for all its threads.
    * **Fix:** `llmBackend("mlx")` had no effect in 3.2.0: the worker did not pass the setting to the `llm` extra, which kept running on transformers. It now runs on mlx-lm, and the test checks the loaded model's backend.

* **v3.2.0**
    * **Feature:** Spring AI. With Spring AI 2.x on the classpath (Spring Boot 4) and `jpyrust.llm-model` set, the starter registers `JPyRustChatModel`, a `ChatModel` over the `llm` extra: `ChatClient` calls and streams answers from the Hugging Face model in the workers, and cancelling a stream stops generation. It backs off when another `ChatModel` is defined.
    * **Feature:** `llmBackend("mlx")` (`jpyrust.llm-backend`, `-Djpyrust.llm-backend`) runs the `llm` extra on Apple's mlx-lm instead of PyTorch MPS, Apple Silicon only. On an Apple M5 it generates 2× faster with SmolLM2-360M (153 vs 75 tokens/s) and 1.3× faster with Qwen2.5-1.5B (40 vs 31 tokens/s), with a later first token on the larger model, so `transformers` stays the default. mlx-lm is installed only when chosen.

* **v3.1.0**
    * **Performance:** Each call copies its input and output once instead of twice on the Java side. The native bridge reads the `byte[]` straight into shared memory (no temporary direct buffer) and builds the result array straight from shared memory. On an Apple M5 a 1 MB round trip drops from 151 µs to 80 µs and 64 KB from 27 µs to 16 µs (p50); 16 B calls are unchanged.
    * **Fix:** Calls from virtual threads (Java 21+) no longer pin their carrier thread while Python runs. `call`, `callAsync`, `callStream` and everything built on them wait for the worker on a platform thread, and streams use locks instead of `synchronized` (which pins on Java 21–23). Before, a few slow tasks could stall every other virtual thread, for example with `spring.threads.virtual.enabled=true`.
    * **Tests:** A soak test makes 500,000 calls with failures, worker crashes and abandoned streams mixed in, then closes the bridge under load, and fails if file descriptors, heap, worker memory, Python processes, shared memory or temp files grow. It runs weekly and on pull requests that change the bridge.
    * **Docs:** [BENCHMARKS.md](BENCHMARKS.md) also compares a raw socket server, gRPC and Jep (CPython inside the JVM). JPyRust is the fastest of the out-of-process options at every size measured; Jep, in-process, is 2–5× faster and gives up crash isolation.

* **v3.0.1**
    * **Performance:** The native libraries are built with link-time optimization, one codegen unit and stripped symbols: each is 33–43% smaller (Windows 9%), and the JAR goes from 2.7 MB to 2.2 MB. Benchmarks are unchanged.

* **v3.0.0**
    * **Upgrading from 2.x** — read these first (details in [Migrating to 3.0.0](COMPATIBILITY.md#migrating-to-300)):
        * **Python 3.11–3.12 use the 3.13+ pins.** The core requirements and the built-in extras pin `numpy` 2.3.5, torch 2.14.1, `pandas` 3.1.2 and current releases on every Python version, instead of `numpy` 1.26.4 and torch 2.2 on 3.11–3.12. Check tasks that run on 3.11–3.12 against `numpy` 2, torch 2.14 and `pandas` 3. Each instance reinstalls on its first `initialize()` after the upgrade.
        * **Internal classes left the public API.** `NativeLoader` and `JPyRustCli` moved to `com.jpyrust.internal`, `TaskProxy` is no longer public (use `TaskCalls.proxy(type, calls)`), and the empty `JPyRust` class is gone. `java -jar jpyrust.jar doctor` / `setup` / `version` work as before.
        * **The JAR is a named module.** `module com.jpyrust` exports only `com.jpyrust` and requires `java.net.http`; OpenTelemetry and the GraalVM SDK are optional. Nothing changes on the class path.

* **v2.5.0**
    * **Feature:** `TaskCalls` builds `proxy(...)`-style interfaces over your own call routing: implement `call`, `callAsync` and `callStream` and pass it to `TaskCalls.proxy(type, calls)`. `JPyRustBridge` and the Spring starter's `JPyRustTemplate` implement it, and `JPyRustTemplate.proxy(...)` now uses it. It replaces `TaskProxy.create(type, calls)`.
    * **Deprecated:** `NativeLoader`, `JPyRustCli`, `TaskProxy` (use `TaskCalls`) and the empty `JPyRust` class are internal and deprecated for removal; in 3.0.0 they move to `com.jpyrust.internal` (or, for `JPyRust`, go away). In 3.0.0 Python 3.11–3.12 also move to the 3.13+ pins (torch 2.14, `numpy` 2.3, `pandas` 3). See [Planned for 3.0.0](COMPATIBILITY.md#migrating-to-300).
    * **Fix:** GPU out-of-memory is recognized by the Python exception type (`torch.OutOfMemoryError` or `torch.cuda.OutOfMemoryError`) instead of by matching the message in the native bridge, so `GpuOutOfMemoryException` and the worker restart still happen when torch rewords its message. An MPS `RuntimeError` saying `MPS backend out of memory` is still treated as out of memory. The exception message is unchanged.
    * **Feature:** GraalVM native image registers interfaces passed to `proxy(...)` by itself when they have a `@Task` method, so applications no longer add reflection and proxy entries for them. A build-time feature in the JAR (`--features` in its `native-image.properties`) also registers the bridge's JNI access, which was listed in `reachability-metadata.json` before. Interfaces without `@Task` are still registered by the application. Native images need GraalVM for JDK 23 or later; CI also builds the examples with GraalVM 23. With the GraalVM Gradle plugin on a GraalVM that is not the latest release of its line, turn off its metadata repository (see [API.md](API.md#graalvm-native-image)).
    * **Fix:** `close()` lets each Python worker exit on its own (stdin is closed, then the worker is killed only if it is still running after 3 seconds) instead of killing it at once. Python now releases what it holds, so the `resource_tracker: There appear to be 1 leaked semaphore objects` warning no longer appears after a worker used `multiprocessing` locks, as `tqdm` does while a model downloads. Restarts after a timeout, crash or GPU out-of-memory still kill the worker right away.

* **v2.4.0**
    * **Feature:** GraalVM native image. The JAR carries native-image metadata for its natives, Python worker files and the JNI calls from the Rust bridge, so applications build with GraalVM 25's `native-image` without extra flags. Interfaces passed to `proxy(...)` are registered by the application. CI builds `examples/quickstart` as a native executable with GraalVM 25 on Linux and macOS and runs it with a real Python worker.

* **v2.3.0**
    * **Feature:** Alpine and other musl-based Linux on x86_64 and aarch64. The JAR carries `linux-x86_64-musl` and `linux-aarch64-musl` natives, picked when `/lib/ld-musl-*.so.1` exists, and `initialize()` downloads the python-build-standalone musl CPython, so the same code runs in `alpine` images with no extra setup. CI builds both natives in `rust:alpine` and runs the Java tests with a real worker in `alpine:3.22`.
    * **Feature:** The built-in extras (`vision`, `audio`, `ml`, `llm`) install on Python 3.13 and 3.14, with torch 2.14.1 and current releases of their packages; 3.11–3.12 keep their torch 2.2 pins. `torch("auto")` reads the torch pin for the Python version in use and knows the `cu129`, `cu130` and `cu132` builds, so on 3.13+ a CUDA 12.6–12.9 driver gets `cu126`.
    * **Feature:** OpenTelemetry tracing. With `opentelemetry-api` on the classpath (optional; JPyRust does not depend on it), `call`, `callAsync` and `callStream` create a client span and send its W3C `traceparent` to the worker, which runs the task in a server span under it when the `opentelemetry` package is installed, so Java and Python spans form one trace. `JPyRustTracing.use(openTelemetry)` picks a non-global instance such as Spring Boot's.
    * **Feature:** `bridge.proxy(MyTasks.class)` (and `JPyRustTemplate.proxy(...)`) implements a Java interface with tasks: methods map to the task of the same name or `@Task("NAME")`, take a `byte[]`, `String` or `NDArray` input and optional `args`, and return `void`, `byte[]`, `String`, `NDArray`, numbers or `boolean`, or a `CompletableFuture` or `Stream` of them. Unsupported signatures are rejected when the proxy is created.
    * **Feature:** `extras("llm")` with `llmModel(...)` serves a Hugging Face chat model from the worker on CUDA, MPS or CPU. The streaming task `LLM` takes a prompt or chat messages and yields the answer piece by piece; closing the stream stops generation. `jpyrust.llm-model` in the Spring starter, and `examples/llm-chat` relays it as Server-Sent Events.
    * **Feature:** `jpyrust.to_device(array, dtype=None, device=None)` moves a task's input array to `config["device"]` as a `torch` tensor without the `torch.from_numpy` read-only warning or an extra host copy, and returns a writable copy on `cpu`.
    * **Fix:** Streams, bridges and batchers that are dropped without `close()` are cleaned up when they are garbage-collected (`java.lang.ref.Cleaner`), with a warning: an unclosed stream is cancelled and returns its worker, an unclosed bridge stops its Python workers and async threads, and an unclosed batcher stops its timer thread. Before, the worker or processes stayed busy until the JVM exited. The native session no longer holds a strong JNI reference to the bridge, which had kept every bridge reachable.
    * **Feature:** `bridge.batcher(task)` builds a `Batcher` that collects `submit(NDArray)` calls into one array (stacked along a new first axis, up to `maxBatch` items or `maxWait`), runs the task once, and splits the result back to each caller's `CompletableFuture`. On an Apple M5 GPU an MLP served 15–18 times more requests per second than one call per request.

* **v2.2.0**
    * **Feature:** `devices("cuda:0", "cuda:1")` runs one worker per GPU: each worker gets its own `CUDA_VISIBLE_DEVICES`, so task code always uses `cuda:0`. `"cpu"` hides every GPU from a worker, and `"mps"` uses the Apple Silicon GPU.
    * **Feature:** `torch("auto" | "cpu" | "cu121" | ...)` chooses which torch build pip installs. `auto` reads the NVIDIA driver's CUDA version and picks the newest build published for the pinned torch version, or `cpu` on machines without a GPU (avoiding gigabytes of CUDA libraries).
    * **Feature:** Settings can be chosen when the application starts, without code changes: `-Djpyrust.python-version`, `-Djpyrust.torch`, `-Djpyrust.devices`, `-Djpyrust.workers`, or the matching `JPYRUST_*` environment variables. The Spring starter adds `jpyrust.torch` and `jpyrust.devices`.
    * **Feature:** The JAR is runnable: `java -jar jpyrust-<version>.jar doctor` reports the machine's GPU and recommended settings, `setup` provisions an instance ahead of time (for example in a Docker build).
    * **Feature:** CUDA and MPS out-of-memory errors throw `GpuOutOfMemoryException` (a `TaskFailedException`) and restart the worker to release GPU memory. `STATUS` and the health check include the GPU name and memory use (on Apple Silicon, the chip name and the memory MPS holds); `doctor` names the Apple chip.

* **v2.1.0**
    * **Behavior Change:** Windows downloads CPython 3.11.18 from python-build-standalone and builds a venv like macOS and Linux, instead of python.org's embeddable 3.11.9 plus a pip wheel. Existing Windows instance directories are reinstalled once on the next `initialize()`.
    * **Feature:** Streaming. A task that `yield`s can be read with `callStream(task, input, args)` as a `java.util.stream.Stream`; values arrive as they are produced, the worker waits for Java before producing the next one, and closing the stream stops the generator (its `finally` blocks run). The task timeout applies per value. `JPyRustTemplate.callStream` records one timer per stream, and `examples/spring-boot` serves a generator as Server-Sent Events. Calling a generator task with `call` now fails with a clear `TaskFailedException`.
    * **Feature:** `NDArray` sends typed, shaped arrays to Python and back: `bridge.call(task, NDArray.of(floats, 32, 128), args)` hands the task a `numpy.ndarray` and returns the array it produces. The wire format is NumPy's `.npy`, so there is no JSON or per-element encoding; float32, float64, int8/16/32/64, uint8 and bool are supported. Any task returning a `numpy.ndarray` now produces `.npy` bytes instead of failing JSON serialization.
    * **Feature:** `pythonVersion("3.12")` chooses the downloaded CPython: 3.11 (default), 3.12, 3.13 or 3.14 (`jpyrust.python-version` in the Spring starter). Changing it rebuilds the instance's venv. The core requirements pin `numpy` 1.26.4 on 3.11–3.12 and 2.3.5 on 3.13+; the built-in extras stay on 3.11–3.12 and fail fast on newer versions.

* **v2.0.1**
    * **Fix:** `jpyrust-spring-boot-starter` registers the `jpyRust` health indicator and the `jpyrust.calls` timer on Spring Boot 4. Boot 4 moved the health and metrics classes to new packages, so on 4.x both were silently skipped while calls still worked. The starter is now tested on Boot 3.2.1 and 4.2.0.
    * **Chore:** `windows-sys` 0.61, GitHub Actions updated, the unused `lazy_static` dependency removed. The examples and `demo-web` use Spring Boot 4.2.

* **v2.0.0**
    * **Upgrading from 1.x** — read these first:
        * **Built-in tasks are opt-in extras.** `vision` (YOLO, edge detection), `audio` (Whisper) and `ml` (TextBlob sentiment, regression). The default install is only `numpy`, so `ultralytics` (AGPL-3.0), `torch` and Whisper are not installed unless you call `extras("vision")` / `extras("audio")` / `extras("ml")`. Calling a built-in task without its extra fails with `Task YOLO requires extras("vision")`.
        * **Failures throw instead of returning `null` or an error string.** All failures are a `JPyRustException` (a `RuntimeException`): `TaskFailedException` (the Python task raised), `WorkerTimeoutException` (the task exceeded the timeout; the worker is restarted) and `WorkerCrashedException` (the worker died, e.g. a segfault). This covers `processImage`, `processAudio`, `processEdgeDetection`, `processNlp`, `processRegression` and `sendTask`. Calls before `initialize()` or after `close()` throw `IllegalStateException`, and `initialize()` throws if the Python worker fails to start. See *Errors & Timeouts* in the [README](../README.md).
        * **Python is downloaded on first run.** macOS and Linux no longer need `uv` or a system Python: the first `initialize()` downloads a portable CPython 3.11.18 (python-build-standalone) and verifies its SHA-256. Windows no longer bundles a ~400 MB Python in the JAR; it downloads python.org's embeddable Python 3.11.9 and a pinned `pip` wheel (both SHA-256 verified). Downloads are cached in `~/.jpyrust/cache` and shared across instances. Without network access, use `python(Path)`.
        * **The `plugins/` directory loader is removed.** It was never extracted from the JAR. Register tasks with `@task` and `moduleDir(...)`.
        * **YOLO `bbox` values are in the original image's pixel coordinates.** Images wider than 640 px were previously reported in the resized image's coordinates.
        * **Logs go through `System.Logger` (`com.jpyrust`)** instead of `System.out`/`System.err`. Native-loading and pip output are at `DEBUG`, hidden by default.
        * **Existing installs run `pip install` once more.** The `.installed` marker now stores the SHA-256 of the requirements, and a mismatch re-runs `pip install`.
        * **Maven Central coordinates.** Releases are published as `io.github.farmer0010:jpyrust` and `io.github.farmer0010:jpyrust-spring-boot-starter`. JitPack keeps `com.github.farmer0010:JPyRust`.
    * **Feature:** Call your own Python code. `@task` (from the `jpyrust` module) registers a function, `moduleDir(Path)` points the worker at your modules, `requirements(Path)` replaces the bundled dependency list, and `call(task, bytes, args)` / `call(task, text)` invoke it. Results come back as bytes, UTF-8 text or JSON.
    * **Feature:** `workers(n)` runs `n` Python processes behind one bridge; calls from different threads run in parallel, so CPU-bound Python is no longer serialized by one GIL. `callAsync(task, bytes, args)` returns a `CompletableFuture`.
    * **Feature:** `timeouts(startup, task)`, `model(path, confidence)` and `whisperModel(path)` configure the bridge before `initialize()`. The long `initialize(...)` overloads still work.
    * **Feature:** `python(Path)` builds the venv from an existing interpreter (`python -m venv --system-site-packages`) on every OS, for offline, intranet and container setups.
    * **Feature:** `JPyRustBridge` implements `AutoCloseable`.
    * **Feature:** `jpyrust-spring-boot-starter` configures the bridge from `jpyrust.*` properties, exposes `JPyRustTemplate`, records a Micrometer timer `jpyrust.calls` (tags `task`, `outcome`) and adds an Actuator health indicator.
    * **Feature:** `sendTask(taskType, metadata)` calls any registered task and returns its output as a UTF-8 string.
    * **Feature:** Audio transcription with OpenAI Whisper (`processAudio(data, length, sampleRate)`, `audio` extra), now on Windows too.
    * **Feature:** MPS (Metal) device on Apple Silicon, alongside CUDA and CPU.
    * **Perf:** Every call passes data through reusable shared-memory buffers that grow on demand (up to 256 MB) instead of files or per-call segments. On Apple M5 a 16 B round trip dropped from 0.22 ms to 0.016 ms and 1 MB from 0.67 ms to 0.19 ms (p50). Larger outputs fall back to a file, so there is no output size limit. On Linux, buffers are kept within half of the free `/dev/shm`, so Docker's 64 MB default no longer risks a crash.
    * **Fix:** Rust JNI entry points are wrapped in `catch_unwind`, so a native panic or JNI error becomes a Java exception instead of aborting the JVM. Closing during an in-flight call can no longer free native state underneath it.
    * **Fix:** Waiting on the Python worker actually times out (600 s startup, 300 s per task, configurable); a hung or dead worker is killed and respawned on the next call. The previous startup timeout never fired.
    * **Fix:** `modelPath`/`confidence`/Whisper model passed to `initialize(...)` are forwarded to Python; they were previously ignored.
    * **Fix:** The Python worker starts without `numpy`/`opencv`; only the tasks that need them fail. Windows dependency install failures make `initialize()` throw instead of being ignored.
    * **Fix (demo-web):** The image and webcam pages draw YOLO detections on a canvas. `/api/plugin/MATH_ADD` runs the `@task` module in `demo-web/python/tasks/`.
    * **Security:** Windows shared-memory mappings are restricted to the owning user and SYSTEM (`D:P(A;;GA;;;OW)(A;;GA;;;SY)`) instead of Everyone.
    * **Build:** `rust-bridge` is versioned with the library, and CI fails if `Cargo.toml` and `gradle.properties` disagree. The JAR carries `META-INF/THIRD_PARTY_NOTICES.md` for the statically linked Rust crates. Maven Central artifacts include sources and javadoc JARs and signed POMs.
    * **Docs:** JMH benchmarks against a persistent Python HTTP server ([BENCHMARKS.md](BENCHMARKS.md)), an [API reference](API.md), a [support matrix and versioning policy](COMPATIBILITY.md), and runnable `examples/quickstart` and `examples/spring-boot`.

* **v1.3.1**
    * **Linux/Docker Support:** `setupEmbeddedPython` detects the OS and uses the system `python3` on Linux instead of the Windows-only embedded distribution.
    * **Custom Parameters:** New `initialize(workDir, modelPath, confidence)` overload for custom AI model configuration.
    * **Backward Compatible:** Existing `initialize(workDir)` still works with defaults (`yolov8n.pt`, `0.5f`).

* **v1.3.0**
    * **Major Refactor:** Switched to Multi-Instance Architecture.
    * **Breaking Change:** Removed static methods; added Constructor-based instantiation.
    * **Feature:** Isolated working directories per instance (`~/.jpyrust/cam1`).

* **v1.2.0**
    * **Performance:** Restored Shared Memory (SHMEM) on Windows via Win32 API.
    * **Security:** Fixed `WinError 5` using custom Security Descriptors.

* **v1.1.0**
    * Initial Windows Support & File-based IPC fallback.
