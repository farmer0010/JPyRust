# native-smoke

Runs the bridge paths the quickstart does not: a line the worker writes to stderr reaching the `com.jpyrust` logger (Rust calls back into Java from its own thread), an array kept in shared memory, a call, a stream and an array reference through a remote agent on loopback, a full stream, a stream closed early, a Python exception, a task timeout with worker restart, a worker crash, a GPU out-of-memory error and `close()`. CI builds it as a GraalVM native image and runs it, then runs it on the GraalVM JVM with the native-image agent and checks that every JNI access the agent recorded is registered by the JAR's native-image feature.

```bash
./gradlew :examples:native-smoke:run
./gradlew :examples:native-smoke:nativeCompile && (cd examples/native-smoke && ./build/native/nativeCompile/native-smoke)
```
