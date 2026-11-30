package com.jpyrust;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.util.function.Supplier;

final class OtelTracing {

    static volatile OpenTelemetry openTelemetry;

    private OtelTracing() {
    }

    static Tracing.Span start(String task) {
        OpenTelemetry otel = openTelemetry != null ? openTelemetry : GlobalOpenTelemetry.get();
        Span span = otel.getTracer("com.jpyrust").spanBuilder("jpyrust " + task)
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute("jpyrust.task", task)
                .startSpan();
        SpanContext context = span.getSpanContext();
        // A no-op tracer still returns the caller's span context, so Python spans join the caller's trace even when
        // JPyRust's own spans are not recorded.
        String traceparent = context.isValid()
                ? "00-" + context.getTraceId() + "-" + context.getSpanId() + "-" + context.getTraceFlags().asHex()
                : null;
        return new Tracing.Span() {
            @Override
            public String traceparent() {
                return traceparent;
            }

            @Override
            public void end(Throwable error) {
                if (error != null) {
                    span.recordException(error);
                    span.setStatus(StatusCode.ERROR, error.getMessage());
                }
                span.end();
            }
        };
    }

    static <T> Supplier<T> withCurrentContext(Supplier<T> action) {
        Context context = Context.current();
        return () -> {
            try (Scope ignored = context.makeCurrent()) {
                return action.get();
            }
        };
    }
}
