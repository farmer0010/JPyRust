package com.jpyrust.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.jpyrust.JPyRustBridge;
import com.jpyrust.RemoteAgent;
import com.jpyrust.Task;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class JPyRustAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JPyRustAutoConfiguration.class));

    @Test
    void backsOffWhenTheApplicationDefinesItsOwnBridge() {
        runner.withBean(JPyRustBridge.class, () -> new JPyRustBridge("user-defined")).run(context -> {
            assertThat(context).hasSingleBean(JPyRustBridge.class);
            assertThat(context).hasSingleBean(JPyRustTemplate.class);
            assertThat(context.getBean("jpyRustHealthIndicator", HealthIndicator.class).health().getStatus())
                    .isEqualTo(Status.DOWN);
        });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
    void startsWorkersFromPropertiesAndRecordsMetrics(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path tasks = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(tasks.resolve("echo_tasks.py"),
                "from jpyrust import task\n\n\n@task(\"ECHO\")\ndef echo(data, args):\n    return data\n");
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "");

        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(
                        "jpyrust.instance-id=spring-test",
                        "jpyrust.work-dir=" + dir.resolve("work"),
                        "jpyrust.requirements=" + requirements,
                        "jpyrust.module-dirs=" + tasks,
                        "jpyrust.workers=2",
                        "jpyrust.task-timeout=30s",
                        "jpyrust.queue-timeout=5s")
                .run(context -> {
                    JPyRustTemplate template = context.getBean(JPyRustTemplate.class);
                    assertThat(template.call("ECHO", "hello")).isEqualTo("hello");
                    try (var chunks = template.callStream("ECHO", "streamed")) {
                        assertThat(chunks.toList()).containsExactly("streamed");
                    }
                    MeterRegistry registry = context.getBean(MeterRegistry.class);
                    assertThat(registry.get("jpyrust.calls").tag("task", "ECHO").tag("outcome", "success")
                            .timer().count()).isEqualTo(2);
                    Echo echo = template.proxy(Echo.class);
                    assertThat(echo.echo("typed")).isEqualTo("typed");
                    assertThat(echo.later("async").join()).isEqualTo("async");
                    try (Stream<String> chunks = echo.chunks("proxied stream")) {
                        assertThat(chunks.toList()).containsExactly("proxied stream");
                    }
                    assertThat(registry.get("jpyrust.calls").tag("task", "ECHO").tag("outcome", "success")
                            .timer().count()).isEqualTo(5);
                    assertThat(registry.get("jpyrust.workers").tag("state", "idle").gauge().value()).isEqualTo(2.0);
                    assertThat(registry.get("jpyrust.workers").tag("state", "busy").gauge().value()).isEqualTo(0.0);
                    assertThat(registry.get("jpyrust.calls.waiting").gauge().value()).isEqualTo(0.0);
                    assertThat(registry.get("jpyrust.worker.failures").functionCounter().count()).isEqualTo(0.0);
                    var health = context.getBean("jpyRustHealthIndicator", HealthIndicator.class).health();
                    assertThat(health.getStatus()).isEqualTo(Status.UP);
                    assertThat(health.getDetails()).containsEntry("workers", 2).containsEntry("idle", 2);
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
    void sendsCallsToAnAgentWhenRemoteIsSet(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path tasks = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(tasks.resolve("echo_tasks.py"),
                "from jpyrust import task\n\n\n@task(\"ECHO\")\ndef echo(data, args):\n    return data\n");
        String token = "spring-remote-token-0123456789";
        try (JPyRustBridge local = new JPyRustBridge("spring-agent").moduleDir(tasks)) {
            local.initialize(dir.resolve("work").toString());
            try (RemoteAgent agent = RemoteAgent.start(local,
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), token)) {
                runner.withPropertyValues(
                                "jpyrust.instance-id=spring-remote",
                                "jpyrust.remote=127.0.0.1:" + agent.address().getPort(),
                                "jpyrust.remote-token=" + token,
                                "jpyrust.remote-compression=true")
                        .run(context -> {
                            JPyRustTemplate template = context.getBean(JPyRustTemplate.class);
                            assertThat(template.call("ECHO", "over the agent")).isEqualTo("over the agent");
                            try (var chunks = template.callStream("ECHO", "streamed")) {
                                assertThat(chunks.toList()).containsExactly("streamed");
                            }
                            assertThat(context.getBean("jpyRustHealthIndicator", HealthIndicator.class).health()
                                    .getStatus()).isEqualTo(Status.UP);
                        });
            }
        }
    }

    interface Echo {
        String echo(String text);

        @Task("ECHO")
        CompletableFuture<String> later(String text);

        @Task("ECHO")
        Stream<String> chunks(String text);
    }
}
