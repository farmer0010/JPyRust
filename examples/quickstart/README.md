# Quickstart

Calls Python functions from a plain Java program: numpy arrays sent as `NDArray` and returned typed, CPU-bound calls spread over four worker processes, and a Python exception surfacing as `TaskFailedException`.

```bash
make native                               # from the repository root, once
./gradlew :examples:quickstart:run
```

The first run downloads Python and installs numpy into `~/.jpyrust/quickstart`; later runs start in about a second.

- `python/tasks/stats.py` registers four tasks with `@task`; `STATS` and `SMOOTH` receive a `numpy.ndarray`.
- `python/requirements.txt` is the worker environment.
- `src/main/java/example/Quickstart.java` configures the bridge and calls the tasks.

## Native image

With GraalVM 23 or later (`GRAALVM_HOME` set), the same program builds into a native executable:

```bash
./gradlew :examples:quickstart:nativeCompile
cd examples/quickstart && ./build/native/nativeCompile/quickstart
```

JPyRust's own metadata comes with its JAR, and its build-time feature registers `Stats` for `proxy(...)` because it has a `@Task` method, so the example has no native-image configuration of its own.
