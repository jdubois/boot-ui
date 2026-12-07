package io.github.jdubois.bootui.engine.security;

import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.core.dto.SecurityScanStatusDto;
import io.github.jdubois.bootui.core.dto.SecuritySeverityCountDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorFindingIdentity;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolation;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import io.github.jdubois.bootui.engine.support.DetailText;
import io.github.jdubois.bootui.engine.support.SeverityOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

/**
 * Shared explicit-scan OWASP Agentic Top 10 rules ({@code SEC-AI-001} through {@code SEC-AI-004}) integrated across the
 * Spring MVC, Spring WebFlux, and Quarkus Security advisors. Confirmed absence of AI frameworks and MCP/AI routes is
 * not applicable and leaves rule counts, scores, and coverage completeness untouched.
 */
public final class AgenticSecurityRules {

    public static final String RULE_PUBLIC_ENDPOINT = "SEC-AI-001";
    public static final String NAME_PUBLIC_ENDPOINT = "Publicly accessible AI or MCP endpoint";
    public static final String SEVERITY_PUBLIC_ENDPOINT = "HIGH";

    public static final String RULE_UNPROTECTED_TOOL = "SEC-AI-002";
    public static final String NAME_UNPROTECTED_TOOL =
            "AI tool method reaches side-effecting operations without authorization";
    public static final String SEVERITY_UNPROTECTED_TOOL = "HIGH";

    public static final String RULE_UNBOUNDED_MODEL = "SEC-AI-003";
    public static final String NAME_UNBOUNDED_MODEL = "AI model configuration has no explicit token or iteration limit";
    public static final String SEVERITY_UNBOUNDED_MODEL = "MEDIUM";

    public static final String RULE_ANONYMOUS_TOOL_RUNTIME = "SEC-AI-004";
    public static final String NAME_ANONYMOUS_TOOL_RUNTIME =
            "Anonymous request invoked AI tools or hit token truncation at runtime";
    public static final String SEVERITY_ANONYMOUS_TOOL_RUNTIME = "MEDIUM";

    public static final List<String> RULE_IDS =
            List.of(RULE_PUBLIC_ENDPOINT, RULE_UNPROTECTED_TOOL, RULE_UNBOUNDED_MODEL, RULE_ANONYMOUS_TOOL_RUNTIME);

    public static final String LEARN_MORE = "https://genai.owasp.org/";
    private static final String CATEGORY = "AI & Agentic Security";
    private static final int MAX_SAMPLES = 10;

    private AgenticSecurityRules() {}

    public static SecurityReport append(
            SecurityReport report, Supplier<AgenticSecurityObservation> supplier, AdvisorViolationCollector collector) {
        AgenticSecurityObservation observation;
        try {
            observation = supplier == null ? AgenticSecurityObservation.notApplicable() : supplier.get();
            if (observation == null) {
                observation = AgenticSecurityObservation.notApplicable();
            }
        } catch (RuntimeException | LinkageError ex) {
            observation = new AgenticSecurityObservation(true, List.of(), List.of(), List.of(), List.of(), false, true);
        }

        boolean hasFindings = !observation.publicAiRoutes().isEmpty()
                || !observation.unprotectedSideEffectTools().isEmpty()
                || !observation.unboundedModelConfigs().isEmpty()
                || !observation.anonymousRuntimeToolRoutes().isEmpty();
        if (!observation.aiSurfacePresent() && !hasFindings && observation.complete() && !observation.failed()) {
            return report;
        }

        List<SecurityRuleResultDto> results = new ArrayList<>(report.results());
        boolean complete = observation.complete() && !observation.failed();

        if (!observation.publicAiRoutes().isEmpty()) {
            List<AdvisorViolation> violations = observation.publicAiRoutes().stream()
                    .map(route -> AdvisorViolation.of(
                            route.method() + " " + route.pattern() + " (" + route.surfaceKind()
                                    + ") permits unauthenticated access.",
                            AdvisorFindingIdentity.of(
                                    "v1", "scope=app", "route=" + route.method() + " " + route.pattern())))
                    .toList();
            recordAndAdd(
                    results,
                    collector,
                    RULE_PUBLIC_ENDPOINT,
                    NAME_PUBLIC_ENDPOINT,
                    SEVERITY_PUBLIC_ENDPOINT,
                    "An application AI chat or Model Context Protocol (MCP) endpoint is reachable without "
                            + "authentication, exposing model quota, prompts, or connected tools to anonymous callers.",
                    "Require authentication and explicit role/scope authorization on all AI and MCP routes.",
                    violations);
        }

        if (!observation.unprotectedSideEffectTools().isEmpty()) {
            List<AdvisorViolation> violations = observation.unprotectedSideEffectTools().stream()
                    .map(tool -> AdvisorViolation.of(
                            tool.methodSignature() + " reaches " + tool.sideEffectSummary()
                                    + " without method-level authorization.",
                            AdvisorFindingIdentity.of("v1", "scope=app", "tool=" + tool.methodSignature())))
                    .toList();
            recordAndAdd(
                    results,
                    collector,
                    RULE_UNPROTECTED_TOOL,
                    NAME_UNPROTECTED_TOOL,
                    SEVERITY_UNPROTECTED_TOOL,
                    "An AI-callable @Tool method performs database writes, process execution, file mutations, or "
                            + "outbound network calls without @PreAuthorize, @Secured, @RolesAllowed, or "
                            + "@PermissionsAllowed, increasing impact under prompt injection or excessive agency.",
                    "Add explicit method-level authorization and human-in-the-loop confirmation to mutating AI tools.",
                    violations);
        }

        if (!observation.unboundedModelConfigs().isEmpty()) {
            List<AdvisorViolation> violations = observation.unboundedModelConfigs().stream()
                    .map(cfg -> AdvisorViolation.of(
                            cfg + ": no explicit max-tokens or tool-iteration limit declared.",
                            AdvisorFindingIdentity.of("v1", "scope=app", "config=" + cfg)))
                    .toList();
            recordAndAdd(
                    results,
                    collector,
                    RULE_UNBOUNDED_MODEL,
                    NAME_UNBOUNDED_MODEL,
                    SEVERITY_UNBOUNDED_MODEL,
                    "Configured AI model options declare no explicit output-token or tool-iteration ceiling, leaving "
                            + "the application exposed to unbounded token consumption and runaway tool loops.",
                    "Configure explicit max-tokens and tool-execution iteration caps on every AI model client.",
                    violations);
        }

        if (!observation.anonymousRuntimeToolRoutes().isEmpty()) {
            List<AdvisorViolation> violations = observation.anonymousRuntimeToolRoutes().stream()
                    .map(route -> AdvisorViolation.of(
                            route, AdvisorFindingIdentity.of("v1", "scope=app", "runtimeRoute=" + route)))
                    .toList();
            recordAndAdd(
                    results,
                    collector,
                    RULE_ANONYMOUS_TOOL_RUNTIME,
                    NAME_ANONYMOUS_TOOL_RUNTIME,
                    SEVERITY_ANONYMOUS_TOOL_RUNTIME,
                    "Retained runtime journal events show anonymous requests invoking AI tools or hitting output-token "
                            + "truncation on an application route.",
                    "Enforce authentication before AI tool execution and apply per-principal rate and token budgets.",
                    violations);
        }

        int rulesAssessedNow = 0;
        if (observation.routesAssessed() || !observation.publicAiRoutes().isEmpty()) {
            rulesAssessedNow++;
            if (complete && observation.routesAssessed() && collector != null) {
                collector.markConcluded(RULE_PUBLIC_ENDPOINT, AdvisorViolationCollector.ALL_SCOPES);
            }
        }
        if (observation.toolsAssessed()
                || !observation.unprotectedSideEffectTools().isEmpty()) {
            rulesAssessedNow++;
            if (complete && observation.toolsAssessed() && collector != null) {
                collector.markConcluded(RULE_UNPROTECTED_TOOL, AdvisorViolationCollector.ALL_SCOPES);
            }
        }
        if (observation.configsAssessed()
                || !observation.unboundedModelConfigs().isEmpty()) {
            rulesAssessedNow++;
            if (complete && observation.configsAssessed() && collector != null) {
                collector.markConcluded(RULE_UNBOUNDED_MODEL, AdvisorViolationCollector.ALL_SCOPES);
            }
        }
        if (observation.runtimeAssessed()
                || !observation.anonymousRuntimeToolRoutes().isEmpty()) {
            rulesAssessedNow++;
            if (complete && observation.runtimeAssessed() && collector != null) {
                collector.markConcluded(RULE_ANONYMOUS_TOOL_RUNTIME, AdvisorViolationCollector.ALL_SCOPES);
            }
        }

        results.sort(Comparator.comparingInt((SecurityRuleResultDto r) -> SeverityOrder.rank(r.severity()))
                .thenComparing(Comparator.comparingInt(SecurityRuleResultDto::violationCount)
                        .reversed())
                .thenComparing(SecurityRuleResultDto::id));

        List<SecurityRuleResultDto> errors = new ArrayList<>(report.analysisErrors());
        if (observation.failed() && !hasFindings) {
            errors.add(new SecurityRuleResultDto(
                    RULE_PUBLIC_ENDPOINT,
                    NAME_PUBLIC_ENDPOINT,
                    CATEGORY,
                    SEVERITY_PUBLIC_ENDPOINT,
                    "Passive AI/MCP security inspection failed.",
                    "ERROR",
                    0,
                    List.of("Passive AI/MCP security collection failed; no exception text is exposed."),
                    "Inspect application AI/MCP bean configuration.",
                    LEARN_MORE));
        }

        List<String> limitations = new ArrayList<>(report.evidence().limitations());
        if (!complete) {
            limitations.add("AI and MCP security coverage is incomplete: bounded metadata or runtime journal "
                    + "inspection did not complete.");
        }
        boolean usable = report.evidence().usable() || observation.aiSurfacePresent() || hasFindings;
        AdvisorEvidenceDto evidence =
                new AdvisorEvidenceDto(usable, report.evidence().coverageComplete() && complete, limitations);
        int evaluated = report.rulesEvaluated() + rulesAssessedNow;
        int activeRuleRows = (int) results.stream().filter(r -> !r.dismissed()).count();
        var old = report.scan();
        String status = old.status();
        if (!complete || "DISABLED".equals(status)) {
            if (!"ERROR".equals(status)) {
                status = complete ? "SCANNED" : "PARTIAL";
            }
        }
        var scan = new SecurityScanStatusDto(
                old.analyzer(),
                status,
                old.message() + " AI and MCP surfaces reviewed.",
                old.scannedAt(),
                evaluated,
                old.filterChainsAnalyzed(),
                activeRuleRows);
        var severities = SeverityOrder.occurrenceCounts(
                        List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO"),
                        results,
                        r -> !r.dismissed(),
                        SecurityRuleResultDto::severity,
                        SecurityRuleResultDto::violationCount)
                .entrySet()
                .stream()
                .map(e -> new SecuritySeverityCountDto(e.getKey(), e.getValue()))
                .toList();
        return new SecurityReport(
                report.localOnly(),
                report.disclaimer(),
                report.filterChains(),
                report.filterChainsAnalyzed(),
                evaluated,
                activeRuleRows,
                severities,
                scan,
                results,
                errors,
                evidence,
                report.violationDetails());
    }

    private static void recordAndAdd(
            List<SecurityRuleResultDto> results,
            AdvisorViolationCollector collector,
            String id,
            String name,
            String severity,
            String description,
            String recommendation,
            List<AdvisorViolation> violations) {
        List<String> samples;
        if (collector != null) {
            samples = AdvisorViolation.texts(
                    collector.record(id, violations.size(), violations, DetailText::sanitize, MAX_SAMPLES));
        } else {
            samples = violations.stream()
                    .limit(MAX_SAMPLES)
                    .map(v -> DetailText.sanitize(v.text()))
                    .toList();
        }
        results.add(new SecurityRuleResultDto(
                id,
                name,
                CATEGORY,
                severity,
                description,
                "VIOLATION",
                violations.size(),
                samples,
                recommendation,
                LEARN_MORE));
    }
}
