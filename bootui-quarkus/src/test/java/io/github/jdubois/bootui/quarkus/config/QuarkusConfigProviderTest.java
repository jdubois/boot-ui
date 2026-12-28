package io.github.jdubois.bootui.quarkus.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QuarkusConfigProviderTest {

    @Test
    void resolvesExpressionsAndAnswersNullForOneThatDoesNotResolve() {
        QuarkusConfigProvider provider = new QuarkusConfigProvider(new SmallRyeConfigBuilder()
                .addDefaultInterceptors()
                .withSources(new PropertiesConfigSource(
                        Map.of(
                                "base", "made-up",
                                "resolved", "${base}-value",
                                "defaulted", "${missing:fallback}",
                                "unresolved", "${missing}-value"),
                        "test",
                        500))
                .build());

        assertThat(provider.resolvedValue("resolved")).isEqualTo("made-up-value");
        assertThat(provider.resolvedValue("defaulted")).isEqualTo("fallback");
        assertThat(provider.resolvedValue("unresolved")).isNull();
        assertThat(provider.resolvedValue("absent")).isNull();
    }
}
