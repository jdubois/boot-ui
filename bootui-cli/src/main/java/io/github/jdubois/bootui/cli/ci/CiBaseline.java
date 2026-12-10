package io.github.jdubois.bootui.cli.ci;

import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.client.JsonWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Sanitized CI finding baseline and run-to-baseline comparison ({@code #1795}).
 *
 * <p>A finding absent from the current run is marked {@value #FIXED} only when positive evidence shows its owner was
 * exercised in a complete window (or, for static advisors, that the advisor assessed the whole application). When a
 * route or method was not exercised, an optional advisor was skipped, or runtime capture was incomplete, the finding is
 * marked {@value #INCONCLUSIVE} and retained when updating the baseline.</p>
 */
public final class CiBaseline {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BASELINE_BYTES = 1024 * 1024;
    public static final int MAX_ENTRIES = 10_000;

    public static final String NEW = "new";
    public static final String PRESENT = "present";
    public static final String FIXED = "fixed";
    public static final String INCONCLUSIVE = "inconclusive";

    public static final String SOURCE_ADVISOR = "advisor";
    public static final String SOURCE_RUNTIME = "runtime";

    public static final String CATEGORY_RUNTIME_INSIGHTS = "runtime-insights";
    public static final String CATEGORY_SECURITY_SINKS = "security-sinks";

    public static final String OWNER_APPLICATION = "application";
    public static final String OWNER_RUN = "run";
    public static final String OWNER_ROUTE = "route";
    public static final String OWNER_CODE = "code";
    public static final String OWNER_UNATTRIBUTED = "unattributed";

    private static final Pattern HEX_64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SAFE_CATEGORY = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern SAFE_RUNTIME_KIND = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern SAFE_RULE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    private static final Set<String> SOURCES = Set.of(SOURCE_ADVISOR, SOURCE_RUNTIME);
    private static final Set<String> OWNER_KINDS =
            Set.of(OWNER_APPLICATION, OWNER_RUN, OWNER_ROUTE, OWNER_CODE, OWNER_UNATTRIBUTED);
    private static final Set<String> ROOT_KEYS = Set.of("schemaVersion", "entries");
    private static final Set<String> ENTRY_KEYS =
            Set.of("fingerprint", "source", "category", "ruleId", "severity", "ownerKind", "ownerSha256", "codeOwner");

    private final List<Entry> entries;
    private final String sha256;

    private CiBaseline(List<Entry> entries, String sha256) {
        this.entries = List.copyOf(entries);
        this.sha256 = Objects.requireNonNull(sha256, "sha256");
    }

    public static CiBaseline of(List<Entry> entries) {
        Map<String, Entry> deduplicated = new LinkedHashMap<>();
        for (Entry entry : entries) {
            Objects.requireNonNull(entry, "entry");
            deduplicated.putIfAbsent(entry.fingerprint(), entry);
        }
        List<Entry> sorted = new ArrayList<>(deduplicated.values());
        sorted.sort(Comparator.comparing(Entry::source)
                .thenComparing(Entry::category)
                .thenComparing(Entry::ruleId)
                .thenComparing(Entry::fingerprint));
        if (sorted.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("CI baseline exceeds " + MAX_ENTRIES + " entries");
        }
        String canonical = JsonWriter.pretty(toJson(sorted)) + "\n";
        return new CiBaseline(sorted, sha256Hex(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    public List<Entry> entries() {
        return entries;
    }

    public String sha256() {
        return sha256;
    }

    public JsonValue toJson() {
        return toJson(entries);
    }

    public static CiBaseline read(Path path) throws IOException {
        Objects.requireNonNull(path, "baseline path");
        if (Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("Refusing symbolic link baseline file");
        }
        byte[] bytes;
        try (InputStream in = Files.newInputStream(path)) {
            bytes = in.readNBytes(MAX_BASELINE_BYTES + 1);
        }
        if (bytes.length == 0 || bytes.length > MAX_BASELINE_BYTES) {
            throw new IllegalArgumentException("Baseline file must be non-empty and at most 1 MiB");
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
            throw new IllegalArgumentException("Baseline file is not valid UTF-8", invalidUtf8);
        }
        JsonValue root;
        try {
            root = JsonValue.parseStrict(text);
        } catch (JsonParseException invalidJson) {
            throw new IllegalArgumentException("Baseline file is not strict JSON", invalidJson);
        }
        if (!root.isObject()
                || !Set.copyOf(root.names()).equals(ROOT_KEYS)
                || !root.get("schemaVersion").isNumber()
                || !"1".equals(root.get("schemaVersion").asDisplayText())
                || !root.get("entries").isArray()) {
            throw new IllegalArgumentException("Baseline file must have schemaVersion 1 and entries array");
        }
        JsonValue rawEntries = root.get("entries");
        if (rawEntries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("Baseline file exceeds " + MAX_ENTRIES + " entries");
        }
        List<Entry> parsed = new ArrayList<>(rawEntries.size());
        Set<String> seen = new LinkedHashSet<>();
        for (JsonValue item : rawEntries.values()) {
            Entry entry = parseEntry(item);
            if (!seen.add(entry.fingerprint())) {
                throw new IllegalArgumentException("Baseline file contains duplicate fingerprint");
            }
            parsed.add(entry);
        }
        return new CiBaseline(parsed, sha256Hex(bytes));
    }

    public static void write(Path path, CiBaseline baseline) throws IOException {
        Objects.requireNonNull(path, "output baseline path");
        Objects.requireNonNull(baseline, "baseline");
        Path absolute = path.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(absolute)) {
            throw new IOException("Refusing to write baseline through symbolic link: " + absolute);
        }
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new IOException("Baseline path has no parent directory");
        }
        Files.createDirectories(parent);
        String content = JsonWriter.pretty(baseline.toJson()) + "\n";
        byte[] encoded = content.getBytes(StandardCharsets.UTF_8);
        if (encoded.length > MAX_BASELINE_BYTES) {
            throw new IOException("Baseline exceeds 1 MiB limit");
        }
        Path temp = Files.createTempFile(parent, ".bootui-baseline-", ".tmp");
        try {
            Files.write(temp, encoded, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(temp, absolute, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Compares {@code current} against {@code baseline}, classifying each entry as new, present, fixed, or inconclusive. */
    public static Comparison compare(CiBaseline baseline, RunEvidence current) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(current, "current");
        Map<String, Entry> currentByFp = new LinkedHashMap<>();
        for (Entry entry : current.findings()) {
            currentByFp.putIfAbsent(entry.fingerprint(), entry);
        }
        Map<String, Entry> baselineByFp = new LinkedHashMap<>();
        for (Entry entry : baseline.entries()) {
            baselineByFp.put(entry.fingerprint(), entry);
        }

        List<Outcome> outcomes = new ArrayList<>();
        List<Entry> retainedForNextBaseline = new ArrayList<>();
        int newCount = 0;
        int presentCount = 0;
        int fixedCount = 0;
        int inconclusiveCount = 0;

        for (Entry currentEntry : currentByFp.values()) {
            if (baselineByFp.containsKey(currentEntry.fingerprint())) {
                presentCount++;
                outcomes.add(new Outcome(currentEntry, PRESENT, "-"));
                retainedForNextBaseline.add(currentEntry);
            } else {
                newCount++;
                outcomes.add(new Outcome(currentEntry, NEW, "-"));
                retainedForNextBaseline.add(currentEntry);
            }
        }

        for (Entry prior : baseline.entries()) {
            if (currentByFp.containsKey(prior.fingerprint())) {
                continue;
            }
            AbsenceVerdict verdict = judgeAbsence(prior, current);
            if (FIXED.equals(verdict.state())) {
                fixedCount++;
                outcomes.add(new Outcome(prior, FIXED, "-"));
            } else {
                inconclusiveCount++;
                outcomes.add(new Outcome(prior, INCONCLUSIVE, verdict.reason()));
                retainedForNextBaseline.add(prior);
            }
        }

        outcomes.sort(Comparator.comparing((Outcome o) -> stateOrder(o.state()))
                .thenComparing(o -> o.entry().source())
                .thenComparing(o -> o.entry().category())
                .thenComparing(o -> o.entry().ruleId())
                .thenComparing(o -> o.entry().fingerprint()));

        return new Comparison(
                baseline.sha256(),
                newCount,
                presentCount,
                fixedCount,
                inconclusiveCount,
                List.copyOf(outcomes),
                CiBaseline.of(retainedForNextBaseline));
    }

    private static int stateOrder(String state) {
        return switch (state) {
            case NEW -> 0;
            case INCONCLUSIVE -> 1;
            case PRESENT -> 2;
            case FIXED -> 3;
            default -> 4;
        };
    }

    private record AbsenceVerdict(String state, String reason) {}

    private static AbsenceVerdict judgeAbsence(Entry prior, RunEvidence current) {
        if (SOURCE_ADVISOR.equals(prior.source())) {
            if (!current.assessedAdvisors().contains(prior.category())) {
                return new AbsenceVerdict(INCONCLUSIVE, "ADVISOR_NOT_ASSESSED");
            }
            if (current.skippedAdvisorRules().contains(prior.category() + ":" + prior.ruleId())) {
                return new AbsenceVerdict(INCONCLUSIVE, "RULE_NOT_EVALUATED");
            }
            return new AbsenceVerdict(FIXED, "-");
        }

        if (CATEGORY_RUNTIME_INSIGHTS.equals(prior.category())) {
            if (!current.insightsCompleteWindow()) {
                return new AbsenceVerdict(INCONCLUSIVE, "WINDOW_INCOMPLETE");
            }
            if (!current.evaluatedChecks().contains(prior.ruleId())
                    || current.checksNotRunPrefixes().contains(prior.ruleId())) {
                return new AbsenceVerdict(INCONCLUSIVE, "CHECK_NOT_EVALUATED");
            }
            if (current.incompleteObservationFingerprints().contains(prior.fingerprint())) {
                return new AbsenceVerdict(INCONCLUSIVE, "INSUFFICIENT_EVIDENCE");
            }
            return switch (prior.ownerKind()) {
                case OWNER_RUN -> new AbsenceVerdict(FIXED, "-");
                case OWNER_ROUTE, OWNER_CODE -> {
                    long samples = current.exercisedOwnerCounts().getOrDefault(prior.ownerSha256(), 0L);
                    long required = minimumInsightSamples(prior.ruleId());
                    if (samples >= required) {
                        yield new AbsenceVerdict(FIXED, "-");
                    }
                    if (OWNER_CODE.equals(prior.ownerKind())
                            && !prior.codeOwner().isEmpty()
                            && current.codeInventoryAvailable()
                            && current.executedCodeOwners().contains(prior.codeOwner())
                            && required <= 1) {
                        yield new AbsenceVerdict(FIXED, "-");
                    }
                    yield new AbsenceVerdict(
                            INCONCLUSIVE, samples == 0 ? "OWNER_NOT_EXERCISED" : "INSUFFICIENT_EVIDENCE");
                }
                default -> new AbsenceVerdict(INCONCLUSIVE, "OWNER_NOT_EXERCISED");
            };
        }

        if (CATEGORY_SECURITY_SINKS.equals(prior.category())) {
            if (!current.sinksComplete()) {
                return new AbsenceVerdict(INCONCLUSIVE, "WINDOW_INCOMPLETE");
            }
            if (!prior.codeOwner().isEmpty()) {
                if (!current.codeInventoryAvailable()
                        || !current.executedCodeOwners().contains(prior.codeOwner())) {
                    return new AbsenceVerdict(INCONCLUSIVE, "OWNER_NOT_EXERCISED");
                }
            }
            if (OWNER_ROUTE.equals(prior.ownerKind())) {
                long routeSamples = current.exercisedOwnerCounts().getOrDefault(prior.ownerSha256(), 0L);
                if (routeSamples < 2) {
                    return new AbsenceVerdict(
                            INCONCLUSIVE, routeSamples == 0 ? "OWNER_NOT_EXERCISED" : "INSUFFICIENT_EVIDENCE");
                }
                return new AbsenceVerdict(FIXED, "-");
            }
            return new AbsenceVerdict(INCONCLUSIVE, "OWNER_NOT_EXERCISED");
        }

        return new AbsenceVerdict(INCONCLUSIVE, "OWNER_NOT_EXERCISED");
    }

    static long minimumInsightSamples(String kind) {
        return switch (kind) {
            case "gc-inflated-latency" -> 11L;
            case "route-time-breakdown", "route-latency-outliers" -> 6L;
            case "repeated-selects",
                    "lazy-sql-after-handler",
                    "connection-reacquisition",
                    "large-persistence-context",
                    "slow-flush",
                    "readonly-candidate-transaction",
                    "transaction-across-remote-call",
                    "ai-usage-by-route" -> 3L;
            case "unbatched-write-loop", "paged-without-order", "large-result-set" -> 2L;
            default -> 1L;
        };
    }

    public static Entry advisorFinding(
            String advisorName, String ruleId, CiPolicy.Severity severity, String identityOrNull) {
        return advisorFinding(advisorName, ruleId, severity, identityOrNull, null);
    }

    public static Entry advisorFinding(
            String advisorName,
            String ruleId,
            CiPolicy.Severity severity,
            String identityOrNull,
            String unkeyedViolationTextOrNull) {
        String raw;
        if (identityOrNull != null && !identityOrNull.isEmpty()) {
            raw = "advisor:" + advisorName + ":" + ruleId + ":" + identityOrNull;
        } else if (unkeyedViolationTextOrNull != null && !unkeyedViolationTextOrNull.isEmpty()) {
            raw = "advisor-text:" + advisorName + ":" + ruleId + ":" + unkeyedViolationTextOrNull;
        } else {
            raw = "advisor-rule:" + advisorName + ":" + ruleId;
        }
        return new Entry(
                sha256Hex(raw), SOURCE_ADVISOR, advisorName, ruleId, severity.name(), OWNER_APPLICATION, "", "");
    }

    public static Entry runtimeInsightFinding(String id, String kind, String subject) {
        if (kind == null || !SAFE_RUNTIME_KIND.matcher(kind).matches()) {
            throw new IllegalArgumentException("Invalid runtime insight kind");
        }
        String safeSubject = subject == null ? "" : subject;
        String ownerKind;
        String ownerSha256;
        String codeOwner = "";
        if ("heap-growth-after-gc".equals(kind)
                || "changed-code-not-executed".equals(kind)
                || "Heap".equals(safeSubject)) {
            ownerKind = OWNER_RUN;
            ownerSha256 = ownerDigest(safeSubject.isEmpty() ? kind : safeSubject);
        } else if (CiRuntimeGate.CALL_SITE.matcher(safeSubject).matches()) {
            ownerKind = OWNER_CODE;
            ownerSha256 = ownerDigest(safeSubject);
            codeOwner = safeSubject;
        } else if (safeSubject.isEmpty()
                || "No request".equalsIgnoreCase(safeSubject)
                || "no-request".equalsIgnoreCase(safeSubject)
                || "Behind 4xx responses".equalsIgnoreCase(safeSubject)
                || "behind-4xx".equalsIgnoreCase(safeSubject)
                || "Caught in completed runs or messages".equalsIgnoreCase(safeSubject)
                || "caught-in-runs".equalsIgnoreCase(safeSubject)) {
            ownerKind = OWNER_UNATTRIBUTED;
            ownerSha256 = "";
        } else {
            ownerKind = OWNER_ROUTE;
            ownerSha256 = CiRuntimeGate.RUNTIME_INSIGHTS_KINDS.contains(kind)
                    ? anonymousOwnerDigest(safeSubject)
                    : ownerDigest(safeSubject);
        }
        CiPolicy.Severity severity =
                CiRuntimeGate.RUNTIME_INSIGHTS_KINDS.contains(kind) ? CiPolicy.Severity.HIGH : CiPolicy.Severity.MEDIUM;
        return new Entry(
                runtimeInsightFingerprint(id),
                SOURCE_RUNTIME,
                CATEGORY_RUNTIME_INSIGHTS,
                kind,
                severity.name(),
                ownerKind,
                ownerSha256,
                codeOwner);
    }

    public static String runtimeInsightFingerprint(String id) {
        return sha256Hex("runtime-insight:" + (id == null ? "" : id));
    }

    public static Entry securitySinkFinding(
            String rowKind, String scope, String attribution, String callSite, String parameter) {
        String safeScope = scope == null ? "" : scope;
        String safeAttr = attribution == null ? "" : attribution;
        String safeSite =
                callSite != null && CiRuntimeGate.CALL_SITE.matcher(callSite).matches() ? callSite : "";
        String safeParam = parameter == null ? "" : parameter;
        String ownerKind;
        String ownerSha256;
        if ("route".equals(safeScope) && !safeAttr.isBlank()) {
            ownerKind = OWNER_ROUTE;
            ownerSha256 = ownerDigest(safeAttr);
        } else if (!safeSite.isEmpty()) {
            ownerKind = OWNER_CODE;
            ownerSha256 = ownerDigest(safeSite);
        } else {
            ownerKind = OWNER_UNATTRIBUTED;
            ownerSha256 = "";
        }
        String raw = "security-sink:" + rowKind + ":" + safeScope + ":" + safeAttr + ":" + safeSite + ":" + safeParam;
        return new Entry(
                sha256Hex(raw),
                SOURCE_RUNTIME,
                CATEGORY_SECURITY_SINKS,
                CiRuntimeGate.SINK_KIND,
                CiPolicy.Severity.HIGH.name(),
                ownerKind,
                ownerSha256,
                safeSite);
    }

    public static String ownerDigest(String owner) {
        return sha256Hex("owner:" + (owner == null ? "" : owner));
    }

    public static String anonymousOwnerDigest(String owner) {
        return sha256Hex("anon-owner:" + (owner == null ? "" : owner));
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static Entry parseEntry(JsonValue item) {
        if (!item.isObject() || !Set.copyOf(item.names()).equals(ENTRY_KEYS)) {
            throw new IllegalArgumentException("Baseline entry has invalid keys");
        }
        String fingerprint = item.get("fingerprint").asString(null);
        String source = item.get("source").asString(null);
        String category = item.get("category").asString(null);
        String ruleId = item.get("ruleId").asString(null);
        String severity = item.get("severity").asString(null);
        String ownerKind = item.get("ownerKind").asString(null);
        String ownerSha256 = item.get("ownerSha256").asString(null);
        String codeOwner = item.get("codeOwner").asString(null);
        if (fingerprint == null
                || !HEX_64.matcher(fingerprint).matches()
                || source == null
                || !SOURCES.contains(source)
                || category == null
                || !SAFE_CATEGORY.matcher(category).matches()
                || ruleId == null
                || !SAFE_RULE_ID.matcher(ruleId).matches()
                || severity == null
                || ownerKind == null
                || !OWNER_KINDS.contains(ownerKind)
                || ownerSha256 == null
                || (!ownerSha256.isEmpty() && !HEX_64.matcher(ownerSha256).matches())
                || codeOwner == null
                || (!codeOwner.isEmpty()
                        && !CiRuntimeGate.CALL_SITE.matcher(codeOwner).matches())) {
            throw new IllegalArgumentException("Baseline entry field failed validation");
        }
        CiPolicy.Severity.valueOf(severity);
        if ((OWNER_ROUTE.equals(ownerKind) || OWNER_CODE.equals(ownerKind) || OWNER_RUN.equals(ownerKind))
                && ownerSha256.isEmpty()) {
            throw new IllegalArgumentException("Baseline entry with owner requires ownerSha256");
        }
        return new Entry(fingerprint, source, category, ruleId, severity, ownerKind, ownerSha256, codeOwner);
    }

    private static JsonValue toJson(List<Entry> entries) {
        Map<String, JsonValue> root = new LinkedHashMap<>();
        root.put("schemaVersion", JsonValue.of(SCHEMA_VERSION));
        root.put("entries", JsonValue.array(entries.stream().map(Entry::toJson).toList()));
        return JsonValue.object(root);
    }

    public record Entry(
            String fingerprint,
            String source,
            String category,
            String ruleId,
            String severity,
            String ownerKind,
            String ownerSha256,
            String codeOwner) {

        JsonValue toJson() {
            Map<String, JsonValue> row = new LinkedHashMap<>();
            row.put("fingerprint", JsonValue.of(fingerprint));
            row.put("source", JsonValue.of(source));
            row.put("category", JsonValue.of(category));
            row.put("ruleId", JsonValue.of(ruleId));
            row.put("severity", JsonValue.of(severity));
            row.put("ownerKind", JsonValue.of(ownerKind));
            row.put("ownerSha256", JsonValue.of(ownerSha256));
            row.put("codeOwner", JsonValue.of(codeOwner));
            return JsonValue.object(row);
        }
    }

    public record RunEvidence(
            List<Entry> findings,
            Set<String> assessedAdvisors,
            Set<String> skippedAdvisorRules,
            boolean insightsCompleteWindow,
            Set<String> evaluatedChecks,
            Set<String> checksNotRunPrefixes,
            Set<String> incompleteObservationFingerprints,
            Map<String, Long> exercisedOwnerCounts,
            boolean sinksComplete,
            long sinkRequestValuesHeld,
            boolean codeInventoryAvailable,
            Set<String> executedCodeOwners) {

        public RunEvidence {
            findings = List.copyOf(findings);
            assessedAdvisors = Set.copyOf(assessedAdvisors);
            skippedAdvisorRules = Set.copyOf(skippedAdvisorRules);
            evaluatedChecks = Set.copyOf(evaluatedChecks);
            checksNotRunPrefixes = Set.copyOf(checksNotRunPrefixes);
            incompleteObservationFingerprints = Set.copyOf(incompleteObservationFingerprints);
            exercisedOwnerCounts = Map.copyOf(exercisedOwnerCounts);
            executedCodeOwners = Set.copyOf(executedCodeOwners);
        }

        public RunEvidence(
                List<Entry> findings,
                Set<String> assessedAdvisors,
                boolean insightsCompleteWindow,
                Set<String> evaluatedChecks,
                Set<String> checksNotRunPrefixes,
                Set<String> incompleteObservationFingerprints,
                Map<String, Long> exercisedOwnerCounts,
                boolean sinksComplete,
                long sinkRequestValuesHeld,
                boolean codeInventoryAvailable,
                Set<String> executedCodeOwners) {
            this(
                    findings,
                    assessedAdvisors,
                    Set.of(),
                    insightsCompleteWindow,
                    evaluatedChecks,
                    checksNotRunPrefixes,
                    incompleteObservationFingerprints,
                    exercisedOwnerCounts,
                    sinksComplete,
                    sinkRequestValuesHeld,
                    codeInventoryAvailable,
                    executedCodeOwners);
        }
    }

    public record Outcome(Entry entry, String state, String reason) {
        JsonValue toJson() {
            Map<String, JsonValue> row = new LinkedHashMap<>();
            row.put("fingerprint", JsonValue.of(entry.fingerprint()));
            row.put("source", JsonValue.of(entry.source()));
            row.put("category", JsonValue.of(entry.category()));
            row.put("ruleId", JsonValue.of(entry.ruleId()));
            row.put("severity", JsonValue.of(entry.severity()));
            row.put("state", JsonValue.of(state));
            row.put("reason", JsonValue.of(reason));
            return JsonValue.object(row);
        }
    }

    public record Comparison(
            String baselineSha256,
            int newCount,
            int presentCount,
            int fixedCount,
            int inconclusiveCount,
            List<Outcome> outcomes,
            CiBaseline updatedBaseline) {

        public Comparison {
            outcomes = List.copyOf(outcomes);
        }

        public boolean hasNewViolation(CiPolicy policy) {
            for (Outcome outcome : outcomes) {
                if (!NEW.equals(outcome.state())) {
                    continue;
                }
                Entry entry = outcome.entry();
                CiPolicy.Severity severity = CiPolicy.Severity.valueOf(entry.severity());
                if (SOURCE_ADVISOR.equals(entry.source())) {
                    for (Map.Entry<CiPolicy.Advisor, CiPolicy.Selection> sel :
                            policy.advisors().entrySet()) {
                        if (sel.getKey().policyName().equals(entry.category())
                                && severity.meets(sel.getValue().failOn())) {
                            return true;
                        }
                    }
                } else if (SOURCE_RUNTIME.equals(entry.source())) {
                    if (policy.failOnObservations().contains(entry.ruleId())) {
                        return true;
                    }
                }
            }
            return false;
        }

        public JsonValue toJson() {
            Map<String, JsonValue> root = new LinkedHashMap<>();
            root.put("baselineSha256", JsonValue.of(baselineSha256));
            root.put("newCount", JsonValue.of(newCount));
            root.put("presentCount", JsonValue.of(presentCount));
            root.put("fixedCount", JsonValue.of(fixedCount));
            root.put("inconclusiveCount", JsonValue.of(inconclusiveCount));
            root.put(
                    "findings",
                    JsonValue.array(
                            outcomes.stream().limit(500).map(Outcome::toJson).toList()));
            root.put("omittedFindings", JsonValue.of(Math.max(0, outcomes.size() - 500)));
            return JsonValue.object(root);
        }
    }
}
