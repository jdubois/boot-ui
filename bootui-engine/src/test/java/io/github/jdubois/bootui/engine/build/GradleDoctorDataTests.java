package io.github.jdubois.bootui.engine.build;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GradleDoctorDataTests {
    private static final String WRAPPER = "gradle/wrapper/gradle-wrapper.properties";
    private static final String WORKFLOW = ".github/workflows/build.yml";
    private static final String METADATA = "gradle/verification-metadata.xml";
    private static final String CATALOG = "gradle/libs.versions.toml";

    @TempDir
    Path root;

    @BeforeEach
    void project() throws IOException {
        write("build.gradle.kts", "");
    }

    private void write(String file, String text) throws IOException {
        Path path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private static BuildDoctor.Result rule(BuildDoctor report, String id) {
        return report.rules().stream()
                .filter(result -> result.rule().id().equals("BUILD-" + id))
                .findFirst()
                .orElseThrow();
    }

    private static void status(BuildDoctor report, String status, String... ids) {
        for (String id : ids) assertThat(rule(report, id).status()).as(id).isEqualTo(status);
    }

    @Test
    void wrapperRequiresBootstrapFilesAndALowercasePinAndDoesNotExposeUrls() throws IOException {
        write("gradlew", "");
        status(GradleDoctorScanner.scan(root), "VIOLATION", "WRAPPER-001");
        write(WRAPPER, """
                distributionUrl=https\\://private:do-not-print@example.org/gradle-9.0.0-all.zip
                distributionSha256Sum=%s
                """.formatted("A".repeat(64)));
        var report = GradleDoctorScanner.scan(root);
        status(report, "VIOLATION", "WRAPPER-001", "WRAPPER-002", "WRAPPER-004", "WRAPPER-101");
        status(report, "SKIPPED", "WRAPPER-003");
        assertThat(report.toString()).doesNotContain("do-not-print", "example.org");
        write("gradle/wrapper/gradle-wrapper.jar", "");
        write(WRAPPER, "#distributionUrl=http://ignored\n");
        status(GradleDoctorScanner.scan(root), "VIOLATION", "WRAPPER-001");
        write(
                WRAPPER,
                "distributionUrl=https\\://example.org/gradle-8.12-bin.zip\ndistributionSha256Sum=" + "a".repeat(64));
        status(GradleDoctorScanner.scan(root), "PASSED", "WRAPPER-001", "WRAPPER-002", "WRAPPER-004", "WRAPPER-101");
        write(WRAPPER, "distributionUrl=${customDistribution}");
        status(GradleDoctorScanner.scan(root), "SKIPPED", "WRAPPER-004", "WRAPPER-101");
    }

    @Test
    void onlyLiteralGradleWorkflowStepsCountAndChecksDoNotCrossJobs() throws IOException {
        write(WRAPPER, "distributionUrl=http://example.org/gradle-9.0.0-bin.zip");
        write(WORKFLOW, """
                jobs:
                  first:
                    steps:
                      - uses: gradle/actions/setup-gradle@v4
                      - run: ./gradlew publish --no-build-cache
                  second:
                    steps:
                      # - uses: gradle/actions/wrapper-validation@v4
                      - uses: gradle/actions/setup-gradle@v3
                      - run: |
                          echo './gradlew -c other'
                          ./gradlew -b other :app:publish
                """);
        var report = GradleDoctorScanner.scan(root);
        status(report, "VIOLATION", "WRAPPER-003", "WRAPPER-004", "MODEL-101");
        status(report, "TIP", "CACHE-103");
        for (String id : new String[] {"WRAPPER-003", "MODEL-101", "CACHE-103"}) {
            assertThat(rule(report, id).details()).singleElement().asString().contains(WORKFLOW + ":12:");
        }
        write(WRAPPER, "distributionUrl=https://example.org/gradle-8.14-bin.zip");
        write(WORKFLOW, """
                - uses: gradle/actions/wrapper-validation@v4
                - run: ./gradlew -c settings.gradle publish --build-cache
                """);
        report = GradleDoctorScanner.scan(root);
        status(report, "PASSED", "WRAPPER-003");
        status(report, "TIP", "CACHE-103");
        status(report, "VIOLATION", "MODEL-103");
        status(report, "SKIPPED", "MODEL-101");
        write(WORKFLOW, """
                - uses: gradle/actions/setup-gradle@v5
                - run: ./gradlew publish --no-build-cache # -c --build-cache
                """);
        status(GradleDoctorScanner.scan(root), "PASSED", "WRAPPER-003", "CACHE-103");
    }

    @Test
    void wrapperValidationRequiresAnEffectiveActionStep() throws IOException {
        write(WORKFLOW, """
                steps:
                  - uses: gradle/actions/setup-gradle@v4
                    with:
                      validate-wrappers: 'false'
                  - run: ./gradlew check
                """);
        status(GradleDoctorScanner.scan(root), "VIOLATION", "WRAPPER-003");
        write(WORKFLOW, """
                steps:
                  - name: Set up
                    with:
                      validate-wrappers: ${{ inputs.validate }}
                    uses: gradle/actions/setup-gradle@v4
                  - run: ./gradlew check
                """);
        status(GradleDoctorScanner.scan(root), "SKIPPED", "WRAPPER-003");
        write(WORKFLOW, """
                steps:
                  - if: github.event_name == 'push'
                    uses: gradle/actions/wrapper-validation@v4
                  - run: ./gradlew check
                """);
        status(GradleDoctorScanner.scan(root), "SKIPPED", "WRAPPER-003");
    }

    @Test
    void acceptsPropertiesEncodedLikeJavaPropertiesInputStreams() throws IOException {
        Files.writeString(
                root.resolve("gradle.properties"),
                "# caf\u00e9\norg.gradle.debug=true",
                java.nio.charset.StandardCharsets.ISO_8859_1);
        status(GradleDoctorScanner.scan(root), "VIOLATION", "CONFIG-103");
    }

    @Test
    void propertiesKeepLocationsAndRedactCredentialsAcrossSubprojects() throws IOException {
        write("settings.gradle.kts", "include(\":app\")");
        write("app/gradle.properties", "apiToken: should-stay-local");
        write(WRAPPER, "distributionUrl=https://example.org/gradle-9.0.0-bin.zip");
        write("gradle.properties", """
                ! ignoredPassword=ignored
                systemProp.gradle.wrapperPassword=private-value
                org.gradle.unsafe.configuration-cache.problems: warn
                org.gradle.debug true
                org.gradle.daemon=false
                org.gradle.jvmargs=-XX:+UseG1GC \\
                     -Xmx256m
                org.gradle.cache.cleanup=false
                org.gradle.dependency.verification=lenient
                """);
        var report = GradleDoctorScanner.scan(root);
        status(
                report,
                "VIOLATION",
                "WRAPPER-004",
                "CONFIG-101",
                "CONFIG-102",
                "CONFIG-103",
                "CONFIG-104",
                "CONFIG-105",
                "CONFIG-106",
                "CONFIG-107",
                "SPEED-101",
                "MODEL-101",
                "SUPPLY-005");
        status(report, "TIP", "REACTOR-001", "SPEED-004", "CACHE-005", "SPEED-102");
        assertThat(report.toString()).doesNotContain("private-value", "should-stay-local");
        assertThat(rule(report, "CONFIG-104").details())
                .hasSize(2)
                .anyMatch(detail -> detail.contains("app/gradle.properties:1:"));
        assertThat(rule(report, "CONFIG-107").details())
                .singleElement()
                .asString()
                .contains("gradle.properties:6:");
    }

    @Test
    void validSettingsAndPlaceholdersAreNotFindings() throws IOException {
        write("settings.gradle", "include 'app'");
        write("app/build.gradle", "");
        write("gradle.properties", """
                # org.gradle.unsafe.configuration-cache=true
                # org.gradle.cache.cleanup=false
                org.gradle.configuration-cache.problems=fail
                org.gradle.configuration-cache=true
                org.gradle.caching=false
                org.gradle.parallel=true
                org.gradle.debug=false
                org.gradle.daemon=true
                org.gradle.jvmargs=-Xmx524288k -Dfile.encoding=UTF-8
                org.gradle.dependency.verification=strict
                """);
        var report = GradleDoctorScanner.scan(root);
        status(
                report,
                "PASSED",
                "CONFIG-101",
                "CONFIG-102",
                "CONFIG-103",
                "CONFIG-104",
                "CONFIG-105",
                "CONFIG-106",
                "CONFIG-107",
                "SPEED-004",
                "SPEED-101",
                "SPEED-102",
                "CACHE-005",
                "SUPPLY-005");
        write("gradle.properties", """
                repoSecretKey=${environment}
                org.gradle.debug=${debug}
                org.gradle.jvmargs=${args}
                org.gradle.daemon=${daemon}
                org.gradle.dependency.verification=${mode}
                """);
        report = GradleDoctorScanner.scan(root);
        status(report, "SKIPPED", "CONFIG-103", "CONFIG-104", "CONFIG-106", "CONFIG-107", "SPEED-101", "SUPPLY-005");
        assertThat(report.limitations()).isNotEmpty();
    }

    @Test
    void metadataChecksAreScopedToOneArtifactOrKeyAndGeneratedEntriesAreCountedOnce() throws IOException {
        status(GradleDoctorScanner.scan(root), "TIP", "SUPPLY-001");
        write(METADATA, """
                <verification-metadata xmlns="https://schema.gradle.org/dependency-verification">
                  <configuration>
                    <verify-metadata>false</verify-metadata>
                    <trusted-artifacts><trust group=".*" regex="true"/><trust group="org.example"/></trusted-artifacts>
                    <trusted-keys><trusted-key id="not-disclosed"/><trusted-key group="org.example"/></trusted-keys>
                  </configuration>
                  <components><component>
                    <artifact><md5 origin="Generated by Gradle"/></artifact>
                    <artifact><sha1/><sha512 origin="Generated by Gradle"/></artifact>
                    <artifact><pgp/><sha1/></artifact>
                  </component></components>
                </verification-metadata>
                """);
        var report = GradleDoctorScanner.scan(root);
        status(report, "PASSED", "SUPPLY-001");
        status(report, "VIOLATION", "SUPPLY-002", "SUPPLY-003", "SUPPLY-004", "SUPPLY-009");
        status(report, "TIP", "SUPPLY-008");
        for (String id : new String[] {"SUPPLY-003", "SUPPLY-004", "SUPPLY-009"}) {
            assertThat(rule(report, id).details()).hasSize(1);
        }
        assertThat(rule(report, "SUPPLY-008").details())
                .singleElement()
                .asString()
                .endsWith("2");
        assertThat(report.toString()).doesNotContain("not-disclosed");
        write(METADATA, """
                <verification-metadata>
                  <!-- <verify-metadata>false</verify-metadata><trust/><trusted-key/> -->
                  <verify-metadata>true</verify-metadata>
                  <trust group="org.example" name=".*" regex="true"/>
                  <trusted-key><trusting group="org.example"/></trusted-key>
                  <artifact><sha1/><sha256/></artifact>
                </verification-metadata>
                """);
        status(
                GradleDoctorScanner.scan(root),
                "PASSED",
                "SUPPLY-002",
                "SUPPLY-003",
                "SUPPLY-004",
                "SUPPLY-008",
                "SUPPLY-009");
    }

    @Test
    void malformedOrOverNestedMetadataFailsClosed() throws IOException {
        for (String text : new String[] {
            "<!DOCTYPE verification-metadata><verification-metadata/>",
            "<verification-metadata>" + "<x>".repeat(65) + "</x>".repeat(65) + "</verification-metadata>",
            "<verification-metadata><broken>"
        }) {
            write(METADATA, text);
            assertThatThrownBy(() -> GradleDoctorScanner.scan(root)).isInstanceOf(IOException.class);
        }
    }

    @Test
    void catchesBroadTrustEvenWhenTheSameKeyHasAnotherScopedEntry() throws IOException {
        write(METADATA, """
                <verification-metadata>
                  <trusted-key><trusting group="org.example"/><trusting group="^.*$" regex="true"/></trusted-key>
                  <trust version="1.0"/>
                  <verify-metadata>${verify}</verify-metadata>
                </verification-metadata>
                """);
        var report = GradleDoctorScanner.scan(root);
        status(report, "VIOLATION", "SUPPLY-004", "SUPPLY-009");
        status(report, "SKIPPED", "SUPPLY-002");
    }

    @Test
    void distinguishesQuarkusDataFromCommentedOrUnrelatedVersions() throws IOException {
        write("build.gradle.kts", """
                dependencies {
                    implementation(enforcedPlatform("org.springframework.boot:spring-boot-dependencies:3.5.1"))
                }
                """);
        write("gradle.properties", "# quarkusPluginVersion=3.0.0");
        status(GradleDoctorScanner.scan(root), "VIOLATION", "FRAMEWORK-005");
        write("gradle.properties", "quarkusPlatformGroupId=io.quarkus.platform");
        status(GradleDoctorScanner.scan(root), "SKIPPED", "FRAMEWORK-005");
        write("gradle.properties", "");
        write(CATALOG, "[plugins]\nquarkus = { id = 'io.quarkus', version = '3.0.0' }");
        status(GradleDoctorScanner.scan(root), "VIOLATION", "FRAMEWORK-005");
        write("build.gradle.kts", """
                plugins { alias(libs.plugins.quarkus) }
                dependencies {
                    implementation(enforcedPlatform("org.springframework.boot:spring-boot-dependencies:3.5.1"))
                }
                """);
        status(GradleDoctorScanner.scan(root), "SKIPPED", "FRAMEWORK-005");
    }

    @Test
    void catalogVersionsResolveAcrossSectionsBeforeLockChecks() throws IOException {
        write(CATALOG, """
                [plugins]
                boot-app = { id = "org.springframework.boot", version.ref = "boot" }
                tool = "org.example:latest.release"
                [libraries]
                util = { group = 'org.example', name = 'util', version.ref = 'util' }
                snapshot = "org.example:snapshot:3.0-SNAPSHOT"
                [versions]
                boot = '4.0.0'
                util = '1.+'
                """);
        write(WRAPPER, "distributionUrl=https://example.org/gradle-8.13-bin.zip");
        write("build.gradle.kts", """
                plugins { alias(libs.plugins.boot.app) }
                dependencyLocking { lockAllConfigurations() }
                """);
        var report = GradleDoctorScanner.scan(root);
        status(report, "VIOLATION", "FRAMEWORK-001", "SUPPLY-006", "SUPPLY-007", "MODEL-002");
        assertThat(rule(report, "MODEL-002").details()).hasSize(2);
        write("gradle.lockfile", "");
        report = GradleDoctorScanner.scan(root);
        status(report, "PASSED", "SUPPLY-006", "MODEL-002");
        status(report, "VIOLATION", "SUPPLY-007");
        write(CATALOG, """
                [plugins]
                boot-app = 'org.springframework.boot:3.3.13'
                [libraries]
                # old = 'org.example:old:+'
                dep = { module = "org.example:dep", version = { strictly = "1.2" } }
                """);
        status(GradleDoctorScanner.scan(root), "PASSED", "FRAMEWORK-001", "MODEL-002", "SUPPLY-007");
        write(CATALOG, "[libraries]\nmissing = {module = 'x:y', version.ref = 'missing'}");
        status(GradleDoctorScanner.scan(root), "SKIPPED", "MODEL-002");
    }

    @Test
    void requirementsUseTheBootLineAndGradleMajorWithoutGuessingFutureVersions() throws IOException {
        assertThat(GradleDoctorData.floor("3.0.13", 7)).isEqualTo(new GradleDoctorModel.Floor("7.5", 17));
        assertThat(GradleDoctorData.floor("3.4.1", 7)).isEqualTo(new GradleDoctorModel.Floor("7.6.4", 17));
        assertThat(GradleDoctorData.floor("3.5.1", 8)).isEqualTo(new GradleDoctorModel.Floor("8.4", 17));
        assertThat(GradleDoctorData.floor("4.2.0", 8)).isEqualTo(new GradleDoctorModel.Floor("8.14", 17));
        assertThat(GradleDoctorData.floor("4.3.0", 9)).isNull();
        assertThat(GradleDoctorData.floor("3.5.+", 8)).isNull();
        write("build.gradle.kts", "plugins { id(\"org.springframework.boot\") version \"3.5.1\" }");
        write(WRAPPER, "distributionUrl=https://example.org/gradle-8.3-bin.zip");
        status(GradleDoctorScanner.scan(root), "VIOLATION", "FRAMEWORK-001");
        write(WRAPPER, "distributionUrl=https://example.org/gradle-8.4-bin.zip");
        status(GradleDoctorScanner.scan(root), "PASSED", "FRAMEWORK-001");
    }
}
