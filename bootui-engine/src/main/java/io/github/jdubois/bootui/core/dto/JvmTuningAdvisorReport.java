package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Evidence-driven JVM memory and garbage-collector tuning report.
 *
 * <p>Complements the deterministic {@link LiveMemoryReport} budget calculator with passive runtime observations,
 * target-JDK-aware GC candidates, and comparability-gated previous-versus-current run evaluation.</p>
 */
public record JvmTuningAdvisorReport(
        String status,
        String unavailableReason,
        int observedJavaFeatureVersion,
        String observedJvmVendor,
        String observedVmName,
        int observedAvailableProcessors,
        Integer targetJavaVersion,
        String targetJvmVendor,
        Integer targetCpuCores,
        Long targetMemoryBudgetMb,
        String objective,
        Long latencySloMs,
        List<String> maskedJvmInputArguments,
        JvmMemoryPlanningNotesDto memoryPlanning,
        JvmWorkloadEvidenceDto workloadEvidence,
        List<GcCandidateDto> candidates,
        JvmRunComparisonDto runComparison,
        List<String> guidance,
        List<JvmDevelopmentAdviceDto> developmentAdvice) {

    public JvmTuningAdvisorReport {
        maskedJvmInputArguments = DtoCollections.immutableCopy(maskedJvmInputArguments);
        candidates = DtoCollections.immutableCopy(candidates);
        guidance = DtoCollections.immutableCopy(guidance);
        developmentAdvice = DtoCollections.immutableCopy(developmentAdvice);
    }
}
