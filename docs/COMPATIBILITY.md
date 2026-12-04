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
| Python (downloaded) | CPython 3.11.18 (default), 3.12.16, 3.13.18 or 3.14.10 via `pythonVersion(...)`, on every OS | 3.11 in every Java test job; switching 3.12 → 3.13 → 3.14 in every Java test job |
| Built-in extras (`vision`, `audio`, `ml`, `llm`) | Python 3.11–3.12 (torch 2.2) and 3.13–3.14 (torch 2.14); every pinned set resolves to wheels on macOS arm64, Linux x86_64/aarch64 and Windows x86_64 | 3.11, full install on Windows; 3.13 and 3.14 installed and run on Apple Silicon |
| NVIDIA GPUs (`devices`, `torch`) | Linux and Windows x86_64 with an NVIDIA driver; torch builds from download.pytorch.org | Not tested: CI has no GPU runners. Device pinning, OOM handling and the `cpu` torch build are tested on CPU |
| Python (`python(Path)`) | 3.11 tested; other CPython 3.x with `venv` and `pip` should work, and the built-in extras choose their pins from the interpreter's version | Windows job (setup-python 3.11) |

The JitPack build carries natives for Linux x86_64, macOS Apple Silicon and Windows x86_64. The JAR attached to each GitHub Release and the Maven Central artifact carry all seven, including the two musl builds.

## Versioning

JPyRust follows [Semantic Versioning](https://semver.org/) from 2.0.0.

The public API is:

* the public classes and methods in `com.jpyrust` (`JPyRustBridge`, `NDArray` and the exception classes),
* the Python `jpyrust` module (`task`, `config`),
* the `jpyrust.*` system properties, `JPYRUST_*` environment variables and the `doctor` / `setup` / `version` commands,
* the task contract: `(data: bytes | numpy.ndarray, args: str)` in, `bytes`/`str`/`numpy.ndarray`/JSON-serializable out (or a generator of those for `callStream`), with arrays as NumPy `.npy` buffers,
* the names and behavior of the built-in extras and their tasks.

The wire protocol between the native library and `ai_worker.py`, the layout of `~/.jpyrust`, `NativeLoader` and `runPythonRaw` are internal and can change in any release.

| Change | Version bump |
| --- | --- |
| Removing or renaming public API, changing an exception type, changing a default that alters results | Major |
| New methods, extras or options with unchanged defaults | Minor |
| Bug fixes, dependency pins, performance | Patch |

Every release lists behavior changes first in [CHANGELOG.md](CHANGELOG.md). Deprecated API keeps working for at least one minor release before removal in the next major.

## Planned for 3.0.0

3.0.0 has no date yet. These changes break compatibility, so they wait for it; 2.x only announces them.

### One set of pins for every Python version

The core requirements and the built-in extras pin `numpy` 1.26.4, torch 2.2 and older packages on Python 3.11–3.12, and `numpy` 2.3.5, torch 2.14.1 and current releases on 3.13+. In 3.0.0 every Python version uses the 3.13+ pins. Each of them publishes wheels (or is pure Python) for CPython 3.11 and 3.12 on macOS arm64, Linux x86_64/aarch64 and Windows x86_64.

On 3.11–3.12 this moves task code from `numpy` 1 to 2, torch 2.2 to 2.14 and `pandas` 2 to 3, so check your tasks against those releases first. The requirements hash changes, so each instance reinstalls on its first `initialize()` after the upgrade.

### Internal classes leave `com.jpyrust`

These public classes are internal and are deprecated for removal from 2.5.0. In 3.0.0 they move to `com.jpyrust.internal`, and a `module-info.java` exports only `com.jpyrust`.

| Class | Used by | Plan |
| --- | --- | --- |
| `NativeLoader` | `JPyRustBridge`, `JPyRustCli` | Moves to `com.jpyrust.internal` |
| `JPyRustCli` | the JAR's `Main-Class` (`java -jar jpyrust.jar doctor`) | Moves; the manifest follows, so the commands do not change |
| `JPyRust` | nothing (empty class) | Removed |
| `TaskProxy` | `JPyRustBridge.proxy`, and `JPyRustTemplate.proxy` in the Spring Boot starter | See below |

`JPyRustBridge`, `NDArray`, `Task`, `Batcher`, `JPyRustTracing` and the exception classes stay. `JPyRustBridge` and the exception classes cannot move anyway: the Rust bridge reaches them by name over JNI.

The starter's `JPyRustTemplate.proxy(type)` calls `TaskProxy.create(type, calls)` with a `TaskProxy.Calls` that routes `call`, `callAsync` and `callStream` through the template, so proxied calls get its Micrometer timers. Two ways to keep that working:

1. Move `TaskProxy` to `com.jpyrust.internal` and export the package only to the starter (`exports com.jpyrust.internal to <starter module>`). Nothing new is public, but the starter needs a module name, and on the class path, where most applications run, the class stays reachable.
2. Keep a small public entry point for it in `com.jpyrust`: the `Calls` interface and a `proxy(Class<T>, Calls)` factory. The starter uses only public API, and other integrations can build proxies over their own call routing, at the cost of two public types to keep stable.

The baseline of the API compatibility check moves to 3.0.0 with the release.

