package io.github.jdubois.bootui.engine.staticsecurity;

import java.util.Optional;

/**
 * Decides whether a declared 4-segment {@code spotbugs-maven-plugin} version can analyze a project's Java release.
 *
 * <p>SpotBugs reads class files through ASM, and {@code spotbugs-maven-plugin}'s POM imports {@code org.ow2.asm:asm-bom}
 * in {@code <dependencyManagement>}, which governs the ASM version on the plugin's runtime classpath:
 *
 * <ul>
 *   <li>4.8.6.0–4.8.6.4 ship ASM 9.7 (reads up to Java 23)</li>
 *   <li>4.8.6.5–4.8.6.6 and 4.9.0.0–4.9.3.0 ship ASM 9.7.1 (up to Java 24)</li>
 *   <li>4.8.6.7, 4.9.3.1–4.9.3.2, and 4.9.4.0–4.9.6.x ship ASM 9.8 (up to Java 25)</li>
 *   <li>4.8.6.8 and 4.9.7.0+ ship ASM 9.9+ (Java 26)</li>
 * </ul>
 */
final class SpotBugsJavaCompatibility {

    /** The highest Java release with a verified ASM threshold; above this, only plugins that cannot read 26 are flagged. */
    private static final int HIGHEST_KNOWN_RELEASE = 26;

    private SpotBugsJavaCompatibility() {}

    /** A declared plugin version that cannot read {@code javaRelease}, with the declared version and recommended upgrade. */
    record Result(String declaredPlugin, String recommendedMinimum) {}

    enum AssessmentState {
        COMPATIBLE,
        INCOMPATIBLE,
        UNKNOWN
    }

    record Assessment(AssessmentState state, Result incompatible) {
        static Assessment unknown() {
            return new Assessment(AssessmentState.UNKNOWN, null);
        }

        static Assessment compatible() {
            return new Assessment(AssessmentState.COMPATIBLE, null);
        }

        static Assessment incompatible(Result result) {
            return new Assessment(AssessmentState.INCOMPATIBLE, result);
        }
    }

    /**
     * Evaluates compatibility, distinguishing known-compatible 4-segment plugin versions from unknown declarations.
     */
    static Assessment assess(String declaredVersion, int javaRelease) {
        if (javaRelease <= 0) {
            return Assessment.unknown();
        }
        int[] v = parseFourSegmentPluginVersion(declaredVersion);
        if (v == null) {
            return Assessment.unknown();
        }
        String rendered = render(v);
        if (javaRelease <= 23) {
            // 4.8.4.0+ ships ASM 9.7 (Java 23); older Java/plugin combinations stay unjudged rather than claimed
            // compatible.
            return compare4(v, 4, 8, 4, 0) >= 0 ? Assessment.compatible() : Assessment.unknown();
        }
        if (javaRelease == 24) {
            if (compare4(v, 4, 8, 6, 5) >= 0) {
                return Assessment.compatible();
            }
            return Assessment.incompatible(new Result(rendered, "4.9.0.0"));
        }
        if (javaRelease == 25) {
            if (is4(v, 4, 8, 6, 7) || is4(v, 4, 8, 6, 8) || compare4(v, 4, 9, 3, 1) >= 0) {
                return Assessment.compatible();
            }
            return Assessment.incompatible(new Result(rendered, "4.9.4.0"));
        }
        if (javaRelease == HIGHEST_KNOWN_RELEASE) {
            if (is4(v, 4, 8, 6, 8) || compare4(v, 4, 9, 7, 0) >= 0) {
                return Assessment.compatible();
            }
            return Assessment.incompatible(new Result(rendered, "4.9.7.0"));
        }
        // Above Java 26: a plugin that cannot even read Java 26 definitely cannot read a newer release; otherwise
        // unknown.
        if (!is4(v, 4, 8, 6, 8) && compare4(v, 4, 9, 7, 0) < 0) {
            return Assessment.incompatible(new Result(rendered, "4.9.7.0"));
        }
        return Assessment.unknown();
    }

    /**
     * @param declaredPluginVersion the declared 4-segment {@code spotbugs-maven-plugin} version, e.g. {@code 4.9.3.0}
     * @param javaRelease the project's Java feature release, e.g. {@code 25}; {@code 0} when unknown
     * @return a result when the declared version is known to be too old, otherwise empty
     */
    static Optional<Result> evaluate(String declaredPluginVersion, int javaRelease) {
        Assessment assessment = assess(declaredPluginVersion, javaRelease);
        return assessment.state() == AssessmentState.INCOMPATIBLE
                ? Optional.of(assessment.incompatible())
                : Optional.empty();
    }

    private static int[] parseFourSegmentPluginVersion(String version) {
        if (version == null || version.isBlank() || version.contains("$") || version.contains("-")) {
            return null;
        }
        String[] parts = version.trim().split("\\.");
        if (parts.length != 4) {
            return null;
        }
        int[] segments = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!parts[i].matches("\\d{1,6}")) {
                return null;
            }
            segments[i] = Integer.parseInt(parts[i]);
        }
        return segments;
    }

    private static boolean is4(int[] v, int a, int b, int c, int d) {
        return v[0] == a && v[1] == b && v[2] == c && v[3] == d;
    }

    private static int compare4(int[] v, int a, int b, int c, int d) {
        int[] target = {a, b, c, d};
        for (int i = 0; i < 4; i++) {
            if (v[i] != target[i]) {
                return Integer.compare(v[i], target[i]);
            }
        }
        return 0;
    }

    private static String render(int[] v) {
        return v[0] + "." + v[1] + "." + v[2] + "." + v[3];
    }
}
