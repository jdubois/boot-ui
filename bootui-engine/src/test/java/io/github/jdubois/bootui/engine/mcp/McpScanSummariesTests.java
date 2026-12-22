package io.github.jdubois.bootui.engine.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.AdvisorChangesDto;
import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.AdvisorResolvedFindingDto;
import io.github.jdubois.bootui.core.dto.AdvisorRuleChangeDto;
import io.github.jdubois.bootui.core.dto.AdvisorViolationDetailsDto;
import io.github.jdubois.bootui.core.dto.BuildAdvisorReport;
import io.github.jdubois.bootui.core.dto.BuildRuleResultDto;
import io.github.jdubois.bootui.core.dto.DependenciesReport;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.core.dto.DependencyVulnerabilityDto;
import io.github.jdubois.bootui.core.dto.HibernateReport;
import io.github.jdubois.bootui.core.dto.HibernateRuleResultDto;
import io.github.jdubois.bootui.core.dto.HibernateScanStatusDto;
import io.github.jdubois.bootui.core.dto.PentestingFindingDto;
import io.github.jdubois.bootui.core.dto.PentestingReport;
import io.github.jdubois.bootui.core.dto.PentestingScanStatusDto;
import io.github.jdubois.bootui.core.dto.PostgresDatabaseDto;
import io.github.jdubois.bootui.core.dto.PostgresInsightReport;
import io.github.jdubois.bootui.core.dto.PostgresSectionDto;
import io.github.jdubois.bootui.engine.mcp.McpScanSummaries.Finding;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class McpScanSummariesTests {

    @Test
    void buildScanPreservesPartialEvidenceAndActiveFindingsWithoutEmbeddingTheRuleCatalogOrSnippets() {
        var active = new BuildRuleResultDto(
                "BUILD-1",
                "Slow module",
                "Maven",
                "HIGH",
                "Description",
                "VIOLATION",
                2,
                List.of("module-a"),
                "Recommendation",
                null,
                false,
                "<configuration/>",
                Map.of());
        var dismissed = new BuildRuleResultDto(
                "BUILD-2",
                "Dismissed",
                "Maven",
                "HIGH",
                "Description",
                "VIOLATION",
                3,
                List.of(),
                "Recommendation",
                null,
                true,
                null,
                Map.of());
        var tip = new BuildRuleResultDto(
                "BUILD-SPEED-004",
                "Compare workers",
                "Performance",
                "INFO",
                "Description",
                "TIP",
                0,
                List.of(),
                "Recommendation",
                null,
                false,
                "./mvnw -T2 verify",
                Map.of());
        var report = new BuildAdvisorReport(
                true,
                "Local only.",
                2,
                1,
                List.of(new BuildAdvisorReport.SeverityCount("HIGH", 1)),
                new BuildAdvisorReport.Scan("Maven", "PARTIAL", null, 42L, 2, 1),
                List.of(active, dismissed),
                List.of(),
                new AdvisorEvidenceDto(true, false, List.of("Incomplete build history")),
                new AdvisorViolationDetailsDto("scan-42", 5, 5, 1000, false, List.of()),
                List.of(active, dismissed, tip),
                null);

        assertThat(McpScanSummaries.buildAdvisor(report))
                .containsEntry("reportTool", "get_build_advisor_report")
                .containsEntry("detailsTool", "get_build_advisor_rule_violations")
                .containsEntry("tipCount", 1L)
                .containsEntry("findingsFound", 1)
                .containsEntry("severityCounts", report.severityCounts())
                .containsEntry("scan", report.scan())
                .containsEntry("evidence", report.evidence())
                .containsEntry("violationDetails", report.violationDetails())
                .containsEntry("topFindings", List.of(new Finding("BUILD-1", "Slow module", "HIGH", 2)))
                .doesNotContainKeys("results", "rules");
    }

    @Test
    void aRuleAdvisorScanListsItsActiveRulesMostSevereFirstAndPointsAtTheDetailsTool() {
        List<HibernateRuleResultDto> results = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            results.add(rule("HIB-" + i, i == 7 ? "HIGH" : "MEDIUM", i + 1, false));
        }
        results.add(rule("HIB-DISMISSED", "CRITICAL", 99, true));
        AdvisorViolationDetailsDto details = new AdvisorViolationDetailsDto("scan-7", 177, 177, 1000, false, List.of());
        HibernateReport report = new HibernateReport(
                true,
                "Local only.",
                List.of("com.example"),
                3,
                40,
                12,
                List.of(),
                new HibernateScanStatusDto("Hibernate", "COMPLETE", null, 1L, 40, 3, 12),
                results,
                List.of(),
                AdvisorEvidenceDto.unknown(),
                details);

        Map<String, Object> summary = McpScanSummaries.hibernate(report);

        assertThat(summary.keySet())
                .containsExactly(
                        "reportTool",
                        "detailsTool",
                        "scan",
                        "findingsFound",
                        "severityCounts",
                        "topFindings",
                        "moreFindings",
                        "evidence",
                        "violationDetails");
        assertThat(summary)
                .containsEntry("reportTool", "get_hibernate_report")
                .containsEntry("detailsTool", "get_hibernate_rule_violations")
                .containsEntry("findingsFound", 12)
                .containsEntry("moreFindings", 2)
                .containsEntry("violationDetails", details);
        @SuppressWarnings("unchecked")
        List<Finding> top = (List<Finding>) summary.get("topFindings");
        assertThat(top).hasSize(McpScanSummaries.TOP_FINDINGS);
        assertThat(top.get(0)).isEqualTo(new Finding("HIB-7", "Rule HIB-7", "HIGH", 8));
        assertThat(top.get(1).id()).isEqualTo("HIB-11");
        assertThat(top).extracting(Finding::id).doesNotContain("HIB-DISMISSED");
    }

    @Test
    void theCompactAnswerCutsTheResolvedFindingsButKeepsEveryCount() {
        List<AdvisorResolvedFindingDto> resolved = new ArrayList<>();
        List<AdvisorRuleChangeDto> rules = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            resolved.add(new AdvisorResolvedFindingDto("HIB-" + i, "x".repeat(240)));
            rules.add(new AdvisorRuleChangeDto("HIB-" + i, 0, 1, 0));
        }
        AdvisorChangesDto changes = new AdvisorChangesDto("prev", true, 0, 50, 7, 0, resolved, List.of(), 0, rules);
        AdvisorViolationDetailsDto details =
                new AdvisorViolationDetailsDto("scan-8", 7, 7, 1000, false, List.of(), changes);
        HibernateReport report = new HibernateReport(
                true,
                "Local only.",
                List.of(),
                0,
                0,
                0,
                List.of(),
                new HibernateScanStatusDto("Hibernate", "COMPLETE", null, 1L, 0, 0, 0),
                List.of(),
                List.of(),
                AdvisorEvidenceDto.unknown(),
                details);

        AdvisorViolationDetailsDto compact =
                (AdvisorViolationDetailsDto) McpScanSummaries.hibernate(report).get("violationDetails");

        assertThat(compact.changes().resolvedCount()).isEqualTo(50);
        assertThat(compact.changes().unchangedCount()).isEqualTo(7);
        assertThat(compact.changes().resolved()).hasSize(McpScanSummaries.MAX_COMPACT_RESOLVED);
        assertThat(compact.changes().rules()).hasSize(McpScanSummaries.MAX_COMPACT_RULES);
        assertThat(details.changes().resolved()).hasSize(50);
    }

    @Test
    void aFindingAdvisorScanHasNoDetailsToolAndLeavesDismissedFindingsOut() {
        PentestingReport report = new PentestingReport(
                true,
                "Local only.",
                5,
                1,
                List.of(),
                new PentestingScanStatusDto("probe", "COMPLETE", null, 1L, 5, 1),
                List.of(),
                List.of(finding("PT-1", "HIGH", false), finding("PT-2", "CRITICAL", true)),
                AdvisorEvidenceDto.unknown());

        Map<String, Object> summary = McpScanSummaries.pentest(report);

        assertThat(summary)
                .containsEntry("reportTool", "get_pentest_report")
                .containsEntry("detailsTool", null)
                .containsEntry("violationDetails", null)
                .containsEntry("findingsFound", 1)
                .containsEntry("moreFindings", 0)
                .containsEntry("topFindings", List.of(new Finding("PT-1", "Finding PT-1", "HIGH", 1)));
    }

    @Test
    void aPentestScanListsEachCheckOnceCountingItsActiveFindings() {
        List<PentestingFindingDto> findings = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            findings.add(finding("PT-COOKIE", "LOW", false));
        }
        findings.add(finding("PT-COOKIE", "MEDIUM", false));
        findings.add(finding("PT-COOKIE", "CRITICAL", true));
        findings.add(finding("PT-HEADER", "HIGH", false));
        PentestingReport report = new PentestingReport(
                true,
                "Local only.",
                5,
                14,
                List.of(),
                new PentestingScanStatusDto("probe", "COMPLETE", null, 1L, 5, 14),
                List.of(),
                findings,
                AdvisorEvidenceDto.unknown());

        Map<String, Object> summary = McpScanSummaries.pentest(report);

        assertThat(summary)
                .containsEntry("moreFindings", 0)
                .containsEntry(
                        "topFindings",
                        List.of(
                                new Finding("PT-HEADER", "Finding PT-HEADER", "HIGH", 1),
                                new Finding("PT-COOKIE", "Finding PT-COOKIE", "MEDIUM", 13)));
    }

    @Test
    void candidateAssociationsAreSummarizedSeparatelyFromFindings() {
        var candidate = new DependencyDto(
                "g",
                "a",
                "1",
                "g:a",
                "test",
                0,
                "NONE",
                List.of(),
                new io.github.jdubois.bootui.core.dto.DependencyAssessmentDto(true, false, List.of("UNFETCHED"), 1));
        var report = io.github.jdubois.bootui.engine.vulnerabilities.DependencyReports.report(
                true, "PARTIAL", "Details unavailable", 1L, 1, List.of(candidate));
        assertThat(McpScanSummaries.vulnerabilities(report))
                .containsEntry("findingsFound", 0)
                .containsEntry("unassessedAdvisoryCandidates", 1L)
                .containsEntry("topFindings", List.of());
    }

    @Test
    void aVulnerabilityScanListsVulnerableDependenciesByTheirMostSevereActiveAdvisory() {
        DependencyDto risky = new DependencyDto(
                "org.example",
                "risky",
                "1.0",
                null,
                "maven",
                3,
                "CRITICAL",
                List.of(
                        advisory("GHSA-low", "LOW", false),
                        advisory("GHSA-dismissed", "CRITICAL", true),
                        advisory("GHSA-high", "HIGH", false)),
                null,
                null);
        DependencyDto safe =
                new DependencyDto("org.example", "safe", "2.0", null, "maven", 0, null, List.of(), null, null);
        DependenciesReport report =
                new DependenciesReport(true, 2, 1, List.of(), null, null, List.of(safe, risky), null, null);

        Map<String, Object> summary = McpScanSummaries.vulnerabilities(report);

        assertThat(summary)
                .containsEntry("reportTool", "get_vulnerabilities_report")
                .containsEntry("findingsFound", 1)
                .containsEntry("dependencies", 2)
                .containsEntry("scanningEnabled", true)
                .containsEntry(
                        "topFindings",
                        List.of(new Finding("org.example:risky:1.0", "GHSA-high: Advisory GHSA-high", "CRITICAL", 3)));
    }

    @Test
    void aPostgresqlReadSummarizesCoverageWithoutRows() {
        PostgresSectionDto sessions =
                new PostgresSectionDto("sessions", "Sessions", "AVAILABLE", "Role lacks pg_monitor.", null, 3, false);
        PostgresDatabaseDto database = new PostgresDatabaseDto(
                "dataSource",
                "app",
                "17.2",
                17,
                "app",
                false,
                "PARTIAL",
                null,
                null,
                List.of(sessions),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                false);
        PostgresInsightReport report = new PostgresInsightReport(
                true, "Local only.", "PARTIAL", null, 5L, 1, false, List.of(database), List.of(), List.of("note"));

        Map<String, Object> summary = McpScanSummaries.postgresql(report);

        assertThat(summary)
                .containsEntry("reportTool", "get_postgresql_report")
                .containsEntry("status", "PARTIAL")
                .containsEntry("databasesRead", 1)
                .containsEntry("diagnostics", 0)
                .containsEntry("limitations", List.of("note"));
        @SuppressWarnings("unchecked")
        Map<String, Object> summarized = ((List<Map<String, Object>>) summary.get("databases")).get(0);
        assertThat(summarized)
                .containsEntry("name", "dataSource")
                .containsEntry("status", "PARTIAL")
                .containsEntry("truncated", false)
                .containsEntry(
                        "sections",
                        List.of(Map.of(
                                "id",
                                "sessions",
                                "status",
                                "AVAILABLE",
                                "reason",
                                "Role lacks pg_monitor.",
                                "rowCount",
                                3,
                                "truncated",
                                false)))
                .doesNotContainKeys("sessions", "statements", "vitalSigns");
    }

    @Test
    void aLongTitleIsCut() {
        HibernateReport report = new HibernateReport(
                true,
                null,
                List.of(),
                1,
                1,
                1,
                List.of(),
                null,
                List.of(new HibernateRuleResultDto(
                        "HIB-1",
                        "x".repeat(400),
                        "C",
                        "LOW",
                        null,
                        "FAILED",
                        1,
                        List.of(),
                        null,
                        null,
                        false,
                        null,
                        List.of())),
                List.of(),
                null,
                null);
        @SuppressWarnings("unchecked")
        List<Finding> top = (List<Finding>) McpScanSummaries.hibernate(report).get("topFindings");
        assertThat(top.get(0).title())
                .hasSize(McpScanSummaries.MAX_TITLE_LENGTH)
                .endsWith("…");
    }

    private static HibernateRuleResultDto rule(String id, String severity, int violations, boolean dismissed) {
        return new HibernateRuleResultDto(
                id,
                "Rule " + id,
                "PERFORMANCE",
                severity,
                "Description.",
                "FAILED",
                violations,
                List.of("sample"),
                "Recommendation.",
                null,
                dismissed,
                null,
                List.of());
    }

    private static PentestingFindingDto finding(String id, String severity, boolean dismissed) {
        return new PentestingFindingDto(
                id, "Finding " + id, "A01", severity, "HIGH", "/", "evidence", "fix", null, false, dismissed);
    }

    private static DependencyVulnerabilityDto advisory(String id, String severity, boolean dismissed) {
        return new DependencyVulnerabilityDto(
                id,
                "Advisory " + id,
                "details",
                severity,
                null,
                List.of(),
                List.of(),
                List.of(),
                false,
                null,
                null,
                dismissed,
                List.of(),
                null,
                null);
    }
}
