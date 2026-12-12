package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.autoconfigure.SpringVulnerabilityProviders;
import io.github.jdubois.bootui.core.dto.DependenciesReport;
import io.github.jdubois.bootui.engine.action.ActionOperations;
import io.github.jdubois.bootui.engine.action.SingleFlightAction;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.inventory.CodeInventoryService;
import io.github.jdubois.bootui.engine.inventory.VulnerabilityReach;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyInventory;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyProvider;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyReports;
import io.github.jdubois.bootui.engine.vulnerabilities.VulnerabilityScanService;
import io.github.jdubois.bootui.engine.vulnerabilities.VulnerabilityScanner;
import io.github.jdubois.bootui.spi.BasePackageProvider;
import io.github.jdubois.bootui.spi.VulnerabilityProvider;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serves the Dependencies advisor.
 *
 * <p>{@code GET} returns the last scan (initially the local dependency inventory, unscanned);
 * {@code POST /scan} queries OSV.dev. Per-vulnerability dismissals (a developer acknowledging a finding they
 * can't immediately fix) are stored in the shared {@link DismissedRulesStore} keyed by
 * {@link DependencyReports#dismissalKey(String, String)} and applied to whichever report is returned,
 * mirroring every other advisor's dismiss/restore wiring.</p>
 *
 * <p>Both answers carry each dependency's runtime reach from Code Inventory, read when answered, never cached with the
 * scan ({@link VulnerabilityReach}); it never changes a finding's severity or any count.</p>
 */
@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/vulnerabilities")
public class VulnerabilitiesController {

    private static final JsonMapper TRIAGE_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private final BootUiProperties properties;

    private final DependencyProvider dependencyProvider;

    private final VulnerabilityScanner legacyScanner;

    private final VulnerabilityScanService scanService;

    private final DismissedRulesStore dismissedRules;
    private final Supplier<CodeInventoryService> codeInventory;
    private final SingleFlightAction singleFlight = new SingleFlightAction();

    private volatile VulnerabilityScanner.ScanResult lastScan;

    @Autowired
    public VulnerabilitiesController(
            BootUiProperties properties,
            DismissedRulesStore dismissedRules,
            ObjectProvider<BasePackageProvider> basePackageProvider,
            ObjectProvider<VulnerabilityProvider> vulnerabilityProvider,
            ObjectProvider<CodeInventoryService> codeInventory) {
        this(
                properties,
                new DependencyCatalog(new PathMatchingResourcePatternResolver(), () -> {
                    BasePackageProvider provider = basePackageProvider.getIfAvailable();
                    return provider == null ? List.of() : provider.basePackages();
                }),
                null,
                createScanService(properties, vulnerabilityProvider),
                dismissedRules,
                codeInventory::getIfUnique);
    }

    private static VulnerabilityScanService createScanService(
            BootUiProperties properties, ObjectProvider<VulnerabilityProvider> vulnerabilityProvider) {
        VulnerabilityProvider resolved = vulnerabilityProvider != null
                ? vulnerabilityProvider.getIfAvailable(
                        () -> SpringVulnerabilityProviders.create(properties.getVulnerabilities()))
                : SpringVulnerabilityProviders.create(properties.getVulnerabilities());
        return new VulnerabilityScanService(
                resolved, SpringVulnerabilityProviders.scanSettings(properties.getVulnerabilities(), resolved));
    }

    public VulnerabilitiesController(
            BootUiProperties properties,
            DismissedRulesStore dismissedRules,
            ObjectProvider<BasePackageProvider> basePackageProvider,
            ObjectProvider<CodeInventoryService> codeInventory) {
        this(properties, dismissedRules, basePackageProvider, null, codeInventory);
    }

    VulnerabilitiesController(
            BootUiProperties properties,
            DependencyProvider dependencyProvider,
            VulnerabilityScanner vulnerabilityScanner,
            DismissedRulesStore dismissedRules) {
        this(properties, dependencyProvider, vulnerabilityScanner, dismissedRules, () -> null);
    }

    VulnerabilitiesController(
            BootUiProperties properties,
            DependencyProvider dependencyProvider,
            VulnerabilityScanner vulnerabilityScanner,
            DismissedRulesStore dismissedRules,
            Supplier<CodeInventoryService> codeInventory) {
        this(properties, dependencyProvider, vulnerabilityScanner, null, dismissedRules, codeInventory);
    }

    private VulnerabilitiesController(
            BootUiProperties properties,
            DependencyProvider dependencyProvider,
            VulnerabilityScanner legacyScanner,
            VulnerabilityScanService scanService,
            DismissedRulesStore dismissedRules,
            Supplier<CodeInventoryService> codeInventory) {
        this.properties = properties;
        this.dependencyProvider = dependencyProvider;
        this.legacyScanner = legacyScanner;
        this.scanService = scanService;
        this.dismissedRules = dismissedRules;
        this.codeInventory = codeInventory;
    }

    /** The report as answered: dismissals marked, then runtime reach read now. */
    private DependenciesReport answer(DependenciesReport report, Map<String, Set<String>> rawAliases) {
        DismissedRulesStore.VulnerabilitySnapshot snapshot = dismissedRules.vulnerabilitySnapshot();
        return VulnerabilityReach.annotate(
                DependencyReports.applyTriage(report, snapshot.rules(), snapshot.triage(), rawAliases),
                codeInventory,
                () -> properties.isPanelEnabled(BootUiPanels.CODE_INVENTORY));
    }

    @PostMapping(value = "/triage", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> triage(@RequestBody(required = false) Resource body) {
        JsonNode request = parseTriage(body);
        dismissedRules.triageVulnerability(
                triageText(request, "key", false),
                triageText(request, "state", false),
                triageText(request, "justification", true));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping(value = "/triage", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> clearTriage(@RequestBody(required = false) Resource body) {
        dismissedRules.clearVulnerabilityTriage(triageText(parseTriage(body), "key", false));
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public DependenciesReport dependencies() {
        VulnerabilityScanner.ScanResult cached = this.lastScan;
        if (cached != null) {
            return answer(cached.report(), cached.rawAliases());
        }
        DependencyInventory inventory = dependencyProvider.inventory();
        if (scanService != null) {
            return answer(scanService.notScannedReport(inventory), null);
        }
        DependenciesReport report = DependencyReports.report(
                properties.getVulnerabilities().isScanningEnabled(),
                "NOT_SCANNED",
                "Dependency inventory loaded. Click Scan with OSV.dev to check for known vulnerabilities.",
                null,
                0,
                0,
                inventory.dependencies(),
                inventory.coverage());
        return answer(report, null);
    }

    @PostMapping("/scan")
    public DependenciesReport scan() {
        DependencyInventory inventory = dependencyProvider.inventory();
        VulnerabilityScanner.ScanResult scanResult;
        if (scanService != null) {
            if (!scanService.scanningEnabled()) {
                scanResult = scanService.disabledResult(inventory);
            } else {
                scanResult = singleFlight.run(ActionOperations.VULNERABILITIES_SCAN, () -> scanService.scan(inventory));
            }
        } else if (!properties.getVulnerabilities().isScanningEnabled()) {
            scanResult = new VulnerabilityScanner.ScanResult(
                    DependencyReports.report(
                            false,
                            "DISABLED",
                            properties.getVulnerabilities().disabledScanMessage(DependencyReports.DEFAULT_SCANNER),
                            null,
                            0,
                            0,
                            inventory.dependencies(),
                            inventory.coverage()),
                    null);
        } else {
            scanResult = singleFlight.run(ActionOperations.VULNERABILITIES_SCAN, () -> {
                if (legacyScanner instanceof OsvVulnerabilityScanner osvScanner) {
                    return osvScanner.scanWithMetadata(inventory);
                }
                return new VulnerabilityScanner.ScanResult(legacyScanner.scan(inventory), null);
            });
        }
        if (!"DISABLED".equals(scanResult.report().status())) {
            this.lastScan = scanResult;
        }
        return answer(scanResult.report(), scanResult.rawAliases());
    }

    private static JsonNode parseTriage(Resource body) {
        JsonNode node;
        if (body == null) {
            throw invalidTriage();
        }
        try (InputStream input = body.getInputStream()) {
            node = TRIAGE_MAPPER.readTree(input);
        } catch (IOException | tools.jackson.core.JacksonException e) {
            node = null;
        }
        if (node == null || !node.isObject()) {
            throw invalidTriage();
        }
        return node;
    }

    private static String triageText(JsonNode request, String name, boolean optional) {
        JsonNode value = request.get(name);
        if (value == null || value.isNull()) {
            if (optional) {
                return null;
            }
            throw invalidTriage();
        }
        if (!value.isString()) {
            throw invalidTriage();
        }
        return value.asString();
    }

    private static AdvisorViolationException invalidTriage() {
        return new AdvisorViolationException(400, "Vulnerability triage requires a JSON object with string fields.");
    }
}
