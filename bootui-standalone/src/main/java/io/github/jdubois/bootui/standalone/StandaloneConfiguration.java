package io.github.jdubois.bootui.standalone;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.dto.ConfigPropertySuggestionDto;
import io.github.jdubois.bootui.spi.ConfigEntry;
import io.github.jdubois.bootui.spi.ConfigProvider;
import io.github.jdubois.bootui.spi.ProfileSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Supplies strings only. Never invoke user-defined objects held in the JVM's Properties table. */
final class StandaloneConfiguration implements ConfigProvider {
    private static final String PROPERTIES = "System properties";
    private static final String ENVIRONMENT = "Environment variables";
    private static final Set<String> LAUNCH_ARGUMENTS = Set.of(
            "sun.java.command",
            "sun.jvm.args",
            "_JAVA_OPTIONS",
            "JDK_JAVA_OPTIONS",
            "JAVA_TOOL_OPTIONS",
            "JAVA_OPTS",
            "MAVEN_OPTS",
            "GRADLE_OPTS");

    @Override
    public List<ConfigEntry> entries() {
        var merged = new LinkedHashMap<String, ConfigEntry>();
        var properties = System.getProperties();
        for (String key : properties.stringPropertyNames()) {
            merged.put(key, entry(key, properties.getProperty(key), PROPERTIES));
        }
        System.getenv().forEach((key, value) -> merged.putIfAbsent(key, entry(key, value, ENVIRONMENT)));
        return List.copyOf(merged.values());
    }

    private static ConfigEntry entry(String key, String value, String source) {
        // Launcher command lines can embed several unrelated secrets under an innocuous property name.
        return new ConfigEntry(key, LAUNCH_ARGUMENTS.contains(key) ? SecretMasker.MASKED_VALUE : value, source);
    }

    @Override
    public List<String> sources() {
        return List.of(PROPERTIES, ENVIRONMENT);
    }

    @Override
    public List<String> activeProfiles() {
        return List.of();
    }

    @Override
    public String overrideSourceName() {
        return null;
    }

    @Override
    public List<ProfileSource> profileSources() {
        return List.of();
    }

    @Override
    public List<ConfigPropertySuggestionDto> suggestions() {
        return List.of();
    }
}
