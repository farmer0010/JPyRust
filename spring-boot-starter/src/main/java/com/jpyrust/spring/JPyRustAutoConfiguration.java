package com.jpyrust.spring;

import com.jpyrust.JPyRustBridge;
import com.jpyrust.WorkerStats;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@AutoConfiguration(afterName = {
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration"})
@EnableConfigurationProperties(JPyRustProperties.class)
public class JPyRustAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public JPyRustBridge jpyRustBridge(JPyRustProperties properties) {
        JPyRustBridge bridge = new JPyRustBridge(properties.getInstanceId())
                .pythonVersion(properties.getPythonVersion())
                .workers(properties.getWorkers())
                .threads(properties.getThreads())
                .spinWait(properties.getSpinWait())
                .timeouts(properties.getStartupTimeout(), properties.getTaskTimeout())
                .model(properties.getModel(), properties.getConfidence())
                .whisperModel(properties.getWhisperModel())
                .llmModel(properties.getLlmModel())
                .llmBackend(properties.getLlmBackend())
                .embeddingModel(properties.getEmbeddingModel())
                .extras(properties.getExtras().toArray(String[]::new));
        bridge.torch(properties.getTorch());
        if (!properties.getDevices().isEmpty()) {
            bridge.devices(properties.getDevices().toArray(String[]::new));
        }
        if (properties.getRequirements() != null) {
            bridge.requirements(properties.getRequirements());
        }
        if (properties.getPython() != null) {
            bridge.python(properties.getPython());
        }
        properties.getModuleDirs().forEach(bridge::moduleDir);
        if (properties.getQueueTimeout() != null) {
            bridge.queueTimeout(properties.getQueueTimeout());
        }
        if (properties.getRemote() != null) {
            bridge.remote(properties.getRemote(), properties.getRemoteToken())
                    .remoteCompression(properties.isRemoteCompression());
        }
        if (properties.getWorkDir() != null) {
            bridge.initialize(properties.getWorkDir());
        } else {
            bridge.initialize();
        }
        return bridge;
    }

    @Bean
    @ConditionalOnMissingBean
    public JPyRustTemplate jpyRustTemplate(JPyRustBridge bridge, ObjectProvider<CallObserver> observer) {
        return new JPyRustTemplate(bridge, observer.getIfAvailable(() -> CallObserver.NONE));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    @ConditionalOnBean(MeterRegistry.class)
    static class MetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean
        CallObserver jpyRustMicrometerObserver(MeterRegistry registry) {
            return (task, nanos, error) -> Timer.builder("jpyrust.calls")
                    .tag("task", task.toUpperCase())
                    .tag("outcome", error == null ? "success" : error.getClass().getSimpleName())
                    .register(registry)
                    .record(nanos, TimeUnit.NANOSECONDS);
        }

        @Bean
        @ConditionalOnMissingBean
        JPyRustWorkerMetrics jpyRustWorkerMetrics(MeterRegistry registry, JPyRustBridge bridge) {
            return new JPyRustWorkerMetrics(registry, bridge);
        }
    }

    static Map<String, Object> healthDetails(JPyRustBridge bridge) {
        WorkerStats stats = bridge.workerStats();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("status", bridge.statusIfIdle().orElse("all workers busy"));
        details.put("workers", stats.slots());
        details.put("idle", stats.idle());
        details.put("waiting", stats.waiting());
        details.put("failures", stats.failures());
        return details;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HealthIndicator.class)
    static class HealthConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "jpyRustHealthIndicator")
        HealthIndicator jpyRustHealthIndicator(JPyRustBridge bridge) {
            return () -> {
                try {
                    return Health.up().withDetails(healthDetails(bridge)).build();
                } catch (RuntimeException e) {
                    return Health.down(e).build();
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class Boot4HealthConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "jpyRustHealthIndicator")
        org.springframework.boot.health.contributor.HealthIndicator jpyRustHealthIndicator(JPyRustBridge bridge) {
            return () -> {
                try {
                    return org.springframework.boot.health.contributor.Health.up()
                            .withDetails(healthDetails(bridge)).build();
                } catch (RuntimeException e) {
                    return org.springframework.boot.health.contributor.Health.down(e).build();
                }
            };
        }
    }

    // Only with jpyrust.llm-model set, so an application that uses JPyRust for other tasks next to another Spring AI
    // model does not get a second ChatModel.
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.ai.chat.model.ChatModel")
    @ConditionalOnProperty(prefix = "jpyrust", name = "llm-model")
    static class SpringAiConfiguration {

        @Bean
        @ConditionalOnMissingBean(type = "org.springframework.ai.chat.model.ChatModel")
        com.jpyrust.spring.ai.JPyRustChatModel jpyRustChatModel(JPyRustTemplate template) {
            return new com.jpyrust.spring.ai.JPyRustChatModel(template);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.ai.embedding.EmbeddingModel")
    @ConditionalOnProperty(prefix = "jpyrust", name = "embedding-model")
    static class SpringAiEmbeddingConfiguration {

        @Bean
        @ConditionalOnMissingBean(type = "org.springframework.ai.embedding.EmbeddingModel")
        com.jpyrust.spring.ai.JPyRustEmbeddingModel jpyRustEmbeddingModel(JPyRustTemplate template) {
            return new com.jpyrust.spring.ai.JPyRustEmbeddingModel(template);
        }
    }
}
