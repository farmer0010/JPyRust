package com.jpyrust;

import io.opentelemetry.api.OpenTelemetry;

public final class JPyRustTracing {

    private JPyRustTracing() {
    }

    // JPyRust uses GlobalOpenTelemetry unless told otherwise; Spring Boot, for one, does not register its
    // OpenTelemetry as the global instance.
    public static void use(OpenTelemetry openTelemetry) {
        OtelTracing.openTelemetry = openTelemetry;
    }
}
