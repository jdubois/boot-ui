package io.github.jdubois.bootui.spi;

import java.util.List;
import java.util.Set;

/**
 * Internal observation completeness; never serialized as part of the public security report.
 *
 * <p>{@code violationOnlyRules} names rules whose observed violations are established but whose absence is not: their
 * findings are reported, and a rule without one is unknown rather than passing. A rule in {@code unknownRules} stays
 * unknown either way.
 */
public record QuarkusSecurityEvidence(
        Set<String> unknownRules,
        Set<String> violationOnlyRules,
        List<String> incomplete,
        List<String> failures,
        List<QuarkusSecurityEndpoint> endpoints,
        boolean endpointMetadata) {
    public static final QuarkusSecurityEvidence LEGACY =
            new QuarkusSecurityEvidence(Set.of(), List.of(), List.of(), List.of(), false);

    public QuarkusSecurityEvidence {
        unknownRules = Set.copyOf(unknownRules);
        violationOnlyRules = Set.copyOf(violationOnlyRules);
        incomplete = List.copyOf(incomplete);
        failures = List.copyOf(failures);
        endpoints = List.copyOf(endpoints);
    }

    public QuarkusSecurityEvidence(
            Set<String> unknownRules,
            List<String> incomplete,
            List<String> failures,
            List<QuarkusSecurityEndpoint> endpoints,
            boolean endpointMetadata) {
        this(unknownRules, Set.of(), incomplete, failures, endpoints, endpointMetadata);
    }
}
