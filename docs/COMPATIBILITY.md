# Compatibility and Versioning

## Support matrix

| Component | Supported | Tested in CI |
| --- | --- | --- |
| JDK | 17 or newer | Temurin 17 |
| Spring Boot (`jpyrust-spring-boot-starter`) | 3.2 or newer, including 4.x | 3.2.1 and 4.2.0, with a real Python worker |
| Linux x86_64 (glibc) | Yes | `ubuntu-latest`, with a real Python worker |
| Linux aarch64 (glibc) | Yes | `ubuntu-24.04-arm`, with a real Python worker |
| macOS Apple Silicon | Yes | `macos-latest`, with a real Python worker |
| macOS Intel | Yes | Built only (cross-compiled, no Intel runner) |
| Windows x86_64 | Yes | `windows-latest`, with a real Python worker and the full `vision`/`audio`/`ml` install |
| Linux musl (Alpine) x86_64 and aarch64 | Yes, detected from `/lib/ld-musl-*.so.1`; Python is the python-build-standalone musl build | `java-api` tests with a real Python worker in `alpine:3.22` on both architectures |
| Python (downloaded) | CPython 3.11.18, 3.12.16 (default), 3.13.18 or 3.14.10 via `pythonVersion(...)`, on every OS | 3.12 in every Java test job; switching 3.12 → 3.13 → 3.14 in every Java test job |
| Built-in extras (`vision`, `audio`, `ml`, `llm`) | Python 3.11–3.14, all with torch 2.14; every pin resolves to wheels on macOS arm64, Linux x86_64/aarch64 and Windows x86_64 | 3.11, full install on Windows; 3.11–3.14 installed and run on Apple Silicon |
| NVIDIA GPUs (`devices`, `torch`) | Linux and Windows x86_64 with an NVIDIA driver; torch builds from download.pytorch.org | Not tested: CI has no GPU runners. Device pinning, OOM handling and the `cpu` torch build are tested on CPU |
| Python (`python(Path)`) | 3.12 tested; other CPython 3.x with `venv` and `pip` should work, and the built-in extras choose their pins from the interpreter's version | Windows job (setup-python 3.12) |

The JitPack build carries natives for Linux x86_64, macOS Apple Silicon and Windows x86_64. The JAR attached to each GitHub Release and the Maven Central artifact carry all seven, including the two musl builds.

## Versioning

JPyRust follows [Semantic Versioning](https://semver.org/) from 2.0.0.

The public API is:

* the public classes and methods in `com.jpyrust` (`JPyRustBridge`, `NDArray` and the exception classes),
* the Python `jpyrust` module (`task`, `config`),
* the `jpyrust.*` system properties, `JPYRUST_*` environment variables and the `doctor` / `setup` / `version` commands,
* the task contract: `(data: bytes | numpy.ndarray, args: str)` in, `bytes`/`str`/`numpy.ndarray`/JSON-serializable out (or a generator of those for `callStream`), with arrays as NumPy `.npy` buffers,
* the names and behavior of the built-in extras and their tasks.

The wire protocol between the native library and `ai_worker.py`, the layout of `~/.jpyrust`, the `com.jpyrust.internal` package and `runPythonRaw` are internal and can change in any release.

| Change | Version bump |
| --- | --- |
| Removing or renaming public API, changing an exception type, changing a default that alters results | Major |
| New methods, extras or options with unchanged defaults | Minor |
| Bug fixes, dependency pins, performance | Patch |

Every release lists behavior changes first in [CHANGELOG.md](CHANGELOG.md). Deprecated API keeps working for at least one minor release before removal in the next major.

## Deprecated in 4.6.0

These still work in 4.x, print a `[removal]` warning when compiled, and are removed in 5.0.

| Deprecated | Use instead |
| --- | --- |
| `initialize(workDir, modelPath, confidence)` and the overloads that add `memoryKey` and `whisperModelPath` | `model(modelPath, confidence)`, `whisperModel(path)`, then `initialize(workDir)`; the shared-memory key is chosen automatically |
| `processImage(data, length, width, height, channels[, requestId])` | `call("YOLO", imageBytes, width + " " + height + " " + channels)` |
| `processAudio(data, length, sampleRate)` | `call("WHISPER", wavBytes, String.valueOf(sampleRate))` |
| `processEdgeDetection(pixels, width, height, channels)` | `call("EDGE_DETECT", pixels, width + " " + height + " " + channels)` |
| `processNlp(text)` | `call("NLP_TEXTBLOB", text)` |
| `processRegression(jsonPoints)` | `call("REGRESSION", jsonPoints)` |
| `sendTask(task, metadata)` | `new String(call(task, new byte[0], metadata), UTF_8)`, or `statusIfIdle()` for `STATUS` |
| `runPythonRaw(...)` | `call(...)` on a running worker |
| `log(level, message)` | nothing: the native library calls it to forward log lines, and in 5.0 it is no longer public. Configure the `com.jpyrust` logger. |

The built-in tasks themselves (`YOLO`, `WHISPER`, `EDGE_DETECT`, `NLP_TEXTBLOB`, `REGRESSION`) and their extras stay.

## Migrating to 4.0.0

4.0.0 downloads CPython 3.12 instead of 3.11 when `pythonVersion(...)` is not set. The Java API, the pins and the task contract are unchanged.

* **Each instance rebuilds its venv once.** The first `initialize()` after the upgrade downloads CPython 3.12 (about 80 MB, once per machine) and reinstalls the requirements. In a container, rebuild the image with `setup` from the new JAR ([guide](GUIDE.md#preparing-python-in-a-docker-image)).
* **Check task code against Python 3.12.** 3.12 removed `distutils`, `imp`, `asynchat`, `asyncore` and `smtpd`, and packages pinned in your own requirements need 3.12 wheels.
* **To stay on 3.11**, set `pythonVersion("3.11")`, `jpyrust.python-version: 3.11` or `JPYRUST_PYTHON_VERSION=3.11`. 3.11 remains supported with the same pins until its end of life in October 2027.

## Migrating to 3.0.0

3.0.0 takes the internal classes out of the public API and gives every Python version the same pins.

### One set of pins for every Python version

The core requirements and the built-in extras pin the same versions on Python 3.11–3.14: `numpy` 2.4.6, torch 2.14.1, `pandas` 3.1.2 and current releases of the other packages. 2.x pinned `numpy` 1.26.4, torch 2.2 and older packages on 3.11–3.12.

On 3.11–3.12 this moves task code from `numpy` 1 to 2, torch 2.2 to 2.14 and `pandas` 2 to 3, so check your tasks against those releases first. The requirements hash changes, so each instance reinstalls on its first `initialize()` after the upgrade. Your own requirements files can still pin per Python version with `python_version` markers, and `torch("auto")` reads them.

### Internal classes leave the public API

| Class | In 3.0.0 | Use instead |
| --- | --- | --- |
| `NativeLoader` | Moved to `com.jpyrust.internal` | Nothing: `JPyRustBridge` loads the native library |
| `JPyRustCli` | Moved to `com.jpyrust.internal`; the JAR's `Main-Class` follows | `java -jar jpyrust.jar doctor` / `setup` / `version`, unchanged |
| `TaskProxy` | No longer public | `TaskCalls.proxy(type, calls)`; a `TaskProxy.Calls` implementation implements `TaskCalls` instead |
| `JPyRust` | Removed | Nothing (it was empty) |

The JAR is a named module, `com.jpyrust`, that exports only `com.jpyrust`. On the module path `com.jpyrust.internal` cannot be read; on the class path its classes are public but internal and can change in any release. The module requires `java.net.http`; OpenTelemetry and the GraalVM SDK stay optional (`requires static`).

`JPyRustBridge`, `NDArray`, `Task`, `TaskCalls`, `Batcher`, `JPyRustTracing` and the exception classes stay in `com.jpyrust`. `JPyRustBridge` and the exception classes cannot move anyway: the Rust bridge reaches them by name over JNI.

