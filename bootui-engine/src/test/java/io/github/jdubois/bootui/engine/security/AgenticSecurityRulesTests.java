package io.github.jdubois.bootui.engine.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.core.dto.SecurityScanStatusDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgenticSecurityRulesTests {

    @Test
    void notApplicableLeavesReportCountsAndCoverageCompletelyUntouched() {
        SecurityReport baseline = baselineReport();
        AdvisorViolationCollector collector = new AdvisorViolationCollector(100);

        SecurityReport result =
                AgenticSecurityRules.append(baseline, AgenticSecurityObservation::notApplicable, collector);

        assertThat(result).isSameAs(baseline);
        assertThat(result.rulesEvaluated()).isEqualTo(50);
    }

    @Test
    void recordsFindingsAcrossAllFourAgenticRulesAndConcludesWhenComplete() {
        SecurityReport baseline = baselineReport();
        AdvisorViolationCollector collector = new AdvisorViolationCollector(100);
        AgenticSecurityObservation observation = new AgenticSecurityObservation(
                true,
                List.of(new AgenticSecurityObservation.ExposedAiRoute("POST", "/mcp", "MCP")),
                List.of(new AgenticSecurityObservation.UnprotectedTool(
                        "com.example.OrderTools#cancelOrder", "database persistence")),
                List.of("spring.ai.openai.chat"),
                List.of("POST /api/chat (anonymous)"),
                true,
                false);

        SecurityReport result = AgenticSecurityRules.append(baseline, () -> observation, collector);

        assertThat(result.rulesEvaluated()).isEqualTo(54);
        assertThat(result.violationsFound()).isEqualTo(4);
        assertThat(result.results())
                .extracting(SecurityRuleResultDto::id)
                .containsExactly("SEC-AI-001", "SEC-AI-002", "SEC-AI-003", "SEC-AI-004");
        assertThat(collector.retained("SEC-AI-001")).hasSize(1);
        assertThat(collector.retained("SEC-AI-002")).hasSize(1);
        assertThat(result.evidence().coverageComplete()).isTrue();
    }

    private static SecurityReport baselineReport() {
        return new SecurityReport(
                true,
                "Disclaimer.",
                List.of("chain-0"),
                1,
                50,
                0,
                List.of(),
                new SecurityScanStatusDto("Security", "SCANNED", "Completed.", 100L, 50, 1, 0),
                List.of(),
                List.of(),
                new AdvisorEvidenceDto(true, true, List.of()),
                null);
    }
}
