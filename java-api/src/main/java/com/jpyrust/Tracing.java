package com.jpyrust;

import java.util.function.Supplier;

// OpenTelemetry is optional: OtelTracing, the only class that touches its API, is loaded only when it is on the
// classpath.
final class Tracing {

    static final String TRACEPARENT_ARG = "jpyrust-traceparent=";

    interface Span {
        String traceparent();

        void end(Throwable error);
    }

    static final Span NONE = new Span() {
        @Override
        public String traceparent() {
            return null;
        }

        @Override
        public void end(Throwable error) {
        }
    };

    private static final boolean AVAILABLE = available();

    private Tracing() {
    }

    static Span start(String task) {
        return AVAILABLE ? OtelTracing.start(task) : NONE;
    }

    static <T> Supplier<T> withCurrentContext(Supplier<T> action) {
        return AVAILABLE ? OtelTracing.withCurrentContext(action) : action;
    }

    static String args(String args, Span span) {
        String traceparent = span.traceparent();
        return traceparent == null ? args : TRACEPARENT_ARG + traceparent + (args.isEmpty() ? "" : " " + args);
    }

    private static boolean available() {
        try {
            Class.forName("io.opentelemetry.api.GlobalOpenTelemetry", false, Tracing.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
