package io.github.jdubois.bootui.engine.quarkussecurity;

import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.core.dto.SecurityScanStatusDto;
import io.github.jdubois.bootui.core.dto.SecuritySeverityCountDto;
import io.github.jdubois.bootui.engine.action.ActionOperations;
import io.github.jdubois.bootui.engine.action.SingleFlightAction;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import io.github.jdubois.bootui.engine.security.TlsGroupObservation;
import io.github.jdubois.bootui.engine.security.TlsGroupRule;
import io.github.jdubois.bootui.engine.security.WebSocketOriginObservation;
import io.github.jdubois.bootui.engine.security.WebSocketOriginRule;
import io.github.jdubois.bootui.engine.staticsecurity.SpotBugsAnalyzerVersionRule;
import io.github.jdubois.bootui.engine.staticsecurity.StaticSecurityAnalysisDetector;
import io.github.jdubois.bootui.engine.staticsecurity.StaticSecurityAnalysisRule;
import io.github.jdubois.bootui.engine.support.DetailText;
import io.github.jdubois.bootui.engine.support.SeverityOrder;
import io.github.jdubois.bootui.spi.QuarkusSecurityPermission;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Quarkus-native Security advisor scanner. The Quarkus replacement for the Spring {@code SecurityScanner}:
 * it shares the {@link SecurityReport} DTO (so the panel and UI are identical) but evaluates a
 * framework-specific ruleset over a neutral {@link QuarkusSecuritySnapshot} (Elytron/OIDC, HTTP auth
 * permissions, TLS, CORS, headers, dev exposure, config hygiene). The catalogue lives in
 * {@code docs/QUARKUS-CHECKS.md}. Framework-free: depends only on core DTOs and the SPI carrier.
 */
public final class QuarkusSecurityScanner {

    static final String ANALYZER = "BootUI Quarkus security advisor";
    private static final String DISCLAIMER =
            "Heuristic local checks against the Quarkus security configuration (HTTP auth, OIDC/JWT, TLS, CORS, "
                    + "headers) and authorization annotations. Review prompts only; not a substitute for a manual review.";
    private static final Comparator<SecurityRuleResultDto> IMPORTANCE = Comparator.comparingInt(
                    (SecurityRuleResultDto r) -> SeverityOrder.rank(r.severity()))
            .thenComparing(r -> -r.violationCount())
            .thenComparing(SecurityRuleResultDto::id);

    private final Supplier<QuarkusSecuritySnapshot> snapshotSupplier;
    private final Supplier<Path> projectRootSupplier;
    private final StaticSecurityAnalysisDetector staticSecurityDetector = new StaticSecurityAnalysisDetector();
    private final Clock clock;
    private Supplier<WebSocketOriginObservation> webSocketOrigins = WebSocketOriginObservation::unavailable;
    private Supplier<TlsGroupObservation> tlsGroups = () -> TlsGroupObservation.UNKNOWN;
    private Supplier<io.github.jdubois.bootui.engine.security.AgenticSecurityObservation> agenticSecurity =
            io.github.jdubois.bootui.engine.security.AgenticSecurityObservation::notApplicable;
    private Supplier<io.github.jdubois.bootui.core.dto.PentestingReport> hygieneScan = null;

    public void setTlsGroupsSupplier(Supplier<TlsGroupObservation> supplier) {
        this.tlsGroups = java.util.Objects.requireNonNull(supplier);
    }

    public void setWebSocketOriginsSupplier(Supplier<WebSocketOriginObservation> supplier) {
        this.webSocketOrigins = java.util.Objects.requireNonNull(supplier);
    }

    public void setAgenticSecuritySupplier(
            Supplier<io.github.jdubois.bootui.engine.security.AgenticSecurityObservation> supplier) {
        this.agenticSecurity = java.util.Objects.requireNonNull(supplier);
    }

    public void setPentestingHygieneSupplier(Supplier<io.github.jdubois.bootui.core.dto.PentestingReport> supplier) {
        this.hygieneScan = supplier;
    }

    private final SingleFlightAction singleFlight = new SingleFlightAction();
    /** The synthetic id of an analysisErrors entry when the observation itself failed. */
    static final String ANALYSIS_RULE_ID = "QS-ANALYSIS";

    private final AdvisorScanState<SecurityReport> state =
            new AdvisorScanState<>(SecurityReport::withViolationDetails, QuarkusSecurityScanner::ruleCatalog);

    private QuarkusSecurityScanner(
            Supplier<QuarkusSecuritySnapshot> snapshotSupplier, Clock clock, Supplier<Path> projectRootSupplier) {
        this.snapshotSupplier = snapshotSupplier;
        this.clock = clock;
        this.projectRootSupplier = projectRootSupplier;
    }

    public static QuarkusSecurityScanner usingSnapshot(Supplier<QuarkusSecuritySnapshot> supplier, Clock clock) {
        return new QuarkusSecurityScanner(supplier, clock, () -> null);
    }

    public static QuarkusSecurityScanner usingSnapshot(
            Supplier<QuarkusSecuritySnapshot> supplier, Clock clock, Supplier<Path> projectRootSupplier) {
        return new QuarkusSecurityScanner(supplier, clock, projectRootSupplier);
    }

    public SecurityReport initialReport() {
        return report(
                "NOT_SCANNED",
                "Security checks have not run yet. Run security checks in the panel, or call security_scan"
                        + " (bootui security scan), to evaluate the Quarkus configuration.",
                null,
                List.of(),
                List.of());
    }

    public SecurityReport scan() {
        return singleFlight.run(ActionOperations.SECURITY_SCAN, () -> {
            AdvisorViolationCollector collector = state.collector();
            SecurityReport withWs = WebSocketOriginRule.append(doScan(collector), webSocketOrigins, collector);
            SecurityReport withAi = io.github.jdubois.bootui.engine.security.AgenticSecurityRules.append(
                    withWs, agenticSecurity, collector);
            SecurityReport withHygiene = io.github.jdubois.bootui.engine.security.PentestingHygieneRules.append(
                    withAi, hygieneScan, collector);
            return state.publish(TlsGroupRule.append(withHygiene, tlsGroups.get(), collector), collector);
        });
    }

    public SecurityReport lastReport() {
        return state.currentReport(this::initialReport);
    }

    public AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        return state.ruleViolations(ruleId, scanId, offset, limit);
    }

    public void setViolationRetentionLimit(IntSupplier limit) {
        state.setRetentionLimit(limit);
    }

    private SecurityReport doScan(AdvisorViolationCollector collector) {
        QuarkusSecuritySnapshot snap;
        try {
            snap = snapshotSupplier.get();
            if (snap == null) {
                throw new IllegalStateException();
            }
        } catch (RuntimeException | LinkageError ex) {
            StaticSecurityAnalysisDetector.Inspection inspection = inspectStaticSecurity();
            List<SecurityRuleResultDto> findings = StaticSecurityAnalysisRule.evaluate(inspection, collector);
            List<SecurityRuleResultDto> errors = List.of(error("Quarkus security configuration could not be read."));
            if (inspection.state() == StaticSecurityAnalysisDetector.State.INDETERMINATE) {
                return report(
                        "ERROR",
                        "Could not read Quarkus security configuration or assess static analyzer declarations.",
                        clock.millis(),
                        List.of(),
                        findings,
                        errors,
                        StaticSecurityAnalysisRule.addAssessmentLimitation(AdvisorEvidenceDto.unknown()),
                        inspection.rulesEvaluated());
            }
            return report(
                    "ERROR",
                    "Could not read Quarkus security configuration.",
                    clock.millis(),
                    List.of(),
                    findings,
                    errors,
                    AdvisorEvidenceDto.unknown(),
                    inspection.rulesEvaluated());
        }
        QuarkusSecurityChecks.Evaluation evaluation = QuarkusSecurityChecks.evaluateObserved(snap, collector);
        List<SecurityRuleResultDto> violations = new java.util.ArrayList<>(evaluation.findings());
        StaticSecurityAnalysisDetector.Inspection inspection = inspectStaticSecurity();
        violations.addAll(StaticSecurityAnalysisRule.evaluate(inspection, collector));
        List<String> policyLabels = snap.permissions().stream()
                .map(QuarkusSecurityScanner::policyLabel)
                .distinct()
                .toList();
        List<SecurityRuleResultDto> errors = snap.evidence().failures().stream()
                .map(QuarkusSecurityScanner::error)
                .toList();
        boolean partial = !evaluation.evidence().coverageComplete();
        AdvisorEvidenceDto evidence = inspection.state() == StaticSecurityAnalysisDetector.State.INDETERMINATE
                ? StaticSecurityAnalysisRule.addAssessmentLimitation(evaluation.evidence())
                : evaluation.evidence();
        partial |= !evidence.coverageComplete();
        String message = partial
                ? "Known Quarkus security declarations analysed; unsupported or unreadable observations remain incomplete."
                : "Quarkus security configuration analysed.";
        if (inspection.state() == StaticSecurityAnalysisDetector.State.INDETERMINATE) {
            message += " Static analyzer configuration could not be assessed.";
        }
        return report(
                partial ? "PARTIAL" : "SCANNED",
                message,
                clock.millis(),
                policyLabels,
                violations,
                errors,
                evidence,
                QuarkusSecurityChecks.ruleCount() + inspection.rulesEvaluated());
    }

    private StaticSecurityAnalysisDetector.Inspection inspectStaticSecurity() {
        try {
            return staticSecurityDetector.inspect(projectRootSupplier == null ? null : projectRootSupplier.get());
        } catch (RuntimeException | LinkageError ex) {
            return new StaticSecurityAnalysisDetector.Inspection(StaticSecurityAnalysisDetector.State.INDETERMINATE);
        }
    }

    /**
     * One HTTP permission, identified by its name, paths, methods and policy, for example
     * {@code admin: /admin, /admin/* → policy admin-role (all methods)}. Names and policy names that are not plain
     * identifiers are replaced with a placeholder, and paths and methods are flattened and bounded, so configuration
     * text is never echoed unchecked.
     */
    static String policyLabel(QuarkusSecurityPermission p) {
        String paths = p.paths() == null || p.paths().isBlank()
                ? "/*"
                : DetailText.sanitize(String.join(", ", p.paths().split("\\s*,\\s*")), 160);
        String methods = p.methods() == null || p.methods().isBlank()
                ? "all methods"
                : DetailText.sanitize(String.join(", ", p.methods().split("\\s*,\\s*")), 80);
        StringBuilder label = new StringBuilder()
                .append(identifier(p.name(), "unnamed permission"))
                .append(": ")
                .append(paths)
                .append(" → policy ")
                .append(identifier(p.policy(), "(name omitted)"))
                .append(" (")
                .append(methods);
        if (!p.knownPolicy()) {
            label.append(", custom policy not analysed");
        }
        if ("jaxrs".equals(p.appliesTo())) {
            label.append(", JAX-RS only");
        }
        if (p.shared()) {
            label.append(", shared");
        }
        return label.append(')').toString();
    }

    private static String identifier(String value, String placeholder) {
        return value != null && value.length() <= 64 && value.matches("[A-Za-z0-9_-]+") ? value : placeholder;
    }

    private SecurityReport report(
            String status, String message, Long scannedAt, List<String> policyLabels, List<SecurityRuleResultDto> raw) {
        return report(status, message, scannedAt, policyLabels, raw, List.of());
    }

    /** The rule ids detail reads know: every check, plus the analysis entry {@link #error} lists in analysisErrors. */
    private static List<String> ruleCatalog() {
        List<String> catalog = new java.util.ArrayList<>(QuarkusSecurityChecks.ruleIds());
        catalog.add(ANALYSIS_RULE_ID);
        catalog.add(StaticSecurityAnalysisDetector.RULE_ID);
        catalog.add(SpotBugsAnalyzerVersionRule.RULE_ID);
        catalog.add(WebSocketOriginRule.ID);
        catalog.add(TlsGroupRule.ID);
        catalog.addAll(io.github.jdubois.bootui.engine.security.AgenticSecurityRules.RULE_IDS);
        catalog.addAll(io.github.jdubois.bootui.engine.security.PentestingHygieneRules.ruleIds());
        return catalog;
    }

    private static SecurityRuleResultDto error(String message) {
        return new SecurityRuleResultDto(
                ANALYSIS_RULE_ID,
                "Quarkus security observation failed",
                "Analysis",
                "INFO",
                message,
                "ERROR",
                0,
                List.of(),
                "Review local configuration and retry the explicit scan.",
                "");
    }

    private SecurityReport report(
            String status,
            String message,
            Long scannedAt,
            List<String> policyLabels,
            List<SecurityRuleResultDto> raw,
            List<SecurityRuleResultDto> errors) {
        return report(status, message, scannedAt, policyLabels, raw, errors, AdvisorEvidenceDto.unknown());
    }

    private SecurityReport report(
            String status,
            String message,
            Long scannedAt,
            List<String> policyLabels,
            List<SecurityRuleResultDto> raw,
            List<SecurityRuleResultDto> errors,
            AdvisorEvidenceDto evidence) {
        return report(
                status, message, scannedAt, policyLabels, raw, errors, evidence, QuarkusSecurityChecks.ruleCount());
    }

    private SecurityReport report(
            String status,
            String message,
            Long scannedAt,
            List<String> policyLabels,
            List<SecurityRuleResultDto> raw,
            List<SecurityRuleResultDto> errors,
            AdvisorEvidenceDto evidence,
            int rulesEvaluated) {
        List<SecurityRuleResultDto> violations = raw.stream().sorted(IMPORTANCE).toList();
        SecurityScanStatusDto scan = new SecurityScanStatusDto(
                ANALYZER, status, message, scannedAt, rulesEvaluated, policyLabels.size(), violations.size());
        return new SecurityReport(
                true,
                DISCLAIMER,
                policyLabels,
                policyLabels.size(),
                rulesEvaluated,
                violations.size(),
                severityCounts(violations),
                scan,
                violations,
                errors,
                evidence);
    }

    public SecurityReport applyDismissals(SecurityReport report, Set<String> dismissedIds) {
        if (report == null || dismissedIds == null || dismissedIds.isEmpty()) {
            return report;
        }
        List<SecurityRuleResultDto> marked = report.results().stream()
                .map(r -> r.withDismissed(dismissedIds.contains(r.id())))
                .toList();
        List<SecurityRuleResultDto> active =
                marked.stream().filter(r -> !r.dismissed()).toList();
        SecurityScanStatusDto s = report.scan();
        SecurityScanStatusDto scan = new SecurityScanStatusDto(
                s.analyzer(),
                s.status(),
                s.message(),
                s.scannedAt(),
                s.rulesEvaluated(),
                s.filterChainsAnalyzed(),
                active.size());
        return new SecurityReport(
                report.localOnly(),
                report.disclaimer(),
                report.filterChains(),
                report.filterChainsAnalyzed(),
                report.rulesEvaluated(),
                active.size(),
                severityCounts(active),
                scan,
                marked,
                report.analysisErrors(),
                report.evidence(),
                report.violationDetails());
    }

    private List<SecuritySeverityCountDto> severityCounts(List<SecurityRuleResultDto> results) {
        Map<String, Integer> counts = SeverityOrder.occurrenceCounts(
                results, SecurityRuleResultDto::severity, SecurityRuleResultDto::violationCount);
        return counts.entrySet().stream()
                .map(entry -> new SecuritySeverityCountDto(entry.getKey(), entry.getValue()))
                .toList();
    }
}
