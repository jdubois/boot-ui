package io.github.jdubois.bootui.spi;

/**
 * Framework-specific property binding metadata for a JDBC connection pool's maximum size, resolved passively by the
 * Spring or Quarkus {@link ConnectionPoolProvider} without borrowing connections or mutating beans.
 *
 * @param framework {@code spring-boot} or {@code quarkus}
 * @param mappingVerified {@code true} only when the exact external configuration property key governing this pool's
 *     maximum size has been verified against framework binding metadata
 * @param propertyKey the verified external configuration property key (such as
 *     {@code spring.datasource.hikari.maximum-pool-size} or {@code quarkus.datasource.jdbc.max-size}), or {@code null}
 *     when {@code mappingVerified} is {@code false}
 * @param headerComment the single-line {@code # ...} comment describing the target framework and datasource in
 *     generated {@code .properties} snippets
 * @param mappingNote human-readable provenance when verified, or the reason the property key could not be verified
 * @param reloadRequirement honest explanation of whether applying the property requires an application restart or
 *     dev-mode reload
 */
public record PoolConfigMapping(
        String framework,
        boolean mappingVerified,
        String propertyKey,
        String headerComment,
        String mappingNote,
        String reloadRequirement) {}
