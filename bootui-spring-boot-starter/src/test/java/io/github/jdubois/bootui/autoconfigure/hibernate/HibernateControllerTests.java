package io.github.jdubois.bootui.autoconfigure.hibernate;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.HibernateDiagnosticDto;
import io.github.jdubois.bootui.core.dto.HibernateReport;
import io.github.jdubois.bootui.core.dto.HibernateRuleResultDto;
import io.github.jdubois.bootui.core.dto.HibernateScanStatusDto;
import io.github.jdubois.bootui.core.dto.OptimizerFindingDto;
import io.github.jdubois.bootui.core.dto.OptimizerReportDto;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.hibernate.HibernateScanner;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerScope;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Thin MVC wiring tests for {@link HibernateController}. The scan logic lives in the engine
 * {@link HibernateScanner} (covered by {@code HibernateScannerTests}/{@code HibernateRulesTests} in
 * {@code bootui-engine}), so here we only assert that {@code GET} returns the cached report, that
 * {@code POST /scan} refreshes the cache, and that both routes feed the adapter's dismissed-rule ids
 * through {@link HibernateScanner#applyDismissals} before serialization. Live Hibernate {@code SessionFactory}
 * statistics are covered separately by {@code HibernateStatisticsControllerTests}.
 */
class HibernateControllerTests {

    private static HibernateReport report(String status, int violationsFound) {
        return new HibernateReport(
                true,
                "disclaimer",
                List.of("com.example.app"),
                4,
                12,
                violationsFound,
                List.of(),
                new HibernateScanStatusDto("BootUI Hibernate Advisor", status, "message", null, 12, 4, violationsFound),
                List.of(),
                AdvisorEvidenceDto.unknown());
    }

    @Test
    void getReturnsCachedInitialReportWithDismissalsApplied() throws Exception {
        HibernateScanner scanner = mock(HibernateScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        HibernateReport initial = report("NOT_SCANNED", 0);
        HibernateReport dismissedView = report("NOT_SCANNED", 0);
        when(scanner.lastReport()).thenReturn(initial);
        when(dismissedRules.snapshot())
                .thenReturn(new DismissedRulesStore.Snapshot(Set.of("HIB-IGNORED"), List.of(), 0));
        when(scanner.dismissedReport(eq(Set.of("HIB-IGNORED")), eq(List.of()))).thenReturn(dismissedView);

        MockMvc mvc = standaloneSetup(new HibernateController(scanner, dismissedRules))
                .build();

        mvc.perform(get("/bootui/api/hibernate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"))
                .andExpect(jsonPath("$.optimizer").value(nullValue()));
        verify(scanner).dismissedReport(Set.of("HIB-IGNORED"), List.of());
    }

    @Test
    void getProjectsRetainedOptimizerFindingsSeparatelyFromBootUiRules() throws Exception {
        HibernateScanner scanner = mock(HibernateScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        SpringHypersistenceOptimizerIntegration optimizer = mock(SpringHypersistenceOptimizerIntegration.class);
        HibernateReport report = report("NOT_SCANNED", 0);
        when(dismissedRules.snapshot()).thenReturn(new DismissedRulesStore.Snapshot(Set.of(), List.of(), 0));
        when(scanner.dismissedReport(Set.of(), List.of())).thenReturn(report);
        when(optimizer.report(OptimizerScope.HIBERNATE))
                .thenReturn(new OptimizerReportDto(
                        true,
                        List.of(new OptimizerFindingDto(
                                "primary",
                                "QueryEvent",
                                "RUNTIME",
                                "CRITICAL",
                                2,
                                "https://vladmihalcea.com/hypersistence-optimizer/docs/user-guide/#QueryEvent",
                                List.of("The [SELECT p FROM Post p WHERE p.id = ?] query was slow."))),
                        0));

        HibernateController controller = new HibernateController(scanner, dismissedRules);
        controller.setOptimizerIntegration(optimizer);
        standaloneSetup(controller)
                .build()
                .perform(get("/bootui/api/hibernate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.violationsFound").value(0))
                .andExpect(jsonPath("$.optimizer.complete").value(true))
                .andExpect(jsonPath("$.optimizer.findings[0].eventType").value("QueryEvent"))
                .andExpect(jsonPath("$.optimizer.findings[0].occurrences").value(2))
                .andExpect(jsonPath("$.optimizer.findings[0].infoUrl")
                        .value("https://vladmihalcea.com/hypersistence-optimizer/docs/user-guide/#QueryEvent"))
                .andExpect(jsonPath("$.optimizer.findings[0].samples[0]")
                        .value("The [SELECT p FROM Post p WHERE p.id = ?] query was slow."));
    }

    @Test
    void scanRefreshesCachedReportAndAppliesDismissals() throws Exception {
        HibernateScanner scanner = mock(HibernateScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        HibernateReport scanned = report("SCANNED", 2);
        when(scanner.scan()).thenReturn(scanned);
        when(dismissedRules.snapshot()).thenReturn(new DismissedRulesStore.Snapshot(Set.of(), List.of(), 0));
        when(scanner.dismissedReport(any(), any())).thenReturn(scanned);

        MockMvc mvc = standaloneSetup(new HibernateController(scanner, dismissedRules))
                .build();

        mvc.perform(post("/bootui/api/hibernate/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("SCANNED"))
                .andExpect(jsonPath("$.violationsFound").value(2))
                .andExpect(jsonPath("$.diagnostics").isArray());
        verify(scanner).scan();
    }

    @Test
    void scanSerializesDiagnosticsAndCoverageNotes() throws Exception {
        HibernateScanner scanner = mock(HibernateScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        HibernateRuleResultDto finding = new HibernateRuleResultDto(
                        "HIB-QUERY-006",
                        "name",
                        "Queries",
                        "LOW",
                        "description",
                        "VIOLATION",
                        1,
                        List.of("Finding"),
                        "recommendation",
                        "https://example.com")
                .withCoverageNote("Incomplete in [default]: 1 repository query method(s) ...");
        HibernateReport base = report("PARTIAL", 1);
        HibernateReport scanned = new HibernateReport(
                base.localOnly(),
                base.disclaimer(),
                base.entityPackages(),
                base.entitiesAnalyzed(),
                base.rulesEvaluated(),
                base.violationsFound(),
                base.severityCounts(),
                base.scan(),
                List.of(finding),
                List.of(new HibernateDiagnosticDto("HIB-QUERY-006", "default", "WARNING", "Partly evaluated.")),
                base.evidence(),
                base.violationDetails());
        when(scanner.scan()).thenReturn(scanned);
        when(dismissedRules.snapshot()).thenReturn(new DismissedRulesStore.Snapshot(Set.of(), List.of(), 0));
        when(scanner.dismissedReport(any(), any())).thenReturn(scanned);

        standaloneSetup(new HibernateController(scanner, dismissedRules))
                .build()
                .perform(post("/bootui/api/hibernate/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.diagnostics[0].source").value("HIB-QUERY-006"))
                .andExpect(jsonPath("$.diagnostics[0].unit").value("default"))
                .andExpect(jsonPath("$.diagnostics[0].level").value("WARNING"))
                .andExpect(jsonPath("$.diagnostics[0].message").value("Partly evaluated."))
                .andExpect(jsonPath("$.results[0].coverageNote")
                        .value("Incomplete in [default]: 1 repository query method(s) ..."));
    }
}
