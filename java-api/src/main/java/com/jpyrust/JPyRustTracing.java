package com.jpyrust;

import io.opentelemetry.api.OpenTelemetry;

/**
 * Chooses the OpenTelemetry instance JPyRust traces calls with, when {@code opentelemetry-api} is on the classpath.
 */
public final class JPyRustTracing {

    private JPyRustTracing() {
    }

    // JPyRust uses GlobalOpenTelemetry unless told otherwise; Spring Boot, for one, does not register its
    // OpenTelemetry as the global instance.
    /**
     * Traces calls with this OpenTelemetry instead of {@code GlobalOpenTelemetry}, for frameworks such as Spring Boot
     * that do not register theirs as the global one.
     *
     * @param openTelemetry the instance to create spans with
     */
    public static void use(OpenTelemetry openTelemetry) {
        OtelTracing.openTelemetry = openTelemetry;
    }
}
