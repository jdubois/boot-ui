package io.github.jdubois.bootui.core.dto;

/**
 * Framework-specific configuration mapping and copyable snippet for a pool's maximum size.
 *
 * <p>{@code snippet} is non-null only when both a candidate experiment is justified and {@code mappingVerified} is
 * {@code true}; unverified custom or multi-datasource beans explain why in {@code mappingNote} rather than guessing a
 * property prefix.</p>
 */
public record PoolSizingConfigurationDto(
        String framework,
        boolean mappingVerified,
        String propertyKey,
        String snippet,
        String mappingNote,
        String reloadRequirement) {}
