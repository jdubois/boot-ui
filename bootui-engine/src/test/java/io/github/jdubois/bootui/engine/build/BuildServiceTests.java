package io.github.jdubois.bootui.engine.build;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.core.dto.BuildRuleResultDto;
import io.github.jdubois.bootui.core.dto.MavenBuildReport;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Period;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.mcp.McpAgentViews;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildServiceTests {
    @TempDir
    Path root;

    private BuildService service;
    private Map<String, String> environment;

    @BeforeEach
    void setUp() throws IOException {
        environment = Map.of("BOOTUI_HOME", root.resolve("home").toString());
        service = new BuildService(root, environment);
        Files.createDirectories(root.resolve(".mvn/wrapper"));
        pom("");
    }

    private void pom(String body) throws IOException {
        Files.writeString(root.resolve("pom.xml"), "<project>" + body + "</project>");
    }

    private List<String> findings() {
        var report = service.scan();
        assertThat(report.evidence().usable()).isTrue();
        return report.results().stream().map(BuildRuleResultDto::id).toList();
    }

    @Test
    void mavenDoctorAndAdvisorKeepTheSameRulesAndWorkspace() throws IOException {
        Files.writeString(root.resolve(".mvn/maven.config"), "-fn\n-U\n");
        var local = MavenDoctorScanner.scan(root);
        var report = service.scan();
        assertThat(report.scan().analyzer()).isEqualTo("Maven");
        assertThat(report.workspace()).isEqualTo(service.report().workspace());
        assertThat(report.workspace().pom()).isEqualTo("pom.xml");
        assertThat(report.rules()).hasSize(41).zipSatisfy(local.rules(), (row, check) -> {
            assertThat(row.id()).isEqualTo(check.rule().id());
            assertThat(row.status()).isEqualTo(check.status());
            assertThat(row.snippet()).isEqualTo(check.snippet());
            assertThat(row.followUpSnippets()).isEqualTo(check.followUpSnippets());
        });
        assertThat(report.results())
                .extracting(BuildRuleResultDto::id)
                .containsExactly("BUILD-TEST-001", "BUILD-SPEED-001");
    }

    @Test
    void checksConfigurationSyntaxOnlyWhenTheWrapperVersionEstablishesIt() throws IOException {
        Path wrapper = root.resolve(".mvn/wrapper/maven-wrapper.properties");
        String distribution =
                "distributionType=only-script\nwrapperUrl=https://example.org/old.jar\ndistributionUrl=file:///apache-maven-";
        Files.writeString(root.resolve(".mvn/jvm.config"), "# privatevalue\n-Xmx512m\n");
        Files.writeString(root.resolve(".mvn/maven.config"), "-B -Dprivatevalue=hidden\n-Dlabel=with spaces\n");
        assertThat(findings()).isEmpty();
        Files.writeString(wrapper, distribution + "3.8.9-bin.zip");
        assertThat(findings()).containsExactly("BUILD-CONFIG-002");
        Files.writeString(wrapper, distribution + "3.10.3-bin.zip");
        assertThat(findings()).containsExactly("BUILD-CONFIG-001", "BUILD-CONFIG-002");
        assertThat(service.lastReport().toString()).doesNotContain("privatevalue", "hidden");
        Files.writeString(wrapper, distribution + "4.0.0-rc-7-bin.zip");
        assertThat(findings()).containsExactly("BUILD-CONFIG-001");
        Files.writeString(root.resolve(".mvn/maven.config"), "-B\n-Dlabel=a path -X\n-UM\n");
        assertThat(findings()).containsExactly("BUILD-SPEED-001");
    }

    @Test
    void checksEachPluginListAndExecutionNamespaceSeparately() throws IOException {
        String plugin = "<plugin><artifactId>maven-compiler-plugin</artifactId><version>3.16.0</version></plugin>";
        String repeated = plugin.replace("<artifactId>", "<groupId>org.apache.maven.plugins</groupId><artifactId>");
        String execution = "<executions><execution/><execution><id>default</id></execution></executions>";
        String managed = "<pluginManagement><plugins>" + plugin + "</plugins></pluginManagement>";
        pom("<build>" + managed + "<plugins>" + plugin + repeated.replace("</plugin>", execution + "</plugin>")
                + "</plugins></build>");
        assertThat(findings()).containsExactly("BUILD-MODEL-008", "BUILD-MODEL-009");
        pom("<build>" + managed + "<plugins>" + plugin + repeated.replace("org.apache.maven.plugins", "example")
                + "</plugins></build>");
        assertThat(findings()).isEmpty();
        pom("<build>" + managed.replace("3.16.0", "[3,4)") + "</build>");
        assertThat(findings()).containsExactly("BUILD-MODEL-002");
    }

    @Test
    void pluginVersionsFollowLocalManagementAndTheWrapperSuperPom() throws IOException {
        Path wrapper = root.resolve(".mvn/wrapper/maven-wrapper.properties");
        pom("""
                <build><pluginManagement><plugins><plugin><artifactId>maven-compiler-plugin</artifactId>
                <version>3.16.0</version></plugin></plugins></pluginManagement><plugins>
                <plugin><artifactId>maven-compiler-plugin</artifactId><configuration>
                <useIncrementalCompilation>false</useIncrementalCompilation></configuration></plugin>
                <plugin><artifactId>maven-antrun-plugin</artifactId></plugin></plugins></build>
                """);
        Files.writeString(wrapper, "distributionUrl=file:///apache-maven-3.9.11-bin.zip");
        assertThat(findings()).containsExactly("BUILD-MODEL-007");
        Files.writeString(wrapper, "distributionUrl=file:///apache-maven-3.10.3-bin.zip");
        assertThat(findings()).containsExactlyInAnyOrder("BUILD-MODEL-003", "BUILD-MODEL-007");
    }

    @Test
    void checksActualTestGoalsAndLocalExecutionOverrides() throws IOException {
        String failsafe = """
                <build><defaultGoal>clean integration-test</defaultGoal><plugins><plugin>
                <artifactId>maven-failsafe-plugin</artifactId><version>3.6.1</version>
                <configuration><skip>true</skip><forkCount>0</forkCount><argLine>-Xmx512m</argLine></configuration>
                %s</plugin></plugins></build>
                """;
        assertThat(Files.exists(root.resolve("target"))).isFalse();
        pom(failsafe.formatted(""));
        assertThat(findings()).containsExactly("BUILD-TEST-009");
        pom("<parent><artifactId>external</artifactId></parent>" + failsafe.formatted(""));
        assertThat(findings()).isEmpty();
        String both = """
                <executions><execution><configuration><skip>false</skip><forkCount>1</forkCount></configuration>
                <goals><goal>integration-test</goal><goal>verify</goal></goals></execution></executions>
                """;
        pom(failsafe.formatted(both));
        assertThat(findings()).containsExactly("BUILD-TEST-008");
        pom(failsafe.formatted(both)
                .replace("clean integration-test", "verify")
                .replace("<forkCount>1</forkCount>", ""));
        assertThat(findings()).containsExactly("BUILD-TEST-004");
        pom(failsafe.formatted(both)
                .replace("clean integration-test", "verify")
                .replace("<skip>false</skip>", "<skipTests>true</skipTests><skip>false</skip>"));
        assertThat(findings()).containsExactly("BUILD-TEST-002");
    }

    @Test
    void detectsDisabledDefaultTestsAndAvoidsParallelAdviceWhenTestsCannotFork() throws IOException {
        var config = root.resolve(".mvn/maven.config");
        Files.writeString(config, "-DforkCount=0\n-DargLine=-javaagent:privatevalue\n");
        pom("<modules><module>app</module></modules>");
        Files.writeString(Files.createDirectory(root.resolve("app")).resolve("pom.xml"), "<project/>");
        assertThat(findings()).containsExactly("BUILD-TEST-004");
        assertThat(service.lastReport().toString()).doesNotContain("privatevalue");
        assertThat(service.lastReport().rules())
                .noneMatch(r -> r.id().equals("BUILD-SPEED-004") && r.status().equals("TIP"));
        Files.writeString(config, "-DreuseForks=false\n");
        String surefire = """
                <build><plugins><plugin><artifactId>maven-surefire-plugin</artifactId>
                <executions><execution><id>default-test</id><phase>none</phase></execution>%s</executions>
                </plugin></plugins></build>
                """;
        pom(surefire.formatted(""));
        assertThat(findings()).containsExactly("BUILD-TEST-002");
        pom(surefire.formatted("<execution><id>replacement</id><goals><goal>test</goal></goals></execution>"));
        assertThat(findings()).isEmpty();
        assertThat(service.lastReport().rules())
                .anyMatch(r -> r.id().equals("BUILD-TEST-005") && r.status().equals("TIP"));
    }

    @Test
    void declaredNestedModulesShareHistoryButUnrelatedProjectsAndBoundariesDoNot() throws IOException {
        Path app = Files.createDirectories(root.resolve("services/orders"));
        Files.writeString(app.resolve("pom.xml"), "<project/>");
        Path directory = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Files.writeString(
                directory.resolve("1700000000000-00000000-0000-0000-0000-000000000001.events"),
                "START\t1700000000000\t1\t0\tverify\nEND\tSUCCESS\t10\n");
        var child = new BuildService(app, environment);
        assertThat(child.report().builds()).isEmpty();
        Files.writeString(app.getParent().resolve("pom.xml"), "<project/>");
        for (String section : List.of(
                "<modules><module>services/orders</module></modules>",
                "<modules><module>services/orders/pom.xml</module></modules>",
                "<subprojects><subproject>./services/orders</subproject></subprojects>")) {
            pom(section);
            assertThat(child.report().builds()).hasSize(1);
            var workspace = child.lastReport().workspace();
            assertThat(workspace.pom()).isEqualTo("../../pom.xml");
            assertThat(workspace.checkoutId())
                    .isEqualTo(service.report().workspace().checkoutId());
            assertThat(workspace.historyId())
                    .isEqualTo(service.report().workspace().historyId());
            assertThat(child.scan().workspace()).isEqualTo(workspace);
            assertThat(child.lastReport().scan().message()).contains("checked: 2");
        }
        for (String marker : List.of(".git", ".mvn")) {
            Path boundary = Files.createDirectory(app.getParent().resolve(marker));
            assertThat(child.report().builds()).isEmpty();
            assertThat(child.lastReport().scan().status()).isEqualTo("NOT_SCANNED");
            Files.delete(boundary);
        }
        child.scan();
        pom("");
        assertThat(child.lastReport().scan().status()).isEqualTo("NOT_SCANNED");
        assertThat(child.report().builds()).isEmpty();
        assertThat(child.scan().scan().message()).contains("checked: 1");
    }

    @Test
    void explicitRootSelectsOnePomWithoutExposingPathsOrGuessingAtBadOverrides() throws IOException {
        Path other = Files.createDirectory(root.resolve("other"));
        Files.writeString(other.resolve("pom.xml"), "<project/>");
        Files.createFile(root.resolve("build.gradle"));
        assertThat(service.unavailableReason()).contains("Both Maven and Gradle");
        var pinned = new BuildService(
                other,
                Map.of(
                        "BOOTUI_MAVEN_ROOT",
                        root.toString(),
                        "BOOTUI_HOME",
                        root.resolve("private-home").toString()));
        assertThat(pinned.available()).isTrue();
        var info = pinned.scan().workspace();
        assertThat(info.pom()).isEqualTo("BOOTUI_MAVEN_ROOT/pom.xml");
        assertThat(info.checkoutId()).isEqualTo(MavenWorkspace.checkoutId(root));
        assertThat(info.historyId())
                .isNotEqualTo(MavenWorkspace.historyId(MavenWorkspace.historyDirectory(root, environment)));
        assertThat(info.toString()).doesNotContain(root.toString(), "private-home");
        assertThat(pinned.report().workspace()).isEqualTo(info);
        for (String invalid : List.of(
                "",
                "relative",
                root.resolve("missing").toString(),
                root.resolve("pom.xml").toString())) {
            var rejected = new BuildService(other, Map.of("BOOTUI_MAVEN_ROOT", invalid));
            assertThat(rejected.available()).isFalse();
            assertThat(rejected.unavailableReason()).contains("BOOTUI_MAVEN_ROOT");
            assertThat(rejected.report().available()).isFalse();
        }
    }

    @Test
    void discoveryDoesNotParseAncestorsForAvailabilityOrTrustAnUnsafeDeclaration() throws IOException {
        Path child = Files.createDirectories(root.resolve("services/app"));
        Files.writeString(child.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("pom.xml"), "<!DOCTYPE project SYSTEM 'file:///unread'><project/>");
        var nested = new BuildService(child, environment);
        assertThat(nested.available()).isTrue();
        assertThat(nested.report().available()).isTrue();
        assertThat(nested.lastReport().workspace().notice())
                .contains("ancestor POM")
                .doesNotContain("unread");
        assertThat(nested.scan().scan().message()).contains("checked: 1");
        var launched = new BuildService(
                root.resolve("target"),
                Map.of(
                        "BOOTUI_RUN_DIRECTORY",
                        "launch",
                        "BOOTUI_RUN_MAVEN_PROJECT",
                        child.toString(),
                        "BOOTUI_HOME",
                        environment.get("BOOTUI_HOME")));
        assertThat(launched.report().workspace()).isEqualTo(nested.lastReport().workspace());
    }

    @Test
    void readsArePassiveAndTheScanIsBoundToALocalCheckout() throws IOException {
        Files.writeString(root.resolve("pom.xml"), "<!DOCTYPE project SYSTEM 'file:///unread'><project/>");
        assertThat(service.available()).isTrue();
        assertThat(service.lastReport().scan().status()).isEqualTo("NOT_SCANNED");
        assertThat(service.report().builds()).isEmpty();
        assertThat(root.resolve("home")).doesNotExist();
        var failed = service.scan();
        assertThat(failed.scan().status()).isEqualTo("FAILED");
        assertThat(failed.evidence().usable()).isFalse();
        assertThat(failed.toString()).doesNotContain("unread");
        Files.createFile(root.resolve("build.gradle.kts"));
        assertThat(service.available()).isFalse();
        assertThat(service.report().available()).isFalse();
    }

    @Test
    void findingsArePagedDismissibleAndNeverEchoConfigurationValues() throws IOException {
        Files.writeString(
                root.resolve(".mvn/wrapper/maven-wrapper.properties"),
                "distributionUrl=http://user:privatevalue@example.org/x.zip\nwrapperUrl=https://example.org/x.jar\n");
        Files.writeString(
                root.resolve(".mvn/maven.config"),
                "-fn\n-DskipTests\n-Dmaven.repo.local=.m2\n-U\n-X\n-Dpassword=privatevalue\n");
        pom("<properties><maven.test.failure.ignore>true</maven.test.failure.ignore></properties>");
        service.setViolationRetentionLimit(() -> 2);
        var scan = service.scan();
        assertThat(scan.scan().status()).isEqualTo("SCANNED");
        assertThat(scan.toString()).doesNotContain("privatevalue", "example.org");
        assertThat(scan.results())
                .extracting(BuildRuleResultDto::id)
                .containsExactlyInAnyOrder(
                        "BUILD-WRAPPER-002",
                        "BUILD-WRAPPER-003",
                        "BUILD-WRAPPER-004",
                        "BUILD-TEST-001",
                        "BUILD-TEST-002",
                        "BUILD-REACTOR-003",
                        "BUILD-SPEED-001");
        assertThat(scan.violationDetails().truncated()).isTrue();
        String id = scan.violationDetails().scanId();
        var page = service.ruleViolations("BUILD-TEST-001", id, 0, 1);
        assertThat(page.violationCount()).isEqualTo(2);
        assertThat(page.violations()).hasSize(1);
        var filtered = service.applyDismissals(scan, Set.of("BUILD-TEST-001"));
        assertThat(filtered.violationsFound()).isEqualTo(scan.violationsFound() - 2);
        assertThat(filtered.scan().violationsFound()).isEqualTo(filtered.violationsFound());
        assertThat(filtered.severityCounts().stream().mapToInt(c -> c.count()).sum())
                .isEqualTo(filtered.violationsFound());
        assertThat(service.lastReport()).isSameAs(scan);
        service.scan();
        assertThatThrownBy(() -> service.ruleViolations("BUILD-TEST-001", id, 0, 1))
                .isInstanceOf(AdvisorViolationException.class);
    }

    @Test
    void understandsLocalManagementAndSeparatesExperimentsFromDefects() throws IOException {
        pom("""
                <groupId>a</groupId><artifactId>parent</artifactId>
                <modules><module>app</module><module>../outside</module></modules>
                <properties><maven.compiler.release>17</maven.compiler.release></properties>
                <build><pluginManagement><plugins><plugin><artifactId>sample-plugin</artifactId><version>1</version>
                </plugin></plugins></pluginManagement></build>
                """);
        Path app = Files.createDirectory(root.resolve("app"));
        Files.writeString(app.resolve("pom.xml"), """
                <project><parent><groupId>a</groupId><artifactId>parent</artifactId></parent>
                <properties><maven.compiler.target>8</maven.compiler.target></properties>
                <profiles><profile><properties><skipTests>true</skipTests></properties></profile></profiles>
                <build><plugins><plugin><artifactId>sample-plugin</artifactId></plugin>
                <plugin><artifactId>maven-failsafe-plugin</artifactId><version>3.6.1</version><executions>
                <execution><id>run</id><goals><goal>integration-test</goal></goals></execution>
                <execution><id>check</id><goals><goal>verify</goal></goals></execution>
                </executions></plugin></plugins></build></project>
                """);
        assertThat(MavenWorkspace.find(app, environment).root()).isEqualTo(root);
        var scan = new BuildService(app, environment).scan();
        assertThat(scan.scan().status()).isEqualTo("PARTIAL");
        assertThat(scan.evidence().coverageComplete()).isFalse();
        assertThat(scan.violationsFound()).isZero();
        assertThat(scan.rules())
                .filteredOn(r -> r.status().equals("TIP"))
                .extracting(BuildRuleResultDto::id)
                .containsExactlyInAnyOrder(
                        "BUILD-REACTOR-001", "BUILD-SPEED-003", "BUILD-SPEED-004", "BUILD-CACHE-005");
    }

    @Test
    void worktreeRepositoriesDistinguishSharedInstallsFromIsolatedDownloads() throws IOException {
        Files.createFile(root.resolve(".git"));
        Path config = root.resolve(".mvn/maven.config");
        String local = "-Dmaven.repo.local=";
        String fallback = "-Dmaven.repo.local.tail=";
        Path global = Path.of(System.getProperty("user.home"), ".m2", "repository");
        Path privateRepo = root.resolve("private repo");
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-002");
        Files.writeString(config, local + global);
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-004");
        Files.writeString(config, local + privateRepo + "\n" + fallback + root.resolve("releases") + "," + global);
        var shared = service.scan();
        assertThat(shared.results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-004");
        assertThat(shared.toString()).doesNotContain(global.toString(), privateRepo.toString());
        Files.writeString(config, local + privateRepo + "\n" + fallback + "relative," + privateRepo.resolve("nested"));
        assertThat(service.scan().results())
                .extracting(BuildRuleResultDto::id)
                .containsExactlyInAnyOrder("BUILD-REACTOR-003", "BUILD-REACTOR-005");
        Files.writeString(config, local + privateRepo + "\n" + fallback + privateRepo);
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-005");
        Files.writeString(config, "-Dmaven.repo.local.head=" + privateRepo + "\n" + local + global);
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-004");
        Files.writeString(config, "--define=maven.repo.local.head=" + privateRepo);
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-004");
        Files.writeString(config, "-D\nmaven.repo.local=" + privateRepo + "\n--define=maven.repo.local.tail=relative");
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-003");
        Files.writeString(config, local + privateRepo + "\n" + fallback + root.resolve("private repo releases"));
        assertThat(service.scan().results()).isEmpty();
        assertThat(privateRepo).doesNotExist();
    }

    @Test
    void nestedMavenRootChecksTheGitWorktreeAndWrapperSpecificRepositoryChain() throws IOException {
        Files.createFile(root.resolve(".git"));
        Path backend = Files.createDirectories(root.resolve("backend"));
        Files.writeString(backend.resolve("pom.xml"), "<project/>");
        Path settings = Files.createDirectories(backend.resolve(".mvn/wrapper"));
        Path wrapper = settings.resolve("maven-wrapper.properties");
        Path config = backend.resolve(".mvn/maven.config");
        var nested = new BuildService(backend, environment);
        String local = "-Dmaven.repo.local=" + root.resolve(".m2");
        Files.writeString(wrapper, "distributionUrl=https://example.org/apache-maven-3.9.10-bin.zip");
        Files.writeString(config, local + "\n-Dmaven.repo.local.tail=~/.m2/repository/installed");
        assertThat(nested.scan().results()).extracting(BuildRuleResultDto::id).contains("BUILD-REACTOR-004");
        Files.writeString(config, local + "\n-Dmaven.repo.local.tail=~/.m2/releases");
        assertThat(nested.scan().results())
                .extracting(BuildRuleResultDto::id)
                .noneMatch(id -> id.startsWith("BUILD-REACTOR-"));
        Files.writeString(wrapper, "distributionUrl=https://example.org/apache-maven-3.9.9-bin.zip");
        Files.writeString(
                config, "-Dmaven.repo.local.head=" + root.resolve(".m2") + "\n-Dmaven.repo.local.tail=~/.m2/releases");
        var legacy = nested.scan();
        assertThat(legacy.results())
                .extracting(BuildRuleResultDto::id)
                .contains("BUILD-REACTOR-002", "BUILD-REACTOR-003");
        assertThat(legacy.evidence().coverageComplete()).isFalse();
    }

    @Test
    void splitNeedsAnExplicitNonDefaultLocalPrefixInAWorktree() throws IOException {
        Files.createFile(root.resolve(".git"));
        Path config = root.resolve(".mvn/maven.config");
        Files.writeString(
                config, "-Daether.enhancedLocalRepository.split=true\n-Daether.lrm.enhanced.localPrefix=other");
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-REACTOR-002");
        for (String key : List.of("aether.enhancedLocalRepository", "aether.lrm.enhanced")) {
            String split = "-D" + key + ".split=true\n";
            for (String prefix : List.of("", "installed", "${branch}")) {
                Files.writeString(config, split + "-D" + key + ".localPrefix=" + prefix);
                assertThat(service.scan().results())
                        .extracting(BuildRuleResultDto::id)
                        .containsExactly("BUILD-REACTOR-002");
            }
            Files.writeString(config, split + "-D" + key + ".localPrefix=worktrees/orders");
            var prefixed = service.scan();
            assertThat(prefixed.results()).isEmpty();
            assertThat(prefixed.evidence().coverageComplete()).isFalse();
        }
    }

    @Test
    void advisesOnceOnCoreExtensionDownloadsWithoutScoringOrAssumingMissingSettings() throws IOException {
        String extension = """
                <extension><groupId>example</groupId><artifactId>first</artifactId><version>1</version></extension>
                """;
        pom("<build><extensions>" + extension + "</extensions></build>");
        Path file = root.resolve(".mvn/extensions.xml");
        String id = "BUILD-REPOSITORY-001";
        assertThat(service.scan().rules())
                .noneMatch(r -> r.id().equals(id) && r.status().equals("TIP"));
        Files.writeString(file, "<extensions><extension/></extensions>");
        assertThat(service.scan().rules())
                .noneMatch(r -> r.id().equals(id) && r.status().equals("TIP"));

        Files.writeString(file, "<extensions>" + extension + extension.replace("first", "second") + "</extensions>");
        Path config = root.resolve(".mvn/maven.config");
        Files.writeString(config, "--settings\nprivate-settings.xml\n");
        assertThat(findings()).isEmpty();
        var report = service.lastReport();
        assertThat(report.violationsFound()).isZero();
        assertThat(report.rules())
                .filteredOn(r -> r.id().equals(id))
                .singleElement()
                .satisfies(tip -> {
                    assertThat(tip.status()).isEqualTo("TIP");
                    assertThat(tip.violationCount()).isZero();
                    assertThat(tip.snippet()).startsWith("mvn --settings").doesNotContain("private-settings.xml");
                });

        Files.writeString(config, "--offline\n");
        assertThat(service.scan().rules())
                .noneMatch(r -> r.id().equals(id) && r.status().equals("TIP"));
    }

    @Test
    void cacheTrialIsUnscoredOptInAndItsOwnExampleProtectsTestsAndInstall() throws IOException {
        pom("<packaging>pom</packaging><modules><module>app</module></modules>");
        Files.writeString(Files.createDirectory(root.resolve("app")).resolve("pom.xml"), "<project/>");
        Path wrapper = root.resolve(".mvn/wrapper/maven-wrapper.properties");
        Files.writeString(wrapper, "distributionUrl=https://example.org/apache-maven-3.8.9-bin.zip\n");
        assertThat(service.scan().rules())
                .filteredOn(r -> r.status().equals("TIP"))
                .extracting(BuildRuleResultDto::id)
                .doesNotContain("BUILD-CACHE-005");
        Files.delete(wrapper);
        var report = service.scan();
        assertThat(report.violationsFound()).isZero();
        assertThat(report.violationDetails().total()).isZero();
        var trial = report.rules().stream()
                .filter(r -> r.id().equals("BUILD-CACHE-005"))
                .findFirst()
                .orElseThrow();
        assertThat(trial.status()).isEqualTo("TIP");
        assertThat(trial.followUpSnippets().get("Compare three local builds"))
                .contains("enabled=false", "enabled=true");
        Path extensions = root.resolve(".mvn/extensions.xml");
        Path cache = root.resolve(".mvn/maven-build-cache-config.xml");
        assertThat(extensions).doesNotExist();
        assertThat(cache).doesNotExist();
        Files.writeString(cache, trial.snippet());
        Files.writeString(extensions, trial.followUpSnippets().get(".mvn/extensions.xml"));
        assertThat(service.scan().rules())
                .filteredOn(r -> r.id().startsWith("BUILD-CACHE-"))
                .allMatch(r -> r.status().equals("SKIPPED"));
        Files.writeString(root.resolve(".mvn/maven.config"), "-Dmaven.build.cache.enabled=true\n");
        var enabled = service.scan();
        assertThat(enabled.results()).isEmpty();
        assertThat(enabled.rules())
                .filteredOn(r -> r.status().equals("PASSED"))
                .extracting(BuildRuleResultDto::id)
                .contains("BUILD-CACHE-001", "BUILD-CACHE-002", "BUILD-CACHE-003");
        assertThat(enabled.rules())
                .anyMatch(r -> r.id().equals("BUILD-CACHE-007")
                        && r.status().equals("TIP")
                        && r.snippet().contains("skipCache=true")
                        && r.snippet().contains("bootui maven observe -- mvn "));
        Files.writeString(
                root.resolve(".mvn/maven.config"), "-Dmaven.build.cache.enabled=true\n-Dmaven.test.skip=true");
        assertThat(findings()).containsExactly("BUILD-TEST-002");
        Files.writeString(cache, trial.snippet().replace("goal=\"testCompile\"", "goal=\"compile\""));
        assertThat(findings()).containsExactlyInAnyOrder("BUILD-TEST-002", "BUILD-CACHE-008");
        Files.writeString(
                root.resolve(".mvn/maven.config"),
                "-Dmaven.build.cache.enabled=true\n-Dmaven.test.skip=true\n-Dmaven.build.cache.skipSave=true");
        assertThat(findings()).containsExactly("BUILD-TEST-002");
        Files.writeString(root.resolve(".mvn/maven.config"), "-Dmaven.build.cache.enabled=true\n-DskipTests=true");
        assertThat(findings()).containsExactly("BUILD-TEST-002");
        Files.writeString(cache, trial.snippet().replace("<dirName>test-classes</dirName>", ""));
        assertThat(findings()).containsExactlyInAnyOrder("BUILD-TEST-002", "BUILD-CACHE-006");
        assertThat(service.lastReport().rules())
                .noneMatch(r -> r.id().equals("BUILD-CACHE-007") && r.status().equals("TIP"));
    }

    @Test
    void launchCacheRiskRequiresSingleGoalSupportAndAnUnprotectedApplicationGoal() throws IOException {
        Path extensions = root.resolve(".mvn/extensions.xml");
        String extension = """
                <extensions><extension><groupId>org.apache.maven.extensions</groupId>
                <artifactId>maven-build-cache-extension</artifactId><version>%s</version></extension></extensions>
                """;
        pom("""
                <build><plugins>
                <plugin><groupId>org.springframework.boot</groupId><artifactId>spring-boot-maven-plugin</artifactId><version>4.2.0</version></plugin>
                <plugin><groupId>io.quarkus</groupId><artifactId>quarkus-maven-plugin</artifactId><version>3.40.2</version></plugin>
                </plugins></build>
                """);
        Files.writeString(extensions, extension.formatted("1.2.1"));
        assertThat(findings()).doesNotContain("BUILD-CACHE-009");
        Files.writeString(extensions, extension.formatted("1.3.0"));
        assertThat(findings()).contains("BUILD-CACHE-009");
        assertThat(service.lastReport().results())
                .filteredOn(r -> r.id().equals("BUILD-CACHE-009"))
                .singleElement()
                .satisfies(r -> assertThat(r.violationCount()).isEqualTo(2));
        Path config = root.resolve(".mvn/maven-build-cache-config.xml");
        Files.writeString(config, MavenDoctorRules.CACHE_005.snippet.replace("<enabled>false", "<enabled>true"));
        assertThat(findings()).isEmpty();
        Files.writeString(config, Files.readString(config).replace("<goal>run</goal>", "<goal>repackage</goal>"));
        assertThat(findings()).containsExactly("BUILD-CACHE-009");
        assertThat(service.lastReport().results().get(0).sampleViolations())
                .singleElement()
                .asString()
                .contains("spring-boot-maven-plugin:run");
        Files.writeString(root.resolve(".mvn/maven.config"), "-Dmaven.build.cache.cacheSingleGoal=false");
        assertThat(findings()).isEmpty();
    }

    @Test
    void pomCacheExtensionTriggersSafeguardsInsteadOfASecondInstallation() throws IOException {
        pom("""
                <modules><module>app</module></modules>
                <build><extensions><extension><groupId>org.apache.maven.extensions</groupId>
                <artifactId>maven-build-cache-extension</artifactId><version>1.3.0</version>
                </extension></extensions></build>
                """);
        Files.writeString(Files.createDirectory(root.resolve("app")).resolve("pom.xml"), "<project/>");
        var scan = service.scan();
        assertThat(scan.results())
                .extracting(BuildRuleResultDto::id)
                .containsExactly("BUILD-CACHE-001", "BUILD-CACHE-002");
        assertThat(scan.rules())
                .filteredOn(r -> r.id().equals("BUILD-CACHE-005"))
                .allMatch(r -> r.status().equals("SKIPPED")
                        && r.snippet().isEmpty()
                        && r.followUpSnippets().isEmpty());
    }

    @Test
    void checksResolvedSelectorsCompiledTestsAndForks() throws IOException {
        pom("""
                <properties><selector>[1,2)</selector><maven.compiler.target>8</maven.compiler.target></properties>
                <dependencies>
                <dependency><groupId>x</groupId><artifactId>y</artifactId><version>${selector}</version></dependency>
                <dependency><groupId>x</groupId><artifactId>y</artifactId><type>jar</type><version>[1]</version></dependency>
                </dependencies>
                <build><plugins>
                <plugin><artifactId>maven-compiler-plugin</artifactId><version>3.16.0</version>
                <configuration><useIncrementalCompilation>false</useIncrementalCompilation></configuration></plugin>
                <plugin><artifactId>maven-failsafe-plugin</artifactId><version>3.6.1</version>
                <executions><execution><goals><goal>integration-test</goal></goals></execution></executions>
                <configuration><forkCount>0</forkCount><argLine>-javaagent:privatevalue</argLine>
                <includes><include>**/*IT.kt</include></includes></configuration></plugin></plugins></build>
                """);
        var scan = service.scan();
        assertThat(scan.results())
                .extracting(BuildRuleResultDto::id)
                .containsExactlyInAnyOrder(
                        "BUILD-MODEL-001",
                        "BUILD-MODEL-002",
                        "BUILD-MODEL-007",
                        "BUILD-TEST-003",
                        "BUILD-TEST-004",
                        "BUILD-TEST-007");
        assertThat(scan.toString()).doesNotContain("privatevalue");
    }

    @Test
    void cacheDefaultsAreNotTestOrInstallSafeguards() throws IOException {
        Files.writeString(root.resolve(".mvn/extensions.xml"), """
                <extensions><extension><groupId>org.apache.maven.extensions</groupId>
                <artifactId>maven-build-cache-extension</artifactId></extension></extensions>
                """);
        assertThat(service.scan().results())
                .extracting(BuildRuleResultDto::id)
                .containsExactly("BUILD-CACHE-001", "BUILD-CACHE-002");
        Path config = root.resolve(".mvn/maven-build-cache-config.xml");
        String reconcile = """
                <cache><executionControl><reconcile><plugins><plugin artifactId="maven-surefire-plugin" goal="test">
                <reconciles><reconcile propertyName="skip"/><reconcile propertyName="skipTests"/><reconcile propertyName="skipExec"/>
                <reconcile propertyName="testFailureIgnore"/></reconciles></plugin></plugins></reconcile></executionControl></cache>
                """;
        Files.writeString(config, reconcile);
        Files.writeString(
                root.resolve(".mvn/maven.config"), "-Dmaven.build.cache.alwaysRunPlugins=maven-install-plugin:install");
        assertThat(service.scan().results()).isEmpty();
        Files.writeString(
                config,
                reconcile.replace("propertyName=\"skipTests\"", "propertyName=\"skipTests\" skipValue=\"false\""));
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-CACHE-001");
        Files.writeString(config, reconcile.replace("goal=\"test\"", "goal=\"verify\""));
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-CACHE-001");
    }

    @Test
    void parallelReactorRejectsInProcessForksWithoutInferringTheCompilerFromTheScannerJdk() throws IOException {
        assertThat(MavenDoctorScanner.parallelThreads("1.5C", 2)).isTrue();
        assertThat(MavenDoctorScanner.parallelThreads("0.5C", 3)).isFalse();
        Files.writeString(root.resolve(".mvn/maven.config"), "-T2C");
        pom("""
                <groupId>x</groupId><artifactId>root</artifactId><modules><module>app</module></modules>
                <properties><maven.compiler.target>8</maven.compiler.target></properties>
                <build><plugins><plugin><artifactId>maven-surefire-plugin</artifactId>
                <configuration><forkCount>0</forkCount></configuration></plugin></plugins></build>
                """);
        Files.writeString(
                Files.createDirectory(root.resolve("app")).resolve("pom.xml"),
                "<project><parent><groupId>x</groupId><artifactId>root</artifactId></parent></project>");
        var scan = service.scan();
        assertThat(scan.results()).extracting(BuildRuleResultDto::id).containsExactly("BUILD-TEST-004");
        assertThat(scan.violationsFound()).isEqualTo(1);
        assertThat(scan.rules())
                .extracting(BuildRuleResultDto::id)
                .doesNotContain("BUILD-MODEL-004", "BUILD-SPEED-002");
    }

    @Test
    void cacheAdviceRequiresAnEnabledExtensionAndRespectsRunAlways() throws IOException {
        Files.writeString(root.resolve(".mvn/maven-build-cache-config.xml"), """
                <cache><configuration><remote saveToRemote="true"><url>https://cache.example.org</url></remote></configuration>
                <executionControl><runAlways><plugins><plugin artifactId="maven-surefire-plugin"/></plugins></runAlways>
                <reconcile><plugins><plugin artifactId="maven-surefire-plugin"><reconciles>
                <reconcile propertyName="skip"/></reconciles></plugin></plugins></reconcile></executionControl>
                <input><plugins><plugin artifactId="maven-surefire-plugin"><effectivePom><excludeProperties>
                <excludeProperty>argLine</excludeProperty></excludeProperties></effectivePom></plugin></plugins></input></cache>
                """);
        assertThat(service.scan().results()).isEmpty();
        Files.writeString(root.resolve(".mvn/extensions.xml"), """
                <extensions><extension><groupId>org.apache.maven.extensions</groupId>
                <artifactId>maven-build-cache-extension</artifactId></extension></extensions>
                """);
        assertThat(service.scan().results())
                .extracting(BuildRuleResultDto::id)
                .containsExactlyInAnyOrder("BUILD-CACHE-002", "BUILD-CACHE-003", "BUILD-CACHE-004", "BUILD-CACHE-006");
        Files.writeString(root.resolve(".mvn/maven.config"), "-Dmaven.build.cache.remote.enabled=false");
        assertThat(service.scan().results()).extracting(BuildRuleResultDto::id).doesNotContain("BUILD-CACHE-003");
        Files.writeString(root.resolve(".mvn/maven.config"), "-Dmaven.build.cache.enabled=false");
        assertThat(service.scan().results()).isEmpty();
    }

    @Test
    void siblingParentMustMatchCoordinatesAndMayFollowItsChildInTheReactor() throws IOException {
        pom("<modules><module>app</module><module>parent</module></modules>");
        Path parent = Files.createDirectory(root.resolve("parent")).resolve("pom.xml");
        Files.writeString(parent, """
                <project><groupId>x</groupId><artifactId>build</artifactId><version>1</version>
                <properties><tools>RELEASE</tools></properties></project>
                """);
        Path app = Files.createDirectory(root.resolve("app")).resolve("pom.xml");
        Files.writeString(app, """
                <project><parent><groupId>x</groupId><artifactId>build</artifactId><version>1</version>
                <relativePath>../parent/pom.xml</relativePath></parent>
                <build><plugins><plugin><artifactId>tools</artifactId><version>${tools}</version></plugin></plugins></build></project>
                """);
        var scan = service.scan();
        assertThat(scan.evidence().coverageComplete()).isTrue();
        assertThat(scan.results()).singleElement().satisfies(rule -> {
            assertThat(rule.id()).isEqualTo("BUILD-MODEL-002");
            assertThat(rule.sampleViolations()).containsExactly("app/pom.xml:3: floating plugin version");
        });
        Files.writeString(parent, Files.readString(parent).replace("<version>1", "<version>2"));
        var unresolved = service.scan();
        assertThat(unresolved.evidence().coverageComplete()).isFalse();
        assertThat(unresolved.results()).isEmpty();
    }

    @Test
    void distinctMaskedModulesRetainTheirEdgesAndCacheDecisions() throws IOException {
        Path history = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Files.writeString(
                history.resolve("1700000000000-00000000-0000-0000-0000-000000000002.events"),
                "START\t1700000000000\t0\t0\tverify\nMODULE\tpassword-api\t0\t5\tSUCCESS\t\n"
                        + "MODULE\tpassword-service\t5\t5\tSUCCESS\tpassword-api\n"
                        + "CACHE\tpassword-api\tHIT\tLOCAL\nCACHE\tpassword-service\tMISS\tCHECKSUM_MISS\nEND\tSUCCESS\t10\n");
        var build = service.report().builds().get(0);
        assertThat(build.toString()).doesNotContain("password");
        assertThat(build.modules()).hasSize(2);
        assertThat(build.cache())
                .extracting(MavenBuildReport.Cache::module)
                .containsExactlyElementsOf(build.criticalPath());
        assertThat(build.criticalPath()).hasSize(2);
    }

    @Test
    void reportsIncompleteTestTotalsSeparatelyFromUnreadableCacheReports() throws IOException {
        Path directory = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Path file = directory.resolve("1700000000000-00000000-0000-0000-0000-000000000001.events");
        String partial =
                "START\t1700000000000\t0\t0\tverify\nENV\t3.10.3\t17\n" + "TESTS\t12\t0\t0\t0\nLIMIT\tTEST_REPORTS\n";
        Files.writeString(file, partial + "CACHE\tapp\tHIT\tLOCAL\nEND\tSUCCESS\t20\n");
        var build = service.report().builds().get(0);
        assertThat(build.tests().run()).isEqualTo(12);
        assertThat(build.cache()).containsExactly(new MavenBuildReport.Cache("app", "HIT", "LOCAL"));
        assertThat(build.limitations()).singleElement().asString().contains("test totals may be incomplete");

        Files.writeString(file, partial + "LIMIT\tCACHE_REPORT\nEND\tSUCCESS\t20\n");
        assertThat(service.report().builds().get(0).limitations())
                .anyMatch(note -> note.contains("could not read Maven's final cache report"))
                .noneMatch(note -> note.contains("No cache decisions"));
    }

    @Test
    void sameMillisecondGoalsAreDistinctAndTruncatedGraphsHaveNoCriticalPath() throws IOException {
        Path history = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Files.writeString(
                history.resolve("1700000000000-00000000-0000-0000-0000-000000000002.events"),
                "START\t1700000000000\t0\t0\tverify\nMODULE\ta\t0\t5\tSUCCESS\t\n"
                        + "GOAL\ta\tcompiler\tcompile\t4\t0\tRUNNING\nGOAL\ta\tcompiler\tcompile\t4\t0\tSUCCESS\n"
                        + "GOAL\ta\tcompiler\tcompile\t4\t0\tRUNNING\nGOAL\ta\tcompiler\tcompile\t4\t1\tSUCCESS\n"
                        + "LIMIT\tUPSTREAM\nEND\tSUCCESS\t5\n");
        var build = service.report().builds().get(0);
        assertThat(build.executions())
                .extracting(MavenBuildReport.Execution::durationMs)
                .containsExactly(0L, 1L);
        assertThat(build.criticalPath()).isEmpty();
    }

    @Test
    void downloadEvidenceCountsAllRecordedAttemptsBeforeLimitingDetails() throws IOException {
        Path directory = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Path file = directory.resolve("1700000000000-00000000-0000-0000-0000-000000000001.events");
        String header = "START\t1700000000000\t0\t0\tverify\nENV\t3.10.3\t17\n";
        Files.writeString(
                file,
                header
                        + "DOWNLOAD\tx:y\t1\t0\tFAILED\tNOT_REPORTED\tNOT_FOUND\n"
                        + "DOWNLOAD\tx:y\t2\t123\tSUCCESS\tMIRROR\tNONE\n"
                        + "DOWNLOAD\ta:b\t1\t123\tSUCCESS\tNOT_REPORTED\tNONE\n".repeat(248)
                        + "DOWNLOAD\tc:d\t1\t0\tFAILED\tMIRROR\tHTTP_429\nEND\tFAILED\t500\n");
        var build = service.report().builds().get(0);
        assertThat(build.downloads()).hasSize(250);
        assertThat(build.downloads().get(0).failureReason()).isEqualTo("NOT_FOUND");
        assertThat(build.downloads().get(0).mirrorObserved()).isFalse();
        assertThat(build.downloads().get(1).mirrorObserved()).isTrue();
        assertThat(build.downloads().get(1).failureReason()).isNull();
        assertThat(build.downloadSummary()).isEqualTo(new MavenBuildReport.DownloadSummary(251, 2, 2, 1));
        assertThat(build.limitations()).anyMatch(note -> note.contains("first 250"));

        for (String invalid : List.of(
                "FAILED\tprivate-mirror\tUNKNOWN",
                "FAILED\tMIRROR\tprivate-message",
                "SUCCESS\tMIRROR\tHTTP_429",
                "FAILED\tMIRROR")) {
            Files.writeString(file, header + "DOWNLOAD\tx:y\t2\t0\t" + invalid + "\n");
            var report = service.report();
            assertThat(report.builds()).isEmpty();
            assertThat(report.message()).contains("unreadable").doesNotContain("private");
        }
    }

    @Test
    void missingCacheEventsAreNotAFinalLimitationUntilTheBuildEnds() throws IOException {
        Path history = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Path file = history.resolve("1700000000000-00000000-0000-0000-0000-000000000001.events");
        ProcessHandle process = ProcessHandle.current();
        long start = process.info().startInstant().orElseThrow().toEpochMilli();
        String events = "START\t" + start + "\t" + process.pid() + "\t" + start + "\tverify\nENV\t3.10.3\t17\n";
        Files.writeString(file, events);
        var running = service.report().builds().get(0);
        assertThat(running.status()).isEqualTo("RUNNING");
        assertThat(running.cache()).isEmpty();
        assertThat(running.limitations()).noneMatch(note -> note.startsWith("No cache decisions"));

        Files.writeString(file, events + "END\tSUCCESS\t25\n");
        assertThat(service.report().builds().get(0).limitations())
                .anyMatch(note -> note.startsWith("No cache decisions"));
    }

    @Test
    void measuresActualModuleOverlapWithinTheReactorNotTheProcessLifetime() throws IOException {
        var build = recorded("REACTOR\t4\t2\tMULTI\n"
                + "MODULE\ta\t100\t0\tRUNNING\t\nMODULE\tb\t150\t0\tRUNNING\t\n"
                + "MODULE\ta\t100\t100\tSUCCESS\t\nMODULE\tb\t150\t100\tSUCCESS\t\n");
        assertThat(build.requestedWorkers()).isEqualTo(4);
        var summary = build.parallelism();
        assertThat(summary.workerCapacity()).isEqualTo(2);
        assertThat(summary.peakModules()).isEqualTo(2);
        assertThat(summary.averageModules()).isEqualTo(4.0 / 3);
        assertThat(summary.utilizationPercent()).isCloseTo(66.67, org.assertj.core.data.Offset.offset(0.01));
        assertThat(summary.underfilledMs()).isEqualTo(100);
        assertThat(summary.underfilledPeriods()).containsExactly(new Period(100, 50), new Period(200, 50));
        assertThat(summary.readyWhileFullMs()).isZero();
        assertThat(summary.guidance()).doesNotContain("Try more workers");
    }

    @Test
    void separatesDependencyLimitsFromReadyWorkAndIncludesGapsAndTiedEvents() throws IOException {
        String modules = "MODULE\ta\t10\t10\tSUCCESS\t\nMODULE\tb\t20\t10\tSUCCESS\t";
        var independent = recorded("REACTOR\t1\t2\tSINGLE\n" + modules + "\n").parallelism();
        assertThat(independent.peakModules()).isOne();
        assertThat(independent.readyWhileFullMs()).isEqualTo(10);
        assertThat(independent.guidance()).contains("Try more workers");
        assertThat(independent.underfilledPeriods()).isEmpty();
        var constrained = recorded("REACTOR\t2\t3\tMULTI\n" + modules + "a\nMODULE\tc\t40\t10\tSUCCESS\tb\n")
                .parallelism();
        assertThat(constrained.averageModules()).isEqualTo(0.75);
        assertThat(constrained.utilizationPercent()).isEqualTo(37.5);
        assertThat(constrained.underfilledPeriods()).containsExactly(new Period(10, 40));
        assertThat(constrained.readyWhileFullMs()).isZero();
        assertThat(constrained.guidance()).contains("dependency chain");
        var single =
                recorded("REACTOR\t4\t1\tMULTI\nMODULE\ta\t0\t20\tSUCCESS\t\n").parallelism();
        assertThat(single.workerCapacity()).isOne();
        assertThat(single.guidance()).contains("Only one module");
    }

    @Test
    void previewUsesTheWholeReactorAndBoundsTheLongestUnderfilledPeriods() throws IOException {
        var events = new StringBuilder("REACTOR\t1\t13\tSINGLE\n");
        int start = 0;
        for (int i = 0; i < 13; i++) {
            events.append("MODULE\tm" + i + "\t" + start + "\t1\tSUCCESS\t\n");
            start += i + 2;
        }
        var build = recorded(events.toString());
        var preview = McpAgentViews.builds(service.report()).builds().get(0);
        assertThat(preview.modules()).hasSize(10);
        assertThat(preview.parallelism()).isEqualTo(build.parallelism());
        assertThat(preview.parallelism().underfilledCount()).isEqualTo(12);
        assertThat(preview.parallelism().underfilledMs()).isEqualTo(78);
        assertThat(preview.parallelism().underfilledPeriods()).hasSize(10).startsWith(new Period(6, 3));
    }

    @Test
    void neverInfersWorkersFromOldOrUnreliableHistory() throws IOException {
        String a = "MODULE\ta\t0\t20\tSUCCESS\t\n";
        assertThat(recorded(a).requestedWorkers()).isNull();
        assertThat(recorded(a).parallelism()).isNull();
        for (String events : List.of(
                "REACTOR\t2\t2\tMULTI\n" + a,
                "REACTOR\t2\t1\tOTHER\n" + a,
                "REACTOR\t2\t1\tMULTI\n" + a + "LIMIT\tUPSTREAM\n",
                "REACTOR\t2\t1\tMULTI\n" + a + a,
                "REACTOR\t2\t1\tMULTI\nMODULE\ta\t0\t0\tSUCCESS\t\n",
                "REACTOR\t2\t2\tMULTI\n" + a + "MODULE\tb\t10\t10\tSUCCESS\ta\n",
                "REACTOR\t2\t2\tSINGLE\n" + a + "MODULE\tb\t10\t10\tSUCCESS\t\n")) {
            var build = recorded(events);
            assertThat(build.requestedWorkers()).isEqualTo(2);
            assertThat(build.parallelism()).as(events).isNull();
            assertThat(build.limitations()).anyMatch(note -> note.startsWith("Worker utilization"));
        }
    }

    private MavenBuildReport.Build recorded(String events) throws IOException {
        Path directory = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Files.writeString(
                directory.resolve("1700000000000-00000000-0000-0000-0000-000000000001.events"),
                "START\t1700000000000\t0\t0\tverify\n" + events + "END\tSUCCESS\t500\n");
        return service.report().builds().get(0);
    }

    @Test
    void historyMergesLifecycleEventsAndDoesNotAddParallelDurations() throws IOException {
        Path directory = Files.createDirectories(MavenWorkspace.historyDirectory(root, environment));
        Path file = directory.resolve("1700000000000-00000000-0000-0000-0000-000000000001.events");
        Files.writeString(
                file,
                "START\t1700000000000\t0\t0\tverify\nENV\t3.10.3\t17\n"
                        + "MODULE\ta\t0\t0\tRUNNING\t\nMODULE\ta\t0\t5\tSUCCESS\t\nMODULE\tb\t0\t8\tSUCCESS\t\n"
                        + "MODULE\tc\t8\t9\tSUCCESS\ta,b\nGOAL\tc\tcompiler\tcompile\t9\t0\tRUNNING\n"
                        + "GOAL\tc\tcompiler\tcompile\t9\t6\tSUCCESS\nDOWNLOAD\tx:y\t2\t123\tSUCCESS\n"
                        + "DOWNLOAD\tp:q\t1\t0\tFAILED\n"
                        + "TESTS\t5\t0\t0\t1\nTESTS\t2\t0\t0\t0\nCACHE\ta\tHIT\tLOCAL\nEND\tSUCCESS\t20\n");
        var build = service.report().builds().get(0);
        assertThat(build.criticalPath()).containsExactly("b", "c");
        assertThat(build.executions())
                .singleElement()
                .satisfies(goal -> assertThat(goal.durationMs()).isEqualTo(6));
        assertThat(build.tests().run()).isEqualTo(7);
        assertThat(build.cache()).hasSize(1);
        assertThat(build.downloads().get(0).bytes()).isEqualTo(123);
        assertThat(build.downloads().get(1).mirrorObserved()).isNull();
        assertThat(build.downloads().get(1).failureReason()).isEqualTo("UNKNOWN");
        assertThat(build.downloadSummary()).isEqualTo(new MavenBuildReport.DownloadSummary(2, 1, null, null));
        Files.writeString(file, "START\t1700000000000\t0\t0\tverify\nMODULE\ta\t0\t1\tSUCCESS\tmissing\nGOAL\tpending");
        var stopped = service.report().builds().get(0);
        assertThat(stopped.status()).isEqualTo("INTERRUPTED");
        assertThat(stopped.cache()).isEmpty();
        assertThat(stopped.tests()).isNull();
        assertThat(stopped.criticalPath()).isEmpty();
        Files.writeString(file, "START\t1700000000000\t0\t0\tverify\nDOWNLOAD\thttps://privatevalue\t0\t2\tSUCCESS\n");
        assertThat(service.report().builds()).isEmpty();
        assertThat(service.report().message()).contains("unreadable").doesNotContain("privatevalue");
    }
}
