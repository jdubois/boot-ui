package io.github.jdubois.bootui.cli.ci;

import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.client.JsonValue;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Revalidates a saved CI assessment without contacting the application. */
public final class CiBundleEvaluator {

    private static final int MAX_BUNDLE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_BUNDLE_BYTES_PLUS_ONE = MAX_BUNDLE_BYTES + 1;
    private static final Pattern ASSESSMENT_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}");
    private static final Pattern RULE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    private static final Pattern RUNTIME_KIND = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern ERROR_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9][0-9]*)");
    private static final Set<String> REQUIRED_ROOT_KEYS = Set.of(
            "schemaVersion",
            "assessmentId",
            "status",
            "bootUiVersion",
            "instanceId",
            "runId",
            "policySha256",
            "advisors",
            "errors");
    private static final Set<String> REQUIRED_ROOT_KEYS_V2 = Set.of(
            "schemaVersion",
            "assessmentId",
            "status",
            "frameworkName",
            "bootUiVersion",
            "instanceId",
            "runId",
            "policySha256",
            "advisors",
            "errors");
    private static final Set<String> ALLOWED_ROOT_KEYS = Set.of(
            "schemaVersion",
            "assessmentId",
            "status",
            "bootUiVersion",
            "instanceId",
            "runId",
            "policySha256",
            "advisors",
            "errors",
            "runtimeContext",
            "baseline");
    private static final Set<String> ALLOWED_ROOT_KEYS_V2 = Set.of(
            "schemaVersion",
            "assessmentId",
            "status",
            "frameworkName",
            "bootUiVersion",
            "instanceId",
            "runId",
            "policySha256",
            "advisors",
            "errors",
            "runtimeContext",
            "baseline");
    private static final Set<String> BASELINE_KEYS = Set.of(
            "baselineSha256",
            "newCount",
            "presentCount",
            "fixedCount",
            "inconclusiveCount",
            "findings",
            "omittedFindings");
    private static final Set<String> BASELINE_FINDING_KEYS =
            Set.of("fingerprint", "source", "category", "ruleId", "severity", "state", "reason");
    private static final Set<String> BASELINE_STATES =
            Set.of(CiBaseline.NEW, CiBaseline.PRESENT, CiBaseline.FIXED, CiBaseline.INCONCLUSIVE);
    private static final Set<String> RUNTIME_CONTEXT_KEYS = Set.of(
            "status",
            "workloadAttribution",
            "lowFootprintActive",
            "capturePaused",
            "httpExchangesRead",
            "coverage",
            "observations",
            "omittedObservations",
            "checksNotRunCount",
            "notExercisedRouteCount",
            "limitationsCount");
    private static final Set<String> RUNTIME_CONTEXT_KEYS_WITH_GATE = union(RUNTIME_CONTEXT_KEYS, "gate");
    private static final Set<String> RUNTIME_GATE_KEYS = Set.of("kind", "result", "reason", "affected", "callSites");
    private static final Set<String> RUNTIME_COVERAGE_KEYS = Set.of(
            "sources", "retainedEvents", "byRequestId", "byExecutionId", "byTraceId", "unlinked", "droppedEvents");
    private static final Set<String> RUNTIME_OBSERVATION_KEYS = Set.of("kind", "status", "eligible", "affected");
    private static final Set<String> ADVISOR_KEYS = Set.of(
            "name",
            "required",
            "status",
            "reason",
            "findingCount",
            "rulesSkipped",
            "rulesEvaluated",
            "subjectsAnalyzed",
            "usable",
            "coverageComplete",
            "limitations",
            "findings");
    private static final Set<String> FINDING_KEYS = Set.of("ruleId", "severity", "count");
    private static final Set<String> ERROR_KEYS = Set.of("code");
    private static final Set<String> OPTIONAL_SKIP_REASONS = Set.of(
            "UNAVAILABLE",
            "PANEL_DISABLED",
            "PANEL_READ_ONLY",
            "FRAMEWORK_UNAVAILABLE",
            "REQUEST_FAILED",
            "SCAN_FAILED",
            "REPORT_FAILED",
            "SCAN_REPORT_MISMATCH",
            "EVIDENCE_UNEVALUABLE",
            "ZERO_SUBJECTS",
            "SCAN_INCOMPLETE",
            "INVALID_REPORT",
            "ADVISOR_ERRORS",
            "DETAILS_INCOMPLETE",
            "SUPPRESSION_PRESENT",
            "COUNTS_INCONSISTENT",
            "DETAIL_BUDGET_EXCEEDED",
            "DETAIL_PAGE_FAILED",
            "DETAIL_PAGE_INCONSISTENT",
            "DETAIL_PAGE_NO_PROGRESS",
            "UNKNOWN_SEVERITY");

    private CiBundleEvaluator() {}

    public static Result evaluate(Path bundlePath, String expectedAssessmentId, Path policyPath) throws IOException {
        return evaluate(bundlePath, expectedAssessmentId, policyPath, null);
    }

    public static Result evaluate(Path bundlePath, String expectedAssessmentId, Path policyPath, Path baselinePath)
            throws IOException {
        JsonValue bundle;
        try {
            bundle = readBundle(bundlePath);
            CiBaseline baseline = baselinePath == null ? null : CiBaseline.read(baselinePath);
            return evaluate(bundle, expectedAssessmentId, CiPolicy.read(policyPath), baseline);
        } catch (JsonParseException | IllegalArgumentException | ArithmeticException invalid) {
            return new Result("NOT_ASSESSED", 1);
        }
    }

    static Result evaluateSnapshot(byte[] bundleBytes, String expectedAssessmentId, CiPolicy policy) {
        try {
            return evaluate(parseBundle(bundleBytes), expectedAssessmentId, policy, null);
        } catch (JsonParseException | IllegalArgumentException | ArithmeticException invalid) {
            return new Result("NOT_ASSESSED", 1);
        }
    }

    private static Result evaluate(
            JsonValue bundle, String expectedAssessmentId, CiPolicy policy, CiBaseline expectedBaseline) {
        requireObject(bundle);
        int schemaVersion = schemaVersion(bundle.get("schemaVersion"));
        requireKeys(
                bundle,
                schemaVersion == 1 ? REQUIRED_ROOT_KEYS : REQUIRED_ROOT_KEYS_V2,
                schemaVersion == 1 ? ALLOWED_ROOT_KEYS : ALLOWED_ROOT_KEYS_V2);
        CiFramework framework = schemaVersion == 1
                ? CiFramework.SPRING_BOOT
                : CiFramework.fromName(bundle.get("frameworkName").asString(null));
        if (framework == null
                || !framework.supportsPolicy(policy)
                || !isAssessmentId(expectedAssessmentId)
                || !expectedAssessmentId.equals(bundle.get("assessmentId").asString(null))) {
            throw invalid();
        }
        String reportedStatus = bundle.get("status").asString(null);
        if (reportedStatus == null
                || !Set.of("PASS", "VIOLATION", "NOT_ASSESSED").contains(reportedStatus)) {
            throw invalid();
        }
        JsonValue errors = bundle.get("errors");
        validateErrors(errors);
        if (errors.size() > 0) {
            if (!"NOT_ASSESSED".equals(reportedStatus)) {
                throw invalid();
            }
            return new Result("NOT_ASSESSED", 1);
        }
        if ("NOT_ASSESSED".equals(reportedStatus)
                || !policy.sha256().equals(bundle.get("policySha256").asString(null))
                || !isHexDigest(bundle.get("policySha256").asString(null))
                || !isSafeVersion(bundle.get("bootUiVersion").asString(null))
                || !isInstanceId(bundle.get("instanceId").asString(null))
                || !isRunId(bundle.get("runId").asString(null))) {
            throw invalid();
        }
        boolean gateViolation = validateRuntimeContext(bundle.get("runtimeContext"), policy);

        JsonValue advisors = bundle.get("advisors");
        if (!advisors.isArray() || advisors.size() != policy.advisors().size()) {
            throw invalid();
        }
        Set<CiPolicy.Advisor> seen = new HashSet<>();
        boolean violation = gateViolation;
        long totalFindingCount = 0;
        for (JsonValue advisor : advisors.values()) {
            CiPolicy.Advisor name = validateAdvisor(advisor, policy);
            if (!seen.add(name)) {
                throw invalid();
            }
            CiPolicy.Selection selection = policy.advisors().get(name);
            String status = advisor.get("status").asString(null);
            if (!framework.supports(name)
                    && (!"SKIPPED".equals(status)
                            || !"FRAMEWORK_UNAVAILABLE"
                                    .equals(advisor.get("reason").asString(null)))) {
                throw invalid();
            }
            if ("SKIPPED".equals(status)) {
                validateSkipped(advisor, selection);
            } else {
                violation |= validateAssessed(advisor, name, selection);
            }
            totalFindingCount = Math.addExact(totalFindingCount, integer(advisor.get("findingCount")));
            if (totalFindingCount > CiAssessmentRunner.MAX_TOTAL_DETAILS) {
                throw invalid();
            }
        }
        if (seen.size() != policy.advisors().size()) {
            throw invalid();
        }
        JsonValue baselineJson = bundle.get("baseline");
        if (!baselineJson.isMissing()) {
            if (expectedBaseline == null) {
                throw invalid();
            }
            violation =
                    validateBaseline(baselineJson, expectedBaseline, policy, advisors, bundle.get("runtimeContext"));
        } else if (expectedBaseline != null) {
            throw invalid();
        }
        String status = violation ? "VIOLATION" : "PASS";
        if (!status.equals(reportedStatus)) {
            throw invalid();
        }
        return new Result(status, violation ? 3 : 0);
    }

    private static final Set<String> BASELINE_REASONS = Set.of(
            "-",
            "ADVISOR_NOT_ASSESSED",
            "RULE_NOT_EVALUATED",
            "WINDOW_INCOMPLETE",
            "CHECK_NOT_EVALUATED",
            "INSUFFICIENT_EVIDENCE",
            "OWNER_NOT_EXERCISED");

    private static boolean validateBaseline(
            JsonValue baselineJson,
            CiBaseline expectedBaseline,
            CiPolicy policy,
            JsonValue advisors,
            JsonValue runtimeContext) {
        requireObject(baselineJson);
        requireKeys(baselineJson, BASELINE_KEYS);
        if (!expectedBaseline.sha256().equals(baselineJson.get("baselineSha256").asString(null))) {
            throw invalid();
        }
        long newCount = integer(baselineJson.get("newCount"));
        long presentCount = integer(baselineJson.get("presentCount"));
        long fixedCount = integer(baselineJson.get("fixedCount"));
        long inconclusiveCount = integer(baselineJson.get("inconclusiveCount"));
        long omittedFindings = integer(baselineJson.get("omittedFindings"));
        JsonValue findings = baselineJson.get("findings");
        if (newCount < 0
                || presentCount < 0
                || fixedCount < 0
                || inconclusiveCount < 0
                || omittedFindings != 0
                || !findings.isArray()
                || Math.addExact(Math.addExact(newCount, presentCount), Math.addExact(fixedCount, inconclusiveCount))
                        != findings.size()) {
            throw invalid();
        }
        Map<String, CiBaseline.Entry> priorByFp = new LinkedHashMap<>();
        for (CiBaseline.Entry entry : expectedBaseline.entries()) {
            priorByFp.put(entry.fingerprint(), entry);
        }
        Set<String> assessedAdvisors = new HashSet<>();
        Set<String> requiredAdvisorRules = new HashSet<>();
        for (JsonValue advisor : advisors.values()) {
            String name = advisor.get("name").asString("");
            if ("ASSESSED".equals(advisor.get("status").asString(null))) {
                assessedAdvisors.add(name);
                for (JsonValue f : advisor.get("findings").values()) {
                    requiredAdvisorRules.add(name + ":" + f.get("ruleId").asString(""));
                }
            }
        }
        Set<String> requiredGateKinds = new HashSet<>();
        if (runtimeContext.isObject() && runtimeContext.get("gate").isArray()) {
            for (JsonValue gate : runtimeContext.get("gate").values()) {
                if (CiRuntimeGate.VIOLATION.equals(gate.get("result").asString(null))) {
                    requiredGateKinds.add(gate.get("kind").asString(""));
                }
            }
        }

        Set<String> seenFp = new HashSet<>();
        Set<String> matchedPriorFp = new HashSet<>();
        Set<String> seenActiveAdvisorRules = new HashSet<>();
        Set<String> seenActiveRuntimeRules = new HashSet<>();
        long observedNew = 0;
        long observedPresent = 0;
        long observedFixed = 0;
        long observedInconclusive = 0;
        boolean hasNewViolation = false;
        for (JsonValue item : findings.values()) {
            requireObject(item);
            requireKeys(item, BASELINE_FINDING_KEYS);
            String fp = item.get("fingerprint").asString(null);
            String source = item.get("source").asString(null);
            String category = item.get("category").asString(null);
            String ruleId = item.get("ruleId").asString(null);
            String severityText = item.get("severity").asString(null);
            String state = item.get("state").asString(null);
            String reason = item.get("reason").asString(null);
            if (fp == null
                    || !isHexDigest(fp)
                    || !seenFp.add(fp)
                    || source == null
                    || !Set.of(CiBaseline.SOURCE_ADVISOR, CiBaseline.SOURCE_RUNTIME)
                            .contains(source)
                    || category == null
                    || !RUNTIME_KIND.matcher(category).matches()
                    || ruleId == null
                    || !RULE_ID.matcher(ruleId).matches()
                    || severityText == null
                    || state == null
                    || !BASELINE_STATES.contains(state)
                    || reason == null
                    || !BASELINE_REASONS.contains(reason)) {
                throw invalid();
            }
            CiPolicy.Severity severity = CiPolicy.Severity.valueOf(severityText);
            CiBaseline.Entry prior = priorByFp.get(fp);
            if (CiBaseline.NEW.equals(state)) {
                if (prior != null || !"-".equals(reason)) {
                    throw invalid();
                }
                observedNew++;
                if (CiBaseline.SOURCE_ADVISOR.equals(source)) {
                    seenActiveAdvisorRules.add(category + ":" + ruleId);
                    for (var entry : policy.advisors().entrySet()) {
                        if (entry.getKey().policyName().equals(category)
                                && severity.meets(entry.getValue().failOn())) {
                            hasNewViolation = true;
                        }
                    }
                } else {
                    seenActiveRuntimeRules.add(ruleId);
                    if (policy.failOnObservations().contains(ruleId)) {
                        hasNewViolation = true;
                    }
                }
            } else {
                if (prior == null
                        || !prior.source().equals(source)
                        || !prior.category().equals(category)
                        || !prior.ruleId().equals(ruleId)
                        || !prior.severity().equals(severityText)) {
                    throw invalid();
                }
                matchedPriorFp.add(fp);
                if (CiBaseline.PRESENT.equals(state)) {
                    if (!"-".equals(reason)) {
                        throw invalid();
                    }
                    observedPresent++;
                    if (CiBaseline.SOURCE_ADVISOR.equals(source)) {
                        seenActiveAdvisorRules.add(category + ":" + ruleId);
                    } else {
                        seenActiveRuntimeRules.add(ruleId);
                    }
                } else if (CiBaseline.FIXED.equals(state)) {
                    if (!"-".equals(reason)
                            || (CiBaseline.SOURCE_ADVISOR.equals(source) && !assessedAdvisors.contains(category))) {
                        throw invalid();
                    }
                    observedFixed++;
                } else {
                    if ("-".equals(reason)) {
                        throw invalid();
                    }
                    observedInconclusive++;
                }
            }
        }
        if (observedNew != newCount
                || observedPresent != presentCount
                || observedFixed != fixedCount
                || observedInconclusive != inconclusiveCount
                || matchedPriorFp.size() != priorByFp.size()
                || !seenActiveAdvisorRules.containsAll(requiredAdvisorRules)
                || !seenActiveRuntimeRules.containsAll(requiredGateKinds)) {
            throw invalid();
        }
        return hasNewViolation;
    }

    private static int schemaVersion(JsonValue value) {
        if (!value.isNumber()) {
            throw invalid();
        }
        String version = value.asDisplayText();
        if ("1".equals(version)) {
            return 1;
        }
        if ("2".equals(version)) {
            return 2;
        }
        throw invalid();
    }

    private static CiPolicy.Advisor validateAdvisor(JsonValue advisor, CiPolicy policy) {
        requireObject(advisor);
        requireKeys(advisor, ADVISOR_KEYS);
        String policyName = advisor.get("name").asString(null);
        CiPolicy.Advisor name = null;
        for (CiPolicy.Advisor candidate : policy.orderedAdvisors()) {
            if (candidate.policyName().equals(policyName)) {
                name = candidate;
                break;
            }
        }
        if (name == null) {
            throw invalid();
        }
        CiPolicy.Selection selection = policy.advisors().get(name);
        if (!advisor.get("required").isBoolean()
                || advisor.get("required").asBoolean(false) != selection.required()
                || !advisor.get("findingCount").isNumber()
                || !advisor.get("rulesSkipped").isNumber()
                || !advisor.get("rulesEvaluated").isNumber()
                || !advisor.get("subjectsAnalyzed").isNumber()
                || !advisor.get("usable").isBoolean()
                || !advisor.get("coverageComplete").isBoolean()
                || !advisor.get("limitations").isArray()
                || !advisor.get("findings").isArray()) {
            throw invalid();
        }
        return name;
    }

    private static void validateSkipped(JsonValue advisor, CiPolicy.Selection selection) {
        String reason = advisor.get("reason").asString(null);
        if (selection.required()
                || reason == null
                || !OPTIONAL_SKIP_REASONS.contains(reason)
                || integer(advisor.get("findingCount")) != 0
                || integer(advisor.get("rulesSkipped")) != 0
                || integer(advisor.get("rulesEvaluated")) != 0
                || integer(advisor.get("subjectsAnalyzed")) != 0
                || advisor.get("usable").asBoolean(true)
                || advisor.get("coverageComplete").asBoolean(true)
                || advisor.get("limitations").size() != 0
                || advisor.get("findings").size() != 0) {
            throw invalid();
        }
    }

    private static boolean validateAssessed(JsonValue advisor, CiPolicy.Advisor name, CiPolicy.Selection selection) {
        if (!"ASSESSED".equals(advisor.get("status").asString(null))
                || !advisor.get("reason").isNull()
                || !advisor.get("usable").asBoolean(false)
                || !advisor.get("coverageComplete").asBoolean(false)
                || advisor.get("limitations").size() != 0) {
            throw invalid();
        }
        long findingCount = integer(advisor.get("findingCount"));
        long rulesSkipped = integer(advisor.get("rulesSkipped"));
        long rulesEvaluated = integer(advisor.get("rulesEvaluated"));
        long subjectsAnalyzed = integer(advisor.get("subjectsAnalyzed"));
        long activeRules = rulesEvaluated - rulesSkipped;
        if (findingCount < 0
                || rulesEvaluated <= 0
                || subjectsAnalyzed <= 0
                || name != CiPolicy.Advisor.DATABASE && rulesSkipped != 0
                || name == CiPolicy.Advisor.DATABASE && (rulesSkipped < 0 || rulesSkipped >= rulesEvaluated)
                || advisor.get("findings").size() > activeRules) {
            throw invalid();
        }
        Set<String> seenRules = new HashSet<>();
        boolean violation = false;
        long observedFindingCount = 0;
        for (JsonValue finding : advisor.get("findings").values()) {
            requireObject(finding);
            requireKeys(finding, FINDING_KEYS);
            String ruleId = finding.get("ruleId").asString(null);
            String severityText = finding.get("severity").asString(null);
            long count = integer(finding.get("count"));
            if (ruleId == null
                    || !RULE_ID.matcher(ruleId).matches()
                    || !seenRules.add(ruleId)
                    || count <= 0
                    || severityText == null) {
                throw invalid();
            }
            CiPolicy.Severity severity = parseSeverity(severityText);
            observedFindingCount = Math.addExact(observedFindingCount, count);
            violation |= severity.meets(selection.failOn());
        }
        if (observedFindingCount != findingCount) {
            throw invalid();
        }
        return violation;
    }

    /** Validates the runtime context and returns whether its runtime gate holds a violation. */
    private static boolean validateRuntimeContext(JsonValue context, CiPolicy policy) {
        if (context.isMissing()) {
            if (policy.includeInsights() || !policy.failOnObservations().isEmpty()) {
                throw invalid();
            }
            return false;
        }
        requireObject(context);
        requireKeys(
                context, policy.failOnObservations().isEmpty() ? RUNTIME_CONTEXT_KEYS : RUNTIME_CONTEXT_KEYS_WITH_GATE);
        String status = context.get("status").asString(null);
        if (status == null
                || !"UNVERIFIED".equals(context.get("workloadAttribution").asString(null))
                || !context.get("lowFootprintActive").isBoolean()
                || !context.get("capturePaused").isBoolean()
                || !policy.includeInsights() && !"NOT_REQUESTED".equals(status)
                || policy.includeInsights()
                        && !Set.of("CAPTURED", "PARTIAL", "UNAVAILABLE", "ERROR")
                                .contains(status)) {
            throw invalid();
        }
        boolean lowFootprintActive = context.get("lowFootprintActive").asBoolean(false);
        boolean capturePaused = context.get("capturePaused").asBoolean(false);
        if (capturePaused && !lowFootprintActive || "PARTIAL".equals(status) != lowFootprintActive) {
            throw invalid();
        }

        JsonValue coverage = context.get("coverage");
        requireObject(coverage);
        requireKeys(coverage, RUNTIME_COVERAGE_KEYS);
        long sources = nonnegative(integer(coverage.get("sources")));
        long retainedEvents = nonnegative(integer(coverage.get("retainedEvents")));
        long byRequestId = nonnegative(integer(coverage.get("byRequestId")));
        long byExecutionId = nonnegative(integer(coverage.get("byExecutionId")));
        long byTraceId = nonnegative(integer(coverage.get("byTraceId")));
        long unlinked = nonnegative(integer(coverage.get("unlinked")));
        long droppedEvents = nonnegative(integer(coverage.get("droppedEvents")));
        if (sources > 64
                || sources == 0 && (retainedEvents != 0 || droppedEvents != 0)
                || retainedEvents
                        != Math.addExact(
                                Math.addExact(byRequestId, byExecutionId), Math.addExact(byTraceId, unlinked))) {
            throw invalid();
        }

        long httpExchangesRead = nonnegative(integer(context.get("httpExchangesRead")));
        long omittedObservations = nonnegative(integer(context.get("omittedObservations")));
        long checksNotRunCount = nonnegative(integer(context.get("checksNotRunCount")));
        long notExercisedRouteCount = nonnegative(integer(context.get("notExercisedRouteCount")));
        long limitationsCount = nonnegative(integer(context.get("limitationsCount")));
        JsonValue observations = context.get("observations");
        if (!observations.isArray() || observations.size() > CiAssessmentRunner.MAX_RUNTIME_OBSERVATIONS) {
            throw invalid();
        }
        for (JsonValue observation : observations.values()) {
            requireObject(observation);
            requireKeys(observation, RUNTIME_OBSERVATION_KEYS);
            String kind = observation.get("kind").asString(null);
            String observationStatus = observation.get("status").asString(null);
            if (kind == null
                    || !RUNTIME_KIND.matcher(kind).matches()
                    || observationStatus == null
                    || !Set.of("OBSERVED", "PARTIAL", "INSUFFICIENT").contains(observationStatus)) {
                throw invalid();
            }
            nonnegative(integer(observation.get("eligible")));
            nonnegative(integer(observation.get("affected")));
        }

        if (!Set.of("CAPTURED", "PARTIAL").contains(status)
                && (lowFootprintActive
                        || capturePaused
                        || httpExchangesRead != 0
                        || sources != 0
                        || retainedEvents != 0
                        || byRequestId != 0
                        || byExecutionId != 0
                        || byTraceId != 0
                        || unlinked != 0
                        || droppedEvents != 0
                        || observations.size() != 0
                        || omittedObservations != 0
                        || checksNotRunCount != 0
                        || notExercisedRouteCount != 0
                        || limitationsCount != 0)) {
            throw invalid();
        }
        return validateRuntimeGate(context.get("gate"), policy);
    }

    /** A completed assessment's gate rows: one per policy kind, in order, each passed or violated. */
    private static boolean validateRuntimeGate(JsonValue gate, CiPolicy policy) {
        List<String> kinds = policy.failOnObservations();
        if (kinds.isEmpty()) {
            return false;
        }
        if (!gate.isArray() || gate.size() != kinds.size()) {
            throw invalid();
        }
        boolean violation = false;
        for (int index = 0; index < kinds.size(); index++) {
            JsonValue row = gate.get(index);
            requireObject(row);
            requireKeys(row, RUNTIME_GATE_KEYS);
            String result = row.get("result").asString(null);
            long affected = nonnegative(integer(row.get("affected")));
            JsonValue callSites = row.get("callSites");
            if (!callSites.isArray() || callSites.size() > CiRuntimeGate.MAX_CALL_SITES) {
                throw invalid();
            }
            for (JsonValue callSite : callSites.values()) {
                if (!CiRuntimeGate.CALL_SITE.matcher(callSite.asString("")).matches()) {
                    throw invalid();
                }
            }
            boolean passed = CiRuntimeGate.PASS.equals(result) && affected == 0 && callSites.size() == 0;
            boolean violated = CiRuntimeGate.VIOLATION.equals(result)
                    && affected > 0
                    && (CiRuntimeGate.SINK_KIND.equals(kinds.get(index)) || callSites.size() == 0);
            if (!kinds.get(index).equals(row.get("kind").asString(null))
                    || !"-".equals(row.get("reason").asString(null))
                    || !passed && !violated) {
                throw invalid();
            }
            violation |= violated;
        }
        return violation;
    }

    private static Set<String> union(Set<String> keys, String key) {
        Set<String> all = new HashSet<>(keys);
        all.add(key);
        return Set.copyOf(all);
    }

    private static long nonnegative(long value) {
        if (value < 0) {
            throw invalid();
        }
        return value;
    }

    private static void validateErrors(JsonValue errors) {
        if (!errors.isArray() || errors.size() > 64) {
            throw invalid();
        }
        for (JsonValue error : errors.values()) {
            requireObject(error);
            requireKeys(error, ERROR_KEYS);
            String code = error.get("code").asString(null);
            if (code == null || !ERROR_CODE.matcher(code).matches()) {
                throw invalid();
            }
        }
    }

    private static JsonValue readBundle(Path path) throws IOException {
        byte[] bytes;
        try (InputStream input = Files.newInputStream(path)) {
            bytes = input.readNBytes(MAX_BUNDLE_BYTES_PLUS_ONE);
        }
        return parseBundle(bytes);
    }

    static JsonValue parseBundle(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BUNDLE_BYTES) {
            throw invalid();
        }
        String text;
        try {
            text = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalidUtf8) {
            throw invalid();
        }
        return JsonValue.parseStrict(text);
    }

    private static long integer(JsonValue value) {
        if (!value.isNumber() || !INTEGER.matcher(value.asDisplayText()).matches()) {
            throw invalid();
        }
        try {
            return Long.parseLong(value.asDisplayText());
        } catch (NumberFormatException overflow) {
            throw invalid();
        }
    }

    private static CiPolicy.Severity parseSeverity(String value) {
        try {
            return CiPolicy.Severity.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw invalid();
        }
    }

    private static void requireObject(JsonValue value) {
        if (!value.isObject()) {
            throw invalid();
        }
    }

    private static void requireKeys(JsonValue value, Set<String> keys) {
        if (!value.names().containsAll(keys) || !keys.containsAll(value.names())) {
            throw invalid();
        }
    }

    private static void requireKeys(JsonValue value, Set<String> required, Set<String> allowed) {
        if (!value.names().containsAll(required) || !allowed.containsAll(value.names())) {
            throw invalid();
        }
    }

    private static boolean isAssessmentId(String value) {
        return value != null && ASSESSMENT_ID.matcher(value).matches();
    }

    private static boolean isSafeVersion(String value) {
        return value != null && VERSION.matcher(value).matches();
    }

    private static boolean isRunId(String value) {
        return value != null && value.matches("[0-9a-f]{32}");
    }

    private static boolean isInstanceId(String value) {
        return value != null && value.matches("[0-9a-f]{8}");
    }

    private static boolean isHexDigest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid CI assessment bundle");
    }

    public record Result(String status, int exitCode) {}
}
