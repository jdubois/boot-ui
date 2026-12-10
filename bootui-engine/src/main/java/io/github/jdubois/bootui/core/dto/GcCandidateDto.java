package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * One garbage-collector candidate evaluated against observed workload evidence and target runtime constraints.
 */
public record GcCandidateDto(
        String id,
        String name,
        String status,
        boolean currentCollector,
        boolean requiresRestart,
        String confidence,
        List<String> jvmFlags,
        String summary,
        List<String> tradeoffs,
        List<String> evidence,
        List<String> compatibilityNotes) {

    public GcCandidateDto {
        jvmFlags = DtoCollections.immutableCopy(jvmFlags);
        tradeoffs = DtoCollections.immutableCopy(tradeoffs);
        evidence = DtoCollections.immutableCopy(evidence);
        compatibilityNotes = DtoCollections.immutableCopy(compatibilityNotes);
    }
}
