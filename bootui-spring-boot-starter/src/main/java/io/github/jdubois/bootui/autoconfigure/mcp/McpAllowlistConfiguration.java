package io.github.jdubois.bootui.autoconfigure.mcp;

import io.github.jdubois.bootui.autoconfigure.config.BootUiOverridesPropertySource;
import io.github.jdubois.bootui.engine.mcp.McpToolAllowlist;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/** Validate before the first request, even if the MCP server starts disabled. */
public class McpAllowlistConfiguration {
    @Bean
    @Lazy(false)
    McpToolAllowlist bootUiMcpToolAllowlist(ConfigurableEnvironment environment) {
        // Neither the console nor Spring's aggregate view of it may supply a placeholder in an operator policy.
        var sources = environment.getPropertySources().stream()
                .filter(source -> !(source instanceof BootUiOverridesPropertySource)
                        && !ConfigurationPropertySources.isAttachedConfigurationPropertySource(source))
                .toList();
        var key = ConfigurationPropertyName.of(McpToolAllowlist.PROPERTY);
        String scalar = null;
        for (var source : ConfigurationPropertySources.from(sources)) {
            var descendants = source.containsDescendantOf(key);
            if (descendants == ConfigurationPropertyState.PRESENT
                    || (descendants == ConfigurationPropertyState.UNKNOWN
                            && source.getConfigurationProperty(key.append("[0]")) != null)) {
                throw McpToolAllowlist.invalidShape();
            }
            // Inspect before Spring can convert collections to CSV or treat a retained null as absent.
            var property = source.getConfigurationProperty(key);
            if (property == null) {
                if (source.getUnderlyingSource() instanceof PropertySource<?> underlying
                        && underlying.containsProperty(McpToolAllowlist.PROPERTY)) {
                    throw McpToolAllowlist.invalidShape();
                }
            } else if (!(property.getValue() instanceof String value)) {
                throw McpToolAllowlist.invalidShape();
            } else if (scalar == null) {
                scalar = value;
            }
        }
        if (scalar == null) {
            return McpToolAllowlist.UNRESTRICTED;
        }
        Object resolved = new PropertySourcesPlaceholdersResolver(sources).resolvePlaceholders(scalar);
        if (!(resolved instanceof String value)) {
            throw McpToolAllowlist.invalidShape();
        }
        return McpToolAllowlist.parse(value);
    }
}
