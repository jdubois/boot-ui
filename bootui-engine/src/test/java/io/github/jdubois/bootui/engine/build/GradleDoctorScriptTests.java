package io.github.jdubois.bootui.engine.build;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GradleDoctorScriptTests {
    @TempDir
    Path root;

    private void write(String path, String source) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private void wrapper(String version) throws IOException {
        write(
                "gradle/wrapper/gradle-wrapper.properties",
                "distributionUrl=https://services.gradle.org/distributions/gradle-" + version + "-bin.zip");
    }

    private BuildDoctor scan() throws IOException {
        return GradleDoctorScanner.scan(root);
    }

    private static BuildDoctor.Result result(BuildDoctor report, String id) {
        return report.rules().stream()
                .filter(r -> r.rule().id().equals("BUILD-" + id))
                .findFirst()
                .orElseThrow();
    }

    private static void status(BuildDoctor report, String expected, String... ids) {
        for (String id : ids) assertThat(result(report, id).status()).as(id).isEqualTo(expected);
    }

    @Test
    void followsOnlyLiteralDeclarationsAndHidesStringBodies() throws IOException {
        String source = """
                // include(":comment")
                /* excludes com/example/* */
                val text = "${someFunction("include(':not-a-module')")}"
                def re = /include(':slashy')/
                def dollar = $/include(":nested")/$
                def single = '''include(":single")'''
                val raw = \"""include(":raw")\"""
                include ':foo:bar', ':web'
                include(
                  "api", /* note */ ":lib",
                )
                include(":${prefix}")
                include(":prefix" + name)
                includeBuild("elsewhere")
                pluginManagement { includeBuild("build-logic") }
                """;
        var layout = GradleDoctorScript.layout(source, "settings.gradle");
        assertThat(layout.projects().keySet()).containsExactly("foo", "foo:bar", "web", "api", "lib");
        assertThat(layout.buildLogic()).isTrue();
        assertThat(GradleDoctorScript.layout("includeBuild(\"build-logic\" + suffix)", "settings.gradle.kts")
                        .buildLogic())
                .isFalse();
        assertThat(GradleDoctorScript.layout("/* /* nested */ include(\":hidden\") */", "settings.gradle.kts")
                        .projects())
                .isEmpty();
        assertThatThrownBy(() -> GradleDoctorScript.layout("{".repeat(65) + "}".repeat(65), "settings.gradle"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> GradleDoctorScript.layout("include('unterminated)", "settings.gradle"))
                .isInstanceOf(IOException.class);
    }

    @Test
    void missingProjectChecksUseLiteralLocationsNotComputedPathsOrComments() throws IOException {
        wrapper("9.0.0");
        write("settings.gradle.kts", """
                rootProject.name = "demo"
                // include(":unused")
                include(":absent")
                """);
        var report = scan();
        assertThat(result(report, "MODEL-101").details()).containsExactly("settings.gradle.kts:3: include");
        status(report, "PASSED", "STRUCTURE-004");
        status(report, "SKIPPED", "REACTOR-001");
        write("settings.gradle.kts", """
                rootProject.name = computedName
                include(":absent")
                project(":absent").projectDir = file("existing")
                """);
        write("build.gradle.kts", """
                // allprojects { afterEvaluate { } }
                val example = "repositories { flatDir { } }"
                """);
        report = scan();
        status(report, "SKIPPED", "MODEL-101", "STRUCTURE-004", "STRUCTURE-001", "STRUCTURE-002", "REPOSITORY-106");
        assertThat(report.limitations()).anyMatch(note -> note.contains("remapped"));
    }

    @Test
    void testsAndArchiveFlagsAreContextualAndComputedValuesAreNotPasses() throws IOException {
        wrapper("8.12");
        write("build.gradle.kts", """
                tasks.withType<Test>().configureEach {
                    ignoreFailures = true
                    enabled = false
                    forkEvery = 10L
                }
                tasks.withType<AbstractArchiveTask>().configureEach {
                    isPreserveFileTimestamps = true
                    isReproducibleFileOrder = false
                    useFileSystemPermissions()
                }
                """);
        var report = scan();
        status(report, "VIOLATION", "TEST-001", "TEST-002", "MODEL-005");
        status(report, "TIP", "TEST-005");
        assertThat(result(report, "MODEL-005").details()).hasSize(3);
        write("build.gradle.kts", """
                test {
                    ignoreFailures = true && ci
                    onlyIf { false || ci }
                    forkEvery = 1 + offset
                }
                jar { isReproducibleFileOrder = fromProject }
                """);
        status(scan(), "SKIPPED", "TEST-001", "TEST-002", "TEST-005", "MODEL-005");
        write("build.gradle.kts", """
                tasks.named("test") {
                    ignoreFailures = false
                    failOnNoDiscoveredTests = true
                    forkEvery = 11
                }
                publish { enabled = false; ignoreFailures = true }
                // jar { isPreserveFileTimestamps = true }
                """);
        report = scan();
        status(report, "PASSED", "TEST-001", "TEST-002", "TEST-005");
        status(report, "TIP", "MODEL-005");
    }

    @Test
    void taskNameSuffixesAndUnappliedPluginsDoNotEstablishTaskOrProjectTypes() throws IOException {
        wrapper("8.1");
        write("settings.gradle", """
                pluginManagement {
                    plugins {
                        id('io.quarkus') version '3.0.0'
                        id('java')
                        id('org.springframework.boot') version '4.2.0'
                    }
                }
                """);
        write("build.gradle", """
                plugins {
                    id 'java' apply false
                    id 'org.springframework.boot' version '4.2.0' apply false
                    id('io.quarkus').apply(false)
                }
                checkstyleAotTest.enabled = false
                checkFormatAotTest.enabled = false
                formatAotTest.enabled = false
                tasks.named('formatAotTest') { enabled = false }
                dependencies { implementation enforcedPlatform('org.springframework.boot:spring-boot-dependencies:4.2.0') }
                """);
        var report = scan();
        status(report, "SKIPPED", "TEST-002", "TOOLCHAIN-001", "FRAMEWORK-001");
        status(report, "VIOLATION", "FRAMEWORK-005");
        write("build.gradle", "tasks.register('aotTest', Test) { enabled = false }");
        status(scan(), "VIOLATION", "TEST-002");
    }

    @Test
    void groovyRepositoriesAndRemoteCachesDoNotShareCredentialsOrValues() throws IOException {
        write("build.gradle", """
                repositories {
                    mavenLocal()
                    flatDir { dirs 'libs' }
                    maven {
                        url = uri('http://example.org/protected')
                        credentials { password = 'private-literal' }
                    }
                }
                """);
        write("settings.gradle", """
                rootProject.name = 'app'
                buildCache {
                    local { push = false }
                    remote(HttpBuildCache) {
                        push = true
                        allowUntrustedServer = true
                        credentials { password = 'private-cache-value' }
                    }
                }
                """);
        var report = scan();
        status(
                report,
                "VIOLATION",
                "REPOSITORY-101",
                "REPOSITORY-102",
                "REPOSITORY-103",
                "REPOSITORY-104",
                "REPOSITORY-105",
                "REPOSITORY-106",
                "CACHE-003",
                "CACHE-101",
                "CACHE-102");
        assertThat(result(report, "REPOSITORY-101").severity()).isEqualTo("MEDIUM");
        assertThat(result(report, "CACHE-003").details()).containsExactly("settings.gradle:5: push");
        assertThat(report.toString()).doesNotContain("private-literal", "private-cache-value", "example.org/protected");
        write("build.gradle", """
                repositories {
                    mavenLocal { content { includeGroup("org.sample") } }
                    maven {
                        url = uri("http://${host}")
                        credentials { password = "prefix" + token }
                    }
                }
                """);
        write("settings.gradle", """
                dependencyResolutionManagement { repositories { mavenCentral() } }
                buildCache {
                    local { push = true }
                    remote(HttpBuildCache) {
                        push = isCi
                        allowUntrustedServer = settings.trust
                        credentials { password = providers.environmentVariable('CACHE') }
                    }
                }
                """);
        report = scan();
        assertThat(result(report, "REPOSITORY-101").severity()).isEqualTo("LOW");
        status(report, "PASSED", "REPOSITORY-104", "REPOSITORY-105");
        status(report, "SKIPPED", "REPOSITORY-102", "REPOSITORY-103", "CACHE-003", "CACHE-101", "CACHE-102");
    }

    @Test
    void resolvesBootFloorsFromPluginAliasesAndExcludesQuarkusFromBomAdvice() throws IOException {
        wrapper("8.13");
        write("gradle/libs.versions.toml", """
                [versions]
                boot = "4.2.0"
                [plugins]
                spring-boot = { id = "org.springframework.boot", version.ref = "boot" }
                [libraries]
                boot-tests = { module = "org.springframework.boot:spring-boot-starter-test" }
                """);
        write("build.gradle.kts", """
                plugins { java; alias(libs.plugins.spring.boot) }
                java { toolchain { languageVersion.set(JavaLanguageVersion.of(11)) } }
                dependencies {
                    implementation("org.springframework.boot:spring-boot-devtools")
                    testImplementation(libs.boot.tests)
                    implementation(enforcedPlatform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
                }
                springBoot { buildInfo() }
                """);
        var report = scan();
        status(
                report,
                "VIOLATION",
                "FRAMEWORK-001",
                "FRAMEWORK-002",
                "FRAMEWORK-003",
                "FRAMEWORK-004",
                "FRAMEWORK-005",
                "TEST-101");
        status(report, "TIP", "TOOLCHAIN-002");
        status(report, "PASSED", "TOOLCHAIN-001");
        wrapper("8.14");
        write("settings.gradle.kts", """
                plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }
                pluginManagement { includeBuild("build-logic") }
                """);
        write("build-logic/src/main/kotlin/testing.gradle.kts", "tasks.test { useJUnitPlatform() }");
        write("build.gradle.kts", """
                plugins { java; alias(libs.plugins.spring.boot); id("io.quarkus"); id("testing") }
                java.toolchain.languageVersion.set(JavaLanguageVersion.of(17))
                dependencies {
                    developmentOnly("org.springframework.boot:spring-boot-devtools")
                    testImplementation(libs.boot.tests)
                    implementation(enforcedPlatform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
                }
                springBoot { buildInfo { excludes.set(setOf("time")) } }
                """);
        report = scan();
        status(
                report,
                "PASSED",
                "FRAMEWORK-001",
                "FRAMEWORK-002",
                "FRAMEWORK-003",
                "FRAMEWORK-004",
                "TOOLCHAIN-002",
                "TEST-101");
        status(report, "SKIPPED", "FRAMEWORK-005");
    }

    @Test
    void doesNotInferMissingConfigurationFromUnknownPluginsOrVersions() throws IOException {
        wrapper("8.1");
        write("build.gradle", """
                plugins {
                    id 'org.springframework.boot' version bootVersion
                    id 'external.convention'
                }
                sourceCompatibility = 11
                tasks.withType(JavaCompile) { options.release = 11 }
                dependencies { testImplementation 'org.junit.jupiter:junit-jupiter' }
                """);
        status(scan(), "SKIPPED", "FRAMEWORK-001", "FRAMEWORK-002", "TEST-101", "TOOLCHAIN-001");
        write("build.gradle", """
                plugins { id 'org.springframework.boot' version '4.2.0' }
                sourceCompatibility = 11
                compileJava { options.release.set(11) }
                dependencies { testImplementation 'io.quarkus:quarkus-junit' }
                """);
        status(scan(), "VIOLATION", "FRAMEWORK-001", "FRAMEWORK-002", "TEST-101", "TOOLCHAIN-001");
    }

    @Test
    void detectsCustomTestTasksAndSuitesAndTheirGate() throws IOException {
        write("build.gradle.kts", """
                tasks.register<Test>("smoke") {}
                testing { suites { register<JvmTestSuite>("integrationTest") } }
                """);
        var report = scan();
        status(report, "VIOLATION", "TEST-009", "TEST-102");
        assertThat(result(report, "TEST-009").details()).hasSize(2);
        write("build.gradle.kts", """
                tasks.register<Test>("smoke") { testClassesDirs = sourceSets.test.get().output.classesDirs }
                testing { suites { register<JvmTestSuite>("integrationTest") } }
                tasks.named("check") { dependsOn("smoke", testing.suites.named("integrationTest")) }
                """);
        status(scan(), "PASSED", "TEST-009", "TEST-102");
        write("build.gradle.kts", "tasks.register<Test>(taskName) {}");
        status(scan(), "SKIPPED", "TEST-009", "TEST-102");
    }

    @Test
    void gatesRemovedApisByReleaseAndRecognizesGroovyTaskAndPluginSyntax() throws IOException {
        wrapper("8.14");
        write("build.gradle", """
                buildscript { dependencies { classpath 'example:plugin:1.0' } }
                allprojects { repositories { jcenter() } }
                subprojects { afterEvaluate { project.exec { } } }
                task integrationTest(type: Test) { onlyIf { false } }
                dependencies { implementation group: 'org.example', name: 'library', version: '1.0' }
                """);
        status(
                scan(),
                "VIOLATION",
                "STRUCTURE-001",
                "STRUCTURE-002",
                "STRUCTURE-003",
                "STRUCTURE-004",
                "STRUCTURE-006",
                "MODEL-102",
                "MODEL-103",
                "TEST-002",
                "TEST-009");
        wrapper("9.0.0");
        status(scan(), "VIOLATION", "MODEL-101");
        write("build.gradle", """
                apply plugin: 'io.spring.dependency-management'
                dependencies { implementation('g:n:1') { exclude(group: 'legacy') } }
                providers.exec { }
                // tasks.create('eager')
                """);
        status(scan(), "SKIPPED", "MODEL-101", "MODEL-102", "STRUCTURE-006");
        status(scan(), "PASSED", "STRUCTURE-003");
        wrapper("7.0");
        write("build.gradle", "dependencies { compile 'g:n:1' }");
        status(scan(), "VIOLATION", "MODEL-101");
    }

    @Test
    void conditionalAndInheritedTestConfigurationCannotEstablishAPassOrAnAbsence() throws IOException {
        write("settings.gradle", "include ':app'");
        write("app/build.gradle.kts", """
                dependencies { testImplementation("org.junit.jupiter:junit-jupiter") }
                tasks.test { if (enablePlatform) { useJUnitPlatform() } }
                """);
        var report = scan();
        status(report, "SKIPPED", "TEST-101");
        assertThat(report.limitations()).isNotEmpty();
        write("app/build.gradle.kts", "dependencies { testImplementation(\"org.junit.jupiter:junit-jupiter\") }");
        write("build.gradle", "subprojects { tasks.withType(Test) { useJUnitPlatform() } }");
        status(scan(), "SKIPPED", "TEST-101");
        write("build.gradle", "");
        status(scan(), "VIOLATION", "TEST-101");
    }

    @Test
    void siblingModulesDoNotShareLanguageLevelsTestFrameworksOrLockfiles() throws IOException {
        wrapper("9.1.0");
        write("settings.gradle.kts", "include(\":boot\", \":library\")");
        write("boot/build.gradle.kts", """
                plugins { id("org.springframework.boot") version "4.2.0" }
                java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))
                dependencies {
                    implementation("example:dynamic:1.+")
                    testImplementation("org.junit.jupiter:junit-jupiter")
                }
                """);
        write("library/build.gradle.kts", """
                plugins { java }
                tasks.test { useJUnitPlatform() }
                java.toolchain.languageVersion.set(JavaLanguageVersion.of(11))
                dependencyLocking { lockAllConfigurations() }
                """);
        write("library/gradle.lockfile", "empty=");
        var report = scan();
        status(report, "PASSED", "FRAMEWORK-002", "SUPPLY-006");
        status(report, "VIOLATION", "TEST-101", "MODEL-002");
        assertThat(result(report, "MODEL-002").details())
                .containsExactly("boot/build.gradle.kts:4: dependency version");
        write("boot/build.gradle.kts", "dependencyLocking { lockAllConfigurations() }");
        status(scan(), "VIOLATION", "SUPPLY-006");
    }

    @Test
    void groovyGlobsAndSourcePackageNamesCannotHideBuildLogic() throws IOException {
        wrapper("9.0");
        write("build.gradle", """
                /* excludes com/example/* */
                repositories { maven { url = 'http://example.org' } }
                """);
        write("buildSrc/src/main/kotlin/com/example/build/Repos.kt", """
                fun exec() {}
                fun repositories() {
                    maven { credentials { password = "not-an-output" } }
                }
                """);
        var report = scan();
        status(report, "VIOLATION", "REPOSITORY-102", "REPOSITORY-103");
        status(report, "SKIPPED", "MODEL-101");
        assertThat(report.toString()).doesNotContain("not-an-output");
    }

    @Test
    void respectsTestDefaultsAndDoesNotConfuseNestedSettingsWithTheTask() throws IOException {
        write("build.gradle", """
                plugins { id 'io.quarkus' }
                dependencies { testImplementation 'io.quarkus:quarkus-junit' }
                test {
                    reports { html.enabled = false }
                    jacoco { enabled = false }
                }
                """);
        var report = scan();
        status(report, "PASSED", "TEST-101");
        status(report, "SKIPPED", "TEST-002");
        write("build.gradle", "dependencies { testImplementation 'junit:junit:4.13.2' }");
        status(scan(), "SKIPPED", "TEST-101");
        write("build.gradle", "test { useJUnit(); enabled = false }");
        status(scan(), "VIOLATION", "TEST-002");
    }

    @Test
    void groovyAliasAndVarargsAreInspectedButPublishTargetsAreNotDependencyRepositories() throws IOException {
        wrapper("7.6");
        write("gradle/libs.versions.toml", "[plugins]\nboot = 'org.springframework.boot:4.0.1'");
        write("build.gradle", """
                plugins { alias libs.plugins.boot }
                publishing { repositories { maven { }; maven { } } }
                dependencies { implementation 'a:b:1.0', 'c:d:latest.release' }
                """);
        var report = scan();
        status(report, "VIOLATION", "FRAMEWORK-001", "MODEL-002");
        status(report, "SKIPPED", "REPOSITORY-104", "REPOSITORY-105");
    }

    @Test
    void unknownPluginApplicationsDoNotProveTheAbsenceOfTestConfiguration() throws IOException {
        for (String apply : java.util.List.of(
                "apply<Convention>()", "apply { plugin(\"convention\") }", "pluginManager.apply(\"convention\")")) {
            write(
                    "build.gradle.kts",
                    apply + "\ndependencies { testImplementation(\"org.junit.jupiter:junit-jupiter\") }");
            status(scan(), "SKIPPED", "TEST-101");
        }
    }

    @Test
    void crossProjectClosuresCannotProveMissingTestsOrUnlockedDependencies() throws IOException {
        write("settings.gradle", "include ':app'");
        write("app/build.gradle", """
                dependencies {
                    testImplementation 'org.junit.jupiter:junit-jupiter'
                    implementation 'g:a:1.+'
                }
                """);
        write("app/gradle.lockfile", "empty=");
        for (String block : java.util.List.of("configure(subprojects)", "project(':app')", "allprojects")) {
            write(
                    "build.gradle",
                    block + " { dependencyLocking { lockAllConfigurations() }; test { useJUnitPlatform() } }");
            status(scan(), "SKIPPED", "MODEL-002", "TEST-101");
        }
    }

    @Test
    void rootLockfilesDoNotCoverSubprojectDeclarations() throws IOException {
        write("settings.gradle", "include 'child'");
        write("child/build.gradle", "");
        write("gradle.lockfile", "empty=");
        write("build.gradle", """
                subprojects { dependencyLocking { lockAllConfigurations() } }
                dependencies { implementation 'example:root:1.+' }
                """);
        var report = scan();
        status(report, "VIOLATION", "MODEL-002");
        status(report, "SKIPPED", "SUPPLY-006");
        write("build.gradle", """
                dependencyLocking { lockAllConfigurations() }
                subprojects { dependencies { implementation 'example:child:1.+' } }
                """);
        status(scan(), "SKIPPED", "MODEL-002");
    }

    @Test
    void conventionVersionsUseTheApplyingProjectsLockState() throws IOException {
        write("buildSrc/src/main/kotlin/common.gradle.kts", """
                dependencyLocking { lockAllConfigurations() }
                dependencies { implementation("example:common:1.+") }
                """);
        write("build.gradle.kts", "plugins { id(\"common\") }");
        write("gradle.lockfile", "empty=");
        status(scan(), "PASSED", "MODEL-002", "SUPPLY-006");
        write("settings.gradle.kts", "include(\":app\")");
        write("app/build.gradle.kts", "plugins { id(\"common\") }");
        status(scan(), "VIOLATION", "MODEL-002", "SUPPLY-006");
    }

    @Test
    void settingsSupplyADefaultVersionOnlyForAnAppliedPluginWithoutAnOverride() throws IOException {
        wrapper("8.10");
        write("settings.gradle.kts", """
                pluginManagement { plugins { id("org.springframework.boot") version "4.2.0" } }
                """);
        write("build.gradle.kts", "plugins { java }");
        status(scan(), "SKIPPED", "FRAMEWORK-001");
        write("build.gradle.kts", "plugins { id(\"org.springframework.boot\") }");
        status(scan(), "VIOLATION", "FRAMEWORK-001");
        write("build.gradle.kts", "plugins { id(\"org.springframework.boot\") version bootVersion }");
        status(scan(), "SKIPPED", "FRAMEWORK-001");
        write("build.gradle.kts", "plugins { id(\"org.springframework.boot\") version \"3.5.1\" }");
        status(scan(), "PASSED", "FRAMEWORK-001");
        write("build.gradle.kts", "plugins { id(\"org.springframework.boot\") }");
        wrapper("8.14-rc-1");
        var report = scan();
        status(report, "SKIPPED", "FRAMEWORK-001");
        assertThat(report.limitations()).isNotEmpty();
    }

    @Test
    void flatIncludesCannotCertifyUninspectedSiblings() throws IOException {
        write("settings.gradle", "includeFlat 'external'");
        write("gradle.properties", "org.gradle.daemon=true");
        var report = scan();
        status(report, "SKIPPED", "CONFIG-104", "CONFIG-105");
        assertThat(report.limitations()).anyMatch(note -> note.contains("includeFlat"));
    }

    @Test
    void aggregatesDependencyLockingAcrossScriptsAndChecksDurationBoundaries() throws IOException {
        write("build.gradle", """
                plugins { id 'org.example' version '1.+'; id 'shared' }
                dependencies {
                    implementation 'org.sample:a:latest.release'
                    implementation 'org.sample:b:[1.0,)'
                    implementation 'org.sample:c:1-SNAPSHOT'
                }
                configurations.all { resolutionStrategy.cacheDynamicVersionsFor 60, 'seconds' }
                """);
        status(scan(), "VIOLATION", "MODEL-002", "SPEED-001");
        write("buildSrc/src/main/groovy/unused.gradle", "dependencyLocking { lockAllConfigurations() }");
        status(scan(), "SKIPPED", "SUPPLY-006");
        write("buildSrc/src/main/groovy/shared.gradle", "dependencyLocking { lockAllConfigurations() }");
        status(scan(), "VIOLATION", "SUPPLY-006", "SUPPLY-007");
        status(scan(), "TIP", "STRUCTURE-005");
        write("gradle.lockfile", "empty=");
        status(scan(), "PASSED", "MODEL-002", "SUPPLY-006");
        write("build.gradle", "resolutionStrategy.cacheChangingModulesFor(61, TimeUnit.SECONDS)");
        status(scan(), "PASSED", "SPEED-001");
        write("build.gradle", "resolutionStrategy.cacheChangingModulesFor(0, 'days')");
        status(scan(), "VIOLATION", "SPEED-001");
        write("build.gradle", "resolutionStrategy.cacheChangingModulesFor(ttl, 'minutes')");
        status(scan(), "SKIPPED", "SPEED-001");
    }
}
