package io.github.jdubois.bootui.autoconfigure.databaseadvisor;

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

import io.github.jdubois.bootui.autoconfigure.hibernate.SpringHypersistenceOptimizerIntegration;
import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.DatabaseAdvisorDataSourceDto;
import io.github.jdubois.bootui.core.dto.DatabaseAdvisorReport;
import io.github.jdubois.bootui.core.dto.DatabaseAdvisorScanStatusDto;
import io.github.jdubois.bootui.core.dto.OptimizerFindingDto;
import io.github.jdubois.bootui.core.dto.OptimizerReportDto;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.databaseadvisor.DatabaseAdvisorScanner;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerScope;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Thin MVC wiring tests for {@link DatabaseAdvisorController}. The scan logic lives in the engine
 * {@link DatabaseAdvisorScanner} (covered by {@code DatabaseAdvisorScannerTests}/
 * {@code DatabaseAdvisorRulesTests} in {@code bootui-engine}), so here we only assert that {@code GET}
 * returns the cached report, that {@code POST /scan} refreshes the cache, and that both routes feed the
 * adapter's dismissed-rule ids through {@link DatabaseAdvisorScanner#applyDismissals} before
 * serialization.
 */
class DatabaseAdvisorControllerTests {

    private static DatabaseAdvisorReport report(String status, int violationsFound) {
        return new DatabaseAdvisorReport(
                true,
                "disclaimer",
                List.of("dataSource"),
                List.of(new DatabaseAdvisorDataSourceDto(
                        "dataSource", "H2 2.3", "Generic JDBC", "UPPER", "AVAILABLE", null, 4, false)),
                4,
                8,
                violationsFound,
                0,
                0,
                false,
                List.of(),
                new DatabaseAdvisorScanStatusDto(
                        "BootUI Database Advisor", status, "message", null, 8, 4, violationsFound),
                List.of(),
                List.of(),
                AdvisorEvidenceDto.unknown());
    }

    @Test
    void getComposesDatabaseOptimizerFindingsSeparatelyFromBootUiRules() throws Exception {
        DatabaseAdvisorScanner scanner = mock(DatabaseAdvisorScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        when(dismissedRules.snapshot()).thenReturn(new DismissedRulesStore.Snapshot(Set.of(), List.of(), 0));
        when(scanner.dismissedReport(Set.of(), List.of())).thenReturn(report("NOT_SCANNED", 0));
        SpringHypersistenceOptimizerIntegration optimizer = mock(SpringHypersistenceOptimizerIntegration.class);
        when(optimizer.report(OptimizerScope.DATABASE))
                .thenReturn(new OptimizerReportDto(
                        true,
                        List.of(new OptimizerFindingDto(
                                "primary", "PostgreSQLStatementTimeoutEvent", "CONFIGURATION", "CRITICAL", 1)),
                        0));
        DatabaseAdvisorController controller = new DatabaseAdvisorController(scanner, dismissedRules);

        MockMvc withoutOptimizer = standaloneSetup(controller).build();
        withoutOptimizer
                .perform(get("/bootui/api/database-advisor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.optimizer").value(nullValue()));

        controller.setOptimizerIntegration(optimizer);
        standaloneSetup(controller)
                .build()
                .perform(get("/bootui/api/database-advisor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.violationsFound").value(0))
                .andExpect(jsonPath("$.optimizer.findings[0].eventType").value("PostgreSQLStatementTimeoutEvent"))
                .andExpect(jsonPath("$.optimizer.findings[0].category").value("CONFIGURATION"));
    }

    @Test
    void getReturnsCachedInitialReportWithDismissalsApplied() throws Exception {
        DatabaseAdvisorScanner scanner = mock(DatabaseAdvisorScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        DatabaseAdvisorReport initial = report("NOT_SCANNED", 0);
        DatabaseAdvisorReport dismissedView = report("NOT_SCANNED", 0);
        when(scanner.lastReport()).thenReturn(initial);
        when(dismissedRules.snapshot())
                .thenReturn(new DismissedRulesStore.Snapshot(Set.of("DB-IGNORED"), List.of(), 0));
        when(scanner.dismissedReport(eq(Set.of("DB-IGNORED")), eq(List.of()))).thenReturn(dismissedView);

        MockMvc mvc = standaloneSetup(new DatabaseAdvisorController(scanner, dismissedRules))
                .build();

        mvc.perform(get("/bootui/api/database-advisor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"));
        verify(scanner).dismissedReport(Set.of("DB-IGNORED"), List.of());
    }

    @Test
    void scanRefreshesCachedReportAndAppliesDismissals() throws Exception {
        DatabaseAdvisorScanner scanner = mock(DatabaseAdvisorScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        DatabaseAdvisorReport scanned = report("SCANNED", 2);
        when(scanner.scan()).thenReturn(scanned);
        when(dismissedRules.snapshot()).thenReturn(new DismissedRulesStore.Snapshot(Set.of(), List.of(), 0));
        when(scanner.dismissedReport(any(), any())).thenReturn(scanned);

        MockMvc mvc = standaloneSetup(new DatabaseAdvisorController(scanner, dismissedRules))
                .build();

        mvc.perform(post("/bootui/api/database-advisor/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("SCANNED"))
                .andExpect(jsonPath("$.violationsFound").value(2));
        verify(scanner).scan();
    }

    @Test
    void getReturnsTheLastScannedReportAfterAScan() throws Exception {
        DatabaseAdvisorScanner scanner = mock(DatabaseAdvisorScanner.class);
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        DatabaseAdvisorReport scanned = report("SCANNED", 1);
        when(scanner.lastReport()).thenReturn(scanned);
        when(scanner.scan()).thenReturn(scanned);
        when(dismissedRules.snapshot()).thenReturn(new DismissedRulesStore.Snapshot(Set.of(), List.of(), 0));
        when(scanner.dismissedReport(any(), any())).thenReturn(scanned);

        MockMvc mvc = standaloneSetup(new DatabaseAdvisorController(scanner, dismissedRules))
                .build();

        mvc.perform(post("/bootui/api/database-advisor/scan")).andExpect(status().isOk());
        mvc.perform(get("/bootui/api/database-advisor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("SCANNED"));
    }
}
