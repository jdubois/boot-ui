package io.github.jdubois.bootui.core.dto;

import java.util.List;
import java.util.Map;

public record BuildRuleResultDto(
        String id,
        String name,
        String category,
        String severity,
        String description,
        String status,
        int violationCount,
        List<String> sampleViolations,
        String recommendation,
        String learnMoreUrl,
        boolean dismissed,
        String snippet,
        Map<String, String> followUpSnippets,
        boolean heuristic) {
    public BuildRuleResultDto(
            String id,
            String name,
            String category,
            String severity,
            String description,
            String status,
            int violationCount,
            List<String> sampleViolations,
            String recommendation,
            String learnMoreUrl,
            boolean dismissed,
            String snippet,
            Map<String, String> followUpSnippets) {
        this(
                id,
                name,
                category,
                severity,
                description,
                status,
                violationCount,
                sampleViolations,
                recommendation,
                learnMoreUrl,
                dismissed,
                snippet,
                followUpSnippets,
                false);
    }

    public BuildRuleResultDto {
        sampleViolations = DtoCollections.immutableCopy(sampleViolations);
        followUpSnippets = DtoCollections.immutableCopy(followUpSnippets);
    }

    public BuildRuleResultDto withDismissed(boolean value) {
        return new BuildRuleResultDto(
                id,
                name,
                category,
                severity,
                description,
                status,
                violationCount,
                sampleViolations,
                recommendation,
                learnMoreUrl,
                value,
                snippet,
                followUpSnippets,
                heuristic);
    }
}
