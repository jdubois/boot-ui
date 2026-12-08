package io.github.jdubois.bootui.cli.ci;

import io.github.jdubois.bootui.client.BootUiCatalog;
import io.github.jdubois.bootui.client.BootUiClient;
import io.github.jdubois.bootui.client.BootUiClientException;
import io.github.jdubois.bootui.client.BootUiClientOptions;
import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.client.JsonWriter;
import io.github.jdubois.bootui.client.ToolResult;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Bounded live-target CI attach and assessment orchestration.
 *
 * <p>This is a client-side workflow exception, not a diagnostic tool or MCP command. It invokes only the selected
 * existing advisor tools, uses the current overview/catalog projections, and never starts or owns the application.
 */
public final class CiAssessmentRunner {

    static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    static final int MAX_BUNDLE_BYTES = 2 * 1024 * 1024;
    static final int MAX_SUMMARY_BYTES = 256 * 1024;
    static final int MAX_SARIF_BYTES = 4 * 1024 * 1024;
    /** Every report an assessment writes, together or not at all. */
    static final List<String> REPORT_FILES = List.of("junit.xml", "bundle.json", "summary.md", "sarif.json");

    static final int MAX_SUMMARY_FINDINGS = 50;
    static final int MAX_DETAIL_PAGE_SIZE = 200;
    static final int MAX_TOTAL_DETAILS = 20_000;
    static final int MAX_TOTAL_PAGES = 1_000;
    static final Duration MAX_ASSESSMENT_BUDGET = Duration.ofMinutes(3);
    static final int MAX_RUNTIME_OBSERVATIONS = 20;

    private static final Pattern ASSESSMENT_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern SAFE_VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}");
    private static final Pattern SAFE_RULE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    private static final Pattern HIBERNATE_DIAGNOSTIC_RULE =
            Pattern.compile("HIB-(?:CACHE|CONFIG|ENTITY|FETCH|ID|MAP|QUERY)-[0-9]{3}");
    private static final int MAX_DIAGNOSTIC_RULES = 10;
    private static final Pattern SAFE_RUNTIME_KIND = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern SAFE_RUNTIME_SOURCE = Pattern.compile("[a-z][a-z0-9.-]{0,63}");
    private static final Duration MAX_RUNTIME_CONTEXT_BUDGET = Duration.ofSeconds(10);
    private static final Duration FINAL_IDENTITY_MARGIN = Duration.ofSeconds(1);
    private static final String RUNTIME_INSIGHTS_TOOL = "get_runtime_insights";
    private static final String RUNTIME_INSIGHTS_PANEL = "runtime-insights";
    private static final Set<String> RUNTIME_OBSERVATION_STATUSES = Set.of("OBSERVED", "PARTIAL", "INSUFFICIENT");
    private static final int LEGACY_SCHEMA_VERSION = 1;
    private static final int CURRENT_SCHEMA_VERSION = 2;
    private static final Set<String> LEGACY_WITNESS_KEYS = Set.of(
            "schemaVersion",
            "assessmentId",
            "targetUrl",
            "apiPath",
            "policySha256",
            "bootUiVersion",
            "instanceId",
            "runId",
            "attachedAt",
            "advisors");
    private static final Set<String> WITNESS_KEYS = Set.of(
            "schemaVersion",
            "assessmentId",
            "targetUrl",
            "apiPath",
            "policySha256",
            "bootUiVersion",
            "frameworkName",
            "instanceId",
            "runId",
            "attachedAt",
            "advisors");
    private static final Set<String> GATED_WITNESS_KEYS;

    static {
        Set<String> keys = new HashSet<>(WITNESS_KEYS);
        keys.add("runtimeGateStart");
        GATED_WITNESS_KEYS = Set.copyOf(keys);
    }

    private static final Set<String> ATTACH_ERRORS = Set.of(
            "POLICY_READ_FAILED",
            "INVALID_POLICY",
            "INVALID_TARGET",
            "INVALID_CATALOG",
            "UNSUPPORTED_FRAMEWORK",
            "UNSUPPORTED_ADVISOR_FOR_FRAMEWORK",
            "MISSING_IDENTITY",
            "REQUIRED_ADVISOR_UNAVAILABLE",
            "ASSESSMENT_BUDGET_EXCEEDED",
            "TARGET_REQUEST_FAILED",
            "WITNESS_WRITE_FAILED");

    private final String url;
    private final String apiPath;
    private final Duration timeout;
    private final String assessmentId;
    private final Path policyPath;
    private final Path witnessPath;
    private final Path outputDirectory;
    private final Path baselinePath;
    private final Path writeBaselinePath;
    private final List<AdvisorResult> collected = new ArrayList<>();
    private String attachFailureCode;

    public CiAssessmentRunner(
            String url,
            String apiPath,
            int timeoutSeconds,
            String assessmentId,
            Path policyPath,
            Path witnessPath,
            Path outputDirectory) {
        this(url, apiPath, timeoutSeconds, assessmentId, policyPath, witnessPath, outputDirectory, null, null);
    }

    public CiAssessmentRunner(
            String url,
            String apiPath,
            int timeoutSeconds,
            String assessmentId,
            Path policyPath,
            Path witnessPath,
            Path outputDirectory,
            Path baselinePath,
            Path writeBaselinePath) {
        this.url = validateTarget(url);
        if (timeoutSeconds < 1 || timeoutSeconds > 180) {
            throw new IllegalArgumentException("--timeout must be between 1 and 180 seconds");
        }
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.apiPath = validateApiPath(new BootUiClientOptions(this.url, apiPath, null, timeout).apiPath());
        this.assessmentId = validateAssessmentId(assessmentId);
        this.policyPath = policyPath;
        this.witnessPath = witnessPath;
        this.outputDirectory = outputDirectory;
        this.baselinePath = baselinePath;
        this.writeBaselinePath = validateWriteBaselinePath(writeBaselinePath, outputDirectory, policyPath, witnessPath);
    }

    private static Path validateWriteBaselinePath(Path writeBaseline, Path outputDir, Path policy, Path witness) {
        if (writeBaseline == null) {
            return null;
        }
        Path target = writeBaseline.toAbsolutePath().normalize();
        if (outputDir != null) {
            Path out = outputDir.toAbsolutePath().normalize();
            if (target.equals(out) || target.startsWith(out)) {
                throw new IllegalArgumentException("--write-baseline must be outside --output-dir");
            }
        }
        if (policy != null && target.equals(policy.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("--write-baseline must not overwrite --policy");
        }
        if (witness != null && target.equals(witness.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("--write-baseline must not overwrite --witness");
        }
        return writeBaseline;
    }

    public int attach() {
        attachFailureCode = null;
        long deadline = System.nanoTime() + MAX_ASSESSMENT_BUDGET.toNanos();
        CiPolicy policy;
        try {
            policy = CiPolicy.read(policyPath);
        } catch (IOException unreadable) {
            return failAttach("POLICY_READ_FAILED");
        } catch (IllegalArgumentException invalid) {
            return failAttach("INVALID_POLICY");
        }
        try (BootUiClient client = client()) {
            BootUiCatalog catalog = requireCatalog(client, deadline);
            Identity identity = identity(client, deadline);
            List<JsonValue> advisors = preflight(policy, catalog, identity.framework());
            Map<String, JsonValue> witness = new LinkedHashMap<>();
            witness.put("schemaVersion", JsonValue.of(CURRENT_SCHEMA_VERSION));
            witness.put("assessmentId", JsonValue.of(assessmentId));
            witness.put("targetUrl", JsonValue.of(url));
            witness.put("apiPath", JsonValue.of(apiPath));
            witness.put("policySha256", JsonValue.of(policy.sha256()));
            witness.put("bootUiVersion", JsonValue.of(identity.bootUiVersion()));
            witness.put("frameworkName", JsonValue.of(identity.framework().displayName()));
            witness.put("instanceId", JsonValue.of(identity.instanceId()));
            witness.put("runId", JsonValue.of(identity.runId()));
            witness.put("attachedAt", JsonValue.of(Instant.now().toString()));
            witness.put("advisors", JsonValue.array(advisors));
            if (!policy.failOnObservations().isEmpty()) {
                List<CiRuntimeGate.Result> start = collectRuntimeGate(policy, catalog, client, deadline, null);
                witness.put(
                        "runtimeGateStart",
                        JsonValue.array(
                                start.stream().map(CiRuntimeGate.Result::toJson).toList()));
                Identity after = identity(client, deadline);
                if (!identity.equals(after)) {
                    throw new AssessmentFailure("MISSING_IDENTITY");
                }
            }
            writeNewFile(witnessPath, JsonWriter.pretty(JsonValue.object(witness)));
            return 0;
        } catch (AssessmentFailure failure) {
            return failAttach(failure.code());
        } catch (BootUiClientException requestFailure) {
            return failAttach(System.nanoTime() >= deadline ? "ASSESSMENT_BUDGET_EXCEEDED" : "TARGET_REQUEST_FAILED");
        } catch (IOException witnessFailure) {
            return failAttach("WITNESS_WRITE_FAILED");
        }
    }

    public String attachFailureCode() {
        return attachFailureCode;
    }

    public int assess() {
        collected.clear();
        long deadline = System.nanoTime() + MAX_ASSESSMENT_BUDGET.toNanos();
        try {
            Path absoluteOutput = outputDirectory.toAbsolutePath().normalize();
            Path parent = absoluteOutput.getParent();
            if (parent == null) {
                throw new IOException("Output directory has no parent");
            }
            Files.createDirectories(parent);
            Files.createDirectory(absoluteOutput);
        } catch (IOException | RuntimeException failure) {
            throw new BootUiClientException("Cannot create a fresh assessment output directory", failure);
        }

        Assessment state = new Assessment(assessmentId, outputDirectory, writeBaselinePath);
        try {
            CiPolicy policy = null;
            IOException policyReadFailure = null;
            IllegalArgumentException invalidPolicy = null;
            try {
                policy = CiPolicy.read(policyPath);
                state.policy(policy);
            } catch (IOException unreadable) {
                policyReadFailure = unreadable;
            } catch (IllegalArgumentException invalid) {
                invalidPolicy = invalid;
            }
            JsonValue witness = readWitness();
            if (policy == null) {
                if (policyReadFailure != null) {
                    throw policyReadFailure;
                }
                if (invalidPolicy != null) {
                    throw invalidPolicy;
                }
                throw new IllegalStateException("Policy was not loaded");
            }
            CiBaseline baseline = null;
            if (baselinePath != null) {
                try {
                    baseline = CiBaseline.read(baselinePath);
                } catch (IOException unreadable) {
                    throw new AssessmentFailure("BASELINE_READ_FAILED");
                } catch (IllegalArgumentException invalidBaseline) {
                    throw new AssessmentFailure("INVALID_BASELINE");
                }
            }
            validateWitness(witness, policy);
            try (BootUiClient client = client()) {
                BootUiCatalog before = requireCatalog(client, deadline);
                Identity current = identity(client, deadline);
                requireSameIdentity(witness, current);
                state.context(policy, current);
                preflight(policy, before, current.framework());
                List<AdvisorResult> results = collect(policy, before, current.framework(), client, deadline);
                RuntimeContext runtimeContext = collectRuntimeInsights(policy, before, client, deadline);
                state.runtimeContext(runtimeContext);
                state.runtimeGate(
                        collectRuntimeGate(policy, before, client, deadline, witness.get("runtimeGateStart")));
                if (baseline != null || writeBaselinePath != null) {
                    CiBaseline.RunEvidence evidence =
                            collectBaselineEvidence(policy, before, client, deadline, results, baseline);
                    if (baseline != null) {
                        state.baselineComparison(CiBaseline.compare(baseline, evidence));
                    } else {
                        state.seedBaseline(CiBaseline.of(evidence.findings()));
                    }
                }
                Identity after = identity(client, deadline);
                requireSameIdentity(witness, after);
                if (!policy.sha256().equals(CiPolicy.read(policyPath).sha256())) {
                    throw new AssessmentFailure("POLICY_CHANGED");
                }
                if (baseline != null
                        && !baseline.sha256()
                                .equals(CiBaseline.read(baselinePath).sha256())) {
                    throw new AssessmentFailure("BASELINE_CHANGED");
                }
                state.finish(policy, current, results, List.of());
            }
        } catch (AssessmentFailure failure) {
            state.finishError(failure.code(), collected);
            state.failedAdvisor = failure.advisorFailure;
        } catch (BootUiClientException requestFailure) {
            state.finishError(
                    System.nanoTime() >= deadline ? "ASSESSMENT_BUDGET_EXCEEDED" : "TARGET_REQUEST_FAILED", collected);
        } catch (IOException ioFailure) {
            state.finishError("ASSESSMENT_IO_FAILED", collected);
        } catch (RuntimeException failure) {
            state.finishError("ASSESSMENT_ERROR", collected);
        }
        state.writeOutputs();
        return state.exitCode();
    }

    private BootUiClient client() {
        return BootUiClient.direct(new BootUiClientOptions(url, apiPath, null, timeout));
    }

    private BootUiCatalog requireCatalog(BootUiClient client, long deadline) {
        BootUiCatalog catalog = client.catalogBounded(MAX_RESPONSE_BYTES, remaining(deadline));
        if (!catalog.enabled()
                || catalog.serverVersion() == null
                || catalog.serverVersion().isBlank()
                || catalog.maxResults() < 1) {
            throw new AssessmentFailure("INVALID_TARGET");
        }
        return catalog;
    }

    private Identity identity(BootUiClient client, long deadline) {
        JsonValue overview = client.getBounded("/overview", MAX_RESPONSE_BYTES, remaining(deadline));
        CiFramework framework = overview.isObject()
                ? CiFramework.fromName(overview.get("frameworkName").asString(null))
                : null;
        if (framework == null) {
            throw new AssessmentFailure("UNSUPPORTED_FRAMEWORK");
        }
        String version = overview.get("bootUiVersion").asString(null);
        JsonValue run = overview.get("run");
        String instanceId = run.get("instanceId").asString(null);
        String runId = run.get("runId").asString(null);
        if (version == null
                || !SAFE_VERSION.matcher(version).matches()
                || !isInstanceId(instanceId)
                || !isRunId(runId)) {
            throw new AssessmentFailure("MISSING_IDENTITY");
        }
        return new Identity(framework, version, instanceId, runId);
    }

    private List<JsonValue> preflight(CiPolicy policy, BootUiCatalog catalog, CiFramework framework) {
        if (!framework.supportsPolicy(policy)) {
            throw new AssessmentFailure("UNSUPPORTED_ADVISOR_FOR_FRAMEWORK");
        }
        List<JsonValue> outcomes = new ArrayList<>();
        for (CiPolicy.Advisor advisor : policy.orderedAdvisors()) {
            CiPolicy.Selection selection = policy.advisors().get(advisor);
            String unavailable =
                    framework.supports(advisor) ? unavailability(advisor, catalog) : "FRAMEWORK_UNAVAILABLE";
            if (unavailable != null && selection.required()) {
                throw new AssessmentFailure("REQUIRED_ADVISOR_UNAVAILABLE").forAdvisor(advisor, null);
            }
            outcomes.add(object(
                    "advisor",
                    advisor.policyName(),
                    "required",
                    selection.required(),
                    "preflight",
                    unavailable == null ? "READY" : unavailable));
        }
        return outcomes;
    }

    private List<AdvisorResult> collect(
            CiPolicy policy, BootUiCatalog catalog, CiFramework framework, BootUiClient client, long deadline) {
        List<AdvisorResult> output = new ArrayList<>();
        DetailBudget budget = new DetailBudget();
        for (CiPolicy.Advisor advisor : policy.orderedAdvisors()) {
            if (System.nanoTime() >= deadline) {
                throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED").forAdvisor(advisor, null);
            }
            CiPolicy.Selection selection = policy.advisors().get(advisor);
            if (!framework.supports(advisor)) {
                if (selection.required()) {
                    throw new AssessmentFailure("UNSUPPORTED_ADVISOR_FOR_FRAMEWORK").forAdvisor(advisor, null);
                }
                AdvisorResult skipped = AdvisorResult.skipped(advisor, false, "FRAMEWORK_UNAVAILABLE");
                output.add(skipped);
                collected.add(skipped);
                continue;
            }
            String unavailable = unavailability(advisor, catalog);
            if (unavailable != null) {
                if (selection.required()) {
                    throw new AssessmentFailure("REQUIRED_ADVISOR_UNAVAILABLE").forAdvisor(advisor, null);
                }
                AdvisorResult skipped = AdvisorResult.skipped(advisor, selection.required(), unavailable);
                output.add(skipped);
                collected.add(skipped);
                continue;
            }
            JsonValue advisorReport = null;
            try {
                ToolResult scan =
                        client.invokeBounded(advisor.scanTool(), Map.of(), MAX_RESPONSE_BYTES, remaining(deadline));
                if (!scan.successful()) {
                    throw new AssessmentFailure("SCAN_FAILED");
                }
                ToolResult reportResult =
                        client.invokeBounded(advisor.reportTool(), Map.of(), MAX_RESPONSE_BYTES, remaining(deadline));
                if (!reportResult.successful()) {
                    throw new AssessmentFailure("REPORT_FAILED");
                }
                JsonValue report = reportResult.payload();
                advisorReport = report;
                EvaluatedReport evaluated = evaluateReport(advisor, selection, report);
                if (!evaluated
                        .scanId()
                        .equals(scan.payload()
                                .get("violationDetails")
                                .get("scanId")
                                .asString(null))) {
                    throw new AssessmentFailure("SCAN_REPORT_MISMATCH");
                }
                JsonValue scanSummary = scan.payload();
                JsonValue scanStatus = scanSummary.get("scan");
                JsonValue scanEvidence = scanSummary.get("evidence");
                if (!"SCANNED".equals(scanStatus.get("status").asString(null))
                        || integer(scanStatus.get("rulesEvaluated")) != integer(report.get("rulesEvaluated"))
                        || integer(scanStatus.get(advisor.subjectField()))
                                != integer(report.get(advisor.subjectField()))
                        || integer(scanStatus.get("violationsFound"))
                                != evaluated.findings().size()
                        || integer(scanSummary.get("findingsFound"))
                                != evaluated.findings().size()
                        || !scanEvidence.get("usable").isBoolean()
                        || !scanEvidence.get("usable").asBoolean(false)
                        || !scanEvidence.get("coverageComplete").isBoolean()
                        || !scanEvidence.get("coverageComplete").asBoolean(false)
                        || !scanEvidence.get("limitations").isArray()
                        || scanEvidence.get("limitations").size() != 0
                        || !severityCounts(scanSummary.get("severityCounts")).equals(evaluated.severityCounts())) {
                    throw new AssessmentFailure("SCAN_REPORT_MISMATCH");
                }
                PagedFindings pages = pageFindings(advisor, evaluated, catalog, client, budget, deadline);
                AdvisorResult completed = new AdvisorResult(
                        advisor,
                        selection.required(),
                        "ASSESSED",
                        evaluated.totalFindings(),
                        evaluated.rulesSkipped(),
                        evaluated.rulesEvaluated(),
                        evaluated.subjectsAnalyzed(),
                        true,
                        true,
                        List.of(),
                        pages.findings(),
                        null,
                        evaluated.findings().stream()
                                .anyMatch(finding -> finding.severity().meets(selection.failOn())),
                        List.of(),
                        pages.baselineEntries(),
                        evaluated.skippedRuleKeys());
                output.add(completed);
                collected.add(completed);
            } catch (AssessmentFailure failure) {
                if (selection.required() || "ASSESSMENT_BUDGET_EXCEEDED".equals(failure.code())) {
                    throw failure.forAdvisor(advisor, advisorReport);
                }
                AdvisorResult skipped = AdvisorResult.skipped(advisor, false, failure.code(), advisorReport);
                output.add(skipped);
                collected.add(skipped);
            } catch (BootUiClientException requestFailure) {
                if (selection.required()) {
                    throw new AssessmentFailure(
                                    System.nanoTime() >= deadline
                                            ? "ASSESSMENT_BUDGET_EXCEEDED"
                                            : "TARGET_REQUEST_FAILED")
                            .forAdvisor(advisor, advisorReport);
                }
                AdvisorResult skipped = AdvisorResult.skipped(advisor, false, "REQUEST_FAILED");
                output.add(skipped);
                collected.add(skipped);
            }
        }
        return List.copyOf(output);
    }

    private RuntimeContext collectRuntimeInsights(
            CiPolicy policy, BootUiCatalog catalog, BootUiClient client, long deadline) {
        if (!policy.includeInsights()) {
            return RuntimeContext.empty("NOT_REQUESTED");
        }
        String toolProblem = queryToolProblem(catalog, RUNTIME_INSIGHTS_TOOL, RUNTIME_INSIGHTS_PANEL);
        if (toolProblem != null) {
            return RuntimeContext.empty(toolProblem);
        }
        Duration contextBudget = runtimeReadBudget(deadline);
        if (contextBudget == null) {
            return RuntimeContext.empty("ERROR");
        }
        int observationLimit = Math.min(MAX_RUNTIME_OBSERVATIONS, Math.max(1, catalog.maxResults()));
        Map<String, JsonValue> arguments = Map.of("query", JsonValue.of(""), "limit", JsonValue.of(observationLimit));
        try {
            ToolResult result =
                    client.invokeBounded(RUNTIME_INSIGHTS_TOOL, arguments, MAX_RESPONSE_BYTES, contextBudget);
            if (!result.successful()) {
                return RuntimeContext.empty(result.status() == 403 || result.status() == 404 ? "UNAVAILABLE" : "ERROR");
            }
            return projectRuntimeInsights(result.payload(), observationLimit);
        } catch (BootUiClientException requestFailure) {
            if (System.nanoTime() >= deadline) {
                throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED");
            }
            return RuntimeContext.empty("ERROR");
        } catch (AssessmentFailure invalidContext) {
            if ("ASSESSMENT_BUDGET_EXCEEDED".equals(invalidContext.code())) {
                throw invalidContext;
            }
            return RuntimeContext.empty("ERROR");
        } catch (ArithmeticException invalidCount) {
            return RuntimeContext.empty("ERROR");
        } catch (RuntimeException unexpectedContextFailure) {
            return RuntimeContext.empty("ERROR");
        }
    }

    /** {@code null} when a read-only query tool can be read, else {@code UNAVAILABLE} or {@code ERROR}. */
    private static String queryToolProblem(BootUiCatalog catalog, String name, String panel) {
        BootUiCatalog.CatalogTool tool = catalog.tool(name);
        if (tool == null || !tool.panelEnabled()) {
            return "UNAVAILABLE";
        }
        if (tool.action()
                || !panel.equals(tool.panel())
                || !"QUERY_LIMIT".equals(tool.schema())
                || !tool.arguments().containsAll(List.of("query", "limit"))) {
            return "ERROR";
        }
        return null;
    }

    /** One bounded Runtime Insights read's budget, keeping time for the final identity check, or {@code null}. */
    private Duration runtimeReadBudget(long deadline) {
        long remainingNanos = deadline - System.nanoTime();
        long reservedNanos = timeout.plus(FINAL_IDENTITY_MARGIN).toNanos();
        if (remainingNanos <= reservedNanos) {
            return null;
        }
        return Duration.ofNanos(Math.min(MAX_RUNTIME_CONTEXT_BUDGET.toNanos(), remainingNanos - reservedNanos));
    }

    private List<CiRuntimeGate.Result> collectRuntimeGate(
            CiPolicy policy, BootUiCatalog catalog, BootUiClient client, long deadline, JsonValue start) {
        int limit = Math.min(MAX_RUNTIME_OBSERVATIONS, Math.max(1, catalog.maxResults()));
        List<CiRuntimeGate.Result> gate = new ArrayList<>();
        for (String kind : policy.failOnObservations()) {
            int index = gate.size();
            if (start != null
                    && !CiRuntimeGate.PASS.equals(start.get(index).get("result").asString(null))) {
                gate.add(CiRuntimeGate.Result.notAssessed(
                        kind, start.get(index).get("reason").asString("ERROR")));
                continue;
            }
            String toolProblem = queryToolProblem(catalog, CiRuntimeGate.toolFor(kind), CiRuntimeGate.panelFor(kind));
            gate.add(
                    toolProblem != null
                            ? CiRuntimeGate.Result.notAssessed(kind, toolProblem)
                            : readRuntimeGate(kind, limit, client, deadline, start == null));
        }
        return gate;
    }

    private CiRuntimeGate.Result readRuntimeGate(
            String kind, int limit, BootUiClient client, long deadline, boolean starting) {
        Duration budget = runtimeReadBudget(deadline);
        if (budget == null) {
            return CiRuntimeGate.Result.notAssessed(kind, "ERROR");
        }
        Map<String, JsonValue> arguments =
                Map.of("query", JsonValue.of(CiRuntimeGate.queryFor(kind)), "limit", JsonValue.of(limit));
        try {
            ToolResult result =
                    client.invokeBounded(CiRuntimeGate.toolFor(kind), arguments, MAX_RESPONSE_BYTES, budget);
            if (!result.successful()) {
                return CiRuntimeGate.Result.notAssessed(
                        kind, result.status() == 403 || result.status() == 404 ? "UNAVAILABLE" : "ERROR");
            }
            return starting
                    ? CiRuntimeGate.start(kind, result.payload())
                    : CiRuntimeGate.evaluate(kind, result.payload());
        } catch (BootUiClientException requestFailure) {
            if (System.nanoTime() >= deadline) {
                throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED");
            }
            return CiRuntimeGate.Result.notAssessed(kind, "ERROR");
        } catch (RuntimeException invalidReport) {
            return CiRuntimeGate.Result.notAssessed(kind, "ERROR");
        }
    }

    private RuntimeContext projectRuntimeInsights(JsonValue report, int observationLimit) {
        if (!report.isObject() || !report.get("available").isBoolean()) {
            throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
        }
        if (!report.get("available").asBoolean(false)) {
            return RuntimeContext.empty("UNAVAILABLE");
        }

        JsonValue lowFootprint = report.get("lowFootprint");
        boolean lowFootprintActive = false;
        boolean capturePaused = false;
        if (!lowFootprint.isMissing()) {
            if (!lowFootprint.isObject()
                    || !lowFootprint.get("active").isBoolean()
                    || !lowFootprint.get("paused").isBoolean()) {
                throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
            }
            lowFootprintActive = lowFootprint.get("active").asBoolean(false);
            capturePaused = lowFootprint.get("paused").asBoolean(false);
            if (capturePaused && !lowFootprintActive) {
                throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
            }
        }

        long sources = 0;
        long retainedEvents = 0;
        long byRequestId = 0;
        long byExecutionId = 0;
        long byTraceId = 0;
        long unlinked = 0;
        long droppedEvents = 0;
        JsonValue coverage = report.get("coverage");
        if (!coverage.isArray() || coverage.size() > 64) {
            throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
        }
        Set<String> seenSources = new HashSet<>();
        for (JsonValue source : coverage.values()) {
            String name = source.get("source").asString(null);
            long events = nonnegative(source.get("events"));
            long requestLinked = nonnegative(source.get("byRequestId"));
            long executionLinked = nonnegative(source.get("byExecutionId"));
            long traceLinked = nonnegative(source.get("byTraceId"));
            long sourceUnlinked = nonnegative(source.get("unlinked"));
            long dropped = nonnegative(source.get("dropped"));
            long linked = Math.addExact(
                    Math.addExact(requestLinked, executionLinked), Math.addExact(traceLinked, sourceUnlinked));
            if (name == null
                    || !SAFE_RUNTIME_SOURCE.matcher(name).matches()
                    || !seenSources.add(name)
                    || events != linked) {
                throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
            }
            sources++;
            retainedEvents = Math.addExact(retainedEvents, events);
            byRequestId = Math.addExact(byRequestId, requestLinked);
            byExecutionId = Math.addExact(byExecutionId, executionLinked);
            byTraceId = Math.addExact(byTraceId, traceLinked);
            unlinked = Math.addExact(unlinked, sourceUnlinked);
            droppedEvents = Math.addExact(droppedEvents, dropped);
        }

        long httpExchangesRead = nonnegative(report.get("requests"));
        long omittedObservations = nonnegative(report.get("omitted"));
        long checksNotRun = stringArraySize(report.get("checksNotRun"));
        long notExercisedRoutes = Math.addExact(
                stringArraySize(report.get("notExercised")), nonnegative(report.get("notExercisedOmitted")));
        long limitations = stringArraySize(report.get("limitations"));
        JsonValue listed = report.get("observations");
        if (!listed.isArray() || listed.size() > observationLimit) {
            throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
        }
        List<RuntimeObservation> observations = new ArrayList<>();
        for (JsonValue observation : listed.values()) {
            String kind = observation.get("kind").asString(null);
            String status = observation.get("status").asString(null);
            long eligible = nonnegative(observation.get("eligible"));
            long affected = nonnegative(observation.get("affected"));
            if (kind == null
                    || !SAFE_RUNTIME_KIND.matcher(kind).matches()
                    || status == null
                    || !RUNTIME_OBSERVATION_STATUSES.contains(status)) {
                throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
            }
            observations.add(new RuntimeObservation(kind, status, eligible, affected));
        }
        return new RuntimeContext(
                lowFootprintActive || capturePaused ? "PARTIAL" : "CAPTURED",
                lowFootprintActive,
                capturePaused,
                httpExchangesRead,
                sources,
                retainedEvents,
                byRequestId,
                byExecutionId,
                byTraceId,
                unlinked,
                droppedEvents,
                observations,
                omittedObservations,
                checksNotRun,
                notExercisedRoutes,
                limitations);
    }

    private static long nonnegative(JsonValue value) {
        long number = integer(value);
        if (number < 0) {
            throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
        }
        return number;
    }

    private static long stringArraySize(JsonValue value) {
        if (!value.isArray() || value.values().stream().anyMatch(item -> !item.isString())) {
            throw new AssessmentFailure("INVALID_RUNTIME_CONTEXT");
        }
        return value.size();
    }

    private EvaluatedReport evaluateReport(CiPolicy.Advisor advisor, CiPolicy.Selection selection, JsonValue report) {
        JsonValue evidence = report.get("evidence");
        if (!evidence.isObject()
                || !evidence.get("usable").isBoolean()
                || !evidence.get("usable").asBoolean(false)
                || !evidence.get("coverageComplete").isBoolean()
                || !evidence.get("coverageComplete").asBoolean(false)) {
            throw new AssessmentFailure("EVIDENCE_UNEVALUABLE");
        }
        if (integer(report.get(advisor.subjectField())) <= 0) {
            throw new AssessmentFailure("ZERO_SUBJECTS");
        }
        JsonValue scan = report.get("scan");
        if (!"SCANNED".equals(scan.get("status").asString(null))) {
            throw new AssessmentFailure("SCAN_INCOMPLETE");
        }
        long rulesEvaluated = integer(report.get("rulesEvaluated"));
        if (rulesEvaluated <= 0 || integer(scan.get("rulesEvaluated")) != rulesEvaluated) {
            throw new AssessmentFailure("INVALID_REPORT");
        }
        for (String errorField : List.of("analysisErrors", "diagnostics")) {
            JsonValue errors = report.get(errorField);
            boolean neutralDatabaseDiagnostics = advisor == CiPolicy.Advisor.DATABASE
                    && errorField.equals("diagnostics")
                    && errors.isArray()
                    && errors.values().stream()
                            .allMatch(item -> "INFO".equals(item.get("level").asString(null)));
            if (!errors.isMissing() && (!errors.isArray() || errors.size() != 0 && !neutralDatabaseDiagnostics)) {
                throw new AssessmentFailure("ADVISOR_ERRORS");
            }
        }
        JsonValue limitations = evidence.get("limitations");
        JsonValue skipped = report.get("rulesSkipped");
        if (advisor == CiPolicy.Advisor.DATABASE
                && (skipped.isMissing()
                        || report.get("rulesErrored").isMissing()
                        || !report.get("diagnostics").isArray()
                        || !report.get("truncated").isBoolean())) {
            throw new AssessmentFailure("INVALID_REPORT");
        }
        boolean invalidSkipped = advisor == CiPolicy.Advisor.DATABASE
                ? !skipped.isMissing() && integer(skipped) < 0
                : nonzeroIfPresent(skipped);
        if (!limitations.isArray()
                || limitations.size() != 0
                || invalidSkipped
                || nonzeroIfPresent(report.get("rulesErrored"))
                || !report.get("truncated").isMissing()
                        && (!report.get("truncated").isBoolean()
                                || report.get("truncated").asBoolean(false))) {
            throw new AssessmentFailure("ADVISOR_ERRORS");
        }

        JsonValue details = report.get("violationDetails");
        String scanId = details.get("scanId").asString(null);
        long totalDetails = integer(details.get("total"));
        long retainedDetails = integer(details.get("retained"));
        if (!isNonblank(scanId)
                || totalDetails < 0
                || retainedDetails < 0
                || totalDetails != retainedDetails
                || details.get("truncated").asBoolean(true)) {
            throw new AssessmentFailure("DETAILS_INCOMPLETE");
        }
        JsonValue results = report.get(advisor.resultsField());
        if (!results.isArray()) {
            throw new AssessmentFailure("INVALID_REPORT");
        }
        JsonValue suppression = report.get("suppression");
        if (!suppression.isMissing()) {
            long suppressedFindings = integer(suppression.get("suppressedFindings"));
            long omitted = integer(suppression.get("omitted"));
            if (suppressedFindings < 0
                    || omitted < 0
                    || suppressedFindings != 0
                    || omitted != 0
                    || !isEmptyArray(suppression.get("incompleteRules"))
                    || !isEmptyArray(suppression.get("findings"))) {
                throw new AssessmentFailure("SUPPRESSION_PRESENT");
            }
        }

        List<RuleFinding> findings = new ArrayList<>();
        Set<String> seenRules = new HashSet<>();
        long activeTotal = 0;
        for (JsonValue rule : results.values()) {
            String id = rule.get("id").asString(null);
            long count = integer(rule.get("violationCount"));
            long suppressed = rule.get("suppressedCount").isMissing() ? 0 : integer(rule.get("suppressedCount"));
            JsonValue dismissedValue = rule.get("dismissed");
            boolean dismissed = dismissedValue.asBoolean(false);
            String severityText = rule.get("severity").asString(null);
            String status = rule.get("status").asString(null);
            if (!isSafeRuleId(id)
                    || !seenRules.add(id)
                    || count < 0
                    || suppressed < 0
                    || !dismissedValue.isBoolean()
                    || dismissed
                    || isNonblank(rule.get("coverageNote").asString(null))) {
                throw new AssessmentFailure(dismissed ? "SUPPRESSION_PRESENT" : "INVALID_REPORT");
            }
            if (status == null
                    || !Set.of("PASS", "VIOLATION", "SKIPPED").contains(status)
                    || "VIOLATION".equals(status) != (count > 0)
                    || advisor != CiPolicy.Advisor.DATABASE && "SKIPPED".equals(status)) {
                throw new AssessmentFailure("INVALID_REPORT");
            }
            if (suppressed > 0) {
                throw new AssessmentFailure("SUPPRESSION_PRESENT");
            }
            if (count > 0) {
                CiPolicy.Severity severity = parseSeverity(severityText);
                activeTotal = Math.addExact(activeTotal, count);
                findings.add(new RuleFinding(id, severity, count));
                if (severity.meets(selection.failOn())) {
                    // Recorded as a finding; errors discovered later still take aggregate precedence.
                }
            }
        }
        long reportTotal = integer(report.get("violationsFound"));
        long databaseSkipped = advisor == CiPolicy.Advisor.DATABASE ? integer(skipped) : 0;
        long databaseErrored = advisor == CiPolicy.Advisor.DATABASE ? integer(report.get("rulesErrored")) : 0;
        Map<CiPolicy.Severity, Long> counts = new EnumMap<>(CiPolicy.Severity.class);
        for (CiPolicy.Severity severity : CiPolicy.Severity.values()) {
            counts.put(severity, 0L);
        }
        for (RuleFinding finding : findings) {
            counts.put(finding.severity(), Math.addExact(counts.get(finding.severity()), finding.count()));
        }
        if (reportTotal < 0
                || reportTotal != findings.size()
                || integer(scan.get("violationsFound")) != reportTotal
                || integer(scan.get(advisor.subjectField())) != integer(report.get(advisor.subjectField()))
                || totalDetails != activeTotal
                || !severityCounts(report.get("severityCounts")).equals(counts)
                || reportTotal > rulesEvaluated
                || advisor == CiPolicy.Advisor.DATABASE
                        && (databaseSkipped < 0
                                || databaseErrored < 0
                                || databaseSkipped > rulesEvaluated
                                || databaseErrored > rulesEvaluated - databaseSkipped
                                || reportTotal > rulesEvaluated - databaseSkipped - databaseErrored
                                || databaseSkipped + databaseErrored >= rulesEvaluated)) {
            throw new AssessmentFailure("COUNTS_INCONSISTENT");
        }
        Set<String> skippedRules = new LinkedHashSet<>();
        if (advisor == CiPolicy.Advisor.DATABASE && report.get("diagnostics").isArray()) {
            for (JsonValue diag : report.get("diagnostics").values()) {
                String source = diag.get("source").asString("");
                if (SAFE_RULE_ID.matcher(source).matches()) {
                    skippedRules.add(advisor.policyName() + ":" + source);
                }
            }
        }
        return new EvaluatedReport(
                scanId,
                List.copyOf(findings),
                activeTotal,
                advisor == CiPolicy.Advisor.DATABASE ? integer(skipped) : 0,
                rulesEvaluated,
                integer(report.get(advisor.subjectField())),
                Map.copyOf(counts),
                Set.copyOf(skippedRules));
    }

    private static Map<CiPolicy.Severity, Long> severityCounts(JsonValue value) {
        if (!value.isArray() || value.size() != CiPolicy.Severity.values().length) {
            throw new AssessmentFailure("COUNTS_INCONSISTENT");
        }
        Map<CiPolicy.Severity, Long> counts = new EnumMap<>(CiPolicy.Severity.class);
        for (JsonValue item : value.values()) {
            CiPolicy.Severity severity = parseSeverity(item.get("severity").asString(null));
            long count = integer(item.get("count"));
            if (count < 0 || counts.putIfAbsent(severity, count) != null) {
                throw new AssessmentFailure("COUNTS_INCONSISTENT");
            }
        }
        return counts;
    }

    private PagedFindings pageFindings(
            CiPolicy.Advisor advisor,
            EvaluatedReport evaluated,
            BootUiCatalog catalog,
            BootUiClient client,
            DetailBudget budget,
            long deadline) {
        List<JsonValue> findings = new ArrayList<>();
        List<CiBaseline.Entry> baselineEntries = new ArrayList<>();
        int pages = 0;
        int details = 0;
        int limit = Math.max(1, Math.min(MAX_DETAIL_PAGE_SIZE, catalog.maxResults()));
        for (RuleFinding finding : evaluated.findings()) {
            long offset = 0;
            long expectedTotal = -1;
            long expectedRetained = -1;
            long expectedSuppressed = -1;
            boolean hasUnkeyed = false;
            boolean more;
            do {
                if (System.nanoTime() >= deadline) {
                    throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED");
                }
                if (!budget.tryPage() || budget.details() >= MAX_TOTAL_DETAILS) {
                    throw new AssessmentFailure("DETAIL_BUDGET_EXCEEDED");
                }
                Map<String, JsonValue> args = new LinkedHashMap<>();
                args.put("id", JsonValue.of(finding.ruleId()));
                args.put("scanId", JsonValue.of(evaluated.scanId()));
                args.put("offset", JsonValue.of(offset));
                args.put("limit", JsonValue.of(limit));
                ToolResult pageResult =
                        client.invokeBounded(advisor.detailsTool(), args, MAX_RESPONSE_BYTES, remaining(deadline));
                if (!pageResult.successful()) {
                    throw new AssessmentFailure("DETAIL_PAGE_FAILED");
                }
                JsonValue page = pageResult.payload();
                JsonValue violations = page.get("violations");
                JsonValue metadata = page.get("page");
                if (!page.get("scanId").isString()
                        || !evaluated.scanId().equals(page.get("scanId").asString(null))
                        || !finding.ruleId().equals(page.get("ruleId").asString(null))
                        || !violations.isArray()
                        || violations.values().stream().anyMatch(violation -> !violation.isString())
                        || !metadata.isObject()) {
                    throw new AssessmentFailure("DETAIL_PAGE_INCONSISTENT");
                }
                long returned = integer(metadata.get("returned"));
                long total = integer(page.get("violationCount"));
                long retained = integer(page.get("retainedCount"));
                long suppressed = integer(page.get("suppressedCount"));
                long pageOffset = integer(metadata.get("offset"));
                long pageLimit = integer(metadata.get("limit"));
                long pageTotal = integer(metadata.get("total"));
                long pageMatched = integer(metadata.get("matched"));
                boolean truncated = page.get("truncated").asBoolean(true);
                if (!metadata.get("hasMore").isBoolean()) {
                    throw new AssessmentFailure("DETAIL_PAGE_INCONSISTENT");
                }
                more = metadata.get("hasMore").asBoolean(false);
                if (returned < 0
                        || returned != violations.size()
                        || pageOffset != offset
                        || pageLimit < 1
                        || pageLimit > limit
                        || returned > pageLimit
                        || total < 0
                        || retained < 0
                        || suppressed < 0
                        || pageTotal != retained
                        || pageMatched != retained
                        || truncated
                        || (returned == 0 && more)
                        || more != offset + returned < pageMatched
                        || (expectedTotal >= 0 && expectedTotal != total)
                        || (expectedRetained >= 0 && expectedRetained != retained)
                        || (expectedSuppressed >= 0 && expectedSuppressed != suppressed)) {
                    throw new AssessmentFailure("DETAIL_PAGE_INCONSISTENT");
                }
                expectedTotal = total;
                expectedRetained = retained;
                expectedSuppressed = suppressed;
                if (suppressed != 0 || hasTrue(page.get("suppressed"))) {
                    throw new AssessmentFailure("SUPPRESSION_PRESENT");
                }
                requireAlignedOrEmpty(page.get("identities"), violations.size());
                requireAlignedOrEmpty(page.get("suppressed"), violations.size());
                if (retained != total || retained != finding.count()) {
                    throw new AssessmentFailure("DETAILS_INCOMPLETE");
                }
                if (!budget.tryDetails(returned)) {
                    throw new AssessmentFailure("DETAIL_BUDGET_EXCEEDED");
                }
                JsonValue identities = page.get("identities");
                for (int i = 0; i < violations.size(); i++) {
                    String identity = identities.isArray() && identities.size() == violations.size()
                            ? identities.get(i).asString(null)
                            : null;
                    if (identity != null && !identity.isBlank()) {
                        baselineEntries.add(CiBaseline.advisorFinding(
                                advisor.policyName(), finding.ruleId(), finding.severity(), identity));
                    } else {
                        String text = violations.get(i).asString("");
                        if (!text.isEmpty()) {
                            baselineEntries.add(CiBaseline.advisorFinding(
                                    advisor.policyName(), finding.ruleId(), finding.severity(), null, text));
                        } else {
                            hasUnkeyed = true;
                        }
                    }
                }
                details += Math.toIntExact(returned);
                offset = Math.addExact(offset, returned);
                if (more && returned == 0) {
                    throw new AssessmentFailure("DETAIL_PAGE_NO_PROGRESS");
                }
            } while (more);
            if (offset != finding.count()) {
                throw new AssessmentFailure("DETAILS_INCOMPLETE");
            }
            if (hasUnkeyed) {
                baselineEntries.add(
                        CiBaseline.advisorFinding(advisor.policyName(), finding.ruleId(), finding.severity(), null));
            }
            findings.add(object(
                    "ruleId", finding.ruleId(), "severity", finding.severity().name(), "count", finding.count()));
        }
        return new PagedFindings(List.copyOf(findings), details, pages, List.copyOf(baselineEntries));
    }

    private static final class DetailBudget {
        private int details;
        private int pages;

        boolean tryPage() {
            if (pages >= MAX_TOTAL_PAGES) {
                return false;
            }
            pages++;
            return true;
        }

        boolean tryDetails(long additional) {
            if (additional < 0 || additional > MAX_TOTAL_DETAILS - details) {
                return false;
            }
            details += Math.toIntExact(additional);
            return true;
        }

        int details() {
            return details;
        }
    }

    private String unavailability(CiPolicy.Advisor advisor, BootUiCatalog catalog) {
        BootUiCatalog.CatalogTool scan = catalog.tool(advisor.scanTool());
        BootUiCatalog.CatalogTool report = catalog.tool(advisor.reportTool());
        BootUiCatalog.CatalogTool details = catalog.tool(advisor.detailsTool());
        if (scan == null || report == null || details == null) {
            return "UNAVAILABLE";
        }
        if (!scan.panel().equals(report.panel())
                || !scan.panel().equals(details.panel())
                || !scan.action()
                || report.action()
                || details.action()
                || !details.arguments().containsAll(List.of("id", "scanId", "offset", "limit"))) {
            throw new AssessmentFailure("INVALID_CATALOG");
        }
        if (!scan.panelEnabled() || !report.panelEnabled() || !details.panelEnabled()) {
            return "PANEL_DISABLED";
        }
        if (scan.panelReadOnly()) {
            return "PANEL_READ_ONLY";
        }
        return null;
    }

    private JsonValue readWitness() throws IOException {
        byte[] bytes;
        try (InputStream input = Files.newInputStream(witnessPath)) {
            bytes = input.readNBytes(16 * 1024 + 1);
        }
        return parseWitness(bytes, assessmentId);
    }

    static JsonValue validateWitnessSnapshot(byte[] bytes, String assessmentId, CiPolicy policy) {
        try {
            JsonValue witness = parseWitness(bytes, assessmentId);
            CiAssessmentRunner validator = new CiAssessmentRunner(
                    witness.get("targetUrl").asString(null),
                    witness.get("apiPath").asString(null),
                    60,
                    assessmentId,
                    null,
                    null,
                    null);
            validator.validateWitness(witness, policy);
            return witness;
        } catch (AssessmentFailure | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid CI witness", invalid);
        }
    }

    private static JsonValue parseWitness(byte[] bytes, String assessmentId) {
        if (bytes.length > 16 * 1024) {
            throw new AssessmentFailure("INVALID_WITNESS");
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
            throw new AssessmentFailure("INVALID_WITNESS");
        }
        JsonValue witness;
        try {
            witness = JsonValue.parseStrict(text);
        } catch (JsonParseException invalid) {
            throw new AssessmentFailure("INVALID_WITNESS");
        }
        if (!witness.isObject()) {
            throw new AssessmentFailure("INVALID_WITNESS");
        }
        if ("NOT_ASSESSED".equals(witness.get("status").asString(null))) {
            JsonValue errors = witness.get("errors");
            String code = errors.isArray() && errors.size() == 1
                    ? errors.values().get(0).get("code").asString(null)
                    : null;
            if (!Set.copyOf(witness.names()).equals(Set.of("schemaVersion", "assessmentId", "status", "errors"))
                    || !witness.get("schemaVersion").isNumber()
                    || !isSchemaVersion(witness.get("schemaVersion"), LEGACY_SCHEMA_VERSION)
                    || !assessmentId.equals(witness.get("assessmentId").asString(null))
                    || code == null
                    || !ATTACH_ERRORS.contains(code)
                    || !Set.copyOf(errors.values().get(0).names()).equals(Set.of("code"))) {
                throw new AssessmentFailure("INVALID_WITNESS");
            }
            throw new AssessmentFailure(code);
        }
        int schemaVersion = witnessSchemaVersion(witness);
        Set<String> allowedKeys = schemaVersion == LEGACY_SCHEMA_VERSION ? LEGACY_WITNESS_KEYS : GATED_WITNESS_KEYS;
        List<String> unknown = new ArrayList<>(witness.names());
        unknown.removeAll(allowedKeys);
        if (!unknown.isEmpty()) {
            throw new AssessmentFailure("INVALID_WITNESS");
        }
        return witness;
    }

    private void validateWitness(JsonValue witness, CiPolicy policy) {
        int schemaVersion = witnessSchemaVersion(witness);
        CiFramework framework = schemaVersion == LEGACY_SCHEMA_VERSION
                ? CiFramework.SPRING_BOOT
                : CiFramework.fromName(witness.get("frameworkName").asString(null));
        for (String required : WITNESS_KEYS) {
            if ((schemaVersion == LEGACY_SCHEMA_VERSION ? LEGACY_WITNESS_KEYS : WITNESS_KEYS).contains(required)
                    && witness.get(required).isMissing()) {
                throw new AssessmentFailure("INVALID_WITNESS");
            }
        }
        if (framework == null
                || !framework.supportsPolicy(policy)
                || !assessmentId.equals(witness.get("assessmentId").asString(null))
                || !url.equals(witness.get("targetUrl").asString(null))
                || !apiPath.equals(witness.get("apiPath").asString(null))
                || !policy.sha256().equals(witness.get("policySha256").asString(null))
                || !isInstanceId(witness.get("instanceId").asString(null))
                || !isRunId(witness.get("runId").asString(null))
                || !SAFE_VERSION
                        .matcher(witness.get("bootUiVersion").asString(""))
                        .matches()
                || !isValidTimestamp(witness.get("attachedAt").asString(null))
                || !witnessAdvisorsMatch(witness.get("advisors"), policy)) {
            throw new AssessmentFailure("WITNESS_MISMATCH");
        }
        JsonValue start = witness.get("runtimeGateStart");
        if (policy.failOnObservations().isEmpty()) {
            if (!start.isMissing()) {
                throw new AssessmentFailure("WITNESS_MISMATCH");
            }
        } else if (!CiRuntimeGate.validStart(start, policy.failOnObservations())) {
            throw new AssessmentFailure("WITNESS_MISMATCH");
        }
    }

    private static boolean witnessAdvisorsMatch(JsonValue advisors, CiPolicy policy) {
        if (!advisors.isArray() || advisors.size() != policy.advisors().size()) {
            return false;
        }
        Map<String, Boolean> recorded = new LinkedHashMap<>();
        for (JsonValue advisor : advisors.values()) {
            if (!advisor.isObject()
                    || !Set.of("advisor", "required", "preflight").containsAll(advisor.names())
                    || advisor.names().size() != 3
                    || !advisor.get("advisor").isString()
                    || !advisor.get("required").isBoolean()
                    || !advisor.get("preflight").isString()) {
                return false;
            }
            String name = advisor.get("advisor").asString(null);
            if (name == null
                    || recorded.putIfAbsent(name, advisor.get("required").asBoolean(false)) != null) {
                return false;
            }
            String preflight = advisor.get("preflight").asString(null);
            if (!Set.of("READY", "UNAVAILABLE", "PANEL_DISABLED", "PANEL_READ_ONLY", "FRAMEWORK_UNAVAILABLE")
                    .contains(preflight)) {
                return false;
            }
        }
        if (recorded.size() != policy.advisors().size()) {
            return false;
        }
        for (CiPolicy.Advisor advisor : policy.orderedAdvisors()) {
            CiPolicy.Selection selection = policy.advisors().get(advisor);
            Boolean required = recorded.get(advisor.policyName());
            if (required == null || required != selection.required()) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidTimestamp(String value) {
        if (!isNonblank(value)) {
            return false;
        }
        try {
            Instant.parse(value);
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private void requireSameIdentity(JsonValue witness, Identity identity) {
        CiFramework witnessFramework = witnessSchemaVersion(witness) == LEGACY_SCHEMA_VERSION
                ? CiFramework.SPRING_BOOT
                : CiFramework.fromName(witness.get("frameworkName").asString(null));
        if (identity.framework() != witnessFramework
                || !identity.bootUiVersion().equals(witness.get("bootUiVersion").asString(null))
                || !identity.instanceId().equals(witness.get("instanceId").asString(null))
                || !identity.runId().equals(witness.get("runId").asString(null))) {
            throw new AssessmentFailure("IDENTITY_CHANGED");
        }
    }

    private static int witnessSchemaVersion(JsonValue witness) {
        JsonValue version = witness.get("schemaVersion");
        if (isSchemaVersion(version, LEGACY_SCHEMA_VERSION)) {
            return LEGACY_SCHEMA_VERSION;
        }
        if (isSchemaVersion(version, CURRENT_SCHEMA_VERSION)) {
            return CURRENT_SCHEMA_VERSION;
        }
        throw new AssessmentFailure("INVALID_WITNESS");
    }

    private static boolean isSchemaVersion(JsonValue value, int expected) {
        return value.isNumber() && Integer.toString(expected).equals(value.asDisplayText());
    }

    private int failAttach(String code) {
        attachFailureCode = code;
        writeFailureIfPossible(witnessPath, code);
        return 1;
    }

    private void writeFailureIfPossible(Path path, String code) {
        try {
            Map<String, JsonValue> failure = new LinkedHashMap<>();
            failure.put("schemaVersion", JsonValue.of(1));
            failure.put("assessmentId", JsonValue.of(assessmentId));
            failure.put("status", JsonValue.of("NOT_ASSESSED"));
            failure.put("errors", JsonValue.array(List.of(object("code", code))));
            writeNewFile(path, JsonWriter.pretty(JsonValue.object(failure)));
        } catch (Exception ignored) {
            // A missing/unwritable path is reported by the caller; never replace an existing witness.
        }
    }

    private static void writeNewFile(Path path, String value) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new IOException("Output path has no parent");
        }
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".bootui-ci-", ".tmp");
        try {
            Files.writeString(
                    temporary, value, java.nio.charset.StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.createLink(absolute, temporary);
                Files.delete(temporary);
            } catch (UnsupportedOperationException unsupported) {
                Files.move(temporary, absolute);
            } catch (IOException linkFailure) {
                if (Files.exists(absolute)) {
                    throw linkFailure;
                }
                Files.move(temporary, absolute);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String validateTarget(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("A literal loopback --url is required");
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException("--url is not a valid URI");
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null
                || !(scheme.equals("http") || scheme.equals("https"))
                || host == null
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || uri.getPort() < 1
                || uri.getPort() > 65535
                || !isLiteralLoopback(host)) {
            throw new IllegalArgumentException("--url must use an explicit port and a literal loopback address");
        }
        if (uri.getRawPath() != null && uri.getRawPath().contains("\\")) {
            throw new IllegalArgumentException("--url path is invalid");
        }
        return raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
    }

    private static String validateApiPath(String path) {
        try {
            URI uri = new URI(path);
            if (uri.isAbsolute()
                    || uri.getRawAuthority() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || uri.getRawPath() == null
                    || !uri.getRawPath().startsWith("/")
                    || uri.getRawPath().contains("\\")) {
                throw new IllegalArgumentException(
                        "--api-path must be a local absolute path without query or fragment");
            }
            return uri.getRawPath();
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException("--api-path is not a valid path");
        }
    }

    private static boolean isLiteralLoopback(String host) {
        String literal = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if (literal.equals("::1")) {
            return true;
        }
        String[] parts = literal.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] octets = new int[4];
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) return false;
            try {
                octets[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException invalid) {
                return false;
            }
            if (octets[i] > 255) return false;
        }
        return octets[0] == 127;
    }

    private static String validateAssessmentId(String id) {
        if (id == null || !ASSESSMENT_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("assessment-id must match [A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
        }
        return id;
    }

    private static boolean isRunId(String value) {
        return value != null && value.matches("[0-9a-f]{32}");
    }

    private static boolean isInstanceId(String value) {
        return value != null && value.matches("[0-9a-f]{8}");
    }

    private static boolean isSafeRuleId(String value) {
        return value != null && SAFE_RULE_ID.matcher(value).matches();
    }

    private static boolean isNonblank(String value) {
        return value != null && !value.isBlank();
    }

    private Duration remaining(long deadline) {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) {
            throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED");
        }
        return Duration.ofNanos(nanos);
    }

    private static CiPolicy.Severity parseSeverity(String value) {
        try {
            return CiPolicy.Severity.valueOf(value);
        } catch (Exception invalid) {
            throw new AssessmentFailure("UNKNOWN_SEVERITY");
        }
    }

    private static boolean isEmptyArray(JsonValue value) {
        return value.isMissing() || value.isArray() && value.size() == 0;
    }

    private static boolean nonzeroIfPresent(JsonValue value) {
        if (value.isMissing()) return false;
        long count = integer(value);
        return count < 0 || count != 0;
    }

    private static long integer(JsonValue value) {
        if (!value.isNumber() || !value.asDisplayText().matches("-?(0|[1-9][0-9]*)")) {
            return -1;
        }
        try {
            return Long.parseLong(value.asDisplayText());
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private static void requireAlignedOrEmpty(JsonValue values, int expectedSize) {
        if (!values.isMissing() && (!values.isArray() || values.size() != 0 && values.size() != expectedSize)) {
            throw new AssessmentFailure("DETAIL_PAGE_INCONSISTENT");
        }
    }

    private static boolean hasTrue(JsonValue value) {
        if (!value.isMissing() && !value.isArray()) {
            throw new AssessmentFailure("DETAIL_PAGE_INCONSISTENT");
        }
        return value.isArray()
                && value.values().stream().anyMatch(element -> {
                    if (!element.isBoolean()) {
                        throw new AssessmentFailure("DETAIL_PAGE_INCONSISTENT");
                    }
                    return element.asBoolean(false);
                });
    }

    private static JsonValue object(Object... members) {
        Map<String, JsonValue> values = new LinkedHashMap<>();
        for (int i = 0; i < members.length; i += 2) {
            String key = (String) members[i];
            Object value = members[i + 1];
            if (value instanceof String text) {
                values.put(key, JsonValue.of(text));
            } else if (value instanceof Boolean bool) {
                values.put(key, JsonValue.of(bool));
            } else if (value instanceof Integer number) {
                values.put(key, JsonValue.of(number.longValue()));
            } else if (value instanceof Long number) {
                values.put(key, JsonValue.of(number));
            } else if (value instanceof JsonValue json) {
                values.put(key, json);
            } else {
                throw new IllegalArgumentException("Unsupported JSON field value");
            }
        }
        return JsonValue.object(values);
    }

    private CiBaseline.RunEvidence collectBaselineEvidence(
            CiPolicy policy,
            BootUiCatalog catalog,
            BootUiClient client,
            long deadline,
            List<AdvisorResult> advisorResults,
            CiBaseline baseline) {
        List<CiBaseline.Entry> findings = new ArrayList<>();
        Set<String> assessedAdvisors = new LinkedHashSet<>();
        Set<String> skippedAdvisorRules = new LinkedHashSet<>();
        for (AdvisorResult result : advisorResults) {
            if ("ASSESSED".equals(result.status)) {
                assessedAdvisors.add(result.advisor.policyName());
                skippedAdvisorRules.addAll(result.skippedRuleKeys);
                findings.addAll(result.baselineEntries);
            }
        }

        boolean insightsCompleteWindow = false;
        Set<String> evaluatedChecks = new LinkedHashSet<>();
        Set<String> checksNotRunPrefixes = new LinkedHashSet<>();
        Set<String> incompleteFingerprints = new LinkedHashSet<>();
        Map<String, Long> exercisedOwnerCounts = new LinkedHashMap<>();

        if (queryToolProblem(catalog, RUNTIME_INSIGHTS_TOOL, RUNTIME_INSIGHTS_PANEL) == null) {
            Duration budget = runtimeReadBudget(deadline);
            if (budget != null) {
                int limit = Math.min(200, Math.max(1, catalog.maxResults()));
                try {
                    ToolResult insightsResult = client.invokeBounded(
                            RUNTIME_INSIGHTS_TOOL,
                            Map.of("query", JsonValue.of("all"), "limit", JsonValue.of(limit)),
                            MAX_RESPONSE_BYTES,
                            budget);
                    if (insightsResult.successful()) {
                        JsonValue report = insightsResult.payload();
                        if (report.get("available").asBoolean(false)) {
                            boolean lowFootprint = report.get("lowFootprint")
                                            .get("active")
                                            .asBoolean(false)
                                    || report.get("lowFootprint").get("paused").asBoolean(false);
                            boolean dropped = report.get("coverage").isArray()
                                    && report.get("coverage").values().stream()
                                            .anyMatch(src -> integer(src.get("dropped")) != 0);
                            boolean noOmitted = integer(report.get("omitted")) == 0;
                            JsonValue ownersJson = report.get("exercisedOwnerCounts");
                            if (ownersJson.isObject()) {
                                for (String digest : ownersJson.names()) {
                                    long count = integer(ownersJson.get(digest));
                                    if (digest.matches("[0-9a-f]{64}") && count > 0) {
                                        exercisedOwnerCounts.put(digest, count);
                                    }
                                }
                            }
                            insightsCompleteWindow =
                                    report.get("completeWindow").asBoolean(false)
                                            && !lowFootprint
                                            && !dropped
                                            && noOmitted;
                            if (report.get("evaluatedChecks").isArray()) {
                                for (JsonValue check :
                                        report.get("evaluatedChecks").values()) {
                                    if (check.isString()) {
                                        evaluatedChecks.add(check.asString(""));
                                    }
                                }
                            }
                            if (report.get("checksNotRun").isArray()) {
                                for (JsonValue check :
                                        report.get("checksNotRun").values()) {
                                    String raw = check.asString("");
                                    int colon = raw.indexOf(':');
                                    if (colon > 0) {
                                        checksNotRunPrefixes.add(raw.substring(0, colon));
                                    }
                                }
                            }
                            if (report.get("observations").isArray()) {
                                for (JsonValue obs : report.get("observations").values()) {
                                    String id = obs.get("id").asString("");
                                    String kind = obs.get("kind").asString("");
                                    String status = obs.get("status").asString("");
                                    String subject = obs.get("subject").asString("");
                                    if (id.isEmpty()
                                            || !SAFE_RUNTIME_KIND.matcher(kind).matches()) {
                                        continue;
                                    }
                                    if ("OBSERVED".equals(status)) {
                                        findings.add(CiBaseline.runtimeInsightFinding(id, kind, subject));
                                    } else {
                                        incompleteFingerprints.add(CiBaseline.runtimeInsightFingerprint(id));
                                    }
                                }
                            }
                            if (!noOmitted) {
                                for (String gatedKind : policy.failOnObservations()) {
                                    if (!CiRuntimeGate.RUNTIME_INSIGHTS_KINDS.contains(gatedKind)) {
                                        continue;
                                    }
                                    Duration kindBudget = runtimeReadBudget(deadline);
                                    if (kindBudget == null) {
                                        break;
                                    }
                                    ToolResult kindResult = client.invokeBounded(
                                            RUNTIME_INSIGHTS_TOOL,
                                            Map.of("query", JsonValue.of(gatedKind), "limit", JsonValue.of(limit)),
                                            MAX_RESPONSE_BYTES,
                                            kindBudget);
                                    if (kindResult.successful()
                                            && kindResult
                                                    .payload()
                                                    .get("observations")
                                                    .isArray()) {
                                        for (JsonValue obs : kindResult
                                                .payload()
                                                .get("observations")
                                                .values()) {
                                            String id = obs.get("id").asString("");
                                            String kind = obs.get("kind").asString("");
                                            String status = obs.get("status").asString("");
                                            String subject = obs.get("subject").asString("");
                                            if (!id.isEmpty() && gatedKind.equals(kind) && "OBSERVED".equals(status)) {
                                                findings.add(CiBaseline.runtimeInsightFinding(id, kind, subject));
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (BootUiClientException requestFailure) {
                    if (System.nanoTime() >= deadline) {
                        throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED");
                    }
                    insightsCompleteWindow = false;
                } catch (RuntimeException ignored) {
                    insightsCompleteWindow = false;
                }
            }
        }

        boolean sinksComplete = false;
        long sinkRequestValuesHeld = 0;
        if (queryToolProblem(catalog, "get_side_effects", "side-effects") == null) {
            Duration budget = runtimeReadBudget(deadline);
            if (budget != null) {
                int limit = Math.min(200, Math.max(1, catalog.maxResults()));
                try {
                    ToolResult sinksResult = client.invokeBounded(
                            "get_side_effects",
                            Map.of("query", JsonValue.of("security-sinks"), "limit", JsonValue.of(limit)),
                            MAX_RESPONSE_BYTES,
                            budget);
                    if (sinksResult.successful()) {
                        JsonValue report = sinksResult.payload();
                        if (report.get("available").asBoolean(false)) {
                            sinkRequestValuesHeld = Math.max(0L, integer(report.get("requestValuesHeld")));
                            JsonValue sensor = JsonValue.MISSING;
                            if (report.get("sensors").isArray()) {
                                for (JsonValue candidate : report.get("sensors").values()) {
                                    if ("security-sinks"
                                            .equals(candidate.get("id").asString(null))) {
                                        sensor = candidate;
                                    }
                                }
                            }
                            sinksComplete = "recording"
                                            .equals(sensor.get("state").asString(null))
                                    && integer(sensor.get("dropped")) == 0
                                    && report.get("requestValueMatching").asBoolean(false)
                                    && integer(report.get("requestValueChecksSkipped")) == 0
                                    && integer(report.get("unconfirmedSinkMatches")) == 0
                                    && integer(report.get("omitted")) == 0
                                    && integer(report.get("requestValueChecks")) > 0;
                            if (report.get("rows").isArray()) {
                                for (JsonValue row : report.get("rows").values()) {
                                    if ("security-sinks"
                                            .equals(row.get("sensor").asString(null))) {
                                        String rowKind = row.get("kind").asString("");
                                        if (CiRuntimeGate.SINK_ROW_KINDS.contains(rowKind)) {
                                            findings.add(CiBaseline.securitySinkFinding(
                                                    rowKind,
                                                    row.get("scope").asString(""),
                                                    row.get("attribution").asString(""),
                                                    row.get("callSite").asString(""),
                                                    row.get("parameter").asString("")));
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (BootUiClientException requestFailure) {
                    if (System.nanoTime() >= deadline) {
                        throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED");
                    }
                    sinksComplete = false;
                } catch (RuntimeException ignored) {
                    sinksComplete = false;
                }
            }
        }

        boolean codeInventoryAvailable = false;
        Set<String> executedCodeOwners = new LinkedHashSet<>();
        if (baseline != null && queryToolProblem(catalog, "get_code_inventory", "code-inventory") == null) {
            Set<String> codeOwners = new LinkedHashSet<>();
            boolean tooManyOwners = false;
            for (CiBaseline.Entry entry : baseline.entries()) {
                if (!entry.codeOwner().isEmpty()) {
                    if (codeOwners.size() >= 32 && !codeOwners.contains(entry.codeOwner())) {
                        tooManyOwners = true;
                        break;
                    }
                    codeOwners.add(entry.codeOwner());
                }
            }
            if (!codeOwners.isEmpty() && !tooManyOwners) {
                boolean allQueried = true;
                for (String codeOwner : codeOwners) {
                    Duration budget = runtimeReadBudget(deadline);
                    if (budget == null) {
                        allQueried = false;
                        break;
                    }
                    try {
                        ToolResult invResult = client.invokeBounded(
                                "get_code_inventory",
                                Map.of("query", JsonValue.of(codeOwner), "limit", JsonValue.of(25)),
                                MAX_RESPONSE_BYTES,
                                budget);
                        JsonValue summary = invResult.payload().get("summary");
                        if (!invResult.successful()
                                || !summary.get("available").asBoolean(false)
                                || (!summary.get("recordingClearedAt").isMissing()
                                        && !summary.get("recordingClearedAt").isNull())
                                || integer(invResult.payload().get("omitted")) > 0) {
                            allQueried = false;
                            break;
                        }
                        if (invResult.payload().get("methods").isArray()) {
                            for (JsonValue method :
                                    invResult.payload().get("methods").values()) {
                                String cls = method.get("className").asString("");
                                String name = method.get("name").asString("");
                                String status = method.get("status").asString("");
                                boolean duringRequest =
                                        method.get("firstRequestId").isString()
                                                || method.get("firstRoute").isString();
                                if ((cls + "#" + name).equals(codeOwner)
                                        && ("EXECUTED".equals(status) || "GENERATED".equals(status))
                                        && duringRequest) {
                                    executedCodeOwners.add(codeOwner);
                                }
                            }
                        }
                    } catch (BootUiClientException requestFailure) {
                        if (System.nanoTime() >= deadline) {
                            throw new AssessmentFailure("ASSESSMENT_BUDGET_EXCEEDED");
                        }
                        allQueried = false;
                        break;
                    } catch (RuntimeException failure) {
                        allQueried = false;
                        break;
                    }
                }
                codeInventoryAvailable = allQueried;
            }
        }

        return new CiBaseline.RunEvidence(
                findings,
                assessedAdvisors,
                skippedAdvisorRules,
                insightsCompleteWindow,
                evaluatedChecks,
                checksNotRunPrefixes,
                incompleteFingerprints,
                exercisedOwnerCounts,
                sinksComplete,
                sinkRequestValuesHeld,
                codeInventoryAvailable,
                executedCodeOwners);
    }

    private record Identity(CiFramework framework, String bootUiVersion, String instanceId, String runId) {}

    private record RuleFinding(String ruleId, CiPolicy.Severity severity, long count) {}

    private record EvaluatedReport(
            String scanId,
            List<RuleFinding> findings,
            long totalFindings,
            long rulesSkipped,
            long rulesEvaluated,
            long subjectsAnalyzed,
            Map<CiPolicy.Severity, Long> severityCounts,
            Set<String> skippedRuleKeys) {}

    private record PagedFindings(
            List<JsonValue> findings, int detailCount, int pageCount, List<CiBaseline.Entry> baselineEntries) {}

    private record RuntimeObservation(String kind, String status, long eligible, long affected) {}

    private record RuntimeContext(
            String status,
            boolean lowFootprintActive,
            boolean capturePaused,
            long httpExchangesRead,
            long coverageSources,
            long retainedEvents,
            long byRequestId,
            long byExecutionId,
            long byTraceId,
            long unlinked,
            long droppedEvents,
            List<RuntimeObservation> observations,
            long omittedObservations,
            long checksNotRunCount,
            long notExercisedRouteCount,
            long limitationsCount) {

        private RuntimeContext {
            observations = List.copyOf(observations);
        }

        static RuntimeContext empty(String status) {
            return new RuntimeContext(status, false, false, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), 0, 0, 0, 0);
        }

        JsonValue toJson() {
            return object(
                    "status",
                    status,
                    "workloadAttribution",
                    "UNVERIFIED",
                    "lowFootprintActive",
                    lowFootprintActive,
                    "capturePaused",
                    capturePaused,
                    "httpExchangesRead",
                    httpExchangesRead,
                    "coverage",
                    object(
                            "sources",
                            coverageSources,
                            "retainedEvents",
                            retainedEvents,
                            "byRequestId",
                            byRequestId,
                            "byExecutionId",
                            byExecutionId,
                            "byTraceId",
                            byTraceId,
                            "unlinked",
                            unlinked,
                            "droppedEvents",
                            droppedEvents),
                    "observations",
                    JsonValue.array(observations.stream()
                            .map(observation -> object(
                                    "kind",
                                    observation.kind(),
                                    "status",
                                    observation.status(),
                                    "eligible",
                                    observation.eligible(),
                                    "affected",
                                    observation.affected()))
                            .toList()),
                    "omittedObservations",
                    omittedObservations,
                    "checksNotRunCount",
                    checksNotRunCount,
                    "notExercisedRouteCount",
                    notExercisedRouteCount,
                    "limitationsCount",
                    limitationsCount);
        }
    }

    private static final class AssessmentFailure extends RuntimeException {

        private static final long serialVersionUID = 1L;
        private final String code;
        private AdvisorFailure advisorFailure;

        AssessmentFailure(String code) {
            super(code);
            this.code = code;
        }

        String code() {
            return code;
        }

        AssessmentFailure forAdvisor(CiPolicy.Advisor advisor, JsonValue report) {
            advisorFailure = new AdvisorFailure(advisor, code, AdvisorResult.coverageNotes(advisor, code, report));
            return this;
        }
    }

    private record AdvisorFailure(CiPolicy.Advisor advisor, String reason, List<String> coverageNotes) {
        String message() {
            return "Advisor " + advisor.policyName() + " was not assessed: " + reason
                    + (coverageNotes.isEmpty()
                            ? ""
                            : ". Diagnostic metadata (unvalidated, not assessed findings): "
                                    + String.join("; ", coverageNotes));
        }
    }

    private static final class AdvisorResult {

        private final CiPolicy.Advisor advisor;
        private final boolean required;
        private final String status;
        private final long total;
        private final long rulesSkipped;
        private final long rulesEvaluated;
        private final long subjectsAnalyzed;
        private final boolean usable;
        private final boolean coverageComplete;
        private final List<JsonValue> limitations;
        private final List<JsonValue> findings;
        private final String reason;
        private final boolean violation;
        private final List<String> coverageNotes;
        private final List<CiBaseline.Entry> baselineEntries;
        private final Set<String> skippedRuleKeys;

        AdvisorResult(
                CiPolicy.Advisor advisor,
                boolean required,
                String status,
                long total,
                long rulesSkipped,
                long rulesEvaluated,
                long subjectsAnalyzed,
                boolean usable,
                boolean coverageComplete,
                List<JsonValue> limitations,
                List<JsonValue> findings,
                String reason,
                boolean violation,
                List<String> coverageNotes,
                List<CiBaseline.Entry> baselineEntries,
                Set<String> skippedRuleKeys) {
            this.advisor = advisor;
            this.required = required;
            this.status = status;
            this.total = total;
            this.rulesSkipped = rulesSkipped;
            this.rulesEvaluated = rulesEvaluated;
            this.subjectsAnalyzed = subjectsAnalyzed;
            this.usable = usable;
            this.coverageComplete = coverageComplete;
            this.limitations = limitations;
            this.findings = findings;
            this.reason = reason;
            this.violation = violation;
            this.coverageNotes = coverageNotes;
            this.baselineEntries = List.copyOf(baselineEntries);
            this.skippedRuleKeys = Set.copyOf(skippedRuleKeys);
        }

        static AdvisorResult skipped(CiPolicy.Advisor advisor, boolean required, String reason) {
            return skipped(advisor, required, reason, null);
        }

        static AdvisorResult skipped(CiPolicy.Advisor advisor, boolean required, String reason, JsonValue report) {
            return new AdvisorResult(
                    advisor,
                    required,
                    "SKIPPED",
                    0,
                    0,
                    0,
                    0,
                    false,
                    false,
                    List.of(),
                    List.of(),
                    reason,
                    false,
                    coverageNotes(advisor, reason, report),
                    List.of(),
                    Set.of());
        }

        private static List<String> coverageNotes(CiPolicy.Advisor advisor, String reason, JsonValue report) {
            if (!"EVIDENCE_UNEVALUABLE".equals(reason) || report == null) {
                return List.of();
            }
            List<String> notes = new ArrayList<>();
            JsonValue evidence = report.get("evidence");
            for (String flag : List.of("usable", "coverageComplete")) {
                notes.add(flag + "="
                        + (evidence.get(flag).isBoolean() ? evidence.get(flag).asBoolean(false) : "unknown"));
            }
            for (String field : List.of("rulesEvaluated", advisor.subjectField())) {
                JsonValue count = report.get(field);
                if (count.isNumber() && count.asDisplayText().matches("[0-9]{1,6}")) {
                    notes.add("reported " + field + "=" + count.asDisplayText());
                }
            }
            if (evidence.get("limitations").isArray()) {
                notes.add("reported coverage limitations="
                        + evidence.get("limitations").size());
            }
            JsonValue diagnostics = report.get("diagnostics");
            if (diagnostics.isArray() && diagnostics.size() > 0) {
                notes.add("reported diagnostic entries=" + diagnostics.size());
                for (String level : List.of("ERROR", "WARNING", "INFO")) {
                    long count = diagnostics.values().stream()
                            .filter(entry -> level.equals(entry.get("level").asString(null)))
                            .count();
                    notes.add("reported diagnostic " + level + "=" + count);
                }
                if (advisor == CiPolicy.Advisor.HIBERNATE) {
                    long otherEntries = diagnostics.values().stream()
                            .filter(entry -> !HIBERNATE_DIAGNOSTIC_RULE
                                    .matcher(entry.get("source").asString(""))
                                    .matches())
                            .count();
                    if (otherEntries > 0) {
                        notes.add("reported other diagnostic entries=" + otherEntries);
                    }
                    List<String> rules = diagnostics.values().stream()
                            .map(entry -> entry.get("source").asString(""))
                            .filter(source ->
                                    HIBERNATE_DIAGNOSTIC_RULE.matcher(source).matches())
                            .distinct()
                            .sorted()
                            .toList();
                    if (!rules.isEmpty()) {
                        notes.add("reported Hibernate diagnostic rules="
                                + String.join(", ", rules.subList(0, Math.min(rules.size(), MAX_DIAGNOSTIC_RULES))));
                        if (rules.size() > MAX_DIAGNOSTIC_RULES) {
                            notes.add("reported diagnostic rule identifiers omitted="
                                    + (rules.size() - MAX_DIAGNOSTIC_RULES));
                        }
                    }
                }
            }
            return List.copyOf(notes);
        }
    }

    private static final class Assessment {

        private final String assessmentId;
        private final Path outputDirectory;
        private final Path writeBaselinePath;
        private CiPolicy policy;
        private Identity identity;
        private List<AdvisorResult> results = List.of();
        private List<String> errors = List.of();
        private boolean violation;
        private RuntimeContext runtimeContext = RuntimeContext.empty("NOT_COLLECTED");
        private AdvisorFailure failedAdvisor;
        private List<CiRuntimeGate.Result> runtimeGate = List.of();
        private CiBaseline.Comparison baselineComparison;
        private CiBaseline seedBaseline;

        Assessment(String assessmentId, Path outputDirectory, Path writeBaselinePath) {
            this.assessmentId = assessmentId;
            this.outputDirectory = outputDirectory;
            this.writeBaselinePath = writeBaselinePath;
        }

        void context(CiPolicy policy, Identity identity) {
            this.policy = policy;
            this.identity = identity;
        }

        void policy(CiPolicy policy) {
            this.policy = policy;
            runtimeContext = RuntimeContext.empty(policy.includeInsights() ? "NOT_COLLECTED" : "NOT_REQUESTED");
        }

        void runtimeContext(RuntimeContext runtimeContext) {
            this.runtimeContext = runtimeContext;
        }

        void runtimeGate(List<CiRuntimeGate.Result> runtimeGate) {
            this.runtimeGate = List.copyOf(runtimeGate);
        }

        void baselineComparison(CiBaseline.Comparison comparison) {
            this.baselineComparison = comparison;
        }

        void seedBaseline(CiBaseline baseline) {
            this.seedBaseline = baseline;
        }

        void finish(CiPolicy policy, Identity identity, List<AdvisorResult> results, List<String> errors) {
            this.policy = policy;
            this.identity = identity;
            this.results = results;
            List<String> allErrors = new ArrayList<>(errors);
            if (runtimeGate.stream().anyMatch(gate -> CiRuntimeGate.NOT_ASSESSED.equals(gate.result()))) {
                allErrors.add("RUNTIME_GATE_INCOMPLETE");
            }
            if (baselineComparison != null
                    && !reconcilesWithCurrentViolations(baselineComparison, results, runtimeGate)) {
                allErrors.add("BASELINE_EVIDENCE_INCOMPLETE");
            }
            this.errors = List.copyOf(allErrors);
            if (baselineComparison != null) {
                this.violation = baselineComparison.hasNewViolation(policy);
            } else {
                this.violation = results.stream().anyMatch(result -> result.violation)
                        || runtimeGate.stream().anyMatch(gate -> CiRuntimeGate.VIOLATION.equals(gate.result()));
            }
        }

        private static boolean reconcilesWithCurrentViolations(
                CiBaseline.Comparison comparison,
                List<AdvisorResult> advisorResults,
                List<CiRuntimeGate.Result> gates) {
            Set<String> activeAdvisorRules = new HashSet<>();
            Set<String> activeRuntimeRules = new HashSet<>();
            for (CiBaseline.Outcome outcome : comparison.outcomes()) {
                if (CiBaseline.NEW.equals(outcome.state()) || CiBaseline.PRESENT.equals(outcome.state())) {
                    if (CiBaseline.SOURCE_ADVISOR.equals(outcome.entry().source())) {
                        activeAdvisorRules.add(outcome.entry().category() + ":"
                                + outcome.entry().ruleId());
                    } else {
                        activeRuntimeRules.add(outcome.entry().ruleId());
                    }
                }
            }
            for (AdvisorResult advisor : advisorResults) {
                if (!"ASSESSED".equals(advisor.status)) {
                    continue;
                }
                for (JsonValue finding : advisor.findings) {
                    String key = advisor.advisor.policyName() + ":"
                            + finding.get("ruleId").asString("");
                    if (!activeAdvisorRules.contains(key)) {
                        return false;
                    }
                }
            }
            for (CiRuntimeGate.Result gate : gates) {
                if (CiRuntimeGate.VIOLATION.equals(gate.result()) && !activeRuntimeRules.contains(gate.kind())) {
                    return false;
                }
            }
            return true;
        }

        private boolean gated() {
            return policy != null && !policy.failOnObservations().isEmpty();
        }

        void finishError(String code, List<AdvisorResult> partialResults) {
            errors = List.of(code);
            results = List.copyOf(partialResults);
            violation = results.stream().anyMatch(result -> result.violation);
        }

        int exitCode() {
            if (!errors.isEmpty()) {
                return 1;
            }
            return violation ? 3 : 0;
        }

        void writeOutputs() {
            List<Path> written = new ArrayList<>();
            try {
                JsonValue bundle = toBundle();
                String json = JsonWriter.pretty(bundle) + "\n";
                if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BUNDLE_BYTES) {
                    throw new IOException("Bundle exceeded its byte limit");
                }
                String sarif = JsonWriter.pretty(CiSarif.from(bundle, policy)) + "\n";
                if (sarif.getBytes(StandardCharsets.UTF_8).length > MAX_SARIF_BYTES) {
                    throw new IOException("SARIF report exceeded its byte limit");
                }
                Map<String, String> reports = Map.of(
                        "junit.xml",
                        junit(bundle),
                        "bundle.json",
                        json,
                        "summary.md",
                        markdown(bundle),
                        "sarif.json",
                        sarif);
                for (String name : REPORT_FILES) {
                    Path path = outputDirectory.resolve(name);
                    writeNewFile(path, reports.get(name));
                    written.add(path);
                }
                if (writeBaselinePath != null && errors.isEmpty()) {
                    CiBaseline toWrite =
                            baselineComparison != null ? baselineComparison.updatedBaseline() : seedBaseline;
                    if (toWrite != null) {
                        CiBaseline.write(writeBaselinePath, toWrite);
                    }
                }
            } catch (IOException | RuntimeException failure) {
                for (Path path : written) {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException cleanupFailure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                }
                throw new BootUiClientException("Could not write complete BootUI assessment reports", failure);
            }
        }

        private JsonValue toBundle() {
            Map<String, JsonValue> root = new LinkedHashMap<>();
            root.put("schemaVersion", JsonValue.of(identity == null ? LEGACY_SCHEMA_VERSION : CURRENT_SCHEMA_VERSION));
            root.put("assessmentId", JsonValue.of(assessmentId));
            root.put("status", JsonValue.of(errors.isEmpty() ? (violation ? "VIOLATION" : "PASS") : "NOT_ASSESSED"));
            if (identity != null) {
                root.put("frameworkName", JsonValue.of(identity.framework().displayName()));
            }
            root.put("bootUiVersion", JsonValue.of(identity == null ? "" : identity.bootUiVersion()));
            root.put("instanceId", JsonValue.of(identity == null ? "" : identity.instanceId()));
            root.put("runId", JsonValue.of(identity == null ? "" : identity.runId()));
            root.put("policySha256", JsonValue.of(policy == null ? "" : policy.sha256()));
            JsonValue context = runtimeContext.toJson();
            if (gated()) {
                Map<String, JsonValue> withGate = new LinkedHashMap<>();
                for (String name : context.names()) {
                    withGate.put(name, context.get(name));
                }
                withGate.put(
                        "gate",
                        JsonValue.array(runtimeGate.stream()
                                .map(CiRuntimeGate.Result::toJson)
                                .toList()));
                context = JsonValue.object(withGate);
            }
            root.put("runtimeContext", context);
            root.put(
                    "advisors",
                    JsonValue.array(results.stream()
                            .map(result -> {
                                Map<String, JsonValue> row = new LinkedHashMap<>();
                                row.put("name", JsonValue.of(result.advisor.policyName()));
                                row.put("required", JsonValue.of(result.required));
                                row.put("status", JsonValue.of(result.status));
                                row.put("reason", JsonValue.of(result.reason));
                                row.put("findingCount", JsonValue.of(result.total));
                                row.put("rulesSkipped", JsonValue.of(result.rulesSkipped));
                                row.put("rulesEvaluated", JsonValue.of(result.rulesEvaluated));
                                row.put("subjectsAnalyzed", JsonValue.of(result.subjectsAnalyzed));
                                row.put("usable", JsonValue.of(result.usable));
                                row.put("coverageComplete", JsonValue.of(result.coverageComplete));
                                row.put("limitations", JsonValue.array(result.limitations));
                                row.put("findings", JsonValue.array(result.findings));
                                return JsonValue.object(row);
                            })
                            .toList()));
            root.put(
                    "errors",
                    JsonValue.array(
                            errors.stream().map(error -> object("code", error)).toList()));
            if (baselineComparison != null) {
                root.put("baseline", baselineComparison.toJson());
            }
            return JsonValue.object(root);
        }

        private String markdown(JsonValue bundle) {
            StringBuilder output = new StringBuilder();
            output.append("# BootUI assessment: ")
                    .append(bundle.get("status").asString("NOT_ASSESSED"))
                    .append("\n\n")
                    .append("Assessment `")
                    .append(assessmentId);
            if (bundle.get("frameworkName").isString()) {
                output.append("` — ").append(bundle.get("frameworkName").asString(""));
            } else {
                output.append("`");
            }
            output.append(" — BootUI ")
                    .append(bundle.get("bootUiVersion").asString("unknown"))
                    .append("; instance/run `")
                    .append(bundle.get("instanceId").asString("unknown"))
                    .append("/")
                    .append(bundle.get("runId").asString("unknown"))
                    .append("`.\n\n")
                    .append(
                            "| Advisor | Required | Status | Findings | Rules skipped | Reason |\n|---|---:|---|---:|---:|---|\n");
            for (JsonValue advisor : bundle.get("advisors").values()) {
                output.append("| ")
                        .append(advisor.get("name").asString(""))
                        .append(" | ")
                        .append(advisor.get("required").asBoolean(false))
                        .append(" | ")
                        .append(advisor.get("status").asString(""))
                        .append(" | ")
                        .append(advisor.get("findingCount").asLong(0))
                        .append(" | ")
                        .append(advisor.get("rulesSkipped").asLong(0))
                        .append(" | ")
                        .append(advisor.get("reason").asString("-"))
                        .append(" |\n");
            }
            if (failedAdvisor != null) {
                boolean required =
                        policy.advisors().get(failedAdvisor.advisor()).required();
                output.append("| ")
                        .append(failedAdvisor.advisor().policyName())
                        .append(" | ")
                        .append(required)
                        .append(" | NOT_ASSESSED | - | - | ")
                        .append(failedAdvisor.reason())
                        .append(" |\n\n")
                        .append(failedAdvisor.message())
                        .append(". Collection stopped; unvisited advisors were not assessed.\n");
            }
            appendSkippedCoverage(output);
            appendFindings(output);
            JsonValue context = bundle.get("runtimeContext");
            String contextStatus = context.get("status").asString("ERROR");
            if (policy != null && !"NOT_REQUESTED".equals(contextStatus)) {
                output.append("\n### Runtime Insights context\n\n")
                        .append("Status: `")
                        .append(contextStatus)
                        .append("`. ");
                if ("CAPTURED".equals(contextStatus) || "PARTIAL".equals(contextStatus)) {
                    output.append("Workload attribution: `UNVERIFIED`. This bounded projection is incomplete and ")
                            .append("does not prove that the CI workload exercised this process. Runtime observations ")
                            .append("do not affect the advisor verdict.\n\n")
                            .append("HTTP exchanges read: ")
                            .append(context.get("httpExchangesRead").asLong(0))
                            .append("; observations listed: ")
                            .append(context.get("observations").size())
                            .append("; observations omitted: ")
                            .append(context.get("omittedObservations").asLong(0))
                            .append("; not-exercised routes counted: ")
                            .append(context.get("notExercisedRouteCount").asLong(0))
                            .append(".\n\n");
                    JsonValue coverage = context.get("coverage");
                    output.append("Retained events: ")
                            .append(coverage.get("retainedEvents").asLong(0))
                            .append(" across ")
                            .append(coverage.get("sources").asLong(0))
                            .append(" sources (request-linked: ")
                            .append(coverage.get("byRequestId").asLong(0))
                            .append(", execution-linked: ")
                            .append(coverage.get("byExecutionId").asLong(0))
                            .append(", trace-linked: ")
                            .append(coverage.get("byTraceId").asLong(0))
                            .append(", unlinked: ")
                            .append(coverage.get("unlinked").asLong(0))
                            .append("); dropped events: ")
                            .append(coverage.get("droppedEvents").asLong(0))
                            .append("; checks not run: ")
                            .append(context.get("checksNotRunCount").asLong(0))
                            .append("; limitations: ")
                            .append(context.get("limitationsCount").asLong(0))
                            .append(".\n");
                    if (context.get("lowFootprintActive").asBoolean(false)) {
                        output.append("Low-footprint mode was active; capture paused: ")
                                .append(context.get("capturePaused").asBoolean(false))
                                .append(".\n");
                    }
                    if (context.get("observations").size() > 0) {
                        output.append("\n| Kind | Status | Eligible | Affected |\n|---|---|---:|---:|\n");
                        for (JsonValue observation : context.get("observations").values()) {
                            output.append("| ")
                                    .append(observation.get("kind").asString(""))
                                    .append(" | ")
                                    .append(observation.get("status").asString(""))
                                    .append(" | ")
                                    .append(observation.get("eligible").asLong(0))
                                    .append(" | ")
                                    .append(observation.get("affected").asLong(0))
                                    .append(" |\n");
                        }
                    }
                } else {
                    output.append("No Runtime Insights data was captured; this is not evidence that the application ")
                            .append("was idle or healthy. Runtime observations do not affect the advisor verdict.\n");
                }
            }
            if (gated()) {
                output.append("\n### Runtime gate\n\n")
                        .append("| Observation | Result | Reason | Affected |\n|---|---|---|---:|\n");
                for (CiRuntimeGate.Result gate : runtimeGate) {
                    output.append("| ")
                            .append(gate.kind())
                            .append(" | ")
                            .append(gate.result())
                            .append(" | ")
                            .append(gate.reason())
                            .append(" | ")
                            .append(gate.affected())
                            .append(" |\n");
                }
            }
            if (baselineComparison != null) {
                output.append("\n### Baseline comparison\n\n")
                        .append("Baseline SHA-256: `")
                        .append(baselineComparison.baselineSha256())
                        .append("` — new: ")
                        .append(baselineComparison.newCount())
                        .append(", present: ")
                        .append(baselineComparison.presentCount())
                        .append(", fixed: ")
                        .append(baselineComparison.fixedCount())
                        .append(", inconclusive: ")
                        .append(baselineComparison.inconclusiveCount())
                        .append(". Only `fixed` findings (whose owner route/code was exercised in a complete window, ")
                        .append("or whose static advisor assessed the whole application) leave an updated baseline; ")
                        .append("`inconclusive` findings remain tracked.\n");
                if (!baselineComparison.outcomes().isEmpty()) {
                    output.append("\n| Source | Category | Rule | Severity | State | Reason |\n")
                            .append("|---|---|---|---|---|---|\n");
                    int maxRows = Math.min(
                            MAX_SUMMARY_FINDINGS, baselineComparison.outcomes().size());
                    for (int i = 0; i < maxRows; i++) {
                        CiBaseline.Outcome outcome =
                                baselineComparison.outcomes().get(i);
                        output.append("| ")
                                .append(outcome.entry().source())
                                .append(" | ")
                                .append(outcome.entry().category())
                                .append(" | ")
                                .append(outcome.entry().ruleId())
                                .append(" | ")
                                .append(outcome.entry().severity())
                                .append(" | ")
                                .append(outcome.state())
                                .append(" | ")
                                .append(outcome.reason())
                                .append(" |\n");
                    }
                }
            }
            if (!errors.isEmpty()) {
                output.append("\nAssessment errors: `")
                        .append(String.join("`, `", errors))
                        .append("`.\n");
            }
            String text = output.toString();
            if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_SUMMARY_BYTES) {
                throw new IllegalStateException("Summary exceeded its byte limit");
            }
            return text;
        }

        private void appendSkippedCoverage(StringBuilder output) {
            long skipped = results.stream()
                    .filter(result -> "SKIPPED".equals(result.status))
                    .count();
            if (skipped == 0) {
                return;
            }
            output.append("\n### Skipped advisor coverage\n\n")
                    .append(results.size() - skipped)
                    .append(" of ")
                    .append(policy.advisors().size())
                    .append(
                            " advisors assessed. PASS means the configured policy passed, not that skipped advisors passed.")
                    .append(" Their zero finding counts do not establish that no checks ran or no issues exist.\n\n");
            for (AdvisorResult result : results) {
                if (!"SKIPPED".equals(result.status)) {
                    continue;
                }
                String explanation =
                        switch (result.reason) {
                            case "UNAVAILABLE" -> "Required diagnostic tools are not advertised by this application.";
                            case "FRAMEWORK_UNAVAILABLE" -> "This advisor is not supported on the target framework.";
                            case "EVIDENCE_UNEVALUABLE" ->
                                "A report was returned, but usable, complete evidence was not established.";
                            case "PANEL_DISABLED" -> "The advisor panel is disabled.";
                            case "PANEL_READ_ONLY" -> "Panel policy prevents the required scan.";
                            default -> "The advisor could not complete a trustworthy assessment; see its reason code.";
                        };
                output.append("- **")
                        .append(result.advisor.policyName())
                        .append("** (`")
                        .append(result.reason)
                        .append("`): ")
                        .append(explanation);
                if (!result.coverageNotes.isEmpty()) {
                    output.append(" Diagnostic metadata (unvalidated, not assessed findings): ")
                            .append(String.join("; ", result.coverageNotes))
                            .append(".");
                }
                output.append("\n");
            }
        }

        private void appendFindings(StringBuilder output) {
            List<SummaryFinding> findings = new ArrayList<>();
            for (AdvisorResult result : results) {
                CiPolicy.Selection selection = policy.advisors().get(result.advisor);
                for (JsonValue finding : result.findings) {
                    CiPolicy.Severity severity =
                            CiPolicy.Severity.valueOf(finding.get("severity").asString(null));
                    findings.add(new SummaryFinding(
                            result.advisor.policyName(),
                            finding.get("ruleId").asString(null),
                            severity,
                            finding.get("count").asLong(0),
                            severity.meets(selection.failOn())));
                }
            }
            if (findings.isEmpty()) {
                return;
            }
            findings.sort(Comparator.comparing(SummaryFinding::meetsThreshold)
                    .reversed()
                    .thenComparing(SummaryFinding::severity)
                    .thenComparing(SummaryFinding::advisor)
                    .thenComparing(SummaryFinding::ruleId));
            output.append("\n### Retained finding summaries\n\n")
                    .append("| Advisor | Rule | Severity | Count | Meets threshold |\n")
                    .append("|---|---|---|---:|---|\n");
            int displayed = Math.min(findings.size(), MAX_SUMMARY_FINDINGS);
            for (int index = 0; index < displayed; index++) {
                SummaryFinding finding = findings.get(index);
                output.append("| ")
                        .append(finding.advisor())
                        .append(" | ")
                        .append(finding.ruleId())
                        .append(" | ")
                        .append(finding.severity())
                        .append(" | ")
                        .append(finding.count())
                        .append(" | ")
                        .append(finding.meetsThreshold() ? "yes" : "no")
                        .append(" |\n");
            }
            if (displayed < findings.size()) {
                output.append("\nShowing ")
                        .append(displayed)
                        .append(" of ")
                        .append(findings.size())
                        .append(" rule summaries (")
                        .append(findings.size() - displayed)
                        .append(" omitted); see `bundle.json` for the complete sanitized list.\n");
            }
        }

        private record SummaryFinding(
                String advisor, String ruleId, CiPolicy.Severity severity, long count, boolean meetsThreshold) {}

        private String junit(JsonValue bundle) {
            String status = bundle.get("status").asString("NOT_ASSESSED");
            List<CiRuntimeGate.Result> gates = gated() ? runtimeGate : List.of();
            long failures = baselineComparison != null
                    ? (violation ? 1 : 0)
                    : results.stream().filter(result -> result.violation).count()
                            + gates.stream()
                                    .filter(gate -> CiRuntimeGate.VIOLATION.equals(gate.result()))
                                    .count();
            int errorsCount = "NOT_ASSESSED".equals(status) ? Math.max(1, errors.size()) : 0;
            long gateErrors = gates.stream()
                    .filter(gate -> CiRuntimeGate.NOT_ASSESSED.equals(gate.result()))
                    .count();
            int skipped = (int) bundle.get("advisors").values().stream()
                    .filter(advisor -> "SKIPPED".equals(advisor.get("status").asString(null)))
                    .count();
            StringBuilder xml = new StringBuilder();
            int baselineTest = baselineComparison != null ? 1 : 0;
            int tests = results.size() + gates.size() + baselineTest + errorsCount;
            xml.append("<testsuite name=\"bootui-ci\" tests=\"")
                    .append(tests)
                    .append("\" failures=\"")
                    .append(failures)
                    .append("\" errors=\"")
                    .append(errorsCount + gateErrors)
                    .append("\" skipped=\"")
                    .append(skipped)
                    .append("\">\n");
            for (AdvisorResult result : results) {
                xml.append("  <testcase classname=\"bootui.ci\" name=\"")
                        .append(result.advisor.policyName())
                        .append("\">");
                if (result.status.equals("SKIPPED")) {
                    xml.append("<skipped message=\"Optional advisor was not assessed: ")
                            .append(result.reason)
                            .append("\"/>");
                } else if (baselineComparison == null && result.violation) {
                    xml.append("<failure message=\"Advisor met the configured severity threshold\"/>");
                }
                xml.append("</testcase>\n");
            }
            for (CiRuntimeGate.Result gate : gates) {
                xml.append("  <testcase classname=\"bootui.ci\" name=\"runtime:")
                        .append(gate.kind())
                        .append("\">");
                if (baselineComparison == null && CiRuntimeGate.VIOLATION.equals(gate.result())) {
                    xml.append("<failure message=\"Runtime observation met the policy gate\"/>");
                } else if (CiRuntimeGate.NOT_ASSESSED.equals(gate.result())) {
                    xml.append("<error message=\"Runtime gate could not be assessed: ")
                            .append(gate.reason())
                            .append("\"/>");
                }
                xml.append("</testcase>\n");
            }
            if (baselineComparison != null) {
                xml.append("  <testcase classname=\"bootui.ci\" name=\"baseline\">");
                if (violation) {
                    xml.append("<failure message=\"New finding met the configured policy threshold\"/>");
                }
                xml.append("</testcase>\n");
            }
            if (errorsCount > 0) {
                xml.append("  <testcase classname=\"bootui.ci\" name=\"")
                        .append(
                                failedAdvisor == null
                                        ? "assessment"
                                        : failedAdvisor.advisor().policyName())
                        .append("\"><error message=\"")
                        .append(
                                failedAdvisor == null
                                        ? "BootUI assessment could not be completed"
                                        : failedAdvisor.message())
                        .append("\"/>")
                        .append("</testcase>\n");
            }
            xml.append("</testsuite>\n");
            return xml.toString();
        }
    }
}
