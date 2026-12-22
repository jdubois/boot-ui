package io.github.jdubois.bootui.engine.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.jdubois.bootui.core.dto.ActivityEntryDto;
import io.github.jdubois.bootui.core.dto.ActivityEntryOriginDto;
import io.github.jdubois.bootui.core.dto.ActivityPageInfo;
import io.github.jdubois.bootui.core.dto.ConfigPropertySuggestionDto;
import io.github.jdubois.bootui.core.dto.ConfigReport;
import io.github.jdubois.bootui.core.dto.DependenciesReport;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.core.dto.DependencyVulnerabilityDto;
import io.github.jdubois.bootui.core.dto.JavaAgentHookDto;
import io.github.jdubois.bootui.core.dto.JavaAgentReport;
import io.github.jdubois.bootui.core.dto.JavaAgentSensorDto;
import io.github.jdubois.bootui.core.dto.LiveActivityReport;
import io.github.jdubois.bootui.core.dto.LogLineDto;
import io.github.jdubois.bootui.core.dto.MavenBuildReport;
import io.github.jdubois.bootui.core.dto.PageMetadata;
import io.github.jdubois.bootui.core.dto.RestClientTraceEntryDto;
import io.github.jdubois.bootui.core.dto.RestClientTraceGroupDto;
import io.github.jdubois.bootui.core.dto.RestClientTraceReport;
import io.github.jdubois.bootui.core.dto.SqlTraceEntryDto;
import io.github.jdubois.bootui.core.dto.SqlTraceGroupDto;
import io.github.jdubois.bootui.core.dto.SqlTraceReport;
import io.github.jdubois.bootui.core.dto.StartupReport;
import io.github.jdubois.bootui.core.dto.StartupStepDto;
import io.github.jdubois.bootui.core.dto.TagDto;
import io.github.jdubois.bootui.engine.journal.JournalActivityReports;
import io.github.jdubois.bootui.engine.vulnerabilities.LocalLicenseEvidence;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class McpAgentViewsTests {

    @Test
    void buildsKeepTheSlowestRowsAndDiscloseMissingEvidenceWithoutChangingTheOriginal() {
        var executions = new ArrayList<MavenBuildReport.Execution>();
        var downloads = new ArrayList<MavenBuildReport.Download>();
        var dependencies = new ArrayList<String>();
        for (int i = 0; i < 12; i++) {
            executions.add(new MavenBuildReport.Execution("app", "compiler", "compile", i, i, "SUCCESS"));
            downloads.add(new MavenBuildReport.Download(
                    "app:lib", i, 0, i == 0 ? "FAILED" : "SUCCESS", i == 0, i == 0 ? "HTTP_429" : null));
            dependencies.add("dependency-" + i);
        }
        var build = new MavenBuildReport.Build(
                "one",
                42L,
                100L,
                "FAILED",
                "4",
                "21",
                List.of("verify"),
                List.of(new MavenBuildReport.Module("app", 0, 100, "FAILED", dependencies)),
                executions,
                List.of("app"),
                downloads,
                new MavenBuildReport.DownloadSummary(12, 1, 1, 1),
                List.of(),
                null,
                List.of("No test totals."),
                4,
                null);
        var history = new MavenBuildReport(true, "Some builds were unreadable.", List.of(build));

        var report = McpAgentViews.builds(history);

        assertThat(report.message()).isEqualTo(history.message());
        var preview = report.builds().get(0);
        assertThat(preview.status()).isEqualTo("FAILED");
        assertThat(preview.requestedWorkers()).isEqualTo(4);
        assertThat(preview.tests()).isNull();
        assertThat(preview.executions()).isEqualTo(executions.subList(2, 12));
        assertThat(preview.downloads()).isEqualTo(downloads.subList(2, 12));
        assertThat(preview.downloadSummary()).isEqualTo(build.downloadSummary());
        assertThat(preview.modules().get(0).dependencies()).isEqualTo(dependencies.subList(0, 10));
        assertThat(preview.limitations())
                .contains(
                        "No test totals.",
                        "Showing the slowest 10 of 12 goal executions.",
                        "Showing the first 10 of 12 dependencies of app.");
        assertThat(build.executions()).hasSize(12);
        assertThat(build.limitations()).containsExactly("No test totals.");
        var unavailable = new MavenBuildReport(false, "No Maven project.", List.of());
        assertThat(McpAgentViews.builds(unavailable)).isEqualTo(unavailable);
    }

    @Test
    void configDropsOnlyThePropertySuggestions() {
        ConfigReport report = new ConfigReport(
                List.of("dev"),
                List.of("application.properties"),
                List.of(),
                List.of(new ConfigPropertySuggestionDto("server.port", "java.lang.Integer", "The port.", "8080")),
                new PageMetadata(0, 0, 0, 50, 0, false),
                0);

        ConfigReport view = McpAgentViews.config(report);

        assertThat(view.propertySuggestions()).isEmpty();
        assertThat(view.activeProfiles()).isEqualTo(report.activeProfiles());
        assertThat(view.sources()).isEqualTo(report.sources());
        assertThat(view.page()).isEqualTo(report.page());
    }

    @Test
    void sqlTracesListTheNewestMatchingStatementsInTheirOrderWithAPage() {
        List<SqlTraceEntryDto> entries = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            entries.add(sql(i, i % 2 == 0 ? "select * from orders" : "select * from customers"));
        }
        SqlTraceReport report = new SqlTraceReport(
                true,
                null,
                true,
                false,
                500,
                30,
                100,
                List.of("dataSource"),
                null,
                entries,
                List.of(
                        new SqlTraceGroupDto("select * from orders", "SELECT", 15, 1, 1, false, List.of()),
                        new SqlTraceGroupDto("select * from customers", "SELECT", 15, 1, 1, false, List.of())),
                List.of());

        Map<String, Object> all = McpAgentViews.sqlTraces(report, null, 5);
        assertThat(ids(all.get("entries"))).containsExactly(26L, 27L, 28L, 29L, 30L);
        assertThat(all.get("page")).isEqualTo(new PageMetadata(30, 30, 0, 5, 5, true));
        assertThat(all.get("totalCaptured")).isEqualTo(30L);

        Map<String, Object> orders = McpAgentViews.sqlTraces(report, "ORDERS", 100);
        assertThat(ids(orders.get("entries"))).hasSize(15).allMatch(id -> id % 2 == 0);
        assertThat((List<?>) orders.get("topStatements")).hasSize(1);
        assertThat(orders.get("page")).isEqualTo(new PageMetadata(30, 15, 0, 100, 15, false));

        String shapeId = io.github.jdubois.bootui.engine.sqltrace.SqlStatementNormalizer.shapeId(
                io.github.jdubois.bootui.engine.sqltrace.SqlShapes.fingerprint("select * from orders"));
        Map<String, Object> byShape = McpAgentViews.sqlTraces(report, shapeId, 100);
        assertThat(ids(byShape.get("entries"))).hasSize(15).allMatch(id -> id % 2 == 0);
    }

    @Test
    void restClientTracesListTheNewestMatchingCallsInTheirOrderWithAPage() {
        List<RestClientTraceEntryDto> entries = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            entries.add(restCall(i, i % 2 == 0 ? "api.payments.test" : "api.catalog.test", i % 3 == 0 ? 503 : 200));
        }
        RestClientTraceReport report = new RestClientTraceReport(
                true,
                null,
                true,
                false,
                200,
                30,
                1000,
                List.of("RestClient"),
                null,
                entries,
                List.of(
                        new RestClientTraceGroupDto("GET", "api.payments.test", "/v1", 15, 15, 1, false, List.of()),
                        new RestClientTraceGroupDto("GET", "api.catalog.test", "/v1", 15, 15, 1, false, List.of())),
                List.of());

        Map<String, Object> all = McpAgentViews.restClientTraces(report, null, 5);
        assertThat(restIds(all.get("entries"))).containsExactly(26L, 27L, 28L, 29L, 30L);
        assertThat(all.get("page")).isEqualTo(new PageMetadata(30, 30, 0, 5, 5, true));
        assertThat(all.get("totalCaptured")).isEqualTo(30L);

        Map<String, Object> payments = McpAgentViews.restClientTraces(report, "PAYMENTS", 100);
        assertThat(restIds(payments.get("entries"))).hasSize(15).allMatch(id -> id % 2 == 0);
        assertThat((List<?>) payments.get("topCalls")).hasSize(1);
        assertThat(payments.get("page")).isEqualTo(new PageMetadata(30, 15, 0, 100, 15, false));

        assertThat(restIds(McpAgentViews.restClientTraces(report, "503", 100).get("entries")))
                .as("a status is matched as text")
                .hasSize(10)
                .allMatch(id -> id % 3 == 0);
        assertThat(restIds(
                        McpAgentViews.restClientTraces(report, "request-7", 100).get("entries")))
                .containsExactly(7L);
    }

    @Test
    void startupListsTheSlowestMatchingStepsFirst() {
        StartupReport report = new StartupReport(List.of(
                new StartupStepDto(1, null, "spring.context.refresh", 900, List.of()),
                new StartupStepDto(2, 1L, "spring.beans.instantiate", 40, List.of(new TagDto("beanName", "orders"))),
                new StartupStepDto(3, 1L, "spring.beans.instantiate", 300, List.of(new TagDto("beanName", "db")))));

        Map<String, Object> slowest = McpAgentViews.startup(report, null, 2);
        assertThat(((List<?>) slowest.get("steps")).stream().map(step -> ((StartupStepDto) step).id()))
                .containsExactly(1L, 3L);
        assertThat(slowest.get("page")).isEqualTo(new PageMetadata(3, 3, 0, 2, 2, true));

        Map<String, Object> bean = McpAgentViews.startup(report, "orders", 25);
        assertThat(((List<?>) bean.get("steps")).stream().map(step -> ((StartupStepDto) step).id()))
                .containsExactly(2L);
    }

    @Test
    void logTailKeepsTheNewestMatchingLinesOldestFirst() {
        List<LogLineDto> lines = List.of(
                new LogLineDto(1, "INFO", "app.Orders", "one", "main", false),
                new LogLineDto(2, "WARN", "app.Orders", "two", "main", false),
                new LogLineDto(3, "INFO", "app.Billing", "three", "main", false),
                new LogLineDto(4, "WARN", "app.Billing", "four", "main", false));

        Map<String, Object> newest = McpAgentViews.logTail(lines, null, 2);
        assertThat(messages(newest)).containsExactly("three", "four");
        assertThat(newest.get("page")).isEqualTo(new PageMetadata(4, 4, 0, 2, 2, true));

        Map<String, Object> warnings = McpAgentViews.logTail(lines, "warn", 50);
        assertThat(messages(warnings)).containsExactly("two", "four");
        assertThat(warnings.get("page")).isEqualTo(new PageMetadata(4, 2, 0, 50, 2, false));
    }

    @Test
    void queryOnlyCandidatesRemainSearchableAheadOfDependenciesWithNoFindings() {
        var candidates =
                new io.github.jdubois.bootui.core.dto.DependencyAssessmentDto(true, false, List.of("UNFETCHED-ID"), 1);
        var candidate = new DependencyDto(
                "org.example", "candidate", "1", "org.example:candidate", "maven", 0, "NONE", List.of(), candidates);
        var report = new DependenciesReport(
                true,
                3,
                1,
                List.of(),
                null,
                null,
                List.of(
                        dependency("org.example", "safe", List.of()),
                        candidate,
                        dependency("org.example", "risky", List.of(vulnerability("GHSA-1", "CVE-2026-1")))),
                null,
                null);
        assertThat(artifacts(McpAgentViews.vulnerabilities(report, null, 2))).containsExactly("risky", "candidate");
        var searched = McpAgentViews.vulnerabilities(report, "unfetched-id", 10);
        assertThat(artifacts(searched)).containsExactly("candidate");
        assertThat(((List<?>) searched.get("dependencies")).get(0)).isEqualTo(candidate);
        assertThat(searched).containsEntry("vulnerable", 1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void candidateTotalsSurvivePagingAndSearchWhileOnlyTheProjectedIdPreviewIsShortened() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            ids.add("CANDIDATE-" + i + "-" + "x".repeat(220));
        }
        var assessment = new io.github.jdubois.bootui.core.dto.DependencyAssessmentDto(true, false, ids, 105);
        var candidate = new DependencyDto(
                "org.example", "candidate", "1", "org.example:candidate", "maven", 0, "NONE", List.of(), assessment);
        List<DependencyDto> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            rows.add(dependency("org.example", "risky-" + i, List.of(vulnerability("GHSA-" + i, "CVE-2026-" + i))));
        }
        rows.add(candidate);
        rows.add(new DependencyDto(
                "org.example",
                "other",
                "1",
                "org.example:other",
                "maven",
                0,
                "NONE",
                List.of(),
                new io.github.jdubois.bootui.core.dto.DependencyAssessmentDto(true, false, List.of("OTHER"), 2)));
        var report = new DependenciesReport(true, 12, 10, List.of(), null, null, rows, null, null);
        var firstPage = McpAgentViews.vulnerabilities(report, null, 10);
        assertThat((Map<String, Object>) firstPage.get("advisories"))
                .containsEntry("unassessedCandidates", 107L)
                .containsEntry("candidateIdsListed", 0L)
                .containsEntry("candidateIdsOmitted", 0L);
        assertThat((String) ((Map<String, Object>) firstPage.get("advisories")).get("hint"))
                .contains("full report", "not findings");
        assertThat(firstPage.get("page")).isEqualTo(new PageMetadata(12, 12, 0, 10, 10, true));

        var searched = McpAgentViews.vulnerabilities(report, "CANDIDATE-99-", 1);
        var projected = ((List<DependencyDto>) searched.get("dependencies")).get(0);
        assertThat(projected.assessment().unassessedAdvisoryIds()).hasSize(2).startsWith(ids.get(99));
        assertThat(projected.assessment().unassessedAdvisoryCount()).isEqualTo(105);
        assertThat(projected.assessment().queryComplete()).isTrue();
        assertThat(projected.assessment().detailAssessmentComplete()).isFalse();
        assertThat(searched.get("page")).isEqualTo(new PageMetadata(12, 1, 0, 1, 1, false));
        assertThat((Map<String, Object>) searched.get("advisories"))
                .containsEntry("unassessedCandidates", 107L)
                .containsEntry("candidateIdsListed", 2L)
                .containsEntry("candidateIdsOmitted", 103L);
        var named = McpAgentViews.vulnerabilities(report, "org.example:candidate", 1);
        assertThat(((List<DependencyDto>) named.get("dependencies"))
                        .get(0)
                        .assessment()
                        .unassessedAdvisoryIds())
                .hasSize(2);
        assertThat((Map<String, Object>) named.get("advisories")).containsEntry("candidateIdsOmitted", 103L);
        assertThat(candidate.assessment().unassessedAdvisoryIds()).hasSize(100);
        assertThat(report.vulnerable()).isEqualTo(10);
        assertThat(projected.vulnerabilities()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void compactVulnerabilityViewsKeepThePublicTriageDecision() {
        var triage = new io.github.jdubois.bootui.core.dto.VulnerabilityTriageDto("ACCEPTED_RISK", "exploitable", null);
        var finding =
                vulnerability("GHSA-1", "CVE-2026-1").withCvssVersion("4.0").withTriage(triage, true);
        var license = LocalLicenseEvidence.fromCandidates(
                List.of(new LocalLicenseEvidence.Candidate("MIT", null)), LocalLicenseEvidence.POM);
        var report = new DependenciesReport(
                true,
                1,
                0,
                List.of(),
                null,
                null,
                List.of(dependency("org.example", "risky", List.of(finding)).withLicense(license)),
                null,
                null);

        var view = McpAgentViews.vulnerabilities(report, null, 10);
        var listed = ((List<DependencyDto>) view.get("dependencies")).get(0);
        assertThat(listed.vulnerabilities().get(0).triage()).isEqualTo(triage);
        assertThat(listed.vulnerabilities().get(0).cvssVersion()).isEqualTo("4.0");
        assertThat(listed.vulnerabilities().get(0).dismissed()).isTrue();
        assertThat(listed.license().entries()).isEqualTo(license.entries());
    }

    @Test
    void vulnerabilitiesListVulnerableDependenciesFirstAndMatchAdvisoryIds() {
        DependenciesReport report = new DependenciesReport(
                true,
                3,
                1,
                List.of(),
                null,
                null,
                List.of(
                        dependency("org.example", "safe", List.of()),
                        dependency("org.example", "risky", List.of(vulnerability("GHSA-1", "CVE-2026-1"))),
                        dependency("org.other", "fine", List.of())),
                null,
                null);

        Map<String, Object> first = McpAgentViews.vulnerabilities(report, null, 2);
        assertThat(artifacts(first)).containsExactly("risky", "safe");
        assertThat(first.get("page")).isEqualTo(new PageMetadata(3, 3, 0, 2, 2, true));
        assertThat(first.get("total")).isEqualTo(3);

        assertThat(artifacts(McpAgentViews.vulnerabilities(report, "cve-2026-1", 10)))
                .containsExactly("risky");
        assertThat(artifacts(McpAgentViews.vulnerabilities(report, "org.other", 10)))
                .containsExactly("fine");

        DependencyVulnerabilityDto malware = new DependencyVulnerabilityDto(
                "MAL-2025-191470",
                "Malicious code in org.example:risky (Maven)",
                "Known malicious package: remove this dependency.",
                "CRITICAL",
                null,
                List.of(),
                List.of(),
                List.of(),
                false);
        DependenciesReport withMalware = new DependenciesReport(
                true,
                1,
                1,
                List.of(),
                null,
                null,
                List.of(dependency("org.example", "risky", List.of(malware))),
                null,
                null);
        Map<String, Object> compactMalware = McpAgentViews.vulnerabilities(withMalware, null, 10);
        DependencyDto listedDep = ((List<DependencyDto>) compactMalware.get("dependencies")).get(0);
        assertThat(listedDep.vulnerabilities().get(0).details()).isNull();
        assertThat(listedDep.vulnerabilities().get(0).summary())
                .startsWith("Known malicious package: remove this dependency rather than upgrading it")
                .endsWith("Malicious code in org.example:risky (Maven)");
    }

    @Test
    @SuppressWarnings("unchecked")
    void compactVulnerabilitiesPreserveAndBoundSearchableLicenceEvidence() {
        var candidates = List.of(
                new LocalLicenseEvidence.Candidate("Apache License, Version 2.0", null),
                new LocalLicenseEvidence.Candidate("x".repeat(160), null),
                new LocalLicenseEvidence.Candidate("MIT", null),
                new LocalLicenseEvidence.Candidate("AGPL-3.0-only", null));
        var license = LocalLicenseEvidence.fromCandidates(candidates, LocalLicenseEvidence.POM);
        var dependency = dependency("org.example", "widget", List.of()).withLicense(license);
        var report = new DependenciesReport(true, 1, 0, List.of(), null, null, List.of(dependency), null, null);

        Map<String, Object> page = McpAgentViews.vulnerabilities(report, "apache-2.0", 10);
        var projected = ((List<DependencyDto>) page.get("dependencies")).get(0);

        assertThat(projected.license().entries()).hasSize(1);
        assertThat(projected.license().entries().get(0).spdxId()).isEqualTo("Apache-2.0");
        assertThat(projected.license().incomplete()).isTrue();
        var longMatch = ((List<DependencyDto>) McpAgentViews.vulnerabilities(report, "x".repeat(90), 10)
                        .get("dependencies"))
                .get(0);
        assertThat(longMatch.license().entries().get(0).value()).hasSize(40);
        var lastMatch = ((List<DependencyDto>)
                        McpAgentViews.vulnerabilities(report, "MIT", 10).get("dependencies"))
                .get(0);
        assertThat(lastMatch.license().entries().get(0).spdxId()).isEqualTo("MIT");
        var categoryMatch = ((List<DependencyDto>) McpAgentViews.vulnerabilities(report, "network copyleft", 10)
                        .get("dependencies"))
                .get(0);
        assertThat(categoryMatch.license().entries().get(0).spdxId()).isEqualTo("AGPL-3.0-only");
        assertThat(dependency.license().entries()).hasSize(4);
    }

    @Test
    void agentStatusSummarizesSensorsAndDetailsTheOneAQueryNames() {
        JavaAgentReport report = agentReport(List.of(sensor("executors"), sensor("network")));

        JavaAgentReport summary = McpAgentViews.agentStatus(report, null);
        assertThat(summary.sensors()).extracting(JavaAgentSensorDto::id).containsExactly("executors", "network");
        assertThat(summary.sensors()).allSatisfy(sensor -> {
            assertThat(sensor.hooks()).isEmpty();
            assertThat(sensor.selfTestSteps()).isEmpty();
            assertThat(sensor.selfTestPassed()).isTrue();
            assertThat(sensor.state()).isEqualTo("INSTALLED");
        });
        assertThat(summary.state()).isEqualTo(JavaAgentReport.ARMED);

        JavaAgentReport detail = McpAgentViews.agentStatus(report, "Network");
        assertThat(detail.sensors()).singleElement().satisfies(sensor -> {
            assertThat(sensor.id()).isEqualTo("network");
            assertThat(sensor.hooks()).hasSize(1);
            assertThat(sensor.selfTestSteps()).containsEntry("connect", "PASSED");
        });
    }

    @Test
    void sensorSwitchReturnsTheUpdatedReportWithTheSelectedSensorsDetails() {
        JavaAgentReport report = agentReport(List.of(sensor("executors"), sensor("security-sinks")));

        JavaAgentReport result = McpAgentSensorSwitches.invoke("security-sinks", () -> report);

        assertThat(result).isEqualTo(McpAgentViews.agentStatus(report, "security-sinks"));
        assertThat(result.sensors()).containsExactly(report.sensors().get(1));
    }

    @Test
    void sensorSwitchRefusalsKeepTheirCanonicalStatusAndReason() {
        for (RuntimeException failure : List.of(
                new IllegalArgumentException("Unknown sensor"), new IllegalStateException("Agent is not armed"))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> McpAgentSensorSwitches.invoke("files", () -> {
                        throw failure;
                    }))
                    .isInstanceOf(McpToolClientException.class)
                    .hasMessage(failure.getMessage())
                    .satisfies(ex -> assertThat(((McpToolClientException) ex).status())
                            .isEqualTo(failure instanceof IllegalArgumentException ? 400 : 409));
        }
        RuntimeException fault = new UnsupportedOperationException("Unexpected fault");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> McpAgentSensorSwitches.invoke("files", () -> {
                    throw fault;
                }))
                .isSameAs(fault);
    }

    @Test
    void liveActivityKeepsTheNewestMatchingEntriesAndSaysWhetherMoreMatched() {
        LiveActivityReport report = new LiveActivityReport(
                true,
                List.of(
                        activity("3", "GET /orders/1"),
                        activity("2", "GET /customers"),
                        activity("1", "GET /orders/2")),
                Map.of("REQUEST", 3),
                null,
                List.of(),
                List.of());

        LiveActivityReport newest = McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of(null), 2);
        assertThat(newest.entries()).extracting(ActivityEntryDto::id).containsExactly("3", "2");
        assertThat(newest.pageInfo()).isEqualTo(new ActivityPageInfo(false, null, true));
        assertThat(newest.typeCounts()).containsEntry("REQUEST", 3);

        LiveActivityReport orders = McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of("/ORDERS"), 2);
        assertThat(orders.entries()).extracting(ActivityEntryDto::id).containsExactly("3", "1");
        assertThat(orders.pageInfo().hasMore()).isFalse();

        // A type is applied here too: not every adapter's feed source filters by type.
        assertThat(McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of("SQL"), 2)
                        .entries())
                .isEmpty();
        assertThat(McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of("request"), 5)
                        .entries())
                .hasSize(3);

        assertThat(McpAgentViews.liveActivityFetch(McpAgentViews.ActivityFilter.of(null), 25))
                .isEqualTo(26);
        assertThat(McpAgentViews.liveActivityFetch(McpAgentViews.ActivityFilter.of("SQL"), 25))
                .isEqualTo(JournalActivityReports.MAX_LIMIT);
        assertThat(McpAgentViews.liveActivityFetch(McpAgentViews.ActivityFilter.of("/orders"), 25))
                .isEqualTo(JournalActivityReports.MAX_LIMIT);
        assertThat(McpAgentViews.adapterType(McpAgentViews.ActivityFilter.of("slow")))
                .as("severity and text are applied by the view, to the newest entries")
                .isNull();
        assertThat(McpAgentViews.adapterType(McpAgentViews.ActivityFilter.of("sql")))
                .isEqualTo("SQL");
    }

    @Test
    void aFilteredLiveActivityReadWhoseWindowMissedOlderEntriesSaysSoInsteadOfReportingNoMatch() {
        // A buffers feed answers with its newest 200 entries of 300 retained: the only /old match is older.
        List<ActivityEntryDto> window = new ArrayList<>();
        for (int i = 300; i > 100; i--) {
            window.add(activity(String.valueOf(i), "GET /new"));
        }
        LiveActivityReport report =
                new LiveActivityReport(true, window, Map.of("REQUEST", 300), null, List.of(), List.of());

        LiveActivityReport old = McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of("/old"), 25);

        assertThat(old.entries()).isEmpty();
        assertThat(old.pageInfo().hasMore()).as("not searched is not absent").isTrue();
        assertThat(old.warnings())
                .singleElement()
                .asString()
                .startsWith("Searched the newest 200 of 300 retained entries;");

        LiveActivityReport requests =
                McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of("REQUEST"), 25);
        assertThat(requests.entries()).hasSize(25);
        assertThat(requests.warnings())
                .singleElement()
                .asString()
                .contains("200 of 300 retained entries of type REQUEST");

        LiveActivityReport whole =
                new LiveActivityReport(true, window.subList(0, 10), Map.of("REQUEST", 10), null, List.of(), List.of());
        LiveActivityReport complete = McpAgentViews.liveActivity(whole, McpAgentViews.ActivityFilter.of("/old"), 25);
        assertThat(complete.pageInfo().hasMore()).isFalse();
        assertThat(complete.warnings()).isEmpty();
    }

    @Test
    void liveActivityQueriesSelectATypeOrSeverityByNameAndOtherwiseMatchText() {
        assertThat(McpAgentViews.ActivityFilter.of("sql"))
                .isEqualTo(new McpAgentViews.ActivityFilter("SQL", null, null));
        assertThat(McpAgentViews.ActivityFilter.of("rest-client"))
                .isEqualTo(new McpAgentViews.ActivityFilter("REST_CLIENT", null, null));
        assertThat(McpAgentViews.ActivityFilter.of("HYPERSISTENCE_OPTIMIZER"))
                .isEqualTo(new McpAgentViews.ActivityFilter("HYPERSISTENCE_OPTIMIZER", null, null));
        assertThat(McpAgentViews.ActivityFilter.of("Slow"))
                .isEqualTo(new McpAgentViews.ActivityFilter(null, "SLOW", null));
        assertThat(McpAgentViews.ActivityFilter.of(" /orders "))
                .isEqualTo(new McpAgentViews.ActivityFilter(null, null, "/orders"));
        assertThat(McpAgentViews.ActivityFilter.of(null)).isEqualTo(new McpAgentViews.ActivityFilter(null, null, null));
    }

    @Test
    void liveActivityQueriesRetainTypeSeverityTextAndDurableScopeQualifiers() {
        McpAgentViews.ActivityFilter filter = McpAgentViews.ActivityFilter.of(
                "SQL slow /orders namespace:prod application:shop run:run-7 instance:host-a route:/api/orders");

        assertThat(filter)
                .isEqualTo(new McpAgentViews.ActivityFilter(
                        "SQL", "SLOW", "/orders", "prod", "shop", "run-7", "host-a", "/api/orders"));
        assertThat(filter.instanceId()).isEqualTo("host-a");
        assertThat(McpAgentViews.liveActivityFetch(filter, 25)).isEqualTo(JournalActivityReports.MAX_LIMIT);
    }

    @Test
    void liveActivityProjectionKeepsOriginsAlignedWithFilteredEntriesAndNamesAmbiguousScope() {
        LiveActivityReport report = new LiveActivityReport(
                true,
                List.of(
                        activity("3", "GET /orders/1"),
                        activity("2", "GET /customers"),
                        activity("1", "GET /orders/2")),
                Map.of("REQUEST", 3),
                null,
                List.of(),
                List.of(),
                new ActivityPageInfo(true, null, false),
                null,
                List.of(
                        origin("3", "prod", "shop", "run-2"),
                        origin("2", "prod", "billing", "run-1"),
                        origin("1", "prod", "shop", "run-1")));

        LiveActivityReport filtered = McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of("/orders"), 2);

        assertThat(McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of(null), 3)
                        .warnings())
                .singleElement()
                .asString()
                .contains("multiple applications and runs");
        assertThat(filtered.entries()).extracting(ActivityEntryDto::id).containsExactly("3", "1");
        assertThat(filtered.origins())
                .extracting(
                        ActivityEntryOriginDto::entryId,
                        ActivityEntryOriginDto::application,
                        ActivityEntryOriginDto::run)
                .containsExactly(tuple("3", "shop", "run-2"), tuple("1", "shop", "run-1"));
        assertThat(filtered.warnings()).singleElement().asString().contains("multiple runs");
    }

    @Test
    void liveActivityProjectionMapsOriginsByEntryIdWhenTheListsAreNotIndexAligned() {
        LiveActivityReport report = new LiveActivityReport(
                true,
                List.of(activity("3", "GET /orders"), activity("2", "GET /customers")),
                Map.of("REQUEST", 2),
                null,
                List.of(),
                List.of(),
                new ActivityPageInfo(true, null, false),
                null,
                List.of(origin("2", "prod", "shop", "run-2"), origin("3", "prod", "shop", "run-1")));

        LiveActivityReport filtered = McpAgentViews.liveActivity(report, McpAgentViews.ActivityFilter.of("REQUEST"), 2);

        assertThat(filtered.origins())
                .extracting(ActivityEntryOriginDto::entryId)
                .containsExactly("3", "2");
    }

    private static ActivityEntryOriginDto origin(String entryId, String namespace, String application, String run) {
        return new ActivityEntryOriginDto(entryId, namespace, application, run, "host-a", "journal", 1, 1);
    }

    @Test
    void pagedViewsKeepEveryFieldOfTheReportTheyProject() {
        SqlTraceReport sql =
                new SqlTraceReport(true, null, true, false, 1, 0, 1, List.of(), null, List.of(), List.of(), List.of());
        assertThat(McpAgentViews.sqlTraces(sql, null, 1).keySet())
                .containsExactlyElementsOf(withPage(SqlTraceReport.class));

        DependenciesReport dependencies =
                new DependenciesReport(true, 0, 0, List.of(), null, null, List.of(), null, null);
        // The vulnerabilities view adds the advisories it left out, before the page.
        List<String> vulnerabilityFields = withPage(DependenciesReport.class);
        vulnerabilityFields.add(vulnerabilityFields.size() - 1, "advisories");
        assertThat(McpAgentViews.vulnerabilities(dependencies, null, 1).keySet())
                .containsExactlyElementsOf(vulnerabilityFields);

        assertThat(McpAgentViews.startup(new StartupReport(List.of()), null, 1).keySet())
                .containsExactlyElementsOf(withPage(StartupReport.class));

        RestClientTraceReport rest = new RestClientTraceReport(
                true, null, true, false, 1, 0, 1, List.of(), null, List.of(), List.of(), List.of());
        assertThat(McpAgentViews.restClientTraces(rest, null, 1).keySet())
                .containsExactlyElementsOf(withPage(RestClientTraceReport.class));
    }

    private static List<Long> restIds(Object entries) {
        return ((List<?>) entries)
                .stream().map(entry -> ((RestClientTraceEntryDto) entry).id()).toList();
    }

    private static RestClientTraceEntryDto restCall(long id, String host, int status) {
        return new RestClientTraceEntryDto(
                id,
                id * 1000,
                "GET",
                "https://" + host + "/v1",
                host,
                "/v1",
                status,
                5,
                status < 400,
                null,
                false,
                "RestClient",
                Map.of(),
                "trace-" + id,
                "main",
                "com.example.Client#call",
                "request-" + id,
                null);
    }

    private static List<String> withPage(Class<? extends Record> type) {
        List<String> names = new ArrayList<>(Arrays.stream(type.getRecordComponents())
                .map(RecordComponent::getName)
                .toList());
        names.add("page");
        return names;
    }

    private static List<Long> ids(Object entries) {
        return ((List<?>) entries)
                .stream().map(entry -> ((SqlTraceEntryDto) entry).id()).toList();
    }

    private static List<String> messages(Map<String, Object> view) {
        return ((List<?>) view.get("entries"))
                .stream().map(line -> ((LogLineDto) line).message()).toList();
    }

    private static List<String> artifacts(Map<String, Object> view) {
        return ((List<?>) view.get("dependencies"))
                .stream()
                        .map(dependency -> ((DependencyDto) dependency).artifactId())
                        .toList();
    }

    private static ActivityEntryDto activity(String id, String summary) {
        String[] parts = summary.split(" ");
        return new ActivityEntryDto(
                id,
                "REQUEST",
                Long.parseLong(id),
                "OK",
                summary,
                null,
                5L,
                null,
                parts[0],
                parts[1],
                200,
                "main",
                false,
                null,
                null,
                false,
                List.of());
    }

    private static SqlTraceEntryDto sql(long id, String statement) {
        return new SqlTraceEntryDto(
                id,
                1_000 + id,
                statement,
                "SELECT",
                "SELECT",
                10,
                0,
                true,
                null,
                null,
                1,
                "c1",
                "main",
                false,
                List.of(),
                null,
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void vulnerabilitiesBoundEachDependencysAdvisoriesAndNameTheWayToTheRest() {
        List<DependencyVulnerabilityDto> advisories = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            advisories.add(advisory("GHSA-" + i, i == 9 ? "CRITICAL" : "MEDIUM", "D".repeat(5000), 8));
        }
        DependenciesReport report = new DependenciesReport(
                true,
                1,
                1,
                List.of(),
                null,
                null,
                List.of(dependency("io.netty", "netty-codec", advisories)),
                null,
                null);

        Map<String, Object> page = McpAgentViews.vulnerabilities(report, null, 10);
        DependencyDto listed = ((List<DependencyDto>) page.get("dependencies")).get(0);
        assertThat(listed.vulnerabilityCount()).isEqualTo(12);
        assertThat(listed.vulnerabilities()).hasSize(McpAgentViews.ADVISORIES_PER_DEPENDENCY);
        assertThat(listed.vulnerabilities().get(0).id()).isEqualTo("GHSA-9");
        assertThat(listed.vulnerabilities()).allSatisfy(advisory -> {
            assertThat(advisory.details()).isNull();
            assertThat(advisory.references()).hasSize(McpAgentViews.ADVISORY_LIST_ITEMS);
            assertThat(advisory.advisorySymbols()).hasSize(McpAgentViews.ADVISORY_LIST_ITEMS);
        });
        Map<String, Object> counts = (Map<String, Object>) page.get("advisories");
        assertThat(counts)
                .containsEntry("listed", 5)
                .containsEntry("omitted", 7)
                .containsEntry("detailsOmitted", 5);
        assertThat((String) counts.get("hint")).contains("exact group:artifact", "exact advisory id or alias");

        DependencyDto named = ((List<DependencyDto>) McpAgentViews.vulnerabilities(report, "IO.NETTY:netty-codec", 10)
                        .get("dependencies"))
                .get(0);
        assertThat(named.vulnerabilities())
                .hasSize(12)
                .allSatisfy(advisory -> assertThat(advisory.details()).isNull());

        Map<String, Object> focused = McpAgentViews.vulnerabilities(report, "cve-GHSA-11", 10);
        DependencyDto withOne = ((List<DependencyDto>) focused.get("dependencies")).get(0);
        assertThat(withOne.vulnerabilities()).hasSize(6);
        assertThat(withOne.vulnerabilities())
                .filteredOn(advisory -> advisory.id().equals("GHSA-11"))
                .singleElement()
                .satisfies(advisory -> {
                    assertThat(advisory.details()).hasSize(5000);
                    assertThat(advisory.references()).hasSize(8);
                });
    }

    private static DependencyDto dependency(
            String groupId, String artifactId, List<DependencyVulnerabilityDto> vulnerabilities) {
        return new DependencyDto(
                groupId,
                artifactId,
                "1.0",
                null,
                "maven",
                vulnerabilities.size(),
                vulnerabilities.isEmpty() ? null : "HIGH",
                vulnerabilities,
                null,
                null);
    }

    private static DependencyVulnerabilityDto advisory(String id, String severity, String details, int items) {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < items; i++) {
            many.add("https://osv.dev/" + id + "/" + i);
        }
        return new DependencyVulnerabilityDto(
                id,
                "summary",
                details,
                severity,
                null,
                List.of("cve-" + id),
                many,
                List.of(),
                false,
                null,
                null,
                false,
                many,
                null,
                null);
    }

    private static DependencyVulnerabilityDto vulnerability(String id, String alias) {
        return new DependencyVulnerabilityDto(
                id,
                "summary",
                "details",
                "HIGH",
                8.0,
                List.of(alias),
                List.of(),
                List.of(),
                false,
                null,
                null,
                false,
                List.of(),
                null,
                null);
    }

    private static JavaAgentSensorDto sensor(String id) {
        return new JavaAgentSensorDto(
                id,
                "INSTALLED",
                true,
                3,
                List.of(),
                5L,
                3L,
                2L,
                0L,
                true,
                null,
                Map.of("connect", "PASSED"),
                List.of(new JavaAgentHookDto(id + ".hook", "advice", "java.net.Socket", true, true, "PASSED", 4)),
                0,
                0,
                3,
                0,
                null,
                null,
                null);
    }

    private static JavaAgentReport agentReport(List<JavaAgentSensorDto> sensors) {
        return new JavaAgentReport(
                JavaAgentReport.ARMED,
                null,
                "2.0.0",
                "2.0.0",
                1,
                1,
                "21",
                "javaagent",
                "/tmp/bootui-agent.jar",
                10L,
                null,
                null,
                sensors,
                List.of(),
                null,
                null,
                List.of("BootUI agent 2.0.0 attached (javaagent)"),
                List.of(),
                null);
    }
}
