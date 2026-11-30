package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

public class TracingUnitTest {

    @AfterEach
    void reset() {
        JPyRustTracing.use(null);
    }

    @Test
    public void withoutAnSdkTheCallersTraceIsStillPropagated() {
        JPyRustTracing.use(OpenTelemetry.noop());
        SpanContext caller = SpanContext.create("0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331",
                TraceFlags.getSampled(), TraceState.getDefault());
        try (Scope ignored = Span.wrap(caller).makeCurrent()) {
            Tracing.Span span = Tracing.start("SCORE");
            assertEquals("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", span.traceparent());
            assertEquals("jpyrust-traceparent=00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01 v2",
                    Tracing.args("v2", span));
            span.end(null);
        }
    }

    @Test
    public void withoutAnyTraceTheArgsAreUnchanged() {
        JPyRustTracing.use(OpenTelemetry.noop());
        Tracing.Span span = Tracing.start("SCORE");
        assertNull(span.traceparent());
        assertEquals("v2", Tracing.args("v2", span));
        assertEquals("", Tracing.args("", span));
    }
}
