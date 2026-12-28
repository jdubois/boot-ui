package io.github.jdubois.bootui.engine.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Metadata-only selection. Reading a manifest must never open the project's build files. */
public enum BuildTool {
    MAVEN("Maven", MavenWorkspace.ROOT, "BOOTUI_RUN_MAVEN_PROJECT", "pom.xml"),
    GRADLE(
            "Gradle",
            "BOOTUI_GRADLE_ROOT",
            "BOOTUI_RUN_GRADLE_PROJECT",
            "build.gradle",
            "build.gradle.kts",
            "settings.gradle",
            "settings.gradle.kts");

    static final String CHOICE = "BOOTUI_BUILD_TOOL";
    public static final String NO_PROJECT =
            "No Maven or Gradle project detected. Start in the application module or set BOOTUI_MAVEN_ROOT or BOOTUI_GRADLE_ROOT and restart.";
    final String title;
    final String rootKey;
    final String launchKey;
    private final List<String> markers;

    BuildTool(String title, String rootKey, String launchKey, String... markers) {
        this.title = title;
        this.rootKey = rootKey;
        this.launchKey = launchKey;
        this.markers = List.of(markers);
    }

    public record Selection(BuildTool tool, Path directory, boolean pinned, String problem) {
        private static Selection rejected(String problem) {
            return new Selection(null, null, false, problem);
        }
    }

    public static Selection detect(Path directory, Map<String, String> environment) {
        BuildTool selected =
                switch (environment.getOrDefault(CHOICE, "")) {
                    case "maven" -> MAVEN;
                    case "gradle" -> GRADLE;
                    default -> null;
                };
        if (selected == null && environment.containsKey(CHOICE))
            return Selection.rejected("Set BOOTUI_BUILD_TOOL to maven or gradle, or unset it and restart.");
        BuildTool pinned = null;
        for (var tool : values()) {
            if (!environment.containsKey(tool.rootKey)) continue;
            if (selected != null && selected != tool)
                return Selection.rejected(
                        "Conflicting build settings. Set only one of BOOTUI_MAVEN_ROOT and BOOTUI_GRADLE_ROOT and match BOOTUI_BUILD_TOOL.");
            pinned = selected = tool;
        }
        if (pinned != null) {
            directory = absolute(environment.get(pinned.rootKey));
            if (directory == null || pinned.file(directory) == null)
                return Selection.rejected(
                        pinned.rootKey + " must be an absolute directory containing a readable, non-linked "
                                + pinned.title + " build file. Correct or unset it and restart.");
        } else if (environment.containsKey("BOOTUI_RUN_DIRECTORY")) {
            BuildTool launch = null;
            for (var tool : values()) {
                if (!environment.containsKey(tool.launchKey)) continue;
                if (launch != null) return Selection.rejected("Conflicting launch directories. Restart bootui run.");
                launch = tool;
                directory = absolute(environment.get(tool.launchKey));
                if (directory == null) return Selection.rejected("Invalid launch directory. Restart bootui run.");
            }
            if (selected == null) selected = launch;
        }
        directory = directory.toAbsolutePath().normalize();
        if (selected == null) {
            boolean maven = MAVEN.present(directory);
            boolean gradle = GRADLE.present(directory);
            if (maven && gradle)
                return Selection.rejected(
                        "Both Maven and Gradle builds are present. Set BOOTUI_BUILD_TOOL=maven or gradle (not both), or set BOOTUI_MAVEN_ROOT or BOOTUI_GRADLE_ROOT and restart.");
            if (!maven && !gradle) return Selection.rejected(NO_PROJECT);
            selected = maven ? MAVEN : GRADLE;
        }
        if (selected.file(directory) == null)
            return Selection.rejected("No readable, non-linked " + selected.title + " build file. Check "
                    + selected.rootKey + " and the project directory.");
        return new Selection(selected, directory, pinned != null, null);
    }

    private static Path absolute(String value) {
        try {
            Path path = Path.of(value);
            return path.isAbsolute() ? path.normalize() : null;
        } catch (InvalidPathException invalid) {
            return null;
        }
    }

    private boolean present(Path directory) {
        return markers.stream().anyMatch(name -> Files.exists(directory.resolve(name), LinkOption.NOFOLLOW_LINKS));
    }

    String file(Path directory) {
        if (Files.isSymbolicLink(directory)) return null;
        for (String name : markers) {
            Path file = directory.resolve(name);
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.isReadable(file)) return name;
        }
        return null;
    }

    List<String> ruleIds() {
        BuildRule[] rules = this == MAVEN ? MavenDoctorRules.values() : GradleDoctorRules.values();
        return Arrays.stream(rules).map(BuildRule::id).toList();
    }

    BuildDoctor scan(Path root, String notice) throws IOException {
        return this == MAVEN ? MavenDoctorScanner.scan(root) : GradleDoctorScanner.scan(root, notice);
    }
}
