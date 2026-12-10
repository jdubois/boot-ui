package io.github.jdubois.bootui.sample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlMapFactoryBean;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.FileSystemResource;

class DockerOracleProfileTests {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    void oracleComposeOnlyDeclaresOracleAndRedis() {
        YamlMapFactoryBean yaml = new YamlMapFactoryBean();
        yaml.setResources(new FileSystemResource("compose-oracle.yaml"));
        assertThat(yaml.getObject())
                .extractingByKey("services")
                .asInstanceOf(MAP)
                .containsOnlyKeys("oracle", "redis");
    }

    @Test
    void oracleProfileUsesOracleAndRedisWithoutKafkaOrOllama() {
        runner.withPropertyValues("spring.profiles.active=docker-oracle").run(context -> {
            assertThat(context).hasNotFailed();
            var environment = context.getEnvironment();
            assertThat(environment.getProperty("spring.docker.compose.enabled")).isEqualTo("true");
            assertThat(environment.getProperty("spring.docker.compose.file")).isEqualTo("compose-oracle.yaml");
            assertThat(environment.getProperty("spring.datasource.driver-class-name"))
                    .isEqualTo("oracle.jdbc.OracleDriver");
            assertThat(environment.getProperty("spring.flyway.locations")).isEqualTo("classpath:db/migration-oracle");
            assertThat(environment.getProperty("spring.cache.type")).isEqualTo("redis");
            assertThat(environment.getProperty("spring.cache.redis.enable-statistics"))
                    .isEqualTo("true");
            assertThat(environment.getProperty("spring.kafka.bootstrap-servers"))
                    .isNull();
            assertThat(environment.getProperty("spring.ai.ollama.base-url")).isNull();
            assertThat(environment.getProperty("spring.autoconfigure.exclude", String[].class))
                    .containsExactly(
                            "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration",
                            "org.springframework.boot.kafka.autoconfigure.metrics.KafkaMetricsAutoConfiguration",
                            "org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration",
                            "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration",
                            "org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration");
            assertThat(environment.getProperty("bootui.enabled-profiles")).contains("docker-oracle");
        });
    }
}
