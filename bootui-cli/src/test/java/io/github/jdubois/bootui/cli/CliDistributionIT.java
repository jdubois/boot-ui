package io.github.jdubois.bootui.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.client.JsonValue;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CliDistributionIT {
    @TempDir
    Path directory;

    @Test
    void onlyTheRunnableJarBundlesDocumentation() throws Exception {
        Path runnable = Path.of(System.getProperty("bootui.cli.jar"));
        String thinName = runnable.getFileName().toString().replace("-all.jar", ".jar");
        try (JarFile all = new JarFile(runnable.toFile());
                JarFile thin = new JarFile(runnable.resolveSibling(thinName).toFile())) {
            for (var topic : DocsCommand.TOPICS) {
                var entry = all.getJarEntry("bootui-docs/" + topic.file());
                assertThat(entry).isNotNull();
                try (var input = all.getInputStream(entry)) {
                    assertThat(input.readAllBytes()).isEqualTo(Files.readAllBytes(Path.of("../docs", topic.file())));
                }
            }
            assertThat(all.getJarEntry("io/github/jdubois/bootui/cli/BootUiCli.class"))
                    .isNotNull();
            assertThat(all.getJarEntry("io/github/jdubois/bootui/cli/ci/CiCollection.class"))
                    .isNotNull();
            assertThat(all.getJarEntry("bootui-tools.json")).isNotNull();
            assertThat(all.getJarEntry("bootui-maven-spy.jar")).isNotNull();
            assertThat(thin.getJarEntry("bootui-maven-spy.jar")).isNull();
            assertThat(thin.stream().map(JarEntry::getName))
                    .noneMatch(name -> name.startsWith("bootui-docs/")
                            || (name.startsWith("io/github/jdubois/bootui/cli/")
                                    && !name.equals("io/github/jdubois/bootui/cli/")
                                    && !name.startsWith("io/github/jdubois/bootui/cli/ci/"))
                            || name.equals("bootui-tools.json"));
            assertThat(thin.getJarEntry("io/github/jdubois/bootui/client/BootUiClient.class"))
                    .isNotNull();
            assertThat(thin.getJarEntry("io/github/jdubois/bootui/cli/ci/CiCollection.class"))
                    .isNotNull();
        }
        Path sources = runnable.resolveSibling(thinName.replace(".jar", "-sources.jar"));
        if (Files.exists(sources)) {
            try (JarFile jar = new JarFile(sources.toFile())) {
                assertThat(jar.stream().map(JarEntry::getName))
                        .noneMatch(name -> name.startsWith("bootui-docs/")
                                || (name.startsWith("io/github/jdubois/bootui/cli/")
                                        && !name.equals("io/github/jdubois/bootui/cli/")
                                        && !name.startsWith("io/github/jdubois/bootui/cli/ci/")));
                assertThat(jar.getJarEntry("io/github/jdubois/bootui/client/BootUiClient.java"))
                        .isNotNull();
                assertThat(jar.getJarEntry("io/github/jdubois/bootui/cli/ci/CiCollection.java"))
                        .isNotNull();
            }
        }
    }

    @Test
    void runnableJarDoesNotBundleTheEngineOrItsRuntimeDependencies() throws Exception {
        Path runnable = Path.of(System.getProperty("bootui.cli.jar"));
        try (JarFile jar = new JarFile(runnable.toFile())) {
            assertThat(jar.stream().map(JarEntry::getName))
                    .noneMatch(name -> name.startsWith("io/github/jdubois/bootui/engine/")
                            || name.startsWith("io/github/jdubois/bootui/core/")
                            || name.startsWith("io/github/jdubois/bootui/spi/")
                            || name.startsWith("io/github/jdubois/bootui/cli/ArchiveCommands")
                            || name.startsWith("META-INF/maven/com.julien-dubois.bootui/bootui-engine/")
                            || name.startsWith("io/micrometer/")
                            || name.startsWith("org/HdrHistogram/")
                            || name.startsWith("org/LatencyUtils/")
                            || name.startsWith("org/slf4j/")
                            || name.startsWith("com/tngtech/archunit/")
                            || name.startsWith("org/h2/"));
        }
        Result rejected = process(List.of(java(), "-jar", runnable.toString(), "archive", "runs"), Map.of());
        assertThat(rejected.code()).isEqualTo(ExitCodes.ERROR);
        assertThat(rejected.output()).contains("archive");
    }

    @Test
    void archiveArgumentsExplainTheRunnerAlternativeWithoutExecutingTheBuild() throws Exception {
        String jar = System.getProperty("bootui.cli.jar");
        Files.writeString(directory.resolve("pom.xml"), "not a POM");
        for (String archive : List.of("app.jar", "app.war")) {
            Result result = process(List.of(java(), "-jar", jar, "run", archive), Map.of(), directory);
            assertThat(result.code()).isEqualTo(ExitCodes.ERROR);
            assertThat(result.output())
                    .contains("No file arguments", "jdubois/bootui-spring-runner")
                    .doesNotContain("BootUI run:");
        }
    }

    @Test
    void doctorReportsLocalDeclarationsWithoutRunningTheWrapper() throws Exception {
        Path runnable = Path.of(System.getProperty("bootui.cli.jar"));
        Files.writeString(
                directory.resolve("pom.xml"),
                "<project><properties><skipTests>true</skipTests></properties></project>");
        Files.writeString(directory.resolve("mvnw"), "not a wrapper");
        Files.createFile(directory.resolve("build.gradle"));
        Result result =
                process(List.of(java(), "-jar", runnable.toString(), "maven", "doctor", "--json"), Map.of(), directory);
        assertThat(result.code()).as(result.output()).isZero();
        assertThat(JsonValue.parse(result.output()).get("projects").toJson()).isEqualTo("1");
        assertThat(result.output())
                .contains(MavenWorkspace.checkoutId(directory))
                .doesNotContain(directory.toString());
        assertThat(result.output()).contains("BUILD-TEST-002", "VIOLATION", "snippet");
        assertThat(directory.resolve("target")).doesNotExist();
    }

    @Test
    void gradleDoctorUsesThePackagedCatalogWithoutExecutingScriptsOrEchoingValues() throws Exception {
        String jar = System.getProperty("bootui.cli.jar");
        Files.writeString(directory.resolve("gradlew"), "not a wrapper");
        Files.writeString(directory.resolve("build.gradle.kts"), """
                plugins { id("org.springframework.boot") version "4.2.0" }
                repositories { maven { credentials { password = "privatevalue" } } }
                """);
        Files.writeString(directory.resolve("gradle.properties"), "privateToken=privateproperty");
        Files.writeString(
                Files.createDirectories(directory.resolve("gradle/wrapper")).resolve("gradle-wrapper.properties"),
                "distributionUrl=https://services.gradle.org/distributions/gradle-8.1-bin.zip");
        var result = process(List.of(java(), "-jar", jar, "gradle", "doctor", "--json"), Map.of(), directory);
        assertThat(result.code()).as(result.output()).isZero();
        assertThat(result.output()).doesNotContain("privatevalue", "privateproperty", directory.toString());
        var rules = JsonValue.parse(result.output()).get("rules");
        assertThat(rules.values())
                .filteredOn(row -> row.get("status").asString("").equals("VIOLATION"))
                .extracting(row -> row.get("id").asString(""))
                .contains("BUILD-CONFIG-104", "BUILD-REPOSITORY-103", "BUILD-FRAMEWORK-001");
        assertThat(rules.values())
                .filteredOn(row -> row.get("heuristic").asBoolean(false))
                .hasSize(16);
        assertThat(directory.resolve(".gradle")).doesNotExist();
    }

    @Test
    void gradleDoctorKeepsUnresolvedAncestorNoticeInJson() throws Exception {
        String jar = System.getProperty("bootui.cli.jar");
        Files.writeString(directory.resolve("settings.gradle"), "include projectName");
        Path child = Files.createDirectory(directory.resolve("child"));
        Files.writeString(child.resolve("build.gradle"), "repositories { mavenCentral() }");
        var result = process(List.of(java(), "-jar", jar, "gradle", "doctor", "--json"), Map.of(), child);
        assertThat(result.code()).as(result.output()).isZero();
        var report = JsonValue.parse(result.output());
        assertThat(report.get("limitations").toJson()).contains("BOOTUI_GRADLE_ROOT");
        assertThat(report.get("rules").values())
                .filteredOn(row -> row.get("id").asString("").equals("BUILD-REPOSITORY-104"))
                .singleElement()
                .satisfies(row -> assertThat(row.get("status").asString("")).isEqualTo("SKIPPED"));
    }

    @Test
    void packagedDoctorDistinguishesWorktreeFindingsFromOptionalCacheSetup() throws Exception {
        String jar = System.getProperty("bootui.cli.jar");
        Files.writeString(directory.resolve("pom.xml"), "<project><modules><module>app</module></modules></project>");
        Files.writeString(Files.createDirectory(directory.resolve("app")).resolve("pom.xml"), "<project/>");
        Files.createFile(directory.resolve(".git"));
        Path checkout = directory.toRealPath();
        Path local = checkout.resolve(".m2");
        Files.writeString(
                Files.createDirectory(directory.resolve(".mvn")).resolve("maven.config"),
                "-Dmaven.repo.local=" + local + "\n-Dmaven.repo.local.tail=" + local);
        Result result = process(List.of(java(), "-jar", jar, "maven", "doctor", "--json"), Map.of(), checkout);
        assertThat(result.code()).as(result.output()).isZero();
        var rules = JsonValue.parse(result.output()).get("rules").values();
        assertThat(rules)
                .filteredOn(r -> r.get("status").asString("").equals("VIOLATION"))
                .extracting(r -> r.get("id").asString(""))
                .containsExactly("BUILD-REACTOR-005");
        assertThat(rules)
                .filteredOn(r -> r.get("id").asString("").equals("BUILD-CACHE-005"))
                .singleElement()
                .satisfies(rule -> {
                    assertThat(rule.get("status").asString("")).isEqualTo("TIP");
                    assertThat(rule.get("followUpSnippets")
                                    .get(".mvn/extensions.xml")
                                    .asString(""))
                            .contains("maven-build-cache-extension");
                });
        assertThat(rules)
                .filteredOn(r -> r.get("id").asString("").equals("BUILD-SPEED-004"))
                .singleElement()
                .satisfies(rule -> {
                    assertThat(rule.get("status").asString("")).isEqualTo("TIP");
                    assertThat(rule.get("snippet").asString(""))
                            .contains("observe -- mvn ", "-T1", "-T2")
                            .doesNotContain("./mvnw");
                });
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void observerRecordsResolvedReactorSettingsWithoutRawThreadArguments() throws Exception {
        Path wrapper =
                Files.writeString(directory.resolve("mvnw"), "#!/bin/sh\nexec \"$TEST_MAVEN_HOME/bin/mvn\" \"$@\"\n");
        assertThat(wrapper.toFile().setExecutable(true)).isTrue();
        for (String module : List.of("root", "a", "b")) {
            boolean root = module.equals("root");
            Path project = root ? directory : Files.createDirectory(directory.resolve(module));
            Files.writeString(project.resolve("pom.xml"), """
                    <project><modelVersion>4.0.0</modelVersion><groupId>example</groupId>
                    <artifactId>%s</artifactId><version>1</version><packaging>pom</packaging>
                    %s</project>
                    """.formatted(
                            module, root ? "<modules><module>a</module><module>b</module></modules>" : ""));
        }
        for (String threads : List.of("-T1", "-T4", "-T1C")) {
            Path home = directory.resolve(threads);
            Result result = process(
                    List.of(
                            java(),
                            "-jar",
                            System.getProperty("bootui.cli.jar"),
                            "maven",
                            "observe",
                            "--",
                            "./mvnw",
                            "-o",
                            threads,
                            "validate"),
                    Map.of(
                            "TEST_MAVEN_HOME",
                            System.getProperty("bootui.maven.home"),
                            "BOOTUI_HOME",
                            home.toString(),
                            "MAVEN_OPTS",
                            "-XX:ActiveProcessorCount=2"),
                    directory);
            assertThat(result.code()).as(result.output()).isZero();
            try (var files = Files.walk(home.resolve("builds"))) {
                String events = Files.readString(
                        files.filter(Files::isRegularFile).findFirst().orElseThrow());
                assertThat(events)
                        .as(result.output())
                        .contains(
                                switch (threads) {
                                    case "-T1" -> "REACTOR\t1\t3\tSINGLE";
                                    case "-T4" -> "REACTOR\t4\t3\tMULTI";
                                    default -> "REACTOR\t2\t3\tMULTI";
                                },
                                "MODULE\ta\t",
                                "MODULE\tb\t",
                                "END\tSUCCESS")
                        .doesNotContain(threads);
            }
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void observeForwardsArgumentsAndExitWithoutSavingRawArguments() throws Exception {
        Path runnable = Path.of(System.getProperty("bootui.cli.jar"));
        Files.writeString(directory.resolve("pom.xml"), "<project/>");
        Path abandoned = Files.createDirectories(directory.resolve("builds").resolve("a".repeat(64)))
                .resolve("1600000000000-00000000-0000-0000-0000-000000000001.events");
        Files.writeString(
                abandoned,
                "START\t1600000000000\t" + ProcessHandle.current().pid() + "\t1\tverify\nEND\tSUCCESS\t10\n");
        Files.setLastModifiedTime(abandoned, FileTime.fromMillis(1600000000000L));
        Path wrapper = Files.writeString(directory.resolve("mvnw"), """
                #!/bin/sh
                test -f "${1#-Dmaven.ext.class.path=}" || exit 2
                test -f "${2#-Dbootui.observation.file=}" || exit 3
                test "$3" = verify && test "$4" = "-Dpassword=private value" || exit 4
                exit 7
                """);
        assertThat(wrapper.toFile().setExecutable(true)).isTrue();
        Result result = process(
                List.of(
                        java(),
                        "-jar",
                        runnable.toString(),
                        "maven",
                        "observe",
                        "--",
                        "./mvnw",
                        "verify",
                        "-Dpassword=private value"),
                Map.of("BOOTUI_HOME", directory.toString()),
                directory);
        assertThat(result.code()).as(result.output()).isEqualTo(7);
        assertThat(abandoned).doesNotExist();
        assertThat(result.output())
                .contains(
                        "did not report build events",
                        MavenWorkspace.checkoutId(directory),
                        MavenWorkspace.historyId(MavenWorkspace.historyDirectory(
                                directory, Map.of("BOOTUI_HOME", directory.toString()))));
        try (var files = Files.walk(directory.resolve("builds"))) {
            var history = files.filter(Files::isRegularFile).toList();
            assertThat(history).hasSize(1);
            assertThat(Files.readString(history.get(0)))
                    .contains("\tverify\nEND\tFAILED\t")
                    .doesNotContain("password", "private value");
        }
    }

    @ParameterizedTest
    @CsvSource({"429, HTTP_429", "404, NOT_FOUND", "500, UNKNOWN"})
    void observerRecordsMirrorAndRateLimitEvidenceWithoutRepositoryDetails(int response, String reason)
            throws Exception {
        Files.createDirectory(directory.resolve(".mvn"));
        Files.writeString(directory.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion>
                  <parent><groupId>example</groupId><artifactId>parent</artifactId><version>1</version><relativePath/></parent>
                  <artifactId>app</artifactId>
                </project>
                """);
        Files.writeString(directory.resolve("global.xml"), "<settings/>");
        try (var repository = new UpdateTestRepository()) {
            String artifact = "/private-path/example/parent/1/parent-1.pom";
            repository.statuses.put(artifact, response);
            Files.writeString(directory.resolve("settings.xml"), """
                    <settings><mirrors><mirror><id>private-mirror-429</id><mirrorOf>*</mirrorOf>
                      <url>%s/private-path</url>
                    </mirror></mirrors></settings>
                    """.formatted(repository.url()));
            var mavenBin = Path.of(System.getProperty("bootui.maven.home"), "bin");
            Result result = process(
                    List.of(
                            java(),
                            "-jar",
                            System.getProperty("bootui.cli.jar"),
                            "maven",
                            "observe",
                            "--",
                            "mvn",
                            "-B",
                            "-ntp",
                            "-gs",
                            "global.xml",
                            "-s",
                            "settings.xml",
                            "-Dmaven.repo.local=" + directory.resolve("repo"),
                            "validate"),
                    Map.of(
                            "BOOTUI_HOME",
                            directory.toString(),
                            "PATH",
                            mavenBin + File.pathSeparator + System.getenv("PATH"),
                            "JAVA_HOME",
                            System.getProperty("java.home"),
                            "MAVEN_OPTS",
                            "-Daether.connector.http.retryHandler.count=0 -Daether.transport.http.retryHandler.count=0"),
                    directory);
            assertThat(result.code()).isNotZero();
            assertThat(repository.requests).as(result.output()).contains(artifact);
            try (var files = Files.walk(directory.resolve("builds"))) {
                var history = files.filter(Files::isRegularFile).toList();
                assertThat(history).hasSize(1);
                assertThat(Files.readString(history.get(0)))
                        .contains("DOWNLOAD\texample:parent\t", "\tFAILED\tMIRROR\t" + reason + "\n")
                        .doesNotContain("private-mirror", "private-path", repository.url(), "Exception");
            }
        }
    }

    @Test
    void exhaustedTestReportBudgetDoesNotDiscardTheFinalCacheReport() throws Exception {
        Path spy = directory.resolve("observer.jar");
        try (var cli = new JarFile(System.getProperty("bootui.cli.jar"));
                var input = cli.getInputStream(cli.getJarEntry("bootui-maven-spy.jar"))) {
            Files.copy(input, spy);
        }
        Path mavenLib = Path.of(System.getProperty("bootui.maven.home"), "lib");
        String classpath = spy + File.pathSeparator + mavenLib + File.separator + "*";
        Path fixture = Path.of("src/test/resources/CacheReportFixture.java").toAbsolutePath();
        Result result = process(List.of(java(), "-cp", classpath, fixture.toString()), Map.of(), directory);
        assertThat(result.code()).as(result.output()).isZero();
        assertThat(Files.readString(directory.resolve("build.events")))
                .contains("LIMIT\tTEST_REPORTS\n", "CACHE\tapp\tHIT\tLOCAL\n")
                .doesNotContain("LIMIT\tCACHE_REPORT", "LIMIT\tOBSERVER_ERROR");
    }

    @Test
    void releasedDocsAndHelpNeverContactTheRepositoryEvenOnATerminal() throws Exception {
        Path jar = directory.resolve("bootui.jar");
        Files.write(jar, versionedJar("1.0.0"));
        try (var repository = new UpdateTestRepository()) {
            repository.metadata("2.0.0");
            Map<String, String> environment =
                    Map.of("BOOTUI_MAVEN_REPO", repository.url(), "BOOTUI_INSTALL_DIR", directory.toString());
            String classpath =
                    jar + File.pathSeparator + Path.of("target/test-classes").toAbsolutePath();
            for (List<String> args : List.of(
                    List.of("docs", "cli"),
                    List.of("docs", "--search", "blocking sensor", "--json"),
                    List.of("--help"),
                    List.of("--version"),
                    List.of("docs", "--help"),
                    List.of("maven", "doctor", "--help"),
                    List.of("maven", "observe", "--help"),
                    List.of("update", "--help"))) {
                List<String> command =
                        new ArrayList<>(List.of(java(), "-cp", classpath, CliTerminalProcessMain.class.getName()));
                command.addAll(args);
                assertThat(process(command, environment).code()).isZero();
            }
            assertThat(repository.requests).isEmpty();
            assertThat(directory.resolve("update-checked-at")).doesNotExist();
            Result page = process(List.of(java(), "-jar", jar.toString(), "docs", "cli", "--json"), environment);
            assertThat(JsonValue.parse(page.output()).get("content").asString(""))
                    .startsWith("# Command line");
            assertThat(JsonValue.parse(page.output()).get("version").asString(""))
                    .isEqualTo("1.0.0");
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void realChecksumOnlyShellInstallUpdatesInPlaceAndUninstallsItsProvenance() throws Exception {
        try (var repository = new UpdateTestRepository()) {
            repository.metadata("1.0.0");
            repository.artifact("1.0.0", versionedJar("1.0.0"), "SHA-512");
            repository.artifact("2.0.0", versionedJar("2.0.0"), "SHA-512");
            Path install = directory.resolve("custom installation");
            Path bin = directory.resolve("custom bin");
            Map<String, String> env = Map.of(
                    "BOOTUI_MAVEN_REPO",
                    repository.url(),
                    "BOOTUI_INSTALL_DIR",
                    install.toString(),
                    "BOOTUI_BIN_DIR",
                    bin.toString(),
                    "BOOTUI_NO_UPDATE_CHECK",
                    "1",
                    "JAVA_HOME",
                    System.getProperty("java.home"),
                    "PATH",
                    checksumOnlyTools().toString());
            Path script = Path.of("../docs/.vuepress/public/install.sh").toAbsolutePath();
            Result installed = process(List.of("sh", script.toString()), env);
            assertThat(installed.code()).as(installed.output()).isZero();
            assertThat(installed.output()).contains("signer not authenticated");
            Path launcher = bin.resolve("bootui");
            assertThat(Files.readString(install.resolve(Installation.RECORD)))
                    .contains(install.toString(), bin.toString(), repository.url());
            assertThat(process(List.of(launcher.toString(), "--version"), env).output())
                    .contains("bootui 1.0.0");
            repository.metadata("2.0.0");
            Result check = process(List.of(launcher.toString(), "update", "--check", "--json"), env);
            assertThat(check.code()).isEqualTo(3);
            assertThat(JsonValue.parse(check.output()).get("status").asString(""))
                    .isEqualTo("available");
            Result update = process(List.of(launcher.toString(), "update", "--json"), env);
            assertThat(update.code()).as(update.output()).isZero();
            assertThat(JsonValue.parse(update.output()).get("status").asString(""))
                    .isEqualTo("updated");
            assertThat(process(List.of(launcher.toString(), "--version"), env).output())
                    .contains("bootui 2.0.0");
            assertThat(process(List.of(launcher.toString(), "docs", "properties"), env)
                            .output())
                    .startsWith("# ");
            assertThat(process(List.of("sh", script.toString(), "--uninstall"), env)
                            .code())
                    .isZero();
            assertThat(launcher).doesNotExist();
            assertThat(install.resolve(Installation.RECORD)).doesNotExist();
            assertThat(install.resolve("update.lock")).doesNotExist();
        }
    }

    private Path checksumOnlyTools() throws Exception {
        // Source-built fixture jars are unsigned; exercise the supported checksum-only installation mode.
        Path tools = Files.createDirectory(directory.resolve("checksum tools"));
        for (String command : List.of(
                "sh",
                "curl",
                "wget",
                "awk",
                "sed",
                "tr",
                "mkdir",
                "mv",
                "chmod",
                "mktemp",
                "rm",
                "rmdir",
                "cat",
                "dirname",
                "basename",
                "ln",
                "sha512sum",
                "sha256sum",
                "sha1sum",
                "shasum",
                "openssl")) {
            for (String folder : System.getenv("PATH").split(File.pathSeparator)) {
                Path executable = Path.of(folder).resolve(command);
                if (Files.isRegularFile(executable) && Files.isExecutable(executable)) {
                    Files.createSymbolicLink(tools.resolve(command), executable.toAbsolutePath());
                    break;
                }
            }
        }
        return tools;
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aLockedOrChangedTargetDoesNotLoseItsWorkingVersion() throws Exception {
        Path jar = directory.resolve("bootui.jar");
        Files.write(jar, versionedJar("1.0.0"));
        Path launcher = directory.resolve("bootui");
        Files.writeString(launcher, "# Generated by the BootUI CLI installer.\nJAR=\"" + jar + "\"\n");
        Files.writeString(
                directory.resolve(Installation.RECORD),
                "bootui-install-v1\n" + jar + "\n" + launcher + "\n" + ReleaseRepository.DEFAULT + "\n");
        try (var repository = new UpdateTestRepository();
                var channel = java.nio.channels.FileChannel.open(
                        directory.resolve("update.lock"),
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            assertThat(lock.isValid()).isTrue();
            repository.metadata("2.0.0");
            Result update = process(
                    List.of(java(), "-jar", jar.toString(), "update", "--json"),
                    Map.of("BOOTUI_MAVEN_REPO", repository.url()));
            assertThat(update.code()).isEqualTo(1);
            assertThat(JsonValue.parse(update.output()).get("message").asString(""))
                    .contains("Another BootUI update");
            assertThat(process(List.of(java(), "-jar", jar.toString(), "--version"), Map.of())
                            .output())
                    .contains("1.0.0");
        }
    }

    @Test
    void documentationOutputRemainsUtf8WithAnAsciiJvmDefault() throws Exception {
        Path jar = directory.resolve("bootui.jar");
        Files.write(jar, versionedJar("1.0.0"));
        String content;
        try (JarFile original = new JarFile(jar.toFile());
                var input = original.getInputStream(original.getJarEntry("bootui-docs/CLI.md"))) {
            content = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        Result result =
                process(List.of(java(), "-Dfile.encoding=US-ASCII", "-jar", jar.toString(), "docs", "cli"), Map.of());
        assertThat(result.code()).isZero();
        assertThat(result.output()).isEqualTo(content);
        Result json = process(
                List.of(java(), "-Dfile.encoding=US-ASCII", "-jar", jar.toString(), "docs", "cli", "--json"), Map.of());
        assertThat(JsonValue.parse(json.output()).get("content").asString("")).isEqualTo(content);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(OS.WINDOWS)
    void windowsManagedUpdateDoesNotAttemptToReplaceItsRunningJar() throws Exception {
        var target = UpdateTestRepository.install(directory, ReleaseRepository.DEFAULT, true, true);
        Files.write(target.jar(), versionedJar("1.0.0"));
        try (var repository = new UpdateTestRepository()) {
            repository.metadata("2.0.0");
            Result result = process(
                    List.of(java(), "-jar", target.jar().toString(), "update", "--json"),
                    Map.of("BOOTUI_MAVEN_REPO", repository.url()));
            assertThat(result.code()).isZero();
            assertThat(JsonValue.parse(result.output()).get("status").asString(""))
                    .isEqualTo("manual-action-required");
            assertThat(repository.requests).singleElement().asString().endsWith("maven-metadata.xml");
        }
    }

    private byte[] versionedJar(String version) throws Exception {
        Path source = Path.of(System.getProperty("bootui.cli.jar"));
        assertThat(source).isRegularFile();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarFile original = new JarFile(source.toFile())) {
            var manifest = original.getManifest();
            manifest.getMainAttributes().putValue("Implementation-Version", version);
            try (JarOutputStream output = new JarOutputStream(bytes, manifest)) {
                var entries = original.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if ("META-INF/MANIFEST.MF".equalsIgnoreCase(entry.getName())) {
                        continue;
                    }
                    output.putNextEntry(new JarEntry(entry.getName()));
                    try (var input = original.getInputStream(entry)) {
                        input.transferTo(output);
                    }
                    output.closeEntry();
                }
            }
        }
        return bytes.toByteArray();
    }

    private Result process(List<String> command, Map<String, String> environment) throws Exception {
        return process(command, environment, null);
    }

    private Result process(List<String> command, Map<String, String> environment, Path cwd) throws Exception {
        Path output = Files.createTempFile(directory, "process-", ".log");
        ProcessBuilder builder =
                new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
        if (cwd != null) builder.directory(cwd.toFile());
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.environment().remove("JDK_JAVA_OPTIONS");
        builder.environment().remove("_JAVA_OPTIONS");
        builder.environment().putAll(environment);
        Process process = builder.start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            process.waitFor();
            throw new AssertionError("CLI subprocess timed out: " + command);
        }
        return new Result(process.exitValue(), Files.readString(output));
    }

    private String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private record Result(int code, String output) {}
}
