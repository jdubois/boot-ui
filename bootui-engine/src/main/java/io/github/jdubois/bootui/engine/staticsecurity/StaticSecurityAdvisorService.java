package io.github.jdubois.bootui.engine.staticsecurity;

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
import io.github.jdubois.bootui.engine.support.SeverityOrder;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Static-only Security Advisor used when a Spring application has no Spring Security integration. */
public final class StaticSecurityAdvisorService {

    public static final String ANALYZER = "BootUI Static Security Advisor";
    public static final String DISCLAIMER =
            "These limited checks inspect local analyzer configuration and supported declared WebSocket origins. "
                    + "They also check default JSSE named groups when available. They do not assess runtime security or "
                    + "verify that a configured analyzer ran.";

    private final Supplier<Path> projectRoot;
    private final Clock clock;
    private Supplier<WebSocketOriginObservation> webSocketOrigins = WebSocketOriginObservation::unavailable;
    private Supplier<TlsGroupObservation> tlsGroups = () -> TlsGroupObservation.UNKNOWN;
    private Supplier<io.github.jdubois.bootui.engine.security.AgenticSecurityObservation> agenticSecurity =
            io.github.jdubois.bootui.engine.security.AgenticSecurityObservation::notApplicable;
    private Supplier<io.github.jdubois.bootui.core.dto.PentestingReport> hygieneScan = null;
    private final StaticSecurityAnalysisDetector detector = new StaticSecurityAnalysisDetector();
    private final SingleFlightAction singleFlight = new SingleFlightAction();
    private final AdvisorScanState<SecurityReport> state =
            new AdvisorScanState<>(SecurityReport::withViolationDetails, StaticSecurityAdvisorService::ruleCatalog);

    private static List<String> ruleCatalog() {
        List<String> ids = new java.util.ArrayList<>();
        ids.add(StaticSecurityAnalysisDetector.RULE_ID);
        ids.add(SpotBugsAnalyzerVersionRule.RULE_ID);
        ids.add(WebSocketOriginRule.ID);
        ids.add(TlsGroupRule.ID);
        ids.addAll(io.github.jdubois.bootui.engine.security.AgenticSecurityRules.RULE_IDS);
        ids.addAll(io.github.jdubois.bootui.engine.security.PentestingHygieneRules.ruleIds());
        return List.copyOf(ids);
    }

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

    public StaticSecurityAdvisorService(Supplier<Path> projectRoot, Clock clock) {
        this.projectRoot = projectRoot;
        this.clock = clock;
    }

    public SecurityReport initialReport() {
        return report(
                "NOT_SCANNED",
                "Security Advisor has not run yet. Run security checks to inspect the local analyzer configuration.",
                null,
                0,
                List.of(),
                AdvisorEvidenceDto.unknown());
    }

    public SecurityReport report() {
        return state.currentReport(this::initialReport);
    }

    public SecurityReport applyDismissals(SecurityReport report, java.util.Set<String> dismissedIds) {
        if (report == null || dismissedIds == null || dismissedIds.isEmpty()) {
            return report;
        }
        List<SecurityRuleResultDto> marked = report.results().stream()
                .map(result -> result.withDismissed(dismissedIds.contains(result.id())))
                .toList();
        List<SecurityRuleResultDto> active =
                marked.stream().filter(result -> !result.dismissed()).toList();
        int violationsFound = active.size();
        SecurityScanStatusDto scan = report.scan();
        SecurityScanStatusDto updatedScan = new SecurityScanStatusDto(
                scan.analyzer(),
                scan.status(),
                scan.message(),
                scan.scannedAt(),
                scan.rulesEvaluated(),
                scan.filterChainsAnalyzed(),
                violationsFound);
        return new SecurityReport(
                report.localOnly(),
                report.disclaimer(),
                report.filterChains(),
                report.filterChainsAnalyzed(),
                report.rulesEvaluated(),
                violationsFound,
                severityCounts(active),
                updatedScan,
                marked,
                report.analysisErrors(),
                report.evidence(),
                report.violationDetails());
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

    public AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        return state.ruleViolations(ruleId, scanId, offset, limit);
    }

    public void setViolationRetentionLimit(IntSupplier limit) {
        state.setRetentionLimit(limit);
    }

    private SecurityReport doScan(AdvisorViolationCollector collector) {
        StaticSecurityAnalysisDetector.Inspection inspection;
        try {
            inspection = detector.inspect(projectRoot == null ? null : projectRoot.get());
        } catch (RuntimeException | LinkageError ex) {
            inspection =
                    new StaticSecurityAnalysisDetector.Inspection(StaticSecurityAnalysisDetector.State.INDETERMINATE);
        }
        return switch (inspection.state()) {
            case NOT_APPLICABLE ->
                report(
                        "DISABLED",
                        "No supported build file was found; static analyzer configuration was not assessed.",
                        clock.millis(),
                        0,
                        List.of(),
                        AdvisorEvidenceDto.unknown());
            case INDETERMINATE ->
                report(
                        "PARTIAL",
                        "Static analyzer configuration could not be assessed from bounded local files.",
                        clock.millis(),
                        0,
                        List.of(),
                        StaticSecurityAnalysisRule.addAssessmentLimitation(AdvisorEvidenceDto.unknown()));
            case CONFIGURED -> {
                List<SecurityRuleResultDto> findings = StaticSecurityAnalysisRule.evaluate(inspection, collector);
                String msg = inspection.spotBugsCompatibility().isPresent()
                        ? "A recognized static analyzer is declared, but the declared SpotBugs version cannot analyze "
                                + "this Java release, so it produces no findings. BootUI does not verify that it ran; "
                                + "runtime security was not assessed."
                        : "A recognized static analyzer is declared. BootUI does not verify that it ran; runtime "
                                + "security was not assessed.";
                yield report(
                        "PARTIAL",
                        msg,
                        clock.millis(),
                        inspection.rulesEvaluated(),
                        findings,
                        AdvisorEvidenceDto.unknown());
            }
            case NOT_CONFIGURED -> {
                List<SecurityRuleResultDto> findings = StaticSecurityAnalysisRule.evaluate(inspection, collector);
                yield report(
                        "PARTIAL",
                        "Static analyzer configuration was not found. Runtime security was not assessed.",
                        clock.millis(),
                        inspection.rulesEvaluated(),
                        findings,
                        AdvisorEvidenceDto.unknown());
            }
        };
    }

    private SecurityReport report(
            String status,
            String message,
            Long scannedAt,
            int rulesEvaluated,
            List<SecurityRuleResultDto> results,
            AdvisorEvidenceDto evidence) {
        int violationsFound = results.size();
        List<SecuritySeverityCountDto> severityCounts = severityCounts(results);
        SecurityScanStatusDto scan =
                new SecurityScanStatusDto(ANALYZER, status, message, scannedAt, rulesEvaluated, 0, violationsFound);
        return new SecurityReport(
                true,
                DISCLAIMER,
                List.of(),
                0,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                List.of(),
                evidence);
    }

    private static List<SecuritySeverityCountDto> severityCounts(List<SecurityRuleResultDto> results) {
        return SeverityOrder.occurrenceCounts(
                        List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO"),
                        results,
                        ignored -> true,
                        SecurityRuleResultDto::severity,
                        SecurityRuleResultDto::violationCount)
                .entrySet()
                .stream()
                .map(entry -> new SecuritySeverityCountDto(entry.getKey(), entry.getValue()))
                .toList();
    }
}
