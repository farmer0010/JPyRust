package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class TracingTest {

    // Python spans are written one per line: name trace span parent kind error
    private static final String TASKS = String.join("\n",
            "import os",
            "from opentelemetry import trace",
            "from opentelemetry.sdk.trace import TracerProvider",
            "from opentelemetry.sdk.trace.export import SimpleSpanProcessor, SpanExporter, SpanExportResult",
            "from jpyrust import task",
            "",
            "SPANS = os.path.join(os.path.dirname(__file__), 'spans.txt')",
            "",
            "",
            "class FileExporter(SpanExporter):",
            "    def export(self, spans):",
            "        with open(SPANS, 'a') as f:",
            "            for s in spans:",
            "                parent = format(s.parent.span_id, '016x') if s.parent else '-'",
            "                f.write(f\"{s.name} {s.context.trace_id:032x} {s.context.span_id:016x} {parent} \"",
            "                        f\"{s.kind.name} {not s.status.is_ok}\\n\")",
            "        return SpanExportResult.SUCCESS",
            "",
            "",
            "provider = TracerProvider()",
            "provider.add_span_processor(SimpleSpanProcessor(FileExporter()))",
            "trace.set_tracer_provider(provider)",
            "tracer = trace.get_tracer('tasks')",
            "",
            "",
            "@task('ECHO')",
            "def echo(data, args):",
            "    with tracer.start_as_current_span('inner'):",
            "        return args",
            "",
            "",
            "@task('FAIL')",
            "def fail(data, args):",
            "    raise ValueError('traced failure')",
            "",
            "",
            "@task('WORDS')",
            "def words(data, args):",
            "    yield from data.decode().split()",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static Path spans;
    static InMemorySpanExporter exporter;
    static OpenTelemetrySdk otel;
    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        exporter = InMemorySpanExporter.create();
        otel = OpenTelemetrySdk.builder()
                .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build())
                .build();
        JPyRustTracing.use(otel);
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("traced_tasks.py"), TASKS);
        spans = modules.resolve("spans.txt");
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "opentelemetry-sdk==1.45.2\n");
        bridge = new JPyRustBridge("tracing_test").requirements(requirements).moduleDir(modules).workers(2);
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
        JPyRustTracing.use(null);
        otel.close();
    }

    @BeforeEach
    void reset() throws Exception {
        exporter.reset();
        Files.deleteIfExists(spans);
    }

    @Test
    public void pythonSpansContinueTheJavaTrace() throws Exception {
        String args = inRequest(() -> new String(bridge.call("ECHO", new byte[0], "a b")));
        assertEquals("a b", args, "the traceparent must not reach the task's args");

        SpanData request = javaSpan("request");
        SpanData client = javaSpan("jpyrust ECHO");
        assertEquals(SpanKind.CLIENT, client.getKind());
        assertEquals(request.getSpanId(), client.getParentSpanId());

        String[] server = pythonSpan("ECHO");
        String[] inner = pythonSpan("inner");
        assertEquals(List.of(request.getTraceId(), client.getSpanId(), "SERVER"), List.of(server[1], server[3], server[4]));
        assertEquals(List.of(request.getTraceId(), server[2]), List.of(inner[1], inner[3]));
    }

    @Test
    public void asyncCallsKeepTheCallersContext() throws Exception {
        inRequest(() -> bridge.callAsync("ECHO", new byte[0], "").join());
        assertEquals(javaSpan("request").getSpanId(), javaSpan("jpyrust ECHO").getParentSpanId());
        assertEquals(javaSpan("jpyrust ECHO").getSpanId(), pythonSpan("ECHO")[3]);
    }

    @Test
    public void failuresMarkBothSides() throws Exception {
        assertThrows(TaskFailedException.class, () -> inRequest(() -> bridge.call("FAIL", new byte[0], "")));
        assertEquals(StatusCode.ERROR, javaSpan("jpyrust FAIL").getStatus().getStatusCode());
        assertEquals("True", pythonSpan("FAIL")[5]);
    }

    @Test
    public void aStreamIsOneSpanOnEachSide() throws Exception {
        List<String> words = inRequest(() -> {
            try (Stream<String> stream = bridge.callStream("WORDS", "one two three")) {
                return stream.toList();
            }
        });
        assertEquals(List.of("one", "two", "three"), words);
        assertEquals(javaSpan("jpyrust WORDS").getSpanId(), pythonSpan("WORDS")[3]);
    }

    private static <T> T inRequest(Supplier<T> call) {
        Span request = otel.getTracer("test").spanBuilder("request").startSpan();
        try (Scope ignored = request.makeCurrent()) {
            return call.get();
        } finally {
            request.end();
        }
    }

    private static SpanData javaSpan(String name) {
        return exporter.getFinishedSpanItems().stream().filter(span -> span.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no Java span " + name + " in " + exporter.getFinishedSpanItems()));
    }

    private static String[] pythonSpan(String name) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (Files.exists(spans)) {
                for (String line : Files.readAllLines(spans)) {
                    String[] fields = line.split(" ");
                    if (fields[0].equals(name)) {
                        return fields;
                    }
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no Python span " + name + (Files.exists(spans) ? " in " + Files.readString(spans) : ""));
    }
}
