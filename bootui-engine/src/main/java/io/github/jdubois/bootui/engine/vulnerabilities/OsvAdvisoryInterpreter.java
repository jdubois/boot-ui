package io.github.jdubois.bootui.engine.vulnerabilities;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Interprets package-specific evidence in an advisory returned by a positive OSV Maven query.
 *
 * <p>The query remains the detection authority: even a contradictory or unsupported detail document
 * must retain its finding. This class only selects supported severity and reported upgrade candidates,
 * not whether the installed artifact is safe, reachable, or compatible with an upgrade.
 *
 * <p>Adapters preserve malformed evidence as null list elements (or an {@code Event(null, null)}).
 * Missing lists are empty; a supplied but malformed severity must not become an absent severity.
 *
 * <p>Severity selection prefers a valid {@code CVSS_V4} assessment over {@code CVSS_V3}: the two scales are
 * not comparable, so a v3 score is used only when no v4 assessment at the selected level is valid, and the
 * maximum is taken within one CVSS version only. An OpenSSF Malicious Packages advisory ({@code MAL-} ID) is
 * always CRITICAL: it reports malware published under the coordinate, not a scored weakness.
 */
public final class OsvAdvisoryInterpreter {

    private static final Set<String> EVENT_TYPES = Set.of("introduced", "fixed", "last_affected", "limit");

    /** The OSV ID prefix registered to the OpenSSF Malicious Packages database. */
    private static final String MALICIOUS_PACKAGE_PREFIX = "MAL-";

    private static final String MALICIOUS_PACKAGE_GUIDANCE =
            "Known malicious package: remove this dependency rather than upgrading it, and treat any"
                    + " machine that installed or ran it, and the credentials available there, as compromised.";

    private OsvAdvisoryInterpreter() {}

    public record Severity(String type, String score) {}

    /** One OSV event; adapters must reject multi-key or non-string event objects before projection. */
    public record Event(String type, String version) {}

    public record Range(String type, List<Event> events) {
        public Range {
            events = snapshot(events);
        }
    }

    /**
     * One {@code affected[]} entry; {@code symbols} are the raw class or method symbols its {@code ecosystem_specific}
     * or {@code database_specific} fields name, normalized by {@link AdvisorySymbols}.
     */
    public record Affected(
            String ecosystem,
            String name,
            List<String> versions,
            List<Range> ranges,
            List<Severity> severity,
            List<String> symbols) {
        public Affected {
            versions = snapshot(versions);
            ranges = snapshot(ranges);
            severity = snapshot(severity);
            symbols = snapshot(symbols);
        }

        public Affected(
                String ecosystem, String name, List<String> versions, List<Range> ranges, List<Severity> severity) {
            this(ecosystem, name, versions, ranges, severity, List.of());
        }
    }

    /**
     * Selected evidence, never an unaffected verdict. {@code unresolved} signals missing, contradictory,
     * malformed, or unsupported package/version interpretation. Fixed versions are newer reported
     * candidates verified against the supplied matching evidence, not guaranteed upgrades. {@code malicious}
     * marks a known malicious-package advisory, which removing the package, not upgrading it, remediates.
     */
    public record Result(
            String severity,
            Double cvssScore,
            List<String> fixedVersions,
            boolean unresolved,
            boolean malicious,
            List<String> symbols,
            String cvssVersion) {
        public Result {
            fixedVersions = List.copyOf(fixedVersions);
            symbols = snapshot(symbols);
            cvssVersion = blank(cvssVersion) ? null : cvssVersion.trim();
        }

        public Result(
                String severity,
                Double cvssScore,
                List<String> fixedVersions,
                boolean unresolved,
                boolean malicious,
                List<String> symbols) {
            this(severity, cvssScore, fixedVersions, unresolved, malicious, symbols, null);
        }

        public Result(
                String severity, Double cvssScore, List<String> fixedVersions, boolean unresolved, boolean malicious) {
            this(severity, cvssScore, fixedVersions, unresolved, malicious, List.of(), null);
        }
    }

    /** Whether {@code advisoryId} is an OpenSSF Malicious Packages advisory, by its own OSV ID only. */
    public static boolean maliciousPackage(String advisoryId) {
        return advisoryId != null && advisoryId.startsWith(MALICIOUS_PACKAGE_PREFIX);
    }

    /**
     * The advisory summary a finding presents: a malicious-package advisory leads with its remediation so
     * surfaces that render {@code summary} (the browser table and compact MCP view) always display the
     * removal directive.
     */
    public static String summary(Result result, String advisorySummary) {
        return summary(result != null && result.malicious(), advisorySummary);
    }

    /**
     * The advisory summary a finding presents when {@code malicious} is already known (for example from a
     * compact view over an existing {@code MAL-} DTO).
     */
    public static String summary(boolean malicious, String advisorySummary) {
        if (!malicious) {
            return advisorySummary;
        }
        if (advisorySummary == null || advisorySummary.isBlank()) {
            return MALICIOUS_PACKAGE_GUIDANCE;
        }
        return advisorySummary.startsWith(MALICIOUS_PACKAGE_GUIDANCE)
                ? advisorySummary
                : MALICIOUS_PACKAGE_GUIDANCE + " " + advisorySummary;
    }

    /**
     * The advisory details a finding presents: a malicious-package advisory leads with its remediation, since
     * its empty fix list must not read as "wait for an upgrade".
     */
    public static String details(Result result, String advisoryDetails) {
        if (result == null || !result.malicious()) {
            return advisoryDetails;
        }
        return advisoryDetails == null
                ? MALICIOUS_PACKAGE_GUIDANCE
                : MALICIOUS_PACKAGE_GUIDANCE + "\n\n" + advisoryDetails;
    }

    /** Interprets an advisory whose ID is unknown; it can never be recognized as a malicious package. */
    public static Result interpret(
            String packageName,
            String installedVersion,
            List<Affected> affected,
            List<Severity> severity,
            String databaseSeverity) {
        return interpret(null, packageName, installedVersion, null, affected, severity, databaseSeverity);
    }

    public static Result interpret(
            String advisoryId,
            String packageName,
            String installedVersion,
            List<Affected> affected,
            List<Severity> severity,
            String databaseSeverity) {
        return interpret(advisoryId, packageName, installedVersion, null, affected, severity, databaseSeverity);
    }

    public static Result interpret(
            String advisoryId,
            String packageName,
            String installedVersion,
            String installedRepositoryUrl,
            List<Affected> affected,
            List<Severity> severity,
            String databaseSeverity) {
        boolean installedRepoMalformed =
                !blank(installedRepositoryUrl) && PackageUrls.normalizeRepositoryUrl(installedRepositoryUrl) == null;
        String normalizedInstalledRepo =
                installedRepoMalformed ? null : PackageUrls.normalizeRepositoryUrl(installedRepositoryUrl);
        if (normalizedInstalledRepo != null && PackageUrls.isMavenCentralUrl(normalizedInstalledRepo)) {
            normalizedInstalledRepo = null;
        }

        List<Entry> primaryMatching = new ArrayList<>();
        List<Entry> fallbackMatching = new ArrayList<>();
        boolean unknownIdentity = installedRepoMalformed;
        for (Affected item : snapshot(affected)) {
            if (item == null || blank(item.ecosystem()) || blank(item.name())) {
                unknownIdentity = true;
            } else if (!blank(packageName) && (item.name().equals(packageName) || "*".equals(item.name()))) {
                MavenEcosystem maven = parseMavenEcosystem(item.ecosystem());
                if (maven != null) {
                    if (maven.malformed()) {
                        unknownIdentity = true;
                    } else if (!installedRepoMalformed && provenanceMatches(normalizedInstalledRepo, maven)) {
                        primaryMatching.add(new Entry(item, item.name().equals(packageName)));
                    } else {
                        fallbackMatching.add(new Entry(item, item.name().equals(packageName)));
                    }
                }
            }
        }

        GroupOutcome primary = evaluateGroup(primaryMatching, installedVersion);
        if (primary.applicable()) {
            boolean unresolved = unknownIdentity || primary.unresolved();
            DependencyReports.ScoredCvss cvss =
                    selectCvss(primary.packageSeveritySupplied() ? primary.applicableSeverity() : snapshot(severity));
            List<String> verified =
                    verifyCandidates(installedVersion, primaryMatching, unknownIdentity, primary.candidateStreams());
            if (verified.isEmpty() && primary.boundedBranch()) {
                List<List<String>> crossBranchStreams = new ArrayList<>();
                for (Entry entry : primaryMatching) {
                    if (!entry.exactPackage) {
                        continue;
                    }
                    for (Timeline timeline : entry.timelines) {
                        List<String> fixes = timeline.fixesAfter(installedVersion);
                        if (!fixes.isEmpty()) {
                            crossBranchStreams.add(fixes);
                        }
                    }
                }
                verified = verifyCandidates(installedVersion, primaryMatching, unknownIdentity, crossBranchStreams);
            }
            return buildResult(advisoryId, cvss, databaseSeverity, verified, unresolved, primary.matchedSymbols());
        }

        GroupOutcome fallback = evaluateGroup(fallbackMatching, installedVersion);
        if (fallback.applicable()) {
            // Repository provenance is unconfirmed (e.g. a Maven:<repo-url> entry matched an unqualified or
            // Central dependency): retain the finding and its severity, mark interpretation unresolved, and
            // never propose fixedVersions sourced exclusively from the non-matching repository.
            DependencyReports.ScoredCvss cvss =
                    selectCvss(fallback.packageSeveritySupplied() ? fallback.applicableSeverity() : snapshot(severity));
            return buildResult(advisoryId, cvss, databaseSeverity, List.of(), true, fallback.matchedSymbols());
        }

        List<String> symbols =
                !primary.unresolvedSymbols().isEmpty() ? primary.unresolvedSymbols() : fallback.unresolvedSymbols();
        DependencyReports.ScoredCvss cvss = selectCvss(snapshot(severity));
        return buildResult(advisoryId, cvss, databaseSeverity, List.of(), true, symbols);
    }

    private static Result buildResult(
            String advisoryId,
            DependencyReports.ScoredCvss cvss,
            String databaseSeverity,
            List<String> verifiedCandidates,
            boolean unresolved,
            List<String> symbols) {
        List<String> fixedVersions = DependencyReports.orderFixedVersions(verifiedCandidates, 10);
        if (maliciousPackage(advisoryId)) {
            // A synthesized CRITICAL must not sit beside a contradictory computed score or CVSS version.
            return new Result("CRITICAL", null, fixedVersions, unresolved, true, symbols, null);
        }
        Double score = cvss == null ? null : cvss.score();
        String cvssVersion = cvss == null ? null : cvss.version();
        return new Result(
                score == null
                        ? DependencyReports.normalizeSeverity(databaseSeverity)
                        : DependencyReports.normalizeSeverity(score),
                score,
                fixedVersions,
                unresolved,
                false,
                symbols,
                cvssVersion);
    }

    private record MavenEcosystem(boolean central, String normalizedRepositoryUrl, boolean malformed) {}

    private static MavenEcosystem parseMavenEcosystem(String ecosystem) {
        if ("Maven".equals(ecosystem)) {
            return new MavenEcosystem(true, null, false);
        }
        if (ecosystem != null && ecosystem.startsWith("Maven:")) {
            String suffix = ecosystem.substring("Maven:".length());
            String normalized = PackageUrls.normalizeRepositoryUrl(suffix);
            if (normalized == null) {
                return new MavenEcosystem(false, null, true);
            }
            if (PackageUrls.isMavenCentralUrl(normalized)) {
                return new MavenEcosystem(true, null, false);
            }
            return new MavenEcosystem(false, normalized, false);
        }
        return null;
    }

    private static boolean provenanceMatches(String normalizedInstalledRepo, MavenEcosystem maven) {
        return normalizedInstalledRepo == null
                ? maven.central()
                : (!maven.central() && normalizedInstalledRepo.equals(maven.normalizedRepositoryUrl()));
    }

    private record GroupOutcome(
            boolean applicable,
            boolean unresolved,
            boolean packageSeveritySupplied,
            boolean boundedBranch,
            List<Severity> applicableSeverity,
            List<String> matchedSymbols,
            List<String> unresolvedSymbols,
            List<List<String>> candidateStreams) {}

    private static GroupOutcome evaluateGroup(List<Entry> entries, String installedVersion) {
        List<String> matchedSymbols = new ArrayList<>();
        List<String> unresolvedSymbols = new ArrayList<>();
        boolean applicable = false;
        boolean unresolved = false;
        boolean packageSeveritySupplied = false;
        boolean boundedBranch = false;
        List<Severity> applicableSeverity = new ArrayList<>();
        List<List<String>> candidateStreams = new ArrayList<>();
        for (Entry entry : entries) {
            Evaluation evaluation = entry.evaluate(installedVersion);
            unresolved |= evaluation.unresolved();
            if (evaluation.applicability() == Applicability.MATCHED) {
                applicable = true;
                packageSeveritySupplied |= !entry.affected.severity().isEmpty();
                applicableSeverity.addAll(entry.affected.severity());
                for (String symbol : entry.affected.symbols()) {
                    if (symbol != null) {
                        matchedSymbols.add(symbol);
                    }
                }
                for (Timeline timeline : entry.timelines) {
                    List<String> fixes = timeline.closingFixes(installedVersion);
                    if (!fixes.isEmpty()) {
                        candidateStreams.add(fixes);
                    }
                    if (entry.exactPackage && timeline.isBounded(installedVersion)) {
                        boundedBranch = true;
                    }
                }
            } else if (evaluation.applicability() == Applicability.UNRESOLVED) {
                for (String symbol : entry.affected.symbols()) {
                    if (symbol != null) {
                        unresolvedSymbols.add(symbol);
                    }
                }
            }
        }
        return new GroupOutcome(
                applicable,
                unresolved,
                packageSeveritySupplied,
                boundedBranch,
                applicableSeverity,
                matchedSymbols,
                unresolvedSymbols,
                candidateStreams);
    }

    private static List<String> verifyCandidates(
            String installedVersion,
            List<Entry> matching,
            boolean unknownIdentity,
            List<List<String>> candidateStreams) {
        List<String> verified = new ArrayList<>();
        for (List<String> fixes : candidateStreams) {
            for (String candidate : fixes) {
                if (incompatiblePlatformFlavor(installedVersion, candidate)
                        || !DependencyReports.fixAvailable(installedVersion, List.of(candidate))) {
                    continue;
                }
                boolean unaffected = !matching.isEmpty();
                for (Entry entry : matching) {
                    if (entry.evaluate(candidate).applicability() != Applicability.NOT_MATCHED) {
                        unaffected = false;
                        break;
                    }
                }
                // Missing package identity might describe the proposed target; it cannot verify an upgrade.
                if (unaffected && !unknownIdentity) {
                    verified.add(candidate);
                    break;
                }
            }
        }
        return verified;
    }

    /**
     * Guards against Guava-style cross-flavor fix suggestions: an installed {@code -jre} version must never
     * be offered an {@code -android} upgrade candidate (which sorts lexically before {@code -jre} in Maven
     * qualifier order for the same base version, and after an older {@code -jre} version), and vice versa.
     */
    private static boolean incompatiblePlatformFlavor(String installedVersion, String candidateVersion) {
        if (blank(installedVersion) || blank(candidateVersion)) {
            return false;
        }
        String installed = installedVersion.trim().toLowerCase(Locale.ROOT);
        String candidate = candidateVersion.trim().toLowerCase(Locale.ROOT);
        return (installed.endsWith("-jre") && candidate.endsWith("-android"))
                || (installed.endsWith("-android") && candidate.endsWith("-jre"));
    }

    private enum Applicability {
        MATCHED,
        NOT_MATCHED,
        UNRESOLVED
    }

    private record Evaluation(Applicability applicability, boolean unresolved) {}

    private static final class Entry {
        private final Affected affected;
        private final boolean exactPackage;
        private final List<Timeline> timelines;

        private Entry(Affected affected, boolean exactPackage) {
            this.affected = affected;
            this.exactPackage = exactPackage;
            this.timelines = affected.ranges().stream().map(Timeline::new).toList();
        }

        private Evaluation evaluate(String version) {
            if (blank(version)) {
                return new Evaluation(Applicability.UNRESOLVED, true);
            }
            boolean matched = false;
            boolean unresolved = affected.versions().isEmpty() && timelines.isEmpty();
            for (String listed : affected.versions()) {
                if (blank(listed)) {
                    unresolved = true;
                } else if (version.equals(listed)) {
                    matched = true;
                }
            }
            for (Timeline timeline : timelines) {
                Applicability applicability = timeline.evaluate(version);
                matched |= applicability == Applicability.MATCHED;
                unresolved |= applicability == Applicability.UNRESOLVED;
            }
            return new Evaluation(
                    matched ? Applicability.MATCHED : unresolved ? Applicability.UNRESOLVED : Applicability.NOT_MATCHED,
                    unresolved);
        }
    }

    private static final class Timeline {
        private final List<Event> events = new ArrayList<>();
        private final List<String> limits = new ArrayList<>();
        private boolean valid;

        private Timeline(Range range) {
            if (range == null
                    || !"ECOSYSTEM".equals(range.type())
                    || range.events().isEmpty()) {
                return;
            }
            boolean introduced = false;
            boolean fixed = false;
            boolean lastAffected = false;
            for (Event event : range.events()) {
                if (event == null
                        || event.type() == null
                        || !EVENT_TYPES.contains(event.type())
                        || blank(event.version())) {
                    return;
                }
                introduced |= "introduced".equals(event.type());
                fixed |= "fixed".equals(event.type());
                lastAffected |= "last_affected".equals(event.type());
                if ("limit".equals(event.type())) {
                    limits.add(event.version());
                } else {
                    events.add(event);
                }
            }
            if (!introduced || fixed && lastAffected) {
                return;
            }
            events.sort((left, right) -> {
                if (beginning(left) != beginning(right)) {
                    return beginning(left) ? -1 : 1;
                }
                int compared = MavenVersionComparator.compare(left.version(), right.version());
                if (compared == 0) {
                    // Inclusive singleton intervals close after their equal introduction, in either input order.
                    return Boolean.compare("last_affected".equals(left.type()), "last_affected".equals(right.type()));
                }
                return compared;
            });
            for (int i = 1; i < events.size(); i++) {
                Event previous = events.get(i - 1);
                Event current = events.get(i);
                if (!previous.type().equals(current.type())
                        && !("introduced".equals(previous.type()) && "last_affected".equals(current.type()))
                        && beginning(previous) == beginning(current)
                        && MavenVersionComparator.compare(previous.version(), current.version()) == 0) {
                    // Contradictory status changes at one Maven-equivalent boundary have no unique order.
                    return;
                }
            }
            valid = true;
        }

        private Applicability evaluate(String version) {
            if (!valid || blank(version)) {
                return Applicability.UNRESOLVED;
            }
            if (!limits.isEmpty()
                    && limits.stream()
                            .noneMatch(
                                    limit -> "*".equals(limit) || MavenVersionComparator.compare(version, limit) < 0)) {
                return Applicability.NOT_MATCHED;
            }
            boolean affected = false;
            for (Event event : events) {
                int compared = beginning(event) ? 1 : MavenVersionComparator.compare(version, event.version());
                if ("introduced".equals(event.type()) && compared >= 0) {
                    affected = true;
                } else if ("fixed".equals(event.type()) && compared >= 0
                        || "last_affected".equals(event.type()) && compared > 0) {
                    affected = false;
                }
            }
            return affected ? Applicability.MATCHED : Applicability.NOT_MATCHED;
        }

        private List<String> closingFixes(String version) {
            if (evaluate(version) != Applicability.MATCHED) {
                return List.of();
            }
            return fixesAfter(version);
        }

        private List<String> fixesAfter(String version) {
            if (!valid || blank(version)) {
                return List.of();
            }
            List<String> fixes = new ArrayList<>();
            for (Event event : events) {
                if ("fixed".equals(event.type()) && MavenVersionComparator.compare(version, event.version()) < 0) {
                    fixes.add(event.version());
                }
            }
            return fixes;
        }

        private boolean isBounded(String version) {
            if (evaluate(version) != Applicability.MATCHED) {
                return false;
            }
            if (!limits.isEmpty() && !limits.contains("*")) {
                return true;
            }
            for (Event event : events) {
                if ("last_affected".equals(event.type())
                        && MavenVersionComparator.compare(version, event.version()) <= 0) {
                    return true;
                }
            }
            return false;
        }
    }

    private static boolean beginning(Event event) {
        return "introduced".equals(event.type()) && "0".equals(event.version());
    }

    /** The highest valid CVSS v4 assessment, else the highest valid CVSS v3 assessment, else {@code null}. */
    private static DependencyReports.ScoredCvss selectCvss(List<Severity> severity) {
        DependencyReports.ScoredCvss v4 = null;
        DependencyReports.ScoredCvss v3 = null;
        for (Severity assessment : severity) {
            if (assessment == null) {
                continue;
            }
            DependencyReports.ScoredCvss parsed = DependencyReports.parseCvss(assessment.type(), assessment.score());
            if (parsed == null) {
                continue;
            }
            if ("CVSS_V4".equals(assessment.type())) {
                v4 = maximum(v4, parsed);
            } else {
                v3 = maximum(v3, parsed);
            }
        }
        return v4 != null ? v4 : v3;
    }

    private static DependencyReports.ScoredCvss maximum(
            DependencyReports.ScoredCvss left, DependencyReports.ScoredCvss right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        int compared = Double.compare(left.score(), right.score());
        if (compared != 0) {
            return compared > 0 ? left : right;
        }
        return left.version().compareTo(right.version()) >= 0 ? left : right;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static <T> List<T> snapshot(List<T> values) {
        return values == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(values));
    }
}
