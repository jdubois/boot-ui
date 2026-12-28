package io.github.jdubois.bootui.autoconfigure.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class SpringConfigProviderTests {

    @Test
    void resolvesPlaceholdersAndAnswersNullForOneThatDoesNotResolve() {
        StandardEnvironment environment = new StandardEnvironment();
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "test",
                        Map.of(
                                "base", "made-up",
                                "resolved", "${base}-value",
                                "defaulted", "${missing:fallback}",
                                "unresolved", "${missing}-value",
                                "number", 42)));
        SpringConfigProvider provider = new SpringConfigProvider(environment, null);

        assertThat(provider.resolvedValue("resolved")).isEqualTo("made-up-value");
        assertThat(provider.resolvedValue("defaulted")).isEqualTo("fallback");
        assertThat(provider.resolvedValue("number")).isEqualTo("42");
        assertThat(provider.resolvedValue("unresolved")).isNull();
        assertThat(provider.resolvedValue("absent")).isNull();
    }
}
