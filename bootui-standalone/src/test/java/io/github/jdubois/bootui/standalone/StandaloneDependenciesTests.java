package io.github.jdubois.bootui.standalone;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.jdubois.bootui.core.dto.DependencyCoverageDto;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StandaloneDependenciesTests {
    private static final String POM = "META-INF/maven/org.example/widget/pom.properties";
    private static final String WIDGET = "groupId=org.example\nartifactId=widget\nversion=1.0\n";
    private static final String SBOM = "META-INF/sbom/application.cdx.json";

    @TempDir
    Path root;

    @Test
    void snapshotsOnlyOnFirstReadAndCountsArchivesSeparatelyFromCoordinates() throws IOException {
        Path first = jar("renamed.jar", Map.of(POM, WIDGET));
        Path second = jar("another.jar", Map.of(POM, WIDGET));
        Path agent = jar(
                "agent.jar",
                Map.of(
                        "META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\r\nBootUI-Agent-Protocol: 1\r\n\r\n",
                        POM,
                        WIDGET.replace("1.0", "9.0")));
        var reads = new AtomicInteger();
        var inventory = new StandaloneDependencies(() -> {
            reads.incrementAndGet();
            return path(first, first, second, agent);
        });
        assertThat(reads.get()).isZero();
        var report = inventory.report();
        assertThat(inventory.report()).isSameAs(report);
        assertThat(reads.get()).isOne();
        assertThat(report.coverage()).isEqualTo(DependencyCoverageDto.complete(2));
        assertThat(report.dependencies())
                .extracting(DependencyDto::packageName, DependencyDto::version, DependencyDto::source)
                .containsExactly(tuple("org.example:widget", "1.0", "Maven metadata"));
        assertThat(report.scanningEnabled()).isFalse();
        assertThat(report.status()).isEqualTo("DISABLED");
        assertThat(report.scan().packagesScanned()).isZero();
        assertThat(report.scan().scannedAt()).isNull();
        assertThat(report.evidence().usable()).isFalse();
        assertThat(report.runtimeReach().available()).isFalse();
        assertThat(report.runtimeReach().unavailableReason()).isNotBlank();
        assertThat(report.dependencies().get(0).runtimeReach()).isNull();
    }

    @Test
    void distinguishesSharedRuntimeCoordinatesWithoutClaimingApplicationLibrariesInIsolatedLaunches()
            throws IOException {
        Path engine = jar(
                "renamed.jar", Map.of(POM, "groupId=com.julien-dubois.bootui\nartifactId=bootui-engine\nversion=1"));
        Path shared = jar("logging.jar", Map.of(POM, "groupId=org.slf4j\nartifactId=slf4j-api\nversion=2"));
        Path app = jar("bootui-ui.jar", Map.of(POM, WIDGET.replace("widget", "slf4j-api")));
        Path unknown = jar("micrometer-core-1.jar", Map.of("Library.class", "not bytecode"));

        var report = new StandaloneDependencies(() -> path(engine, shared, app, unknown), false).report();
        assertThat(report.dependencies())
                .extracting(DependencyDto::packageName, DependencyDto::source)
                .containsExactlyInAnyOrder(
                        tuple("com.julien-dubois.bootui:bootui-engine", "BootUI module (Maven metadata)"),
                        tuple("org.slf4j:slf4j-api", "BootUI runtime library (Maven metadata)"),
                        tuple("org.example:slf4j-api", "Maven metadata"));
        assertThat(report.coverage().archivesIdentified()).isEqualTo(3);
        assertThat(report.coverage().unidentifiedArchives()).containsExactly("micrometer-core-1.jar");
        assertThat(report.scan().message()).contains("Unidentified JARs may also belong to BootUI");

        var isolated = new StandaloneDependencies(() -> path(shared, app), true).report();
        assertThat(isolated.dependencies()).extracting(DependencyDto::source).containsOnly("Maven metadata");
        assertThat(isolated.scan().message()).contains("BootUI runs separately");
    }

    @Test
    void distinguishesAnEmptyLaunchClasspathDirectoryFromAnUnreadableEntry() {
        var empty = new StandaloneDependencies(root::toString, true).report();
        assertThat(empty.dependencies()).isEmpty();
        assertThat(empty.coverage()).isEqualTo(DependencyCoverageDto.complete(0));
        var missing = new StandaloneDependencies(() -> root.resolve("missing").toString(), true).report();
        assertThat(missing.coverage()).isEqualTo(DependencyCoverageDto.unavailable());
    }

    @Test
    void doesNotGuessCoordinatesOrExposePrivatePathsAndMalformedInput() throws IOException {
        Path good = jar("good.jar", Map.of(POM, WIDGET));
        Path unknown = jar("library-1.0.jar", Map.of("Library.class", "not bytecode"));
        Path invalid = jar("invalid.jar", Map.of(POM, WIDGET.replace("1.0", "/private/build")));
        Path oversized = jar("large.jar", Map.of(POM, WIDGET + "#".repeat(20_000)));
        Path corrupt = Files.writeString(root.resolve("corrupt.jar"), "private contents");
        var report = new StandaloneDependencies(() -> path(good, unknown, invalid, oversized, corrupt)).report();

        assertThat(report.total()).isOne();
        assertThat(report.coverage().status()).isEqualTo(DependencyCoverageDto.INCOMPLETE);
        assertThat(report.coverage().archivesFound()).isEqualTo(5);
        assertThat(report.coverage().archivesIdentified()).isOne();
        assertThat(report.coverage().archivesUnidentified()).isEqualTo(4);
        assertThat(report.coverage().unidentifiedArchives())
                .containsExactly("library-1.0.jar", "invalid.jar", "large.jar", "corrupt.jar");
        assertThat(new String(StandaloneJson.encode(report), UTF_8))
                .doesNotContain(root.getFileName().toString(), "private", "not bytecode");
    }

    @Test
    void mergesExplodedAndPackagedMetadataWithoutTreatingAnSbomAsAnArchiveCensus() throws IOException {
        resource(POM, WIDGET.replace("1.0", "3.0"));
        resource(SBOM, """
                {"bomFormat":"CycloneDX","components":[
                  {"purl":"pkg:maven/org.example/widget@1.0"},
                  {"purl":"pkg:maven/org.example/widget@1.0"},
                  {"purl":"pkg:maven/org.example/widget@2.0","components":[
                    {"purl":"pkg:maven/org.example/core@1%2Bbuild?repository_url=https://private.example"}]},
                  {"scope":"excluded","components":[{"purl":"pkg:maven/org.example/excluded@1"}]},
                  {"purl":"pkg:maven/org.example/test@1","properties":[{"name":"cdx:maven:package:test","value":"true"}]}
                ]}
                """);
        var exploded = new StandaloneDependencies(root::toString).report();
        assertThat(exploded.coverage()).isEqualTo(DependencyCoverageDto.unavailable());
        assertThat(exploded.dependencies())
                .extracting(DependencyDto::packageName, DependencyDto::version)
                .containsExactly(
                        tuple("org.example:core", "1+build"),
                        tuple("org.example:widget", "1.0"),
                        tuple("org.example:widget", "2.0"),
                        tuple("org.example:widget", "3.0"));
        assertThat(new String(StandaloneJson.encode(exploded), UTF_8)).doesNotContain("private.example");

        Path archive = jar("application.jar", Map.of("META-INF/sbom/bom.json", """
                {"bomFormat":"CycloneDX","components":[{"purl":"pkg:maven/org.example/packaged@1"}]}
                """));
        var combined = new StandaloneDependencies(() -> path(root, archive)).report();
        assertThat(combined.total()).isEqualTo(5);
        assertThat(combined.coverage().unidentifiedArchives()).containsExactly("application.jar");
    }

    @Test
    void unrecognizedOrDuplicateSbomMetadataDoesNotSilentlyProduceCompleteCoverage() throws IOException {
        Path good = jar("good.jar", Map.of(POM, WIDGET));
        resource(SBOM, """
                {"components":[],"components":[{"purl":"pkg:maven/org.example/rejected@1"}]}
                """);
        resource("META-INF/sbom/bom.json", """
                {"components":[{"name":"no Maven identity"},{"purl":"pkg:maven/org.example/accepted@2"}]}
                """);
        var report = new StandaloneDependencies(() -> path(good, root)).report();
        assertThat(report.dependencies()).extracting(DependencyDto::artifactId).containsExactly("accepted", "widget");
        assertThat(report.coverage().status()).isEqualTo(DependencyCoverageDto.UNAVAILABLE);
        assertThat(report.scan().message()).contains("unrecognized");
    }

    @Test
    void doesNotFollowManifestClassPathsOrClaimCoverageOfIndirectLibraries() throws IOException {
        jar("indirect.jar", Map.of(POM, WIDGET.replace("1.0", "2.0")));
        Path launcher = jar(
                "launcher.jar",
                Map.of(
                        "META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\r\nClass-Path: indirect.jar\r\n\r\n",
                        POM,
                        WIDGET));
        var report = new StandaloneDependencies(launcher::toString).report();
        assertThat(report.dependencies()).extracting(DependencyDto::version).containsExactly("1.0");
        assertThat(report.coverage().status()).isEqualTo(DependencyCoverageDto.UNAVAILABLE);
    }

    @Test
    void stopsAtTheClasspathLimitWithoutClaimingFullCoverage() throws IOException {
        Path good = jar("good.jar", Map.of(POM, WIDGET));
        Path late = jar("late.jar", Map.of(POM, WIDGET.replace("1.0", "2.0")));
        String prefix = String.join(File.pathSeparator, Collections.nCopies(512, good.toString()));
        var report = new StandaloneDependencies(() -> prefix + File.pathSeparator + late).report();
        assertThat(report.dependencies()).extracting(DependencyDto::version).containsExactly("1.0");
        assertThat(report.coverage().status()).isEqualTo(DependencyCoverageDto.UNAVAILABLE);
        assertThat(report.scan().message()).contains("limit");
    }

    private static String path(Path... entries) {
        var path = new StringJoiner(File.pathSeparator);
        for (Path entry : entries) path.add(entry.toString());
        return path.toString();
    }

    private void resource(String name, String content) throws IOException {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Path jar(String name, Map<String, String> entries) throws IOException {
        Path file = root.resolve(name);
        try (var output = new JarOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                output.putNextEntry(new JarEntry(entry.getKey()));
                output.write(entry.getValue().getBytes(UTF_8));
                output.closeEntry();
            }
        }
        return file;
    }
}
