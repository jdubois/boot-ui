package io.github.jdubois.bootui.engine.vulnerabilities;

import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.DependenciesReport;
import io.github.jdubois.bootui.core.dto.DependencyAssessmentDto;
import io.github.jdubois.bootui.core.dto.DependencyCoverageDto;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.core.dto.DependencyScanStatusDto;
import io.github.jdubois.bootui.core.dto.DependencySeverityCountDto;
import io.github.jdubois.bootui.core.dto.DependencyVulnerabilityDto;
import io.github.jdubois.bootui.core.dto.VulnerabilityTriageDto;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class DependencyReports {

    public static final String DEFAULT_SCANNER = "OSV.dev";

    private static final List<String> VULNERABILITY_SEVERITIES =
            List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN", "NONE");

    /**
     * FIRST's public EPSS API documents a 2,000-character maximum for the comma-separated {@code cve}
     * parameter.
     */
    public static final int EPSS_CVE_PARAMETER_MAX_LENGTH = 2000;

    private static final int MAX_UNASSESSED_ADVISORY_IDS = 100;
    private static final int MAX_ADVISORY_ID_LENGTH = 240;

    private static final Pattern CVE_ID = Pattern.compile("CVE-[0-9]{4}-[0-9]{4,}");

    private static final Comparator<String> ALPHABETIC =
            Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()));

    private static final Comparator<String> MAVEN_VERSION_ORDER = (left, right) -> {
        Integer compared = MavenVersionComparator.compare(left, right);
        return compared != null && compared != 0 ? compared : ALPHABETIC.compare(left, right);
    };

    private static final Comparator<DependencyDto> DEPENDENCY_ORDER = Comparator.comparingInt(
                    (DependencyDto dependency) -> severityRank(dependency.highestSeverity()))
            .thenComparing(DependencyDto::packageName, ALPHABETIC)
            .thenComparing(DependencyDto::version, MAVEN_VERSION_ORDER);

    /**
     * Not-yet-reviewed vulnerabilities sort first (by severity, then id); dismissed vulnerabilities always
     * sink to the bottom of a dependency's list, mirroring how the other advisors keep dismissed findings
     * out of the way without hiding them.
     */
    public static final Comparator<DependencyVulnerabilityDto> VULNERABILITY_ORDER = Comparator.comparing(
                    DependencyVulnerabilityDto::dismissed)
            .thenComparingInt((DependencyVulnerabilityDto v) -> severityRank(v.severity()))
            .thenComparing(DependencyVulnerabilityDto::id, ALPHABETIC);

    private DependencyReports() {}

    /** Retains query-only candidates independently of parsed findings and of the advisory-fetch cap. */
    public static DependencyAssessmentDto assessment(
            boolean queryComplete, boolean detailComplete, Collection<String> unassessedIds) {
        Set<String> distinct = new LinkedHashSet<>(unassessedIds);
        List<String> preview = distinct.stream()
                .filter(id -> id != null && !id.isBlank() && id.length() <= MAX_ADVISORY_ID_LENGTH)
                .filter(id -> id.chars().noneMatch(Character::isISOControl))
                .limit(MAX_UNASSESSED_ADVISORY_IDS)
                .toList();
        return new DependencyAssessmentDto(
                queryComplete, detailComplete && distinct.isEmpty(), preview, distinct.size());
    }

    public static DependenciesReport report(
            boolean scanningEnabled,
            String status,
            String message,
            Long scannedAt,
            int packagesScanned,
            List<DependencyDto> dependencies) {
        return report(
                scanningEnabled,
                status,
                message,
                scannedAt,
                packagesScanned,
                0,
                dependencies,
                DependencyCoverageDto.unavailable());
    }

    /**
     * Assembles a report that states its own coverage on both axes a green summary could otherwise hide:
     * {@code coverage} says how many of the application's real JAR archives the inventory accounts for, and
     * {@code packagesSkipped} says how many inventory packages the configured scan bound dropped before the
     * scanner ever ran.
     *
     * @param packagesSkipped inventory packages dropped by the {@code max-packages} bound
     * @param coverage the inventory's coverage of the application's archives; {@code null} means unknown
     */
    public static DependenciesReport report(
            boolean scanningEnabled,
            String status,
            String message,
            Long scannedAt,
            int packagesScanned,
            int packagesSkipped,
            List<DependencyDto> dependencies,
            DependencyCoverageDto coverage) {
        return report(
                scanningEnabled,
                status,
                message,
                scannedAt,
                packagesScanned,
                packagesSkipped,
                dependencies,
                coverage,
                null);
    }

    /**
     * Assembles a report while clustering duplicate active advisories per dependency across
     * {@code {advisory.id} U rawAliases} (excluding supply-chain {@code upstream} and {@code related}
     * links) so multi-database advisories (such as {@code GHSA-*} + {@code CVE-*}) count once at the
     * cluster's highest active severity.
     */
    public static DependenciesReport report(
            boolean scanningEnabled,
            String status,
            String message,
            Long scannedAt,
            int packagesScanned,
            int packagesSkipped,
            List<DependencyDto> dependencies,
            DependencyCoverageDto coverage,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        return report(
                DEFAULT_SCANNER,
                scanningEnabled,
                status,
                message,
                scannedAt,
                packagesScanned,
                packagesSkipped,
                dependencies,
                coverage,
                rawAliasesByAdvisoryId);
    }

    /**
     * Assembles a report for the named {@code scanner} while clustering duplicate active advisories per
     * dependency across {@code {advisory.id} U rawAliases}.
     */
    public static DependenciesReport report(
            String scanner,
            boolean scanningEnabled,
            String status,
            String message,
            Long scannedAt,
            int packagesScanned,
            int packagesSkipped,
            List<DependencyDto> dependencies,
            DependencyCoverageDto coverage,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        String effectiveScanner = scanner == null || scanner.isBlank() ? DEFAULT_SCANNER : scanner.trim();
        List<DependencyDto> orderedDependencies = dependencies.stream()
                .map(dependency -> normalizeDependencyCount(dependency, rawAliasesByAdvisoryId))
                .sorted(DEPENDENCY_ORDER)
                .toList();
        int vulnerabilitiesFound = orderedDependencies.stream()
                .mapToInt(DependencyDto::vulnerabilityCount)
                .sum();
        return new DependenciesReport(
                scanningEnabled,
                orderedDependencies.size(),
                (int) orderedDependencies.stream()
                        .filter(dependency -> dependency.vulnerabilityCount() > 0)
                        .count(),
                severityCounts(orderedDependencies, rawAliasesByAdvisoryId),
                new DependencyScanStatusDto(
                        effectiveScanner,
                        status,
                        message,
                        scannedAt,
                        packagesScanned,
                        Math.max(0, packagesSkipped),
                        vulnerabilitiesFound),
                coverage,
                orderedDependencies,
                evidence(status, orderedDependencies, coverage, packagesSkipped));
    }

    private static DependencyDto normalizeDependencyCount(
            DependencyDto dependency, Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        if (dependency.vulnerabilities().isEmpty()) {
            return dependency;
        }
        int activeCount = vulnerabilityCount(dependency.vulnerabilities(), rawAliasesByAdvisoryId);
        if (dependency.vulnerabilityCount() == activeCount) {
            return dependency;
        }
        return new DependencyDto(
                dependency.groupId(),
                dependency.artifactId(),
                dependency.version(),
                dependency.packageName(),
                dependency.source(),
                activeCount,
                dependency.highestSeverity(),
                dependency.vulnerabilities(),
                dependency.assessment(),
                dependency.runtimeReach(),
                dependency.license());
    }

    private static AdvisorEvidenceDto evidence(
            String status, List<DependencyDto> dependencies, DependencyCoverageDto coverage, int packagesSkipped) {
        if (!"SCANNED".equals(status) && !"PARTIAL".equals(status)) {
            return AdvisorEvidenceDto.unknown();
        }
        List<String> limitations = new ArrayList<>();
        boolean usable = dependencies.stream()
                .anyMatch(dependency -> dependency.assessment().queryComplete()
                                && dependency.assessment().detailAssessmentComplete()
                                && dependency.vulnerabilities().stream().allMatch(DependencyReports::hasKnownSeverity)
                        || dependency.vulnerabilities().stream().anyMatch(DependencyReports::hasKnownSeverity));
        if (dependencies.stream()
                .anyMatch(dependency -> !dependency.assessment().queryComplete())) {
            limitations.add("Some dependency queries were not completed.");
        }
        if (dependencies.stream()
                .anyMatch(dependency -> dependency.assessment().queryComplete()
                        && !dependency.assessment().detailAssessmentComplete())) {
            limitations.add("Some advisory details were unavailable or could not be fully interpreted.");
        }
        if (coverage == null || !DependencyCoverageDto.COMPLETE.equals(coverage.status())) {
            limitations.add("Dependency inventory coverage is incomplete or unavailable.");
        }
        if (packagesSkipped > 0) {
            limitations.add("Some inventory packages were excluded by the scan limit.");
        }
        if (dependencies.stream()
                .flatMap(dependency -> dependency.vulnerabilities().stream())
                .anyMatch(vulnerability -> !hasKnownSeverity(vulnerability))) {
            limitations.add("Findings with unknown severity are excluded from score penalties.");
        }
        if ("PARTIAL".equals(status) && limitations.isEmpty()) {
            limitations.add("The vulnerability scan did not complete within its configured limits.");
        }
        return new AdvisorEvidenceDto(usable, limitations.isEmpty(), limitations);
    }

    private static boolean hasKnownSeverity(DependencyVulnerabilityDto vulnerability) {
        return VULNERABILITY_SEVERITIES.contains(vulnerability.severity())
                && !"UNKNOWN".equals(vulnerability.severity());
    }

    /**
     * Tallies vulnerabilities by severity, excluding any marked {@link DependencyVulnerabilityDto#dismissed()}
     * and counting one finding per active alias cluster on each dependency (using that cluster's highest
     * active severity).
     */
    public static List<DependencySeverityCountDto> severityCounts(List<DependencyDto> dependencies) {
        return severityCounts(dependencies, null);
    }

    /**
     * Tallies active alias-clustered vulnerabilities by severity across {@code dependencies}, using
     * {@code rawAliasesByAdvisoryId} (strictly OSV {@code aliases}, excluding {@code upstream} and
     * {@code related}) when supplied, or each DTO's {@code aliases()} when {@code rawAliasesByAdvisoryId}
     * is {@code null}.
     */
    public static List<DependencySeverityCountDto> severityCounts(
            List<DependencyDto> dependencies, Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String severity : VULNERABILITY_SEVERITIES) {
            counts.put(severity, 0);
        }
        for (DependencyDto dependency : dependencies) {
            for (String severity : activeClusterSeverities(dependency.vulnerabilities(), rawAliasesByAdvisoryId)) {
                counts.computeIfPresent(severity, (ignored, count) -> count + 1);
            }
        }
        return counts.entrySet().stream()
                .map(entry -> new DependencySeverityCountDto(entry.getKey(), entry.getValue()))
                .toList();
    }

    /** Counts active alias clusters for one dependency's vulnerabilities. */
    public static int vulnerabilityCount(List<DependencyVulnerabilityDto> vulnerabilities) {
        return vulnerabilityCount(vulnerabilities, null);
    }

    /**
     * Counts active alias clusters for one dependency's vulnerabilities using {@code rawAliasesByAdvisoryId}
     * (excluding {@code upstream} and {@code related}) when supplied.
     */
    public static int vulnerabilityCount(
            List<DependencyVulnerabilityDto> vulnerabilities,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        return activeClusterSeverities(vulnerabilities, rawAliasesByAdvisoryId).size();
    }

    private static List<String> activeClusterSeverities(
            List<DependencyVulnerabilityDto> vulnerabilities,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        if (vulnerabilities == null || vulnerabilities.isEmpty()) {
            return List.of();
        }
        int size = vulnerabilities.size();
        if (size == 1) {
            DependencyVulnerabilityDto single = vulnerabilities.get(0);
            return single.dismissed() ? List.of() : List.of(single.severity());
        }
        int[] parent = new int[size];
        for (int i = 0; i < size; i++) {
            parent[i] = i;
        }
        Map<String, Integer> firstByAliasKey = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            DependencyVulnerabilityDto vulnerability = vulnerabilities.get(i);
            linkAliasKey(normalizeAliasKey(vulnerability.id()), i, firstByAliasKey, parent);
            for (String alias : rawAliasesFor(vulnerability, rawAliasesByAdvisoryId)) {
                linkAliasKey(normalizeAliasKey(alias), i, firstByAliasKey, parent);
            }
        }
        Map<Integer, List<DependencyVulnerabilityDto>> clusters = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            int root = findClusterRoot(parent, i);
            clusters.computeIfAbsent(root, ignored -> new ArrayList<>()).add(vulnerabilities.get(i));
        }
        List<String> severities = new ArrayList<>(clusters.size());
        for (List<DependencyVulnerabilityDto> cluster : clusters.values()) {
            String highestActive = cluster.stream()
                    .filter(v -> !v.dismissed())
                    .map(DependencyVulnerabilityDto::severity)
                    .min(Comparator.comparingInt(DependencyReports::severityRank))
                    .orElse(null);
            if (highestActive != null) {
                severities.add(highestActive);
            }
        }
        return severities;
    }

    private static Collection<String> rawAliasesFor(
            DependencyVulnerabilityDto vulnerability,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        if (rawAliasesByAdvisoryId != null) {
            String id = vulnerability.id();
            if (id == null) {
                return List.of();
            }
            Collection<String> direct = rawAliasesByAdvisoryId.get(id);
            if (direct == null) {
                direct = rawAliasesByAdvisoryId.get(id.trim());
            }
            return direct == null ? List.of() : direct;
        }
        return vulnerability.aliases() == null ? List.of() : vulnerability.aliases();
    }

    private static String normalizeAliasKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private static void linkAliasKey(String key, int index, Map<String, Integer> firstByAliasKey, int[] parent) {
        if (key == null) {
            return;
        }
        Integer existing = firstByAliasKey.putIfAbsent(key, index);
        if (existing != null) {
            int leftRoot = findClusterRoot(parent, existing);
            int rightRoot = findClusterRoot(parent, index);
            if (leftRoot != rightRoot) {
                parent[rightRoot] = leftRoot;
            }
        }
    }

    private static int findClusterRoot(int[] parent, int index) {
        int current = index;
        while (parent[current] != current) {
            parent[current] = parent[parent[current]];
            current = parent[current];
        }
        return current;
    }

    /**
     * The most severe <em>active</em> (non-dismissed) vulnerability in the list, or {@code "NONE"} if there
     * is none.
     */
    public static String highestSeverity(List<DependencyVulnerabilityDto> vulnerabilities) {
        return vulnerabilities.stream()
                .filter(vulnerability -> !vulnerability.dismissed())
                .map(DependencyVulnerabilityDto::severity)
                .min(Comparator.comparingInt(DependencyReports::severityRank))
                .orElse("NONE");
    }

    public static int severityRank(String severity) {
        if (severity == null) {
            return 6;
        }
        return switch (severity) {
            case "CRITICAL" -> 0;
            case "HIGH" -> 1;
            case "MEDIUM" -> 2;
            case "LOW" -> 3;
            case "UNKNOWN" -> 4;
            case "NONE" -> 5;
            default -> 6;
        };
    }

    public static String normalizeSeverity(String value) {
        if (value == null || value.isBlank()) {
            return "UNKNOWN";
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if ("MODERATE".equals(normalized)) {
            // OSV.dev's `database_specific.severity` field (sourced from the GitHub Security Advisory
            // database) always labels this tier "MODERATE" -- verified against 170 real advisories, which
            // used exactly {CRITICAL, HIGH, LOW, MODERATE} and never "MEDIUM". (GitHub's newer REST API
            // uses lowercase "medium" for the same tier via a different, unrelated channel.)
            return "MEDIUM";
        }
        if (VULNERABILITY_SEVERITIES.contains(normalized)) {
            return normalized;
        }
        return "UNKNOWN";
    }

    public static String normalizeSeverity(double score) {
        if (!Double.isFinite(score) || score < 0.0d || score > 10.0d) {
            return "UNKNOWN";
        }
        if (score >= 9.0d) {
            return "CRITICAL";
        }
        if (score >= 7.0d) {
            return "HIGH";
        }
        if (score >= 4.0d) {
            return "MEDIUM";
        }
        return score > 0.0d ? "LOW" : "NONE";
    }

    public record ScoredCvss(Double score, String version) {}

    /**
     * Scores a prefixed CVSS v4.0 ({@code CVSS:4.0/...}) or CVSS v3.x ({@code CVSS:3.1/...},
     * {@code CVSS:3.0/...}) vector string using BootUI's specification-compliant calculators, returning
     * {@code null} when {@code vector} is null, unprefixed, or invalid.
     */
    public static ScoredCvss scoreCvssVector(String vector) {
        if (vector == null || vector.isBlank()) {
            return null;
        }
        String trimmed = vector.trim();
        if (trimmed.startsWith("CVSS:4.0/")) {
            return parseCvss("CVSS_V4", trimmed);
        }
        if (trimmed.startsWith("CVSS:3.1/") || trimmed.startsWith("CVSS:3.0/")) {
            return parseCvss("CVSS_V3", trimmed);
        }
        return null;
    }

    static ScoredCvss parseCvss(String type, String value) {
        if (value == null) {
            return null;
        }
        if ("CVSS_V3".equals(type)) {
            Double score = CvssV3BaseScore.baseScore(value);
            if (score == null) {
                return null;
            }
            return new ScoredCvss(score, value.startsWith("CVSS:3.1/") ? "3.1" : "3.0");
        }
        if ("CVSS_V4".equals(type)) {
            Double score = CvssV4Score.score(value);
            return score == null ? null : new ScoredCvss(score, "4.0");
        }
        return null;
    }

    /**
     * Parses a supported OSV severity entry into a numeric Base Score.
     *
     * <p>Per the <a href="https://ossf.github.io/osv-schema/">OSV schema</a>, {@code type} identifies how
     * {@code score} must be interpreted. This method computes {@code CVSS_V3} entries carrying a prefixed
     * CVSS v3.0/v3.1 vector via {@link CvssV3BaseScore} (Base score) and {@code CVSS_V4} entries carrying a
     * {@code CVSS:4.0/} vector via {@link CvssV4Score} (the vector's score as published); CVSS v2 and
     * provider-specific score types are left to the caller's database-specific severity fallback. Scores of
     * different CVSS versions are not comparable, so callers must not take a maximum across them.
     *
     * @return the score, or {@code null} if it can't be determined from {@code type}/{@code value}
     */
    public static Double parseScore(String type, String value) {
        ScoredCvss parsed = parseCvss(type, value);
        return parsed == null ? null : parsed.score();
    }

    /**
     * Returns the canonical CVSS specification version ({@code "4.0"}, {@code "3.1"}, or {@code "3.0"})
     * when {@code type}/{@code value} form a valid scored vector, or {@code null} otherwise.
     */
    public static String parseCvssVersion(String type, String value) {
        ScoredCvss parsed = parseCvss(type, value);
        return parsed == null ? null : parsed.version();
    }

    /**
     * Compatibility overload for callers that already know they have a {@code CVSS_V3} entry.
     */
    public static Double parseScore(String value) {
        return parseScore("CVSS_V3", value);
    }

    /**
     * The composite key used to persist a Vulnerabilities dismissal in the shared
     * {@code DismissedRulesStore} (the same flat {@code dismissedRules} list every advisor writes to,
     * distinguished by an id format each advisor owns). Deliberately keyed by vulnerability id + package
     * name and <em>not</em> the affected version, so a risk-acceptance dismissal survives a patch-version
     * bump of a dependency that is still vulnerable. The {@code "::"} delimiter is safe here because a
     * {@code packageName} is always exactly one {@code groupId:artifactId} (a single colon), so it can never
     * collide with the delimiter.
     */
    public static String dismissalKey(String vulnerabilityId, String packageName) {
        return vulnerabilityId + "::" + packageName;
    }

    /**
     * Returns a copy of {@code report} with each vulnerability's {@link DependencyVulnerabilityDto#dismissed()}
     * flag set from {@code dismissedIds}, and every count/ordering that depends on it (per-dependency
     * {@code vulnerabilityCount}/{@code highestSeverity}, and the report-level {@code vulnerable} count,
     * {@code severityCounts}, and {@code scan.vulnerabilitiesFound}) recomputed to exclude dismissed
     * vulnerabilities. Dismissed vulnerabilities are kept in each dependency's {@code vulnerabilities} list
     * (so they can be restored) but sink to the bottom via {@link #VULNERABILITY_ORDER}. Mirrors
     * {@code ArchitectureScanner.applyDismissals} and the equivalent method on every other advisor.
     *
     * @return {@code report} unchanged if it, or {@code dismissedIds}, is {@code null}/empty
     */
    public static DependenciesReport applyDismissals(DependenciesReport report, Set<String> dismissedIds) {
        return applyDismissals(report, dismissedIds, null);
    }

    /**
     * Recomputes dismissals and dependent alias-clustered counts using {@code rawAliasesByAdvisoryId}
     * (strictly OSV {@code aliases}, excluding {@code upstream} and {@code related}) when supplied.
     */
    public static DependenciesReport applyDismissals(
            DependenciesReport report,
            Set<String> dismissedIds,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        return applyTriage(report, dismissedIds, Map.of(), rawAliasesByAdvisoryId);
    }

    /** Projects legacy dismissals and CycloneDX VEX triage decisions into the report. */
    public static DependenciesReport applyTriage(
            DependenciesReport report, Set<String> dismissedIds, Map<String, VulnerabilityTriage> triage) {
        return applyTriage(report, dismissedIds, triage, null);
    }

    /** Projects triage and recomputes counts using the scan's raw OSV aliases when supplied. */
    public static DependenciesReport applyTriage(
            DependenciesReport report,
            Set<String> dismissedIds,
            Map<String, VulnerabilityTriage> triage,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        if (report == null
                || ((dismissedIds == null || dismissedIds.isEmpty()) && (triage == null || triage.isEmpty()))) {
            return report;
        }
        Set<String> rules = dismissedIds == null ? Set.of() : dismissedIds;
        Map<String, VulnerabilityTriage> decisions = triage == null ? Map.of() : triage;
        List<DependencyDto> marked = report.dependencies().stream()
                .map(dependency -> markTriage(dependency, rules, decisions, rawAliasesByAdvisoryId))
                .sorted(DEPENDENCY_ORDER)
                .toList();
        int vulnerable = (int) marked.stream()
                .filter(dependency -> dependency.vulnerabilityCount() > 0)
                .count();
        int vulnerabilitiesFound =
                marked.stream().mapToInt(DependencyDto::vulnerabilityCount).sum();
        DependencyScanStatusDto scan = report.scan();
        DependencyScanStatusDto updatedScan = scan == null
                ? null
                : new DependencyScanStatusDto(
                        scan.scanner(),
                        scan.status(),
                        scan.message(),
                        scan.scannedAt(),
                        scan.packagesScanned(),
                        scan.packagesSkipped(),
                        vulnerabilitiesFound);
        return new DependenciesReport(
                report.scanningEnabled(),
                report.total(),
                vulnerable,
                severityCounts(marked, rawAliasesByAdvisoryId),
                updatedScan,
                report.coverage(),
                marked,
                report.evidence(),
                report.runtimeReach());
    }

    private static DependencyDto markTriage(
            DependencyDto dependency,
            Set<String> dismissedIds,
            Map<String, VulnerabilityTriage> triage,
            Map<String, ? extends Collection<String>> rawAliasesByAdvisoryId) {
        List<DependencyVulnerabilityDto> markedVulnerabilities = dependency.vulnerabilities().stream()
                .map(vulnerability -> {
                    String key = dismissalKey(vulnerability.id(), dependency.packageName());
                    VulnerabilityTriage decision = triage.get(key);
                    if (decision != null) {
                        return vulnerability.withTriage(decision.publicView(), decision.suppresses());
                    }
                    boolean dismissed = dismissedIds.contains(key);
                    return vulnerability.withTriage(
                            dismissed ? new VulnerabilityTriageDto("DISMISSED", null, null) : null, dismissed);
                })
                .sorted(VULNERABILITY_ORDER)
                .toList();
        int activeCount = vulnerabilityCount(markedVulnerabilities, rawAliasesByAdvisoryId);
        return new DependencyDto(
                dependency.groupId(),
                dependency.artifactId(),
                dependency.version(),
                dependency.packageName(),
                dependency.source(),
                activeCount,
                highestSeverity(markedVulnerabilities),
                markedVulnerabilities,
                dependency.assessment(),
                dependency.runtimeReach(),
                dependency.license());
    }

    /**
     * Whether at least one of {@code fixedVersions} is newer than {@code currentVersion}, using the
     * lightweight {@link MavenVersionComparator} (BootUI takes no dependency on Maven's own
     * {@code ComparableVersion}). Backs {@link DependencyVulnerabilityDto#fixAvailable()}, which lets the UI
     * distinguish a newer reported fixed-version upgrade target from an advisory without one. A false
     * result means only that no supplied candidate is provably newer than the current version; it does not prove
     * that the current dependency is unaffected, because OSV already matched it as vulnerable and ranges may
     * be reintroduced or branch-specific.
     *
     * <p>An inconclusive comparison cannot establish an upgrade target. Callers must first interpret
     * the affected ranges; this comparison alone does not validate a candidate's applicability.
     *
     * @return {@code true} only when a supplied candidate is positively comparable and newer
     */
    public static boolean fixAvailable(String currentVersion, List<String> fixedVersions) {
        if (fixedVersions == null || fixedVersions.isEmpty()) {
            return false;
        }

        for (String fixedVersion : fixedVersions) {
            Integer compared = MavenVersionComparator.compare(currentVersion, fixedVersion);
            if (compared != null && compared < 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the first distinct package/version scan inputs, preserving inventory order and applying the
     * configured bound after de-duplication.
     */
    public static List<DependencyDto> scanCandidates(List<DependencyDto> dependencies, int maxPackages) {
        Map<String, DependencyDto> distinct = new LinkedHashMap<>();
        for (DependencyDto dependency : dependencies) {
            distinct.putIfAbsent(dependency.packageName() + ":" + dependency.version(), dependency);
        }
        return distinct.values().stream().limit(Math.max(1, maxPackages)).toList();
    }

    /** Returns the number of distinct package/version inputs in the inventory. */
    public static int scanCandidateCount(List<DependencyDto> dependencies) {
        Set<String> distinct = new LinkedHashSet<>();
        for (DependencyDto dependency : dependencies) {
            distinct.add(dependency.packageName() + ":" + dependency.version());
        }
        return distinct.size();
    }

    /**
     * How many distinct package/version inputs {@link #scanCandidates(List, int)} drops for the same
     * {@code maxPackages} bound. Reported alongside {@code packagesScanned} so a bounded scan is visibly
     * partial rather than reading as full coverage of the inventory.
     */
    public static int skippedCandidateCount(List<DependencyDto> dependencies, int maxPackages) {
        return Math.max(0, scanCandidateCount(dependencies) - Math.max(1, maxPackages));
    }

    /**
     * Every distinct canonical CVE id referenced by any vulnerability across {@code dependencies},
     * preserving first-seen order. The advisory's own id is considered before its aliases because OSV
     * records may themselves be CVE records.
     */
    public static List<String> cveAliases(List<DependencyDto> dependencies) {
        Set<String> ids = new LinkedHashSet<>();
        for (DependencyDto dependency : dependencies) {
            for (DependencyVulnerabilityDto vulnerability : dependency.vulnerabilities()) {
                ids.addAll(cveIds(vulnerability));
            }
        }
        return List.copyOf(ids);
    }

    /**
     * Splits canonical CVE ids into deterministic chunks whose comma-separated {@code cve} parameter never
     * exceeds FIRST.org's documented {@value #EPSS_CVE_PARAMETER_MAX_LENGTH}-character maximum.
     */
    public static List<List<String>> epssCveChunks(List<String> cveIds) {
        if (cveIds == null || cveIds.isEmpty()) {
            return List.of();
        }
        List<List<String>> chunks = new ArrayList<>();
        List<String> chunk = new ArrayList<>();
        int chunkLength = 0;
        Set<String> seen = new LinkedHashSet<>();
        for (String value : cveIds) {
            String cveId = canonicalCveId(value);
            if (cveId == null || !seen.add(cveId) || cveId.length() > EPSS_CVE_PARAMETER_MAX_LENGTH) {
                continue;
            }
            int addedLength = cveId.length() + (chunk.isEmpty() ? 0 : 1);
            if (!chunk.isEmpty() && chunkLength + addedLength > EPSS_CVE_PARAMETER_MAX_LENGTH) {
                chunks.add(List.copyOf(chunk));
                chunk.clear();
                chunkLength = 0;
                addedLength = cveId.length();
            }
            chunk.add(cveId);
            chunkLength += addedLength;
        }
        if (!chunk.isEmpty()) {
            chunks.add(List.copyOf(chunk));
        }
        return List.copyOf(chunks);
    }

    /**
     * Returns a canonical uppercase CVE id, or {@code null} for malformed input.
     */
    public static String canonicalCveId(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return CVE_ID.matcher(normalized).matches() ? normalized : null;
    }

    /**
     * De-duplicates and bounds advisory aliases (and {@code upstream} identifiers), prioritizing canonical
     * {@code CVE-} and {@code GHSA-} identifiers ahead of vendor/distribution prefixes (such as {@code BIT-}
     * and {@code CGA-}) while preserving encounter order within each priority tier.
     */
    public static List<String> orderAliases(Collection<String> aliases, int limit) {
        if (aliases == null || aliases.isEmpty() || limit <= 0) {
            return List.of();
        }
        return aliases.stream()
                .filter(alias -> alias != null && !alias.isBlank())
                .map(String::trim)
                .distinct()
                .sorted(Comparator.comparingInt(DependencyReports::aliasPriority))
                .limit(limit)
                .toList();
    }

    private static int aliasPriority(String alias) {
        if (canonicalCveId(alias) != null) {
            return 0;
        }
        if (alias.regionMatches(true, 0, "GHSA-", 0, 5)) {
            return 1;
        }
        return 2;
    }

    /**
     * De-duplicates and orders reported Maven fixed-version candidates using Maven version semantics,
     * falling back to stable lexical ordering when comparison is inconclusive.
     */
    public static List<String> orderFixedVersions(Collection<String> versions, int limit) {
        if (versions == null || versions.isEmpty() || limit <= 0) {
            return List.of();
        }
        return versions.stream()
                .filter(version -> version != null && !version.isBlank())
                .map(String::trim)
                .distinct()
                .sorted(MAVEN_VERSION_ORDER)
                .limit(limit)
                .toList();
    }

    /**
     * Returns a copy of {@code dependencies} with each vulnerability's {@code epssScore}/{@code
     * epssPercentile} set from the highest available valid probability among its own CVE id and aliases,
     * with the percentile from that same record and a lexically smallest CVE id tie-break &mdash; the
     * counterpart to {@link #cveAliases} on the write side of the same adapter-fetched EPSS lookup. A
     * vulnerability whose alias(es) have no entry in {@code epssByCve} (lookup disabled, failed, or the CVE
     * has no published EPSS score) is returned unchanged. This is a prioritization heuristic, not the
     * combined exploit likelihood of the advisory's CVEs.
     *
     * @return {@code dependencies} unchanged if {@code epssByCve} is {@code null}/empty
     */
    public static List<DependencyDto> applyEpssScores(
            List<DependencyDto> dependencies, Map<String, EpssScore> epssByCve) {
        if (epssByCve == null || epssByCve.isEmpty()) {
            return dependencies;
        }
        return dependencies.stream()
                .map(dependency -> applyEpssScores(dependency, epssByCve))
                .toList();
    }

    private static DependencyDto applyEpssScores(DependencyDto dependency, Map<String, EpssScore> epssByCve) {
        List<DependencyVulnerabilityDto> updated = dependency.vulnerabilities().stream()
                .map(vulnerability -> applyEpssScore(vulnerability, epssByCve))
                .toList();
        return new DependencyDto(
                dependency.groupId(),
                dependency.artifactId(),
                dependency.version(),
                dependency.packageName(),
                dependency.source(),
                dependency.vulnerabilityCount(),
                dependency.highestSeverity(),
                updated,
                dependency.assessment(),
                dependency.runtimeReach(),
                dependency.license());
    }

    private static DependencyVulnerabilityDto applyEpssScore(
            DependencyVulnerabilityDto vulnerability, Map<String, EpssScore> epssByCve) {
        EpssScore selected = null;
        String selectedId = null;
        for (String cveId : cveIds(vulnerability)) {
            EpssScore epssScore = epssByCve.get(cveId);
            if (epssScore != null
                    && validEpssValue(epssScore.probability())
                    && validEpssValue(epssScore.percentile())
                    && (selected == null
                            || epssScore.probability() > selected.probability()
                            || epssScore.probability() == selected.probability() && cveId.compareTo(selectedId) < 0)) {
                selected = epssScore;
                selectedId = cveId;
            }
        }
        return selected == null ? vulnerability : vulnerability.withEpss(selected.probability(), selected.percentile());
    }

    private static boolean validEpssValue(double value) {
        return Double.isFinite(value) && value >= 0.0d && value <= 1.0d;
    }

    private static List<String> cveIds(DependencyVulnerabilityDto vulnerability) {
        Set<String> ids = new LinkedHashSet<>();
        String ownId = canonicalCveId(vulnerability.id());
        if (ownId != null) {
            ids.add(ownId);
        }
        if (vulnerability.aliases() != null) {
            for (String alias : vulnerability.aliases()) {
                String cveId = canonicalCveId(alias);
                if (cveId != null) {
                    ids.add(cveId);
                }
            }
        }
        return List.copyOf(ids);
    }
}
