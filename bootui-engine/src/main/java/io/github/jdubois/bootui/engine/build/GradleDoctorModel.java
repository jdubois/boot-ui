package io.github.jdubois.bootui.engine.build;

import java.io.IOException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-scan facts. Never publish a script, a parsed value or a user-supplied error message. */
final class GradleDoctorModel {
    final Map<String, String> files = new LinkedHashMap<>();
    final Set<String> projectScripts = new LinkedHashSet<>();
    final Map<String, String> aliases = new HashMap<>();
    final Map<String, String> versions = new HashMap<>();
    final Map<String, String> libraries = new HashMap<>();
    private final Map<GradleDoctorRules, Set<String>> checks = new EnumMap<>(GradleDoctorRules.class);
    private final Set<GradleDoctorRules> skipped = EnumSet.noneOf(GradleDoctorRules.class);
    private final Set<GradleDoctorRules> tips = EnumSet.noneOf(GradleDoctorRules.class);
    private final Set<GradleDoctorRules> low = EnumSet.noneOf(GradleDoctorRules.class);
    private final Set<String> limitations = new LinkedHashSet<>();
    int projects;
    boolean wrapper;
    boolean wrapperJar;
    int major;
    String gradleVersion = "";
    boolean quarkus;
    boolean locking;
    boolean crossProjectLocking;
    int lockedProjects;
    boolean opaque;
    boolean hasBuildSrc;
    boolean buildLogic;
    boolean computedIncludes;
    boolean unverifiedRoot;

    record Floor(String gradle, int java) {}

    Floor floor(String version) throws IOException {
        if (major == 0) limit("No Gradle wrapper version is available for comparison.");
        return GradleDoctorData.floor(version, major);
    }

    void limit(String message) {
        limitations.add(message);
    }

    void skip(GradleDoctorRules rule) {
        skipped.add(rule);
        limit("Computed values and incomplete declarations are not evaluated.");
    }

    void incompleteProjects() {
        // Keep known findings and root-only checks, but do not certify uninspected projects.
        for (var rule : checks.keySet()) {
            switch (rule) {
                case WRAPPER_001,
                        WRAPPER_002,
                        WRAPPER_003,
                        WRAPPER_101,
                        CACHE_103,
                        SUPPLY_001,
                        SUPPLY_002,
                        SUPPLY_003,
                        SUPPLY_004,
                        SUPPLY_008,
                        SUPPLY_009,
                        STRUCTURE_004 -> {}
                default -> skipped.add(rule);
            }
        }
    }

    void check(GradleDoctorRules rule, boolean problem, String file, int line, String key) {
        var details = checks.computeIfAbsent(rule, ignored -> new LinkedHashSet<>());
        if (!problem) return;
        if (details.size() >= 1000) {
            limit("Only the first 1000 locations per rule were collected.");
            return;
        }
        String label = file.length() <= 120
                        && file.matches("[a-zA-Z0-9_./-]+")
                        && !file.matches("(?i).*(token|password|secret|credential|api[-_]?key).*")
                ? file
                : "Gradle input";
        details.add(label + ":" + Math.max(1, line) + ": " + key);
    }

    void low(GradleDoctorRules rule) {
        low.add(rule);
    }

    void tip(GradleDoctorRules rule, String file, int line, String key) {
        if (!checks.getOrDefault(rule, Set.of()).isEmpty() && !tips.contains(rule)) return;
        tips.add(rule);
        check(rule, true, file, line, key);
    }

    BuildDoctor report() {
        var rules = Arrays.stream(GradleDoctorRules.values())
                .map(rule -> {
                    var details = List.copyOf(checks.getOrDefault(rule, Set.of()));
                    String status = checks.containsKey(rule) && !skipped.contains(rule) ? "PASSED" : "SKIPPED";
                    if (!details.isEmpty()) status = rule.tip() || tips.contains(rule) ? "TIP" : "VIOLATION";
                    return new BuildDoctor.Result(
                            rule, status, details, wrapper, low.contains(rule) ? "LOW" : rule.severity());
                })
                .toList();
        return new BuildDoctor(projects, rules, List.copyOf(limitations));
    }
}
