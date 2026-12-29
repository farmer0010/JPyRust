# JPyRust User Guide

A hands-on guide to installing, initializing, and calling JPyRust from a Java application. For the architecture and benchmark numbers, see the [main README](../README.md). [한국어 가이드](GUIDE_KR.md).

## Table of Contents

- [Requirements](#requirements)
- [Installation](#installation)
- [Basic Usage](#basic-usage)
- [Initialization Options](#initialization-options)
- [Task Types](#task-types)
  - [YOLO Object Detection](#yolo-object-detection)
  - [Edge Detection](#edge-detection)
  - [NLP Sentiment Analysis](#nlp-sentiment-analysis)
  - [Linear Regression](#linear-regression)
- [Multi-Instance Usage](#multi-instance-usage)
- [Platform Notes](#platform-notes)
- [Preparing Python in a Docker Image](#preparing-python-in-a-docker-image)
- [Running in Containers and Kubernetes](#running-in-containers-and-kubernetes)
- [Running Workers on a GPU Server](#running-workers-on-a-gpu-server)
- [Running the Benchmark Yourself](#running-the-benchmark-yourself)
- [Debugging Python Tasks](#debugging-python-tasks)
- [Troubleshooting](#troubleshooting)

## Requirements

| Component | Requirement |
| :--- | :--- |
| Java | 17+ |
| Platform | Windows x86_64, macOS (Apple Silicon or Intel), Linux x86_64 or aarch64 (glibc or musl/Alpine); see [Compatibility](COMPATIBILITY.md) |
| Python | Nothing. JPyRust downloads a checksum-verified portable CPython (python-build-standalone, 3.12 by default, 3.11, 3.13 and 3.14 with `pythonVersion(...)`) on first run and builds an isolated venv from it, on Windows, macOS and Linux. Alpine (musl) is covered too. |
| Docker | Works on glibc and Alpine images; the first run downloads Python into the container unless it is [prepared in the image](#preparing-python-in-a-docker-image). |

## Installation

Add the dependency from Maven Central.

Gradle (`build.gradle.kts`):

```kotlin
dependencies {
    implementation("io.github.farmer0010:jpyrust:4.3.0")
    // Spring Boot: implementation("io.github.farmer0010:jpyrust-spring-boot-starter:4.3.0")
}
```

Maven (`pom.xml`):

```xml
<dependency>
    <groupId>io.github.farmer0010</groupId>
    <artifactId>jpyrust</artifactId>
    <version>4.3.0</version>
</dependency>
<!-- Spring Boot: artifactId jpyrust-spring-boot-starter -->
```

JitPack (`com.github.farmer0010.JPyRust:JPyRust:<tag>`) still serves every tag, but its JAR carries natives for Linux x86_64, macOS Apple Silicon and Windows x86_64 only. Use Maven Central on Linux aarch64, Alpine or an Intel Mac.

## Basic Usage

Write a Python function, register it as a task, and call it from Java:

```python
# python/tasks/text_tasks.py
from jpyrust import task

@task("WORD_COUNT")
def word_count(data: bytes, args: str):
    return {"words": len(data.decode("utf-8").split())}
```

```java
import com.jpyrust.JPyRustBridge;
import java.nio.file.Path;

public class TextService {
    public String countWords(String text) {
        try (JPyRustBridge bridge = new JPyRustBridge("text").moduleDir(Path.of("python/tasks"))) {
            bridge.initialize(); // provisions Python in ~/.jpyrust/text on the first run
            return bridge.call("WORD_COUNT", text); // {"words": 2}
        }
    }
}
```

In a real application, create the bridge once and reuse it; `initialize()` starts a Python worker that stays up until `close()`.

A few things worth calling out for first-time users:

- **`initialize()` is slow the first time, fast after that.** The first call per instance directory downloads a portable CPython, builds a venv and installs dependencies. This takes from several seconds to minutes depending on your network and the packages; each step is logged at INFO by the `com.jpyrust` logger. If `pip install` fails, the exception ends with the last lines of pip's output. Later runs reuse the environment via a `.installed` marker in `~/.jpyrust/<instanceId>/`.
- **Always call `close()`** (or use try-with-resources) when you're done with an instance, or the persistent Python worker process keeps running in the background.
- For arrays, streaming, typed calls and every option, see the [README Quick Start](../README.md#-quick-start) and the [API reference](API.md).
## Initialization Options

```java
// 1. Defaults: model=yolov8n.pt, confidence=0.5, work dir=~/.jpyrust/<instanceId>
bridge.initialize();

// 2. Custom work directory, default model/confidence
bridge.initialize("/var/lib/myapp/cam1");

// 3. Custom model + confidence threshold (v1.3.1+)
bridge.initialize("/var/lib/myapp/cam1", "custom_model.pt", 0.25f);

// 4. Full control, including the shared-memory session key
bridge.initialize("/var/lib/myapp/cam1", "custom_model.pt", 0.25f, "my-session-key");
```

`modelPath` is resolved by Ultralytics' `YOLO(...)` constructor on the Python side — an absolute path to a `.pt` file, or a model name it knows how to fetch. If the model fails to load, JPyRust doesn't crash — YOLO detection calls just return an empty detection list (`{"detections": []}`) instead of failing.

`initialize()` is idempotent per instance: calling it twice on the same `JPyRustBridge` object is a no-op after the first call.

## Task Types

These built-in tasks come from the first versions of JPyRust and need the `vision` or `ml` extras; new code should register its own tasks as in [Basic Usage](#basic-usage). Each task type has its own public method on `JPyRustBridge`. Internally they all go through the same native `executeTask` call — the persistent daemon dispatches by task name.

### YOLO Object Detection

```java
byte[] result = bridge.processImage(directBuffer, length, width, height, channels);
// -> {"detections": [{"bbox": [x, y, w, h], "label": "person", "score": 0.87}, ...]}
```

`processImage` expects an *encoded* image (JPEG/PNG bytes, e.g. what you'd read straight from a `.jpg` file), not a raw pixel buffer; it is decoded with OpenCV's `imdecode`, so `width`/`height`/`channels` are not used and can be `0`. The `ByteBuffer` must be direct (`ByteBuffer.allocateDirect(...)`), because the native side reads it by address.

There's also an overload that lets you supply your own request ID (useful for correlating logs/traces):

```java
byte[] result = bridge.processImage(directBuffer, length, width, height, channels, myRequestId);
```

### Edge Detection

Unlike `processImage`, this one *does* expect **raw pixel bytes** (not encoded JPEG/PNG) — `width`/`height`/`channels` describe how to interpret the buffer, and it runs a Canny edge filter via OpenCV, returning an encoded JPEG.

```java
byte[] jpegResult = bridge.processEdgeDetection(rawPixelBytes, width, height, channels);
```

### NLP Sentiment Analysis

Backed by `pandas`/`scikit-learn`/`TextBlob` on the Python side.

```java
String result = bridge.processNlp("This library saved me a ton of latency!");
// -> "POSITIVE (Polarity: 0.62)"
```

### Linear Regression

```java
String points = "[[1,2],[2,4],[3,6]]"; // [x, y] pairs
String result = bridge.processRegression(points);
// -> "Slope: 2.0000, Intercept: 0.0000"
```

## Multi-Instance Usage

Each `JPyRustBridge` instance is fully independent — its own Python daemon process, its own working directory, its own shared-memory session. This is the intended way to handle, e.g., multiple camera streams in parallel:

```java
JPyRustBridge cam1 = new JPyRustBridge("cam1");
JPyRustBridge cam2 = new JPyRustBridge("cam2");
cam1.initialize();
cam2.initialize();

// Both can be called concurrently from different threads —
// each owns its own daemon process and shared-memory segment.
```

Work directories default to `~/.jpyrust/<instanceId>`, so different `instanceId`s never collide even with the defaults.

## Platform Notes

- **Windows / macOS / Linux**: JPyRust downloads a portable CPython from python-build-standalone, verifies its SHA-256, caches it in `~/.jpyrust/cache` and builds a private venv (`~/.jpyrust/<instanceId>/venv`) from it. Nothing has to be installed beforehand. `pythonVersion("3.12")` and up pick a newer interpreter; changing it rebuilds the venv.
- **Docker**: glibc-based images work; the first `initialize()` downloads Python into the container unless you [prepare it in the image](#preparing-python-in-a-docker-image). Raise `--shm-size` for shared-memory buffers above Docker's 64 MB default (larger payloads fall back to files).
- The Maven Central JAR ships native libraries for seven platforms (macOS Apple Silicon and Intel, Linux x86_64 and aarch64 with glibc or musl, Windows x86_64), so you don't need to build anything yourself. On another platform, loading fails with a message that names the detected `os.name`/`os.arch` and the supported list.

## Preparing Python in a Docker Image

The first `initialize()` downloads CPython and installs the requirements with pip, which takes from seconds to minutes and needs network access. Run `setup` from the JPyRust JAR while building the image, so containers start with everything in place:

```dockerfile
FROM eclipse-temurin:21-jre
RUN useradd --create-home app
ADD --chmod=644 https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.3.0/jpyrust-4.3.0.jar /opt/jpyrust.jar
USER app
RUN java -jar /opt/jpyrust.jar setup --instance app --extras ml
COPY --chown=app app.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

The application then initializes with the same settings: `new JPyRustBridge("app").extras("ml").initialize()`, or `jpyrust.instance-id=app` and `jpyrust.extras=ml` with the Spring Boot starter. Built this way, a container with `--network none` was ready in 0.5 s; the image grew by about 160 MB for Python and 420 MB for the `ml` venv.

- **Use the same settings.** The venv is reused only when the instance directory, Python version (or `--python`), torch build, extras in the same order and requirements file match the application's. Otherwise the first `initialize()` installs again, which fails in a container without network.
- **Use the same user.** Python and the venv go under the build user's `~/.jpyrust`, so run `setup` as the user that runs the application.
- **Use the same JPyRust version** as the application's dependency. Another version can bundle different requirements and install again.
- **Your own tasks:** pass `--module-dir` and `--requirements` the way the application sets `moduleDir(...)` and `requirements(...)`.
- **Model files are not included.** The built-in tasks download weights on first use (YOLO and Whisper weights, Hugging Face models for `llm`). Copy them into the image or mount them as a volume.

## Running in Containers and Kubernetes

Prepare Python in the image as above, then check these four things.

**Arbitrary UIDs and read-only root filesystems.** JPyRust keeps Python under `~/.jpyrust`, where `~` is the JVM's `user.home`. For a UID with no entry in `/etc/passwd`, as OpenShift assigns, `user.home` becomes `/` and `initialize()` fails with `AccessDeniedException: /.jpyrust`. Pin the directory and make it group-writable, since such a UID runs in group 0:

```dockerfile
FROM eclipse-temurin:21-jre
ADD --chmod=644 https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.3.0/jpyrust-4.3.0.jar /opt/jpyrust.jar
ENV JAVA_TOOL_OPTIONS="-Duser.home=/opt/jpyrust-home"
RUN java -jar /opt/jpyrust.jar setup --instance app --extras ml \
    && chgrp -R 0 /opt/jpyrust-home && chmod -R g=u /opt/jpyrust-home
COPY app.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

Run this way with `--user 12345:0 --network none`, a bridge was ready in under 0.1 s. `initialize()` still writes at runtime: it refreshes the worker scripts in the instance directory next to the venv, records shared-memory segments in `~/.jpyrust/shm`, and extracts the native library to `java.io.tmpdir`, which must allow execution. With `readOnlyRootFilesystem: true`, give the pod an `emptyDir` for `/opt/jpyrust-home`, filled from the image by an init container, and one for `/tmp`:

```yaml
initContainers:
  - name: jpyrust-home
    image: your-image
    command: ["sh", "-c", "cp -R /opt/jpyrust-home/. /seed/"]
    volumeMounts:
      - { name: jpyrust-home, mountPath: /seed }
containers:
  - name: app
    image: your-image
    securityContext: { readOnlyRootFilesystem: true }
    volumeMounts:
      - { name: jpyrust-home, mountPath: /opt/jpyrust-home }
      - { name: tmp, mountPath: /tmp }
volumes:
  - { name: jpyrust-home, emptyDir: {} }
  - { name: tmp, emptyDir: {} }
```

The volume must sit at the same path as in the image, because the venv refers to its own absolute path. Use `cp -R`, not `cp -a`: preserving the volume root's timestamps fails for a non-root user and makes the init container exit with an error.

**Shared memory.** Calls pass data through `/dev/shm`, which is 64 MB in Docker and in a Kubernetes pod by default. A buffer can use at most half of the free space, so larger payloads go through files and get slower. Raise it with `docker run --shm-size=1g`, or in Kubernetes:

```yaml
containers:
  - volumeMounts:
      - { name: dshm, mountPath: /dev/shm }
volumes:
  - name: dshm
    emptyDir: { medium: Memory, sizeLimit: 1Gi }
```

A memory-backed `emptyDir` counts against the container's memory limit.

**Probes.** With the Spring Boot starter and Actuator, `/actuator/health` has a `jpyRust` component. It sends `STATUS` to a free worker; when every worker is busy it reports `all workers busy` and stays UP instead of waiting, so a loaded pod is not restarted. Put it in the readiness group and leave liveness to the JVM:

```properties
management.endpoint.health.probes.enabled=true
management.endpoint.health.group.readiness.include=readinessState,jpyRust
jpyrust.queue-timeout=2s
```

With `queue-timeout`, a call that finds every worker busy for 2 s throws `WorkerBusyException`; answer it with HTTP 503 so clients retry instead of requests piling up. Both come after 4.3.0: in 4.3.0 the health check waits for a free worker and `queue-timeout` does not exist. If Python is not prepared in the image, the first `initialize()` installs it while the application starts, so give the pod a `startupProbe` with room for that (minutes with torch).

**Sizing.** Each of `workers(n)` is a Python process with its own copy of the imported packages and models, so memory is roughly n times one worker's resident size. Measure one worker before setting the limit. The Micrometer gauges `jpyrust.workers` (`state=idle|busy`) and `jpyrust.calls.waiting` show whether n is too small.

## Running Workers on a GPU Server

Remote workers (experimental) let the application run on your laptop or an ordinary server while the Python tasks run on a machine with a GPU that you can reach over SSH. The agent on the GPU server is the same JAR as the library; the connection goes through an SSH tunnel, which does the encryption and the login.

**1. On the GPU server**, with Java 17 or later, put your task modules in a directory (here `tasks/`) and start the agent. Keep the token in a file only you can read:

```bash
curl -fLO https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.3.0/jpyrust-4.3.0.jar
umask 077 && openssl rand -hex 24 > ~/.jpyrust-agent-token
JPYRUST_AGENT_TOKEN=$(cat ~/.jpyrust-agent-token) \
  java -jar jpyrust-4.3.0.jar agent --instance detector --module-dir tasks --extras vision --torch auto --workers 2
```

The first start downloads Python and installs the packages, as `setup` does; it prints `Agent listening on /127.0.0.1:7070` when it is ready. Run it inside `tmux` so it survives the SSH session, or as a systemd service:

```ini
# /etc/systemd/system/jpyrust-agent.service
[Service]
User=you
WorkingDirectory=/home/you/app
EnvironmentFile=/home/you/.jpyrust-agent.env
ExecStart=/usr/bin/java -jar /home/you/app/jpyrust-4.3.0.jar agent --instance detector --module-dir tasks --extras vision --torch auto --workers 2
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

with `JPYRUST_AGENT_TOKEN=...` in `~/.jpyrust-agent.env` (mode 600), then `sudo systemctl enable --now jpyrust-agent`.

**2. On your machine**, forward the port. `ServerAliveInterval` makes SSH notice a dead connection within about a minute, and `ExitOnForwardFailure` stops it when the local port is taken:

```bash
ssh -N -o ServerAliveInterval=15 -o ServerAliveCountMax=3 -o ExitOnForwardFailure=yes \
    -L 7070:127.0.0.1:7070 you@gpu-server
```

**3. In the application**, copy the token from the server into `JPYRUST_REMOTE_TOKEN` and connect to the local end of the tunnel:

```java
try (JPyRustBridge bridge = new JPyRustBridge("detector")
        .remote("127.0.0.1:7070", System.getenv("JPYRUST_REMOTE_TOKEN"))) {
    bridge.initialize();
    byte[] boxes = bridge.call("DETECT", image, "");
}
```

or with the Spring Boot starter, `jpyrust.remote=127.0.0.1:7070` and `jpyrust.remote-token=${JPYRUST_REMOTE_TOKEN}`.

- **Use the same JPyRust version on both sides.** The agent refuses a client that speaks another protocol version.
- **Keep the tasks on the server.** The agent imports the task modules and installs the requirements; the client only needs task names.
- **Send less.** Every call crosses the network twice. Keep large intermediate arrays on the server with `put` and `callRef`, and `fetch` only what the application needs.
- **Compress on a slow link.** Below about 50 Mbit/s, `remoteCompression(true)` (starter: `jpyrust.remote-compression=true`) makes text, JSON and images cross faster: 1 MB of JSON came back 3.2× faster at 10 Mbit/s. On a fast link leave it off; it costs CPU time on both sides ([measurements](BENCHMARKS.md#compressing-remote-calls-on-a-slow-link-experiment-e3)).
- **`Could not reach the agent`**: the tunnel is not running, or the agent has not finished starting. **`wrong token`**: the client's token differs from the agent's. **`No reply from the agent`** (`WorkerTimeoutException`): the agent stopped answering; check the tunnel and the agent's log, and give the client the same `timeouts(...)` as the agent when tasks run long.

## Running the Benchmark Yourself

The benchmarks are JMH runs against real Python workers, no mocks or hardcoded numbers:

```bash
./gradlew :benchmarks:jmh                                   # about 7 minutes; results in benchmarks/build/results/jmh/results.json
./gradlew :benchmarks:jmh -PjmhIncludes=CallLatencyBenchmark   # one benchmark class
```

[BENCHMARKS.md](BENCHMARKS.md) lists what each one measures, the numbers on an Apple M5, and how to add Jep for the in-process comparison.

## Debugging Python Tasks

Tasks run in a separate Python process, so a Java debugger does not stop in them. Attach a Python debugger to the worker with [debugpy](https://github.com/microsoft/debugpy): add `debugpy` to your requirements and start it when the module loads, only when an environment variable asks for it.

```python
import os

from jpyrust import task

if os.environ.get("JPYRUST_DEBUGPY"):
    import debugpy

    debugpy.listen(("127.0.0.1", int(os.environ["JPYRUST_DEBUGPY"])))
```

Start the application with `JPYRUST_DEBUGPY=5678` (the worker inherits the JVM's environment), then attach from VS Code with a launch configuration like this one, or from any other client of the Debug Adapter Protocol, and set breakpoints in the task file.

```json
{ "name": "Attach to JPyRust worker", "type": "debugpy", "request": "attach", "connect": { "host": "127.0.0.1", "port": 5678 } }
```

- **Raise the task timeout.** While a breakpoint holds a call, the call's timeout keeps running, and when it expires the worker is killed. Use a long one while debugging:

```java
new JPyRustBridge("app")
        .requirements(Path.of("requirements.txt"))
        .moduleDir(Path.of("tasks"))
        .timeouts(Duration.ofMinutes(10), Duration.ofHours(1));
```

- **Use one worker.** Each worker process imports the module and would listen on the same port, so keep `workers(1)` (the default).
- **`Address already in use` at the next start** means a debugpy adapter from the previous run is still holding the port; it can outlive the worker when a debugger was attached as the worker stopped. End that `debugpy/adapter` process or pick another port.
- debugpy warns about frozen modules on stderr; that does not affect breakpoints in your files, and `PYDEVD_DISABLE_FILE_VALIDATION=1` silences it.

## Troubleshooting

See the **Configuration & Troubleshooting** section in the [main README](../README.md) for the common failure modes (native library not found, Windows shared-memory permissions, Python dependency issues) and their fixes.
