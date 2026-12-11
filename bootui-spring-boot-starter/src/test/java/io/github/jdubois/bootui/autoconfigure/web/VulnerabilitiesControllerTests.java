package io.github.jdubois.bootui.autoconfigure.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.core.dto.DependencyAssessmentDto;
import io.github.jdubois.bootui.core.dto.DependencyCoverageDto;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.core.dto.DependencyLicenseDto;
import io.github.jdubois.bootui.core.dto.DependencyLicensesDto;
import io.github.jdubois.bootui.core.dto.DependencyVulnerabilityDto;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyInventory;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyProvider;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyReports;
import io.github.jdubois.bootui.engine.vulnerabilities.VulnerabilityScanner;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * MVC wiring tests for {@link VulnerabilitiesController}. The scan/parsing logic lives in
 * {@code OsvVulnerabilityScannerTests}; here we only assert routing/caching and that both routes feed the
 * shared {@link DismissedRulesStore} through {@link DependencyReports#applyTriage} before serialization,
 * mirroring {@code ArchitectureControllerTests}.
 */
class VulnerabilitiesControllerTests {

    @Test
    void licenceEvidenceSerializesIdenticallyAcrossJacksonVersionsAndReadsLegacyRows() throws Exception {
        DependencyDto dependency = dependency("org.example", "sample", "1.0.0")
                .withLicense(new DependencyLicensesDto(
                        List.of(new DependencyLicenseDto("MIT", "MIT", "PERMISSIVE", "Maven POM")), true));
        var jackson2 = new com.fasterxml.jackson.databind.ObjectMapper();
        var jackson3 = tools.jackson.databind.json.JsonMapper.builder().build();

        byte[] json = jackson2.writeValueAsBytes(dependency);
        assertThat(jackson3.writeValueAsBytes(dependency)).isEqualTo(json);
        String current = new String(json, java.nio.charset.StandardCharsets.UTF_8);
        String legacy = current.substring(0, current.lastIndexOf(",\"license\":")) + "}";
        assertThat(jackson2.readValue(legacy, DependencyDto.class).license())
                .isEqualTo(DependencyLicensesDto.unknown());
        assertThat(jackson3.readValue(legacy, DependencyDto.class).license())
                .isEqualTo(DependencyLicensesDto.unknown());
    }

    private static DependencyDto dependency(String groupId, String artifactId, String version) {
        String packageName = groupId + ":" + artifactId;
        return new DependencyDto(
                groupId,
                artifactId,
                version,
                packageName,
                "test",
                0,
                "NONE",
                List.of(),
                DependencyAssessmentDto.unknown());
    }

    private static DependencyDto vulnerableDependency(
            String groupId, String artifactId, String version, String vulnerabilityId, String severity) {
        String packageName = groupId + ":" + artifactId;
        List<DependencyVulnerabilityDto> vulnerabilities = List.of(new DependencyVulnerabilityDto(
                vulnerabilityId, null, null, severity, null, List.of(), List.of(), List.of()));
        return new DependencyDto(
                groupId,
                artifactId,
                version,
                packageName,
                "test",
                vulnerabilities.size(),
                severity,
                vulnerabilities,
                DependencyAssessmentDto.unknown());
    }

    private static DismissedRulesStore emptyDismissedRulesStore() {
        DismissedRulesStore store = mock(DismissedRulesStore.class);
        when(store.vulnerabilitySnapshot())
                .thenReturn(new DismissedRulesStore.VulnerabilitySnapshot(Set.of(), Map.of()));
        return store;
    }

    @Test
    void dependenciesReturnsClasspathInventoryWithoutScanning() throws Exception {
        MockMvc mvc = standaloneSetup(new VulnerabilitiesController(
                        new BootUiProperties(),
                        () -> List.of(dependency("org.example", "sample", "1.0.0")),
                        inventory ->
                                DependencyReports.report(true, "SCANNED", "unused", 1L, 1, inventory.dependencies()),
                        emptyDismissedRulesStore()))
                .build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(true))
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.dependencies[0].packageName").value("org.example:sample"))
                .andExpect(jsonPath("$.dependencies[0].vulnerabilityCount").value(0));
    }

    @Test
    void bothAnswersSayWhyRowsCarryNoRuntimeReach() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        MockMvc mvc = standaloneSetup(new VulnerabilitiesController(
                        properties,
                        () -> List.of(vulnerableDependency("org.example", "sample", "1.0.0", "GHSA-1", "HIGH")),
                        inventory -> DependencyReports.report(true, "SCANNED", "done", 1L, 1, inventory.dependencies()),
                        emptyDismissedRulesStore()))
                .build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runtimeReach.available").value(false))
                .andExpect(jsonPath("$.runtimeReach.unavailableReason")
                        .value(io.github.jdubois.bootui.engine.inventory.VulnerabilityReach.NO_CODE_INVENTORY))
                .andExpect(jsonPath("$.dependencies[0].runtimeReach").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runtimeReach.available").value(false))
                .andExpect(jsonPath("$.dependencies[0].vulnerabilities[0].severity")
                        .value("HIGH"))
                .andExpect(jsonPath("$.dependencies[0].vulnerabilities[0].runtimeReach")
                        .value(org.hamcrest.Matchers.nullValue()));

        BootUiProperties.Panel disabled = new BootUiProperties.Panel();
        disabled.setEnabled(false);
        properties.getPanels().put("code-inventory", disabled);
        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(jsonPath("$.runtimeReach.unavailableReason")
                        .value(io.github.jdubois.bootui.engine.inventory.VulnerabilityReach.CODE_INVENTORY_DISABLED));
    }

    @Test
    void scanUsesScannerWhenEnabled() throws Exception {
        MockMvc mvc = standaloneSetup(new VulnerabilitiesController(
                        new BootUiProperties(),
                        () -> List.of(dependency("org.example", "sample", "1.0.0")),
                        inventory -> DependencyReports.report(true, "SCANNED", "done", 1L, 1, inventory.dependencies()),
                        emptyDismissedRulesStore()))
                .build();

        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("SCANNED"))
                .andExpect(jsonPath("$.scan.message").value("done"))
                .andExpect(jsonPath("$.scan.packagesScanned").value(1));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void preservesArchiveCoverageAcrossInventoryScanAndCachedReads(boolean scanningEnabled) throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getVulnerabilities().setOsvEnabled(scanningEnabled);
        DependencyInventory inventory = new DependencyInventory(
                List.of(
                        dependency("com.example", "resolved", "1.0"),
                        dependency("com.example", "sbom-only", "1.0"),
                        dependency("com.example", "another-sbom-component", "1.0")),
                DependencyCoverageDto.of(3, 1, List.of("mystery-1.0.jar"), 1, List.of("orders.jar")));
        Map<String, Object> coverage = Map.ofEntries(
                Map.entry("status", "INCOMPLETE"),
                Map.entry("archivesFound", 3),
                Map.entry("archivesIdentified", 1),
                Map.entry("archivesUnidentified", 1),
                Map.entry("unidentifiedArchives", List.of("mystery-1.0.jar")),
                Map.entry("unidentifiedArchivesTruncated", false),
                Map.entry("archivesFirstParty", 1),
                Map.entry("firstPartyArchives", List.of("orders.jar")),
                Map.entry("firstPartyArchivesTruncated", false));
        DependencyProvider provider = mock(DependencyProvider.class);
        when(provider.inventory()).thenReturn(inventory);
        VulnerabilityScanner scanner = mock(VulnerabilityScanner.class);
        when(scanner.scan(inventory))
                .thenReturn(DependencyReports.report(
                        true, "SCANNED", "done", 1L, 3, 0, inventory.dependencies(), inventory.coverage()));
        MockMvc mvc = standaloneSetup(
                        new VulnerabilitiesController(properties, provider, scanner, emptyDismissedRulesStore()))
                .build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"))
                .andExpect(jsonPath("$.coverage").value(equalTo(coverage)));
        verifyNoInteractions(scanner);

        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.scan.status").value(scanningEnabled ? "SCANNED" : "DISABLED"))
                .andExpect(jsonPath("$.coverage").value(equalTo(coverage)));
        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.scan.status").value(scanningEnabled ? "SCANNED" : "NOT_SCANNED"))
                .andExpect(jsonPath("$.coverage").value(equalTo(coverage)));
        if (scanningEnabled) {
            verify(scanner).scan(inventory);
        } else {
            verifyNoInteractions(scanner);
        }
    }

    @Test
    void duplicateScanReturnsCanonicalConflictWithoutReplacingCachedReport() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger scans = new AtomicInteger();
        VulnerabilitiesController controller = new VulnerabilitiesController(
                new BootUiProperties(),
                () -> List.of(dependency("org.example", "sample", "1.0.0")),
                inventory -> {
                    scans.incrementAndGet();
                    entered.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Timed out waiting for test latch");
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                    return DependencyReports.report(true, "SCANNED", "done", 1L, 1, inventory.dependencies());
                },
                emptyDismissedRulesStore());
        MockMvc mvc = standaloneSetup(controller)
                .setControllerAdvice(new ActionBusyExceptionHandler())
                .build();
        AtomicReference<Throwable> winnerFailure = new AtomicReference<>();
        Thread winner = new Thread(() -> {
            try {
                mvc.perform(post("/bootui/api/vulnerabilities/scan")).andExpect(status().isOk());
            } catch (Throwable failure) {
                winnerFailure.set(failure);
            }
        });
        winner.start();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"));
        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("BootUI action already in progress"))
                .andExpect(jsonPath("$.operation").value("vulnerabilities.scan"))
                .andExpect(jsonPath("$.activeOperation").value("vulnerabilities.scan"))
                .andExpect(
                        jsonPath("$.message")
                                .value(
                                        "Operation 'vulnerabilities.scan' cannot start while 'vulnerabilities.scan' is in progress."));
        assertThat(scans).hasValue(1);

        release.countDown();
        winner.join(5000);
        assertThat(winnerFailure.get()).isNull();
        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("SCANNED"));
    }

    @Test
    void scanReportsDisabledWhenOsvIsDisabled() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getVulnerabilities().setOsvEnabled(false);
        MockMvc mvc = standaloneSetup(new VulnerabilitiesController(
                        properties,
                        () -> List.of(dependency("org.example", "sample", "1.0.0")),
                        inventory ->
                                DependencyReports.report(true, "SCANNED", "unused", 1L, 1, inventory.dependencies()),
                        emptyDismissedRulesStore()))
                .build();

        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(false))
                .andExpect(jsonPath("$.scan.status").value("DISABLED"))
                .andExpect(jsonPath("$.dependencies[*].packageName", contains("org.example:sample")));
    }

    @Test
    void dependenciesReturnsLastScanReportAfterScan() throws Exception {
        MockMvc mvc = standaloneSetup(new VulnerabilitiesController(
                        new BootUiProperties(),
                        () -> List.of(dependency("org.example", "sample", "1.0.0")),
                        inventory -> DependencyReports.report(true, "SCANNED", "done", 1L, 1, inventory.dependencies()),
                        emptyDismissedRulesStore()))
                .build();

        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("SCANNED"));

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.status").value("SCANNED"))
                .andExpect(jsonPath("$.scan.message").value("done"));
    }

    @Test
    void dependenciesAppliesDismissalsFromTheStoreToTheCachedReport() throws Exception {
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        String key = DependencyReports.dismissalKey("GHSA-DISMISSED", "org.example:sample");
        when(dismissedRules.vulnerabilitySnapshot())
                .thenReturn(new DismissedRulesStore.VulnerabilitySnapshot(Set.of(key), Map.of()));
        DependencyDto vulnerable = vulnerableDependency("org.example", "sample", "1.0.0", "GHSA-DISMISSED", "CRITICAL");
        VulnerabilitiesController controller = new VulnerabilitiesController(
                new BootUiProperties(),
                () -> List.of(vulnerable),
                inventory -> DependencyReports.report(true, "SCANNED", "done", 1L, 1, List.of(vulnerable)),
                dismissedRules);
        MockMvc mvc = standaloneSetup(controller).build();
        // Populate the cached lastScanReport so GET serves it (mirroring dependenciesReturnsLastScanReportAfterScan).
        mvc.perform(post("/bootui/api/vulnerabilities/scan")).andExpect(status().isOk());

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dependencies[0].vulnerabilities[0].dismissed")
                        .value(true))
                .andExpect(jsonPath("$.dependencies[0].vulnerabilityCount").value(0))
                .andExpect(jsonPath("$.vulnerable").value(0));
        verify(dismissedRules, atLeastOnce()).vulnerabilitySnapshot();
    }

    @Test
    void scanAppliesDismissalsFromTheStoreToTheFreshReport() throws Exception {
        DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
        String key = DependencyReports.dismissalKey("GHSA-DISMISSED", "org.example:sample");
        when(dismissedRules.vulnerabilitySnapshot())
                .thenReturn(new DismissedRulesStore.VulnerabilitySnapshot(Set.of(key), Map.of()));
        DependencyDto vulnerable = vulnerableDependency("org.example", "sample", "1.0.0", "GHSA-DISMISSED", "HIGH");
        VulnerabilitiesController controller = new VulnerabilitiesController(
                new BootUiProperties(),
                () -> List.of(vulnerable),
                inventory -> DependencyReports.report(true, "SCANNED", "done", 1L, 1, List.of(vulnerable)),
                dismissedRules);
        MockMvc mvc = standaloneSetup(controller).build();

        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dependencies[0].vulnerabilities[0].dismissed")
                        .value(true))
                .andExpect(jsonPath("$.dependencies[0].vulnerabilityCount").value(0));
    }

    @Test
    void preservesRawAliasClusteringWithoutMergingUpstreamAcrossCachedDismissalRefreshes() throws Exception {
        com.sun.net.httpserver.HttpServer osv =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try {
            osv.createContext("/v1/querybatch", exchange -> {
                byte[] body = """
                        {"results":[{"vulns":[{"id":"GHSA-1"},{"id":"CVE-2026-1111"},{"id":"BIT-CHILD"}]}]}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            osv.createContext("/v1/vulns/GHSA-1", exchange -> {
                byte[] body = """
                        {"id":"GHSA-1","aliases":["CVE-2026-1111"],"database_specific":{"severity":"MEDIUM"},
                         "affected":[{"package":{"ecosystem":"Maven","name":"org.example:sample"},"versions":["1.0.0"]}]}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            osv.createContext("/v1/vulns/CVE-2026-1111", exchange -> {
                byte[] body = """
                        {"id":"CVE-2026-1111","aliases":["GHSA-1"],"database_specific":{"severity":"HIGH"},
                         "affected":[{"package":{"ecosystem":"Maven","name":"org.example:sample"},"versions":["1.0.0"]}]}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            osv.createContext("/v1/vulns/BIT-CHILD", exchange -> {
                byte[] body = """
                        {"id":"BIT-CHILD","upstream":["CVE-2026-1111"],"database_specific":{"severity":"CRITICAL"},
                         "affected":[{"package":{"ecosystem":"Maven","name":"org.example:sample"},"versions":["1.0.0"]}]}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            osv.start();

            String baseUri = "http://127.0.0.1:" + osv.getAddress().getPort();
            BootUiProperties properties = new BootUiProperties();
            properties.getVulnerabilities().setOsvBaseUri(baseUri);
            properties.getVulnerabilities().setEpssEnabled(false);

            DismissedRulesStore dismissedRules = mock(DismissedRulesStore.class);
            when(dismissedRules.vulnerabilitySnapshot())
                    .thenReturn(new DismissedRulesStore.VulnerabilitySnapshot(Set.of("OTHER-RULE"), Map.of()));

            VulnerabilitiesController controller = new VulnerabilitiesController(
                    properties,
                    () -> List.of(dependency("org.example", "sample", "1.0.0")),
                    new OsvVulnerabilityScanner(properties.getVulnerabilities()),
                    dismissedRules);
            MockMvc mvc = standaloneSetup(controller).build();

            mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.scan.vulnerabilitiesFound").value(2))
                    .andExpect(jsonPath("$.dependencies[0].vulnerabilityCount").value(2));

            // Cached GET with non-empty dismissedRules must still keep BIT-CHILD (upstream) separate from GHSA-1/CVE!
            mvc.perform(get("/bootui/api/vulnerabilities"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.scan.vulnerabilitiesFound").value(2))
                    .andExpect(jsonPath("$.dependencies[0].vulnerabilityCount").value(2));
        } finally {
            osv.stop(0);
        }
    }

    @Test
    void customVulnerabilityProviderBeanOverridesDefaultEvenWhenOsvDisabled() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getVulnerabilities().setOsvEnabled(false);

        io.github.jdubois.bootui.spi.VulnerabilityProvider custom =
                new io.github.jdubois.bootui.spi.VulnerabilityProvider() {
                    @Override
                    public String id() {
                        return "custom-enterprise";
                    }

                    @Override
                    public String displayName() {
                        return "Enterprise SCA";
                    }

                    @Override
                    public io.github.jdubois.bootui.spi.VulnerabilityScanOutcome scan(
                            io.github.jdubois.bootui.spi.VulnerabilityScanRequest request) {
                        DependencyDto dep = request.candidates().isEmpty()
                                ? dependency("org.example", "custom", "1.0.0")
                                : request.candidates().get(0);
                        DependencyDto enriched = vulnerableDependency(
                                dep.groupId(), dep.artifactId(), dep.version(), "CORP-2026-01", "HIGH");
                        return io.github.jdubois.bootui.spi.VulnerabilityScanOutcome.scanned(
                                "Scan completed against Enterprise SCA.", 1, List.of(enriched));
                    }
                };

        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.spi.VulnerabilityProvider> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable(org.mockito.ArgumentMatchers.any())).thenReturn(custom);
        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.spi.BasePackageProvider> basePkg =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.engine.inventory.CodeInventoryService>
                codeInv = mock(org.springframework.beans.factory.ObjectProvider.class);

        VulnerabilitiesController controller =
                new VulnerabilitiesController(properties, emptyDismissedRulesStore(), basePkg, provider, codeInv);
        MockMvc mvc = standaloneSetup(controller).build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(true))
                .andExpect(jsonPath("$.scan.scanner").value("Enterprise SCA"))
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"));

        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scan.scanner").value("Enterprise SCA"))
                .andExpect(jsonPath("$.scan.status").value("SCANNED"))
                .andExpect(jsonPath("$.scan.vulnerabilitiesFound").value(1));
    }

    @Test
    void unknownConfiguredProviderFailsClosedWithoutCrashing() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getVulnerabilities().setProvider("unknown-vendor");

        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.spi.BasePackageProvider> basePkg =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.engine.inventory.CodeInventoryService>
                codeInv = mock(org.springframework.beans.factory.ObjectProvider.class);

        VulnerabilitiesController controller =
                new VulnerabilitiesController(properties, emptyDismissedRulesStore(), basePkg, null, codeInv);
        MockMvc mvc = standaloneSetup(controller).build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(false))
                .andExpect(jsonPath("$.scan.status").value("NOT_SCANNED"));

        mvc.perform(post("/bootui/api/vulnerabilities/scan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(false))
                .andExpect(jsonPath("$.scan.status").value("DISABLED"));
    }

    @Test
    void selectsNexusIqProviderFromConfiguration() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getVulnerabilities().setProvider("nexus-iq");

        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.spi.BasePackageProvider> basePkg =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.engine.inventory.CodeInventoryService>
                codeInv = mock(org.springframework.beans.factory.ObjectProvider.class);

        VulnerabilitiesController controller =
                new VulnerabilitiesController(properties, emptyDismissedRulesStore(), basePkg, null, codeInv);
        MockMvc mvc = standaloneSetup(controller).build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(false))
                .andExpect(jsonPath("$.scan.scanner").value("Sonatype Nexus IQ"))
                .andExpect(jsonPath("$.scan.message")
                        .value("Sonatype Nexus IQ scanning requires bootui.vulnerabilities.nexus-iq.base-uri."));
    }

    @Test
    void selectsDependencyTrackProviderFromConfiguration() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getVulnerabilities().setProvider("dependency-track");

        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.spi.BasePackageProvider> basePkg =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.engine.inventory.CodeInventoryService>
                codeInv = mock(org.springframework.beans.factory.ObjectProvider.class);

        VulnerabilitiesController controller =
                new VulnerabilitiesController(properties, emptyDismissedRulesStore(), basePkg, null, codeInv);
        MockMvc mvc = standaloneSetup(controller).build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(false))
                .andExpect(jsonPath("$.scan.scanner").value("OWASP Dependency-Track"))
                .andExpect(
                        jsonPath("$.scan.message")
                                .value(
                                        "OWASP Dependency-Track scanning requires bootui.vulnerabilities.dependency-track.base-uri."));
    }

    @Test
    void selectsSnykProviderFromConfiguration() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getVulnerabilities().setProvider("snyk");

        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.spi.BasePackageProvider> basePkg =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        org.springframework.beans.factory.ObjectProvider<io.github.jdubois.bootui.engine.inventory.CodeInventoryService>
                codeInv = mock(org.springframework.beans.factory.ObjectProvider.class);

        VulnerabilitiesController controller =
                new VulnerabilitiesController(properties, emptyDismissedRulesStore(), basePkg, null, codeInv);
        MockMvc mvc = standaloneSetup(controller).build();

        mvc.perform(get("/bootui/api/vulnerabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanningEnabled").value(false))
                .andExpect(jsonPath("$.scan.scanner").value("Snyk"))
                .andExpect(
                        jsonPath("$.scan.message")
                                .value(
                                        "Snyk scanning requires bootui.vulnerabilities.snyk.token (note: Snyk REST API access requires a Snyk Enterprise plan)."));
    }
}
