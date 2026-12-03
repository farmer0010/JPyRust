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

With GraalVM 25 (`GRAALVM_HOME` set), the same program builds into a native executable:

```bash
./gradlew :examples:quickstart:nativeCompile
cd examples/quickstart && ./build/native/nativeCompile/quickstart
```

JPyRust's own metadata comes with its JAR. The application registers the interface it passes to `proxy(...)`: see `src/main/resources/META-INF/native-image/example/quickstart/`.
