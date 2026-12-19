package io.github.jdubois.bootui.core.dto;

import java.util.List;

public record BuildAdvisorReport(
        boolean localOnly,
        String disclaimer,
        int rulesEvaluated,
        int violationsFound,
        List<SeverityCount> severityCounts,
        Scan scan,
        List<BuildRuleResultDto> results,
        List<BuildRuleResultDto> analysisErrors,
        AdvisorEvidenceDto evidence,
        AdvisorViolationDetailsDto violationDetails,
        List<BuildRuleResultDto> rules,
        MavenWorkspaceDto workspace) {
    public record SeverityCount(String severity, int count) {}

    public record Scan(
            String analyzer, String status, String message, Long scannedAt, int rulesEvaluated, int violationsFound) {}

    public BuildAdvisorReport {
        severityCounts = DtoCollections.immutableCopy(severityCounts);
        results = DtoCollections.immutableCopy(results);
        analysisErrors = DtoCollections.immutableCopy(analysisErrors);
        rules = DtoCollections.immutableCopy(rules);
        violationDetails = violationDetails == null ? AdvisorViolationDetailsDto.unknown() : violationDetails;
    }

    public BuildAdvisorReport withViolationDetails(AdvisorViolationDetailsDto details) {
        return new BuildAdvisorReport(
                localOnly,
                disclaimer,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                analysisErrors,
                evidence,
                details,
                rules,
                workspace);
    }
}
