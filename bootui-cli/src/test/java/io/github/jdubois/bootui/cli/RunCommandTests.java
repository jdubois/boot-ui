package io.github.jdubois.bootui.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RunCommandTests {
    @TempDir
    Path directory;

    @Test
    void recordingExpiresOnlyInactiveHistoryLastWrittenMoreThanThirtyDaysAgo() throws IOException {
        Instant now = Instant.parse("2026-12-01T12:00:00Z");
        Instant cutoff = now.minus(Duration.ofDays(30));
        Instant old = cutoff.minusSeconds(1);
        Path current = Files.createDirectory(directory.resolve("a".repeat(64)));
        Path other = Files.createDirectory(directory.resolve("b".repeat(64)));
        Path recording = history(current, now);
        Path expiredHere = history(current, old);
        Path expiredElsewhere = history(other, old);
        Path boundary = history(other, cutoff);
        Path recentlyFinished = history(other, old);
        Files.setLastModifiedTime(recentlyFinished, FileTime.from(now));
        Path live = history(other, old);
        var owner = ProcessHandle.current();
        Files.writeString(
                live,
                "START\t" + old.toEpochMilli() + "\t" + owner.pid() + "\t"
                        + owner.info().startInstant().orElseThrow().toEpochMilli() + "\tverify\n");
        Files.setLastModifiedTime(live, FileTime.from(old));
        Path unrelated = history(Files.createDirectory(directory.resolve("other")), old);
        Path malformed = history(other, old);
        Files.writeString(malformed, "incomplete");
        Files.setLastModifiedTime(malformed, FileTime.from(old));

        MavenObservation.prune(recording, now.toEpochMilli(), new PrintWriter(new StringWriter()));

        assertThat(expiredHere).doesNotExist();
        assertThat(expiredElsewhere).doesNotExist();
        for (Path kept : List.of(recording, boundary, recentlyFinished, live, unrelated, malformed)) {
            assertThat(kept).exists();
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void pruningDoesNotFollowLinkedCheckoutOrRecordingAndStillCapsTheCurrentHistory() throws IOException {
        Instant now = Instant.parse("2026-12-01T12:00:00Z");
        Path builds = Files.createDirectory(directory.resolve("builds"));
        Path current = Files.createDirectory(builds.resolve("a".repeat(64)));
        Path outside = Files.createDirectory(directory.resolve("outside"));
        Path old = history(outside, now.minus(Duration.ofDays(31)));
        Files.createSymbolicLink(builds.resolve("b".repeat(64)), outside);
        Path link = Files.createSymbolicLink(current.resolve(old.getFileName()), old);
        Path oldest = history(current, now.minusSeconds(10));
        for (int i = 1; i < 10; i++) history(current, now.minusSeconds(i));
        Path recording = history(current, now);

        MavenObservation.prune(recording, now.toEpochMilli(), new PrintWriter(new StringWriter()));

        assertThat(old).exists();
        assertThat(link).isSymbolicLink();
        assertThat(oldest).doesNotExist();
        try (var files = Files.list(current)) {
            assertThat(files.filter(file -> !Files.isSymbolicLink(file))).hasSize(10);
        }
    }

    private static Path history(Path checkout, Instant start) throws IOException {
        Path file = checkout.resolve(start.toEpochMilli() + "-" + UUID.randomUUID() + ".events");
        Files.writeString(
                file,
                "START\t" + start.toEpochMilli() + "\t"
                        + ProcessHandle.current().pid() + "\t1\tverify\nEND\tSUCCESS\t10\n");
        return Files.setLastModifiedTime(file, FileTime.from(start));
    }

    @Test
    void pruningDoesNotRemoveAnOlderLiveLaunch() throws IOException {
        var owner = ProcessHandle.current();
        var events = directory.resolve("launch.events");
        Files.writeString(
                events,
                "START\t1\t" + owner.pid() + "\t"
                        + owner.info().startInstant().orElseThrow().toEpochMilli() + "\tspring-boot:run\n");
        assertThat(MavenObservation.inactive(events)).isFalse();
        Files.writeString(events, "START\t1\t" + owner.pid() + "\t0\tverify\n");
        assertThat(MavenObservation.inactive(events)).isFalse();
        Files.writeString(events, "START\t1\t" + owner.pid() + "\t1\tverify\n");
        assertThat(MavenObservation.inactive(events)).isTrue();
    }

    @Test
    void helpDoesNotConnectToAnApplicationOrRunTheBuild() {
        StringWriter output = new StringWriter();
        int result = BootUiCli.run(
                new String[] {"run", "--help"},
                Map.of(),
                false,
                new PrintWriter(output),
                new PrintWriter(output),
                ignored -> {
                    throw new AssertionError("run is local");
                });
        assertThat(result).isZero();
        assertThat(output.toString())
                .contains("--no-agent", "--no-mcp", "trusted", "by default")
                .doesNotContain("--url", "--token");
    }

    @Test
    void rejectsUnsafeObserverPathsOnlyForBatchWrappers() throws IOException {
        var paths = List.of("C:\\Users\\Developer (local)\\.bootui\\builds");
        RunCommand.Launch.checkWrapperArguments(false, paths);
        assertThatThrownBy(() -> RunCommand.Launch.checkWrapperArguments(true, paths))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Windows build wrapper");
        RunCommand.Launch.checkWrapperArguments(true, List.of("C:\\Users\\App Developer\\.bootui\\builds"));
    }

    @Test
    void prefersWindowsBatchWrappersInTheProjectWorkingDirectory() throws IOException {
        Files.createFile(directory.resolve("mvnw.cmd"));
        Files.createFile(directory.resolve("gradlew.bat"));
        assertThat(RunCommand.Launch.executable(directory, "mvn", true))
                .startsWith("cmd.exe", "/d", "/v:off", "/c")
                .endsWith(directory.resolve("mvnw.cmd").toString());
        assertThat(RunCommand.Launch.observedExecutable(directory, "./mvnw", true))
                .isEqualTo(RunCommand.Launch.executable(directory, "mvn", true));
        assertThat(RunCommand.Launch.observedExecutable(directory, "mvn", true)).endsWith("mvn.cmd");
        assertThat(RunCommand.Launch.executable(directory, "gradle", true))
                .endsWith(directory.resolve("gradlew.bat").toString());
        Files.delete(directory.resolve("gradlew.bat"));
        assertThat(RunCommand.Launch.executable(directory, "gradle", true)).endsWith("gradle.bat");
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring-boot:run", "quarkus:dev"})
    @DisabledOnOs(OS.WINDOWS)
    void mavenLaunchCannotRestoreTheApplicationProcessFromCache(String goal) throws Exception {
        Path wrapper = Files.writeString(directory.resolve("mvnw"), """
                #!/bin/sh
                printf '%s\\n' "$@" > arguments
                exit 17
                """);
        assertThat(wrapper.toFile().setExecutable(true)).isTrue();
        try (var launch = new RunCommand.Launch(directory, "mvn", true, true, new PrintWriter(new StringWriter()))) {
            assertThat(launch.run(List.of("-N", goal))).isEqualTo(17);
            assertThat(Files.readAllLines(directory.resolve("arguments")))
                    .containsExactly("-Dmaven.build.cache.cacheSingleGoal=false", "-N", goal);
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void cleansUpTheForkEvenWhenTheWrapperExitsFirst() throws Exception {
        Path wrapper = Files.writeString(directory.resolve("mvnw"), """
                #!/bin/sh
                sleep 30 &
                echo "$!" > child.pid
                sleep 1
                exit 17
                """);
        assertThat(wrapper.toFile().setExecutable(true)).isTrue();
        ProcessHandle fork;
        Path work;
        try (var launch = new RunCommand.Launch(directory, "mvn", true, true, new PrintWriter(new StringWriter()))) {
            work = launch.work;
            assertThat(launch.run(List.of())).isEqualTo(17);
            fork = ProcessHandle.of(Long.parseLong(
                            Files.readString(directory.resolve("child.pid")).trim()))
                    .orElseThrow();
        }
        fork.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(fork.isAlive()).isFalse();
        assertThat(work).doesNotExist();
    }

    @Test
    void identifiesRenamedAgentsAndRejectsClasspathFilters() throws IOException {
        Path agent = directory.resolve("other agent.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", "example.Agent");
        try (var out = new JarOutputStream(Files.newOutputStream(agent), manifest)) {
            out.finish();
        }
        MavenRun.checkJvmArgs("-javaagent:\"" + agent + "\"");
        manifest.getMainAttributes().putValue("BootUI-Agent-Protocol", "1");
        try (var out = new JarOutputStream(Files.newOutputStream(agent), manifest)) {
            out.finish();
        }
        assertThatThrownBy(() -> MavenRun.checkJvmArgs("-javaagent:\"" + agent + "\""))
                .hasMessageContaining("existing BootUI Java agent");
        Path model = Files.writeString(directory.resolve("pom.xml"), """
                <project><properties><spring-boot.excludeGroupIds>org.springframework.boot</spring-boot.excludeGroupIds>
                </properties></project>
                """);
        assertThatThrownBy(() -> MavenRun.readModel(model)).hasMessageContaining("spring-boot.excludeGroupIds");
    }

    @Test
    void buildsASeparateQuarkusModelWithoutChangingTheHostOrItsManagedDependencies() throws IOException {
        Path app = Files.createDirectory(directory.resolve("orders & billing"));
        String pom = """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion><artifactId>orders</artifactId>
                  <dependencyManagement><dependencies><dependency><artifactId>quarkus-bom</artifactId></dependency></dependencies></dependencyManagement>
                  <dependencies><dependency><artifactId>quarkus-rest</artifactId></dependency></dependencies>
                  <build><plugins>
                    <plugin><artifactId>quarkus-maven-plugin</artifactId><configuration><debug>false</debug></configuration></plugin>
                    <plugin><artifactId>maven-compiler-plugin</artifactId></plugin>
                  </plugins></build>
                </project>
                """;
        Path original = Files.writeString(app.resolve("pom.xml"), pom);
        assertThat(MavenRun.readModel(original).quarkus()).isTrue();
        Path target = directory.resolve("staged.xml");
        QuarkusMavenRun.overlay(app, target, "bootui-quarkus-4", "1.2.3", "-Dtest=run");
        String result = Files.readString(target);
        assertThat(result)
                .containsOnlyOnce("<artifactId>bootui-quarkus-4</artifactId>")
                .containsOnlyOnce("<jvmArgs>-Dtest=run</jvmArgs>")
                .contains(
                        "orders &amp; billing</workingDir>",
                        "<debug>false</debug>",
                        "<artifactId>maven-compiler-plugin</artifactId>");
        assertThat(result.indexOf("bootui-quarkus-4")).isGreaterThan(result.indexOf("</dependencyManagement>"));
        assertThat(Files.readString(original)).isEqualTo(pom);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "<parent/>",
                "<modules/>",
                "<build><directory>../target</directory></build>",
                "<build><sourceDirectory>another</sourceDirectory></build>",
                "<properties><jvm.args>-Xmx1g</jvm.args></properties>",
                "<profiles><profile><activation><file><missing>config.yml</missing></file></activation></profile></profiles>",
                "<profiles><profile><build><directory>../target</directory></build></profile></profiles>",
                "<build><plugins><plugin><configuration><buildDir>../target</buildDir></configuration></plugin></plugins></build>",
                "<build><plugins><plugin><executions><execution><id>default-cli</id><configuration combine.self=\"override\"/></execution></executions></plugin></plugins></build>"
            })
    void rejectsUnsafeQuarkusRelocation(String setting) throws IOException {
        String plugins = "<plugins><plugin><artifactId>quarkus-maven-plugin</artifactId></plugin></plugins>";
        String pom = setting.startsWith("<build>")
                ? setting.contains("<plugin>")
                        ? setting.replace("<plugin>", "<plugin><artifactId>quarkus-maven-plugin</artifactId>")
                        : setting.replace("</build>", plugins + "</build>")
                : setting + "<build>" + plugins + "</build>";
        Files.writeString(directory.resolve("pom.xml"), "<project>" + pom + "</project>");
        assertThatThrownBy(
                        () -> QuarkusMavenRun.overlay(directory, directory.resolve("temporary.xml"), null, "1.0.0", ""))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("standalone Quarkus");
    }

    @Test
    void selectsQuarkusByResolvedCoreAndRefusesDependencyDrift() throws IOException {
        Path file = jar("runtime.jar", false);
        RunClasspath three = read("io.quarkus:quarkus-core:jar:3.40.2:compile:" + file);
        RunClasspath four = read("io.quarkus:quarkus-core:jar:4.0.1:compile:" + file);
        assertThat(QuarkusMavenRun.extension(three)).isEqualTo("bootui-quarkus");
        assertThat(QuarkusMavenRun.extension(four)).isEqualTo("bootui-quarkus-4");
        assertThatThrownBy(() -> three.requireUnchanged(four)).hasMessageContaining("quarkus-core");
        RunClasspath mixed = read("io.quarkus:quarkus-core:jar:4.0.1:compile:" + file
                + "\ncom.julien-dubois.bootui:bootui-quarkus:jar:1.0.0:compile:" + file);
        assertThatThrownBy(() -> QuarkusMavenRun.extension(mixed)).hasMessageContaining("incompatible");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void stagesProfileOnlyQuarkusBeforeDiscoveryAndLeavesProfileSelectionToMaven() throws IOException {
        Files.createDirectories(directory.resolve("src/main/java"));
        Path original = Files.writeString(directory.resolve("pom.xml"), """
                <project><profiles>
                <profile><id>first</id><build><plugins><plugin><configuration><debug>false</debug></configuration>
                  <artifactId>quarkus-maven-plugin</artifactId></plugin></plugins></build></profile>
                <profile><id>dev</id><activation><activeByDefault>true</activeByDefault></activation>
                  <dependencies><dependency><artifactId>quarkus-rest</artifactId></dependency></dependencies>
                  <build><plugins><plugin><artifactId>quarkus-maven-plugin</artifactId></plugin></plugins></build></profile>
                </profiles></project>
                """);
        try (var launch = new RunCommand.Launch(directory, "mvn", true, true, new PrintWriter(new StringWriter()))) {
            assertThat(QuarkusMavenRun.stageIfApplicable(launch)).isTrue();
            Path copy = launch.work.resolve("pom.xml");
            assertThat(copy).hasSameBinaryContentAs(original);
            QuarkusMavenRun.overlay(directory, copy, "bootui-quarkus", "1.2.3", "-Dtest=run");
            String staged = Files.readString(copy);
            assertThat(staged)
                    .containsOnlyOnce("<activeByDefault>true</activeByDefault>")
                    .containsOnlyOnce("<artifactId>bootui-quarkus</artifactId>")
                    .contains("<debug>false</debug>");
            assertThat(staged.indexOf("<artifactId>bootui-quarkus")).isGreaterThan(staged.indexOf("</profiles>"));
            assertThat(staged.split("<jvmArgs>", -1)).hasSize(3);
            assertThat(staged.split("<configuration>", -1)).hasSize(3);
        }
        assertThat(directory.resolve("src/main/java")).isDirectory();
        assertThatThrownBy(() -> MavenRun.readModel(original)).hasMessageContaining("activate its Maven profile");
    }

    @Test
    void leavesASpringApplicationWithAnInactiveQuarkusProfileInItsOriginalDirectory() throws IOException {
        Files.writeString(directory.resolve("pom.xml"), """
                <project><parent><artifactId>spring-boot-starter-parent</artifactId></parent>
                <build><plugins><plugin><artifactId>spring-boot-maven-plugin</artifactId></plugin></plugins></build>
                <profiles><profile><id>other</id><build><plugins><plugin>
                  <artifactId>quarkus-maven-plugin</artifactId>
                </plugin></plugins></build></profile></profiles></project>
                """);
        try (var launch = new RunCommand.Launch(directory, "mvn", true, true, new PrintWriter(new StringWriter()))) {
            assertThat(QuarkusMavenRun.stageIfApplicable(launch)).isFalse();
            assertThat(launch.work.resolve("pom.xml")).doesNotExist();
        }
    }

    @Test
    void alternatePomRetainsMavenConfigurationButNotTheWrapperOrBuildCache() throws IOException {
        Path root = Files.createDirectory(directory.resolve("reactor root"));
        Path module = Files.createDirectory(root.resolve("orders"));
        Path config = Files.createDirectory(root.resolve(".mvn"));
        Path work = Files.createDirectory(directory.resolve("work"));
        String original = "-Dmaven.repo.local=${session.rootDirectory}/repo\n-Dapp=${session.topDirectory}\n";
        Files.writeString(config.resolve("maven.config"), original);
        Files.writeString(config.resolve("jvm.config"), "-Dcache=${MAVEN_PROJECTBASEDIR}/cache");
        Files.writeString(config.resolve("maven-user.properties"), "repo=${session.rootDirectory}/repo");
        Files.createDirectory(config.resolve("wrapper"));
        Files.createDirectory(config.resolve("target"));

        MavenRun.stageConfig(root, module, work);

        Path staged = work.resolve(".mvn");
        assertThat(staged.resolve("maven.config")).hasContent("-Dmaven.repo.local=" + root + "/repo\n-Dapp=" + module);
        assertThat(staged.resolve("jvm.config")).hasContent("-Dcache=" + root + "/cache");
        var properties = new java.util.Properties();
        try (var reader = Files.newBufferedReader(staged.resolve("maven-user.properties"))) {
            properties.load(reader);
        }
        assertThat(properties.getProperty("repo")).isEqualTo(root + "/repo");
        assertThat(staged.resolve("wrapper")).doesNotExist();
        assertThat(staged.resolve("target")).doesNotExist();
        assertThat(Files.readString(config.resolve("maven.config"))).isEqualTo(original);
    }

    @Test
    void quarkusRefusalExplainsAllConstraintsAndUsesTheExistingExtensionAndWrapper() throws IOException {
        Path module = Files.createDirectories(directory.resolve("orders"));
        Files.createDirectories(module.resolve("src/main/java"));
        Files.writeString(directory.resolve("pom.xml"), "<project/>");
        Files.createFile(directory.resolve("mvnw"));
        Files.createFile(directory.resolve("mvnw.cmd"));
        Path pom = Files.writeString(module.resolve("pom.xml"), """
                <project><parent><artifactId>parent</artifactId></parent>
                <dependencies><dependency><artifactId>bootui-quarkus-4</artifactId>
                  <groupId>com.julien-dubois.bootui</groupId></dependency></dependencies>
                <build><resources/><plugins><plugin><artifactId>quarkus-maven-plugin</artifactId>
                  <configuration><jvmArgs>-Dpassword=private-value</jvmArgs></configuration>
                </plugin></plugins></build></project>
                """);
        try (var launch = new RunCommand.Launch(module, "mvn", true, true, new PrintWriter(new StringWriter()))) {
            assertThatThrownBy(() -> QuarkusMavenRun.stageIfApplicable(launch))
                    .hasMessageContaining("a parent POM, custom resource settings, custom JVM arguments")
                    .hasMessageContaining("already declares the BootUI Quarkus extension")
                    .hasMessageContaining(
                            java.io.File.separatorChar == '\\' ? "..\\mvnw.cmd quarkus:dev" : "../mvnw quarkus:dev")
                    .hasMessageNotContaining("private-value");
            Files.writeString(
                    pom,
                    Files.readString(pom)
                            .replace("<dependencies>", "<dependencyManagement><dependencies>")
                            .replace("</dependencies>", "</dependencies></dependencyManagement>"));
            assertThatThrownBy(() -> QuarkusMavenRun.stageIfApplicable(launch))
                    .hasMessageContaining("add the matching Quarkus extension")
                    .hasMessageNotContaining("already declares");
            assertThat(launch.work.resolve("pom.xml")).doesNotExist();
        }
    }

    @Test
    void refusesAmbiguousBuildsAndAggregators() throws IOException {
        assertThatThrownBy(() -> RunCommand.buildTool(directory))
                .hasMessageContaining("found no pom.xml")
                .hasMessageContaining("Change to the application module")
                .hasMessageNotContaining("not both");
        Files.createFile(directory.resolve("pom.xml"));
        Files.createFile(directory.resolve("build.gradle.kts"));
        assertThatThrownBy(() -> RunCommand.buildTool(directory)).hasMessageContaining("not both");
        Path model = Files.writeString(
                directory.resolve("model.xml"), "<project><modules><module>app</module></modules></project>");
        assertThatThrownBy(() -> MavenRun.readModel(model)).hasMessageContaining("application module");
        Files.writeString(model, "<project><subprojects><subproject>app</subproject></subprojects></project>");
        assertThatThrownBy(() -> MavenRun.readModel(model)).hasMessageContaining("application module");
    }

    @Test
    void declaredReactorGroupsHistoryWithoutChangingWhichWrapperExecutes() throws IOException {
        Path child = Files.createDirectories(directory.resolve("services/orders"));
        Files.writeString(child.resolve("pom.xml"), "<project/>");
        Files.createDirectory(directory.resolve(".mvn"));
        Path parent = Files.writeString(directory.resolve("pom.xml"), "<project/>");
        Map<String, String> pin = Map.of("BOOTUI_MAVEN_ROOT", directory.toString());
        var messages = new StringWriter();
        var diagnostics = new PrintWriter(messages);
        assertThat(MavenRun.baseDirectory(child)).isEqualTo(child);
        Path other = Files.createDirectory(directory.resolve("other"));
        Files.writeString(other.resolve("pom.xml"), "<project/>");
        assertThatThrownBy(() ->
                        MavenCommand.commandRoot(child, Map.of("BOOTUI_MAVEN_ROOT", other.toString()), diagnostics))
                .hasMessageContaining("does not match");
        assertThat(MavenCommand.commandRoot(child, pin, diagnostics)).isEqualTo(directory);
        Files.writeString(parent, "<project>");
        assertThat(MavenCommand.commandRoot(child, Map.of(), diagnostics)).isEqualTo(child);
        assertThat(messages.toString()).contains("ancestor POM");
        Files.writeString(parent, "<project><modules><module>services/orders</module></modules></project>");
        assertThat(MavenRun.baseDirectory(child)).isEqualTo(child);
        assertThat(MavenCommand.commandRoot(child, Map.of(), diagnostics)).isEqualTo(directory);
        assertThat(MavenCommand.commandRoot(child, pin, diagnostics)).isEqualTo(directory);
        assertThat(MavenCommand.commandRoot(child, Map.of("BOOTUI_MAVEN_ROOT", child.toString()), diagnostics))
                .isEqualTo(child);
        Path work = Files.createDirectory(directory.resolve("work"));
        Files.writeString(directory.resolve(".mvn/jvm.config"), "-Dmaven.ext.class.path=other.jar");
        assertThatThrownBy(() -> MavenObservation.checkConfiguration(child, work))
                .hasMessageContaining("observer");
    }

    @Test
    void respectsModulesWrapperRepositoriesAndOnlyLaunchTimeExclusions() throws IOException {
        Path module = Files.createDirectory(directory.resolve("app"));
        Files.createDirectory(directory.resolve(".mvn"));
        Files.createFile(directory.resolve("pom.xml"));
        assertThat(MavenRun.baseDirectory(module)).isEqualTo(directory);
        Path model = Files.writeString(module.resolve("pom.xml"), """
                <project><repositories><repository><id>private</id>
                <url>https://repo.example/maven</url><snapshots><enabled>false</enabled></snapshots>
                </repository></repositories>
                <build><plugins><plugin><artifactId>spring-boot-maven-plugin</artifactId>
                <executions><execution><id>repackage</id><configuration><includes/></configuration></execution></executions>
                <configuration><excludes><exclude><groupId>org.projectlombok</groupId><artifactId>lombok</artifactId>
                </exclude></excludes></configuration></plugin></plugins></build></project>
                """);
        var config = MavenRun.readModel(model);
        assertThat(config.excluded()).containsExactly("org.projectlombok:lombok");
        assertThat(config.repositories())
                .contains("https://repo.example/maven", "<snapshots><enabled>false</enabled></snapshots>");
    }

    @Test
    void keepsExtraEntriesAndOtherAgentsButRejectsAPluginListThatWouldOverrideInjection() throws IOException {
        Path model = directory.resolve("model.xml");
        String project = """
                <project><properties>
                <spring-boot.run.agents>existing.jar</spring-boot.run.agents>
                <spring-boot.run.additional-classpath-elements>my classes,example.jar</spring-boot.run.additional-classpath-elements>
                </properties><build><plugins><plugin><artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>%s</configuration></plugin></plugins></build></project>
                """;
        var config = MavenRun.readModel(Files.writeString(model, project.formatted("")));
        assertThat(MavenRun.property("classpath", config.extra(), List.of(Path.of("new.jar"))))
                .isEqualTo("-Dclasspath=my classes,example.jar,new.jar");
        assertThat(config.agents()).isEqualTo("existing.jar");
        Files.writeString(model, project.formatted("<agents><agent>custom.jar</agent></agents>"));
        assertThatThrownBy(() -> MavenRun.readModel(model)).hasMessageContaining("Cannot safely merge");
    }

    @Test
    void comparesCoordinatesNotFileNamesExcludesTestOnlyDependenciesAndSeparatesTheAgent() throws IOException {
        Path starter = jar("the starter.jar", true);
        Path existing = jar("same.jar", false);
        Path extra = jar("other.jar", false);
        Path agent = jar("agent.jar", false);
        RunClasspath host = host("""
                example:lib:jar:2.0:provided:%s (optional) -- module example [auto]
                another:lib:jar:1.0:test:%s
                """.formatted(existing, extra));
        RunClasspath resolved = read("""
                com.julien-dubois.bootui:bootui-spring-boot-starter:jar:1.0.0:compile:%s
                example:lib:jar:1.0:runtime:%s
                another:lib:jar:1.0:runtime:%s
                ch.qos.logback:logback-classic:jar:1.2:compile:%s
                com.julien-dubois.bootui:bootui-agent:jar:1.0.0:compile:%s
                """.formatted(starter, extra, extra, existing, agent));
        RunClasspath.Selection selection = host.select(resolved, "1.0.0", true);
        assertThat(selection.jars()).containsExactly(starter, extra);
        assertThat(selection.agent()).isEqualTo(agent);
    }

    @Test
    void refusesFrameworkAndDuplicateBootUiRuntimesBeforeStagingThePlainEntryPoint() throws IOException {
        Path jar = jar("application.jar", false);
        try (var launch = new RunCommand.Launch(directory, "gradle", true, true, new PrintWriter(new StringWriter()))) {
            for (String dependency : List.of(
                    "io.quarkus:quarkus-core",
                    "org.springframework.boot:spring-boot",
                    "com.julien-dubois.bootui:bootui-standalone")) {
                var host = read(dependency + ":jar:1.0:runtime:" + jar);
                assertThatThrownBy(() -> PlainJavaRun.prepare(launch, host, read(""), "demo.Orders"))
                        .isInstanceOf(IOException.class)
                        .hasMessageContaining("Plain Java launch");
            }
            assertThat(launch.marker).doesNotExist();
        }
    }

    @Test
    void plainJavaRejectsInheritedOverridesWithoutEchoingValues() throws IOException {
        for (String name : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) {
            PlainJavaRun.checkEnvironment(Map.of(name, "-Xmx128m -Dbootui.read-only=true"));
            for (String flag : List.of(
                    "-javaagent:private.jar", "@private", "'--class-path=private'", "-Djava.class.path=private")) {
                assertThatThrownBy(() -> PlainJavaRun.checkEnvironment(Map.of(name, "-Xmx64m " + flag)))
                        .isInstanceOf(IOException.class)
                        .hasMessageContaining(name)
                        .hasMessageNotContaining("private");
            }
        }
    }

    @Test
    void rejectsMixedBootVersionsAndOlderStartersInsteadOfLayeringAnotherStarter() throws IOException {
        Path legacy = jar("old.jar", false);
        RunClasspath mixed = host("org.springframework.boot:spring-boot-actuator:jar:4.1.2:compile:" + legacy);
        assertThatThrownBy(mixed::springVersion).hasMessageContaining("Actuator");
        RunClasspath installed =
                host("com.julien-dubois.bootui:bootui-spring-boot-starter:jar:1.0.0:compile:" + legacy);
        assertThatThrownBy(() -> installed.bootUiVersion("2.0.0")).hasMessageContaining("Upgrade the starter");
    }

    private RunClasspath host(String extra) throws IOException {
        Path jar = Files.createTempFile(directory, "host", ".jar");
        return read("""
                org.springframework.boot:spring-boot:jar:4.2.0:compile:%s
                org.springframework:spring-core:jar:7.1.0:compile:%s
                org.springframework:spring-webflux:jar:7.1.0:compile:%s
                """.formatted(jar, jar, jar) + extra);
    }

    private RunClasspath read(String list) throws IOException {
        return RunClasspath.read(Files.writeString(directory.resolve("list"), list));
    }

    private Path jar(String name, boolean supported) throws IOException {
        Path jar = directory.resolve(name);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            if (supported) {
                out.putNextEntry(new JarEntry("META-INF/bootui-run-supported"));
                out.write('1');
            }
        }
        return jar;
    }
}
