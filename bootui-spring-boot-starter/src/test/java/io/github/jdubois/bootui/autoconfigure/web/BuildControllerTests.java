package io.github.jdubois.bootui.autoconfigure.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.autoconfigure.safety.PanelAccessFilter;
import io.github.jdubois.bootui.conformance.GradleBuildFixture;
import io.github.jdubois.bootui.core.dto.BuildAdvisorReport;
import io.github.jdubois.bootui.core.dto.MavenBuildReport;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.build.BuildService;
import io.github.jdubois.bootui.engine.panel.BuildPanelPolicy;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.reactive.server.WebTestClient;

class BuildControllerTests {

    private final BuildService service = mock(BuildService.class);
    private final DismissedRulesStore dismissals = mock(DismissedRulesStore.class);
    private final BuildController build = new BuildController(service);
    private final BuildAdvisorController advisor = new BuildAdvisorController(service, dismissals);

    @Test
    void readsNeverScanAndBothAdvisorRoutesApplyCurrentDismissals() {
        var history = new MavenBuildReport(true, "No observed builds", List.of());
        BuildAdvisorReport cached = mock();
        BuildAdvisorReport scanned = mock();
        BuildAdvisorReport filtered = mock();
        when(service.available()).thenReturn(true);
        when(service.dashboardAvailable()).thenReturn(true);
        when(service.report()).thenReturn(history);
        when(service.lastReport()).thenReturn(cached);
        when(dismissals.load()).thenReturn(Set.of("BUILD-001")).thenReturn(Set.of());
        when(service.applyDismissals(cached, Set.of("BUILD-001"))).thenReturn(filtered);
        assertThat(build.build()).isSameAs(history);
        assertThat(advisor.buildAdvisor()).isSameAs(filtered);
        verify(service, never()).scan();

        when(service.scan()).thenReturn(scanned);
        when(service.applyDismissals(scanned, Set.of())).thenReturn(scanned);
        assertThat(advisor.scan()).isSameAs(scanned);
        verify(service).scan();
    }

    @Test
    void historyAndAdvisorHaveIndependentGuardsBeforeProjectDiscovery() throws Exception {
        var properties = new BootUiProperties();
        properties.panel("build").setEnabled(false);
        properties.panel("build-advisor").setReadOnly(true);
        var mvc = standaloneSetup(build, advisor)
                .addFilters(new PanelAccessFilter(properties))
                .build();
        mvc.perform(get("/bootui/api/build"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.panel").value("build"));
        mvc.perform(post("/bootui/api/build-advisor/scan"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.panel").value("build-advisor"));
        verifyNoInteractions(service, dismissals);
    }

    @Test
    void gradleMvcScanIsCachedWithoutEnablingMavenHistory(@TempDir Path root) throws Exception {
        var gradle = GradleBuildFixture.create(root, "build.gradle");
        var mvc = standaloneSetup(new BuildController(gradle), new BuildAdvisorController(gradle, dismissals))
                .setControllerAdvice(new AdvisorViolationExceptionHandler())
                .build();
        mvc.perform(get("/bootui/api/build"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(gradle.dashboardUnavailableReason()));
        mvc.perform(get("/bootui/api/build-advisor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"))
                .andExpect(jsonPath("$.workspace.tool").value("GRADLE"));
        mvc.perform(post("/bootui/api/build-advisor/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules").isNotEmpty());
        var report = gradle.lastReport();
        var rule = report.results().get(0);
        when(dismissals.load()).thenReturn(Set.of(rule.id()));
        mvc.perform(get("/bootui/api/build-advisor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].dismissed").value(true))
                .andExpect(jsonPath("$.violationDetails.scanId")
                        .value(report.violationDetails().scanId()));
    }

    @Test
    void gradleWebFluxRejectsHistoryButServesKotlinBuildChecks(@TempDir Path root) throws Exception {
        var gradle = GradleBuildFixture.create(root, "build.gradle.kts");
        var client = WebTestClient.bindToController(
                        new BuildController(gradle), new BuildAdvisorController(gradle, dismissals))
                .controllerAdvice(new AdvisorViolationExceptionHandler())
                .build();
        client.get().uri("/bootui/api/build").exchange().expectStatus().isEqualTo(409);
        client.post()
                .uri("/bootui/api/build-advisor/scan")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.workspace.buildFile")
                .isEqualTo("build.gradle.kts")
                .jsonPath("$.results")
                .isNotEmpty();
    }

    @Test
    void directRequestsWithoutBuildEvidenceDoNotReadHistoryOrCachedFindingsOrScan() throws Exception {
        var mvc = standaloneSetup(build, advisor)
                .setControllerAdvice(new AdvisorViolationExceptionHandler())
                .build();
        for (var request : List.of(
                get("/bootui/api/build"),
                get("/bootui/api/build-advisor"),
                get("/bootui/api/build-advisor/rules/BUILD-001/violations?scanId=old"),
                post("/bootui/api/build-advisor/scan"))) {
            mvc.perform(request)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error").value(BuildPanelPolicy.UNAVAILABLE));
        }
        verify(service, never()).report();
        verify(service, never()).lastReport();
        verify(service, never()).scan();
        verifyNoInteractions(dismissals);
    }
}
