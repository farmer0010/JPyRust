# native-smoke

Runs the bridge paths the quickstart does not: a full stream, a stream closed early, a Python exception, a task timeout with worker restart, a worker crash, a GPU out-of-memory error and `close()`. CI builds it as a GraalVM native image and runs it, then runs it on the GraalVM JVM with the native-image agent and checks that every JNI access the agent recorded is registered in the bundled `reachability-metadata.json`.

```bash
./gradlew :examples:native-smoke:run
./gradlew :examples:native-smoke:nativeCompile && (cd examples/native-smoke && ./build/native/nativeCompile/native-smoke)
```
