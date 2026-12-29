package com.jpyrust.spring;

import com.jpyrust.JPyRustBridge;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

final class JPyRustWorkerMetrics {

    JPyRustWorkerMetrics(MeterRegistry registry, JPyRustBridge bridge) {
        Gauge.builder("jpyrust.workers", bridge, b -> b.workerStats().idle()).tag("state", "idle")
                .description("Python worker slots waiting for a call").register(registry);
        Gauge.builder("jpyrust.workers", bridge, b -> b.workerStats().busy()).tag("state", "busy")
                .description("Python worker slots running a call").register(registry);
        Gauge.builder("jpyrust.calls.waiting", bridge, b -> b.workerStats().waiting())
                .description("Calls waiting for a free Python worker").register(registry);
        FunctionCounter.builder("jpyrust.worker.failures", bridge, b -> b.workerStats().failures())
                .description("Calls that ended with a worker crash or timeout").register(registry);
    }
}
