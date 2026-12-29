package com.jpyrust.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.jpyrust.JPyRustBridge;
import com.jpyrust.spring.ai.JPyRustChatModel;
import com.jpyrust.spring.ai.JPyRustEmbeddingModel;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class Boot4AutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JPyRustAutoConfiguration.class,
                    MetricsAutoConfiguration.class,
                    CompositeMeterRegistryAutoConfiguration.class,
                    SimpleMetricsExportAutoConfiguration.class));

    @Test
    void registersHealthAndMetricsOnBoot4() {
        runner.withBean(JPyRustBridge.class, () -> new JPyRustBridge("user-defined")).run(context -> {
            assertThat(context).hasSingleBean(JPyRustTemplate.class);
            assertThat(context).hasBean("jpyRustMicrometerObserver");
            assertThat(context.getBean("jpyRustHealthIndicator", HealthIndicator.class).health().getStatus())
                    .isEqualTo(Status.DOWN);
        });
    }

    @Test
    void registersASpringAiChatModelOnlyWhenAnLlmIsConfigured() {
        runner.withBean(JPyRustBridge.class, () -> new JPyRustBridge("user-defined")).run(context ->
                assertThat(context).doesNotHaveBean(ChatModel.class));
        runner.withBean(JPyRustBridge.class, () -> new JPyRustBridge("user-defined"))
                .withPropertyValues("jpyrust.llm-model=HuggingFaceTB/SmolLM2-135M-Instruct")
                .run(context -> assertThat(context).hasSingleBean(JPyRustChatModel.class));
    }

    @Test
    void registersASpringAiEmbeddingModelOnlyWhenAnEmbeddingModelIsConfigured() {
        runner.withBean(JPyRustBridge.class, () -> new JPyRustBridge("user-defined")).run(context ->
                assertThat(context).doesNotHaveBean(EmbeddingModel.class));
        runner.withBean(JPyRustBridge.class, () -> new JPyRustBridge("user-defined"))
                .withPropertyValues("jpyrust.embedding-model=sentence-transformers/all-MiniLM-L6-v2")
                .run(context -> {
                    assertThat(context).hasSingleBean(JPyRustEmbeddingModel.class);
                    assertThat(context).doesNotHaveBean(ChatModel.class);
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_LLM_TEST", matches = "true")
    void embedsThroughSpringAi(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        runner.withPropertyValues(
                        "jpyrust.instance-id=spring-ai-embedding-test",
                        "jpyrust.work-dir=" + dir.resolve("work"),
                        "jpyrust.extras=embedding",
                        "jpyrust.embedding-model=sentence-transformers/all-MiniLM-L6-v2")
                .run(context -> {
                    EmbeddingModel model = context.getBean(EmbeddingModel.class);
                    java.util.List<float[]> vectors = model.embed(java.util.List.of(
                            "A cat sits on the mat.", "A kitten rests on a rug.", "Stock prices fell sharply today."));
                    assertThat(model.dimensions()).isEqualTo(384);
                    assertThat(dot(vectors.get(0), vectors.get(1))).isGreaterThan(dot(vectors.get(0), vectors.get(2)));
                });
    }

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += a[i] * b[i];
        }
        return sum;
    }

    @Test
    void leavesAnotherChatModelAlone() {
        ChatModel other = prompt -> new ChatResponse(java.util.List.of());
        runner.withBean(JPyRustBridge.class, () -> new JPyRustBridge("user-defined"))
                .withBean("otherChatModel", ChatModel.class, () -> other)
                .withPropertyValues("jpyrust.llm-model=HuggingFaceTB/SmolLM2-135M-Instruct")
                .run(context -> {
                    assertThat(context).hasSingleBean(ChatModel.class);
                    assertThat(context).doesNotHaveBean(JPyRustChatModel.class);
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_LLM_TEST", matches = "true")
    void answersThroughSpringAi(@TempDir(cleanup = CleanupMode.NEVER) Path dir) {
        runner.withPropertyValues(
                        "jpyrust.instance-id=spring-ai-test",
                        "jpyrust.work-dir=" + dir.resolve("work"),
                        "jpyrust.extras=llm",
                        "jpyrust.llm-model=HuggingFaceTB/SmolLM2-135M-Instruct",
                        "jpyrust.task-timeout=120s")
                .run(context -> {
                    ChatModel model = context.getBean(ChatModel.class);
                    String answer = model.call(new Prompt("What is the capital of France? Answer in one word.",
                            org.springframework.ai.chat.prompt.ChatOptions.builder().maxTokens(16).build()))
                            .getResult().getOutput().getText();
                    assertThat(answer).containsIgnoringCase("paris");
                    java.util.List<String> pieces = model.stream(new Prompt("Count from 1 to 5.")).map(
                            r -> r.getResult().getOutput().getText()).collectList().block();
                    assertThat(pieces).hasSizeGreaterThan(1);
                    assertThat(String.join("", pieces)).contains("1").contains("5");
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
    void startsWorkersAndRecordsMetricsOnBoot4(@TempDir(cleanup = CleanupMode.NEVER) Path dir) throws Exception {
        Path tasks = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(tasks.resolve("echo_tasks.py"),
                "from jpyrust import task\n\n\n@task(\"ECHO\")\ndef echo(data, args):\n    return data\n");
        Path requirements = Files.writeString(dir.resolve("requirements.txt"), "");

        runner.withPropertyValues(
                        "jpyrust.instance-id=spring-boot4-test",
                        "jpyrust.work-dir=" + dir.resolve("work"),
                        "jpyrust.requirements=" + requirements,
                        "jpyrust.module-dirs=" + tasks,
                        "jpyrust.task-timeout=30s")
                .run(context -> {
                    assertThat(context.getBean(JPyRustTemplate.class).call("ECHO", "hello")).isEqualTo("hello");
                    assertThat(context.getBean(MeterRegistry.class).get("jpyrust.calls")
                            .tag("task", "ECHO").tag("outcome", "success").timer().count()).isEqualTo(1);
                    assertThat(context.getBean(MeterRegistry.class).get("jpyrust.workers").tag("state", "idle")
                            .gauge().value()).isEqualTo(1.0);
                    assertThat(context.getBean("jpyRustHealthIndicator", HealthIndicator.class).health().getStatus())
                            .isEqualTo(Status.UP);
                });
    }
}
