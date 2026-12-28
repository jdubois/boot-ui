package io.github.jdubois.bootui.engine.build;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.core.dto.BuildRuleResultDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.mcp.McpScanSummaries;
import io.github.jdubois.bootui.engine.panel.BuildPanelPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GradleWorkspaceTests {
    @TempDir
    Path root;

    @Test
    void mixedCheckoutRequiresOneConsistentChoice() throws IOException {
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("settings.gradle.kts"), "rootProject.name = \"app\"");
        assertThat(new BuildService(root, Map.of()).unavailableReason()).contains("BOOTUI_BUILD_TOOL");
        for (var invalid : List.of(
                Map.of("BOOTUI_BUILD_TOOL", "auto"),
                Map.of("BOOTUI_GRADLE_ROOT", "."),
                Map.of("BOOTUI_GRADLE_ROOT", root.toString(), "BOOTUI_MAVEN_ROOT", root.toString()),
                Map.of("BOOTUI_BUILD_TOOL", "maven", "BOOTUI_GRADLE_ROOT", root.toString()))) {
            assertThat(new BuildService(root, invalid).available()).isFalse();
        }
        var gradle = new BuildService(root, Map.of("BOOTUI_GRADLE_ROOT", root.toString()));
        assertThat(gradle.available()).isTrue();
        assertThat(gradle.advisorTitle()).isEqualTo("Gradle Build");
        assertThat(gradle.dashboardAvailable()).isFalse();
        assertThatThrownBy(() -> BuildPanelPolicy.requireDashboard(gradle))
                .isInstanceOf(AdvisorViolationException.class)
                .hasMessageContaining("Maven Dashboard");
        var workspace = gradle.lastReport().workspace();
        assertThat(workspace.buildFile()).isEqualTo("BOOTUI_GRADLE_ROOT/settings.gradle.kts");
        assertThat(workspace.pom()).isNull();
        assertThat(workspace.historyId()).isNull();
        assertThat(workspace.toString()).doesNotContain(root.toString());
        var maven = new BuildService(root, Map.of("BOOTUI_BUILD_TOOL", "maven"));
        assertThat(maven.dashboardAvailable()).isTrue();
        assertThat(maven.report().workspace().buildFile()).isEqualTo("pom.xml");
    }

    @ParameterizedTest
    @ValueSource(strings = {".gradle", ".gradle.kts"})
    void launchFollowsLiteralIncludesAndDetachesStalePages(String extension) throws IOException {
        Path child = Files.createDirectories(root.resolve("apps/service"));
        Files.writeString(child.resolve("build" + extension), "");
        Path settings = root.resolve("settings" + extension);
        Files.writeString(settings, "include(\":apps:service\")");
        Files.writeString(root.resolve("gradle.properties"), "service.password=privatevalue");
        var service = new BuildService(
                root.resolve("target"),
                Map.of("BOOTUI_RUN_DIRECTORY", "launch", "BOOTUI_RUN_GRADLE_PROJECT", child.toString()));
        assertThat(service.lastReport().scan().status()).isEqualTo("NOT_SCANNED");
        var scan = service.scan();
        assertThat(scan.workspace().checkoutId()).isEqualTo(MavenWorkspace.checkoutId(root));
        assertThat(scan.workspace().tool()).isEqualTo("GRADLE");
        assertThat(scan.scan().analyzer()).isEqualTo("Gradle");
        assertThat(scan.rules()).hasSize(61);
        assertThat(scan.rules()).filteredOn(BuildRuleResultDto::heuristic).hasSize(16);
        assertThat(scan.toString()).doesNotContain("privatevalue");
        String id = scan.violationDetails().scanId();
        assertThat(service.ruleViolations("BUILD-CONFIG-104", id, 0, 1).violations())
                .hasSize(1);
        assertThat(service.applyDismissals(scan, Set.of("BUILD-CONFIG-104")).violationsFound())
                .isEqualTo(scan.violationsFound() - 1);
        Files.writeString(settings, "// include(\":apps:service\")");
        assertThat(service.lastReport().workspace().checkoutId()).isEqualTo(MavenWorkspace.checkoutId(child));
        assertThat(service.lastReport().scan().status()).isEqualTo("NOT_SCANNED");
        assertThatThrownBy(() -> service.ruleViolations("BUILD-CONFIG-104", id, 0, 1))
                .isInstanceOf(AdvisorViolationException.class);
        Files.writeString(settings, "include(\":apps:service\")");
        Files.createDirectory(child.resolve(".git"));
        assertThat(service.lastReport().workspace().checkoutId()).isEqualTo(MavenWorkspace.checkoutId(child));
    }

    @Test
    void uncertainAncestorSettingsKeepLocalFindingsButDoNotInventRootChecks() throws IOException {
        Path app = Files.createDirectories(root.resolve("modules/app"));
        Files.writeString(
                app.resolve("build.gradle"), "repositories { mavenCentral() }\ntest { ignoreFailures = true }");
        for (String declaration : List.of(
                "file('modules').eachDir { include \"modules:${it.name}\" }",
                "include ':app'\nproject(':app').projectDir = file('modules/app')",
                "include ':modules:app'\nproject(':modules:app').buildFileName = 'other.gradle'")) {
            Files.writeString(root.resolve("settings.gradle"), declaration);
            var report = new BuildService(app, Map.of()).scan();
            assertThat(report.scan().status()).isEqualTo("PARTIAL");
            assertThat(report.evidence().limitations())
                    .contains(report.workspace().notice());
            assertThat(report.results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-TEST-001");
            assertThat(report.rules())
                    .filteredOn(rule -> Set.of(
                                    "BUILD-STRUCTURE-004",
                                    "BUILD-REPOSITORY-104",
                                    "BUILD-SUPPLY-001",
                                    "BUILD-CACHE-005")
                            .contains(rule.id()))
                    .hasSize(4)
                    .allMatch(rule -> rule.status().equals("SKIPPED"));
        }
    }

    @Test
    void compactScanDistinguishesHeuristicsFromLiteralFindings() throws IOException {
        Files.writeString(root.resolve("build.gradle"), """
                allprojects { }
                test { ignoreFailures = true }
                """);
        var report = new BuildService(root, Map.of()).scan();
        var summary = McpScanSummaries.buildAdvisor(report);
        assertThat(summary.get("topFindings"))
                .isEqualTo(report.results().stream()
                        .map(row -> new McpScanSummaries.GradleFinding(
                                row.id(),
                                row.name(),
                                row.severity(),
                                row.violationCount(),
                                row.id().equals("BUILD-STRUCTURE-001")))
                        .toList());
        assertThat(report.results())
                .extracting(BuildRuleResultDto::id)
                .contains("BUILD-STRUCTURE-001", "BUILD-TEST-001");
    }

    @Test
    void nestedIncludesDiscoverAndCheckImplicitParentsExactlyOnce() throws IOException {
        Path parent = Files.createDirectories(root.resolve("services"));
        Files.createDirectory(parent.resolve("app"));
        Files.writeString(parent.resolve("build.gradle"), "test { ignoreFailures = true }");
        Files.writeString(root.resolve("settings.gradle"), "include ':services:app', 'services:app'");
        var report = new BuildService(parent, Map.of()).scan();
        assertThat(report.workspace().checkoutId()).isEqualTo(MavenWorkspace.checkoutId(root));
        assertThat(report.scan().message()).endsWith("checked: 3");
        assertThat(report.results())
                .filteredOn(row -> row.id().equals("BUILD-TEST-001"))
                .singleElement()
                .satisfies(row ->
                        assertThat(row.sampleViolations()).containsExactly("services/build.gradle:1: ignoreFailures"));
    }

    @Test
    void invalidInputsCannotBecomePassingScans() throws IOException {
        Path script = root.resolve("build.gradle");
        var service = new BuildService(root, Map.of());
        for (String input : List.of("\0", " ".repeat(1024 * 1024 + 1), "{".repeat(10000))) {
            Files.writeString(script, input);
            assertThat(service.available()).isTrue();
            assertThat(service.scan().scan().status()).isEqualTo("FAILED");
        }
        Files.writeString(script, "");
        Files.writeString(
                root.resolve("settings.gradle"),
                IntStream.range(0, 128)
                        .mapToObj(i -> "include(':child" + i + "')")
                        .collect(Collectors.joining("\n")));
        assertThat(service.scan().scan().status()).isEqualTo("FAILED");
        Files.delete(root.resolve("settings.gradle"));
        Path logic = Files.createDirectory(root.resolve("buildSrc"));
        for (int i = 0; i < 9; i++) Files.writeString(logic.resolve(i + ".kt"), " ".repeat(1024 * 1024));
        assertThat(service.scan().scan().status()).isEqualTo("FAILED");
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void linksInIntermediateInputDirectoriesAreNotFollowed() throws IOException {
        Files.writeString(root.resolve("build.gradle"), "");
        Files.createSymbolicLink(root.resolve("gradle"), root);
        assertThat(new BuildService(root, Map.of()).scan().scan().status()).isEqualTo("FAILED");
    }
}
