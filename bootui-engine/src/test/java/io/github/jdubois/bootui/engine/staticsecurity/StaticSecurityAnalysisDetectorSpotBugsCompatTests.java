package io.github.jdubois.bootui.engine.staticsecurity;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.engine.quarkussecurity.QuarkusSecurityScanner;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityEnvironmentSnapshot;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityObservation;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityScanner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StaticSecurityAnalysisDetectorSpotBugsCompatTests {

    private final StaticSecurityAnalysisDetector detector = new StaticSecurityAnalysisDetector();

    @TempDir
    Path tempDir;

    @Test
    void flagsMultiHopPropertyResolvedSpotBugsVersionTooOldForJava25() throws IOException {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <properties>
                <java.version>25</java.version>
                <maven.compiler.release>${java.version}</maven.compiler.release>
                <spotbugs.core>4.9.3</spotbugs.core>
              </properties>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <version>${spotbugs.core}.0</version>
              </plugin></plugins></build>
            </project>
            """);
        StaticSecurityAnalysisDetector.Inspection inspection = detector.inspect(tempDir);
        assertThat(inspection.spotBugsEvaluated()).isTrue();
        assertThat(inspection.rulesEvaluated()).isEqualTo(2);
        assertThat(inspection.spotBugsCompatibility()).isPresent();
        assertThat(inspection.spotBugsCompatibility().get().declaredPlugin()).isEqualTo("4.9.3.0");
        assertThat(inspection.spotBugsCompatibility().get().recommendedMinimum())
                .isEqualTo("4.9.4.0");
        assertThat(inspection.spotBugsCompatibility().get().javaRelease()).isEqualTo(25);
    }

    @Test
    void inheritsVersionFromVerifiedParentPluginManagementFlagsCoreOnlyOverrideAndSkipsAsmOverride()
            throws IOException {
        Files.createDirectories(tempDir.resolve(".git"));
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <groupId>com.example</groupId>
              <artifactId>parent</artifactId>
              <version>1.0.0</version>
              <packaging>pom</packaging>
              <properties><java.version>25</java.version></properties>
              <build><pluginManagement><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <version>4.9.3.0</version>
              </plugin></plugins></pluginManagement></build>
            </project>
            """);
        Path child = Files.createDirectories(tempDir.resolve("app"));
        Files.writeString(child.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>com.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0.0</version>
              </parent>
              <artifactId>app</artifactId>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
              </plugin></plugins></build>
            </project>
            """);
        assertThat(detector.inspect(child).spotBugsCompatibility()).isPresent();

        // Core-only override (com.github.spotbugs:spotbugs) still runs on plugin 4.9.3.0's ASM 9.7.1 -> still flagged!
        Files.writeString(child.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>com.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0.0</version>
              </parent>
              <artifactId>app</artifactId>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <dependencies><dependency>
                  <groupId>com.github.spotbugs</groupId>
                  <artifactId>spotbugs</artifactId>
                  <version>4.9.8</version>
                </dependency></dependencies>
              </plugin></plugins></build>
            </project>
            """);
        assertThat(detector.inspect(child).spotBugsCompatibility()).isPresent();

        // Explicit org.ow2.asm override replaces ASM on plugin classpath -> left unjudged (no false positive)
        Files.writeString(child.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>com.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0.0</version>
              </parent>
              <artifactId>app</artifactId>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <dependencies><dependency>
                  <groupId>org.ow2.asm</groupId>
                  <artifactId>asm</artifactId>
                  <version>9.8</version>
                </dependency></dependencies>
              </plugin></plugins></build>
            </project>
            """);
        assertThat(detector.inspect(child).spotBugsCompatibility()).isEmpty();
        assertThat(detector.inspect(child).spotBugsEvaluated()).isFalse();

        // Mismatched parent coordinate ignores ../pom.xml
        Files.writeString(child.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>org.other</groupId>
                <artifactId>unrelated-parent</artifactId>
                <version>9.9.9</version>
              </parent>
              <artifactId>app</artifactId>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
              </plugin></plugins></build>
            </project>
            """);
        assertThat(detector.inspect(child).spotBugsCompatibility()).isEmpty();
    }

    @Test
    void guardsAgainstPropertyExpansionBlowupAndGradleBuilds() throws IOException {
        String chunk = "x".repeat(64);
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <properties>
                <java.version>25</java.version>
                <a>%s</a>
                <b>${a}${a}${a}</b>
                <c>${b}${b}${b}</c>
              </properties>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <version>${c}</version>
              </plugin></plugins></build>
            </project>
            """.formatted(chunk));
        StaticSecurityAnalysisDetector.Inspection blowup = detector.inspect(tempDir);
        assertThat(blowup.state()).isEqualTo(StaticSecurityAnalysisDetector.State.CONFIGURED);
        assertThat(blowup.spotBugsEvaluated()).isFalse();
        assertThat(blowup.spotBugsCompatibility()).isEmpty();

        Path gradleDir = Files.createDirectories(tempDir.resolve("gradle-app"));
        Files.writeString(gradleDir.resolve("build.gradle"), "plugins { id 'com.github.spotbugs' version '6.0.0' }\n");
        StaticSecurityAnalysisDetector.Inspection gradleInspection = detector.inspect(gradleDir);
        assertThat(gradleInspection.state()).isEqualTo(StaticSecurityAnalysisDetector.State.CONFIGURED);
        assertThat(gradleInspection.rulesEvaluated()).isEqualTo(1);
    }

    @Test
    void doesNotFlagUnusedPluginManagementOnlyOrProfileOnlyProperties() throws IOException {
        Files.writeString(tempDir.resolve(".semgrep.yml"), "rules: []\n");
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <properties><java.version>25</java.version></properties>
              <build><pluginManagement><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <version>4.9.3.0</version>
              </plugin></plugins></pluginManagement></build>
            </project>
            """);
        assertThat(detector.inspect(tempDir).spotBugsCompatibility()).isEmpty();

        // Profile-only <properties> must not be read when the profile is not active
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <profiles><profile><id>jdk25</id>
                <properties><java.version>25</java.version></properties>
              </profile></profiles>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <version>4.9.3.0</version>
              </plugin></plugins></build>
            </project>
            """);
        assertThat(detector.inspect(tempDir).spotBugsCompatibility()).isEmpty();

        // --release 23 takes precedence over <configuration><target>25</target>
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <properties><maven.compiler.release>23</maven.compiler.release></properties>
              <build><plugins>
                <plugin>
                  <artifactId>maven-compiler-plugin</artifactId>
                  <configuration><target>25</target></configuration>
                </plugin>
                <plugin>
                  <groupId>com.github.spotbugs</groupId>
                  <artifactId>spotbugs-maven-plugin</artifactId>
                  <version>4.8.6.0</version>
                </plugin>
              </plugins></build>
            </project>
            """);
        assertThat(detector.inspect(tempDir).spotBugsCompatibility()).isEmpty();
    }

    @Test
    void reportsSecStatic002AcrossStaticReactiveAndQuarkusSecurityAdvisorsAndMarksResolvedAfterUpgrade()
            throws IOException {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <properties><java.version>25</java.version></properties>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <version>4.9.3.0</version>
              </plugin></plugins></build>
            </project>
            """);

        StaticSecurityAdvisorService staticAdvisor = new StaticSecurityAdvisorService(() -> tempDir, Clock.systemUTC());
        SecurityReport staticReport = staticAdvisor.scan();
        assertThat(staticReport.results()).anySatisfy(r -> {
            assertThat(r.id()).isEqualTo(SpotBugsAnalyzerVersionRule.RULE_ID);
            assertThat(r.severity()).isEqualTo("MEDIUM");
            assertThat(r.recommendation()).contains("4.9.4.0");
        });
        assertThat(staticAdvisor
                        .ruleViolations(
                                SpotBugsAnalyzerVersionRule.RULE_ID,
                                staticReport.violationDetails().scanId(),
                                0,
                                10)
                        .violationCount())
                .isOne();

        ReactiveSecurityObservation emptyReactive = new ReactiveSecurityObservation(
                List.of(),
                List.of(),
                false,
                List.of(),
                List.of(),
                List.of(),
                ReactiveSecurityEnvironmentSnapshot.empty(),
                List.of());
        ReactiveSecurityScanner reactiveScanner =
                ReactiveSecurityScanner.using(() -> emptyReactive, Clock.systemUTC(), () -> tempDir);
        assertThat(reactiveScanner.scan().results())
                .extracting(r -> r.id())
                .contains(SpotBugsAnalyzerVersionRule.RULE_ID);

        QuarkusSecurityScanner quarkusScanner = QuarkusSecurityScanner.usingSnapshot(
                () -> {
                    throw new IllegalStateException("snapshot unavailable");
                },
                Clock.systemUTC(),
                () -> tempDir);
        assertThat(quarkusScanner.scan().results())
                .extracting(r -> r.id())
                .contains(SpotBugsAnalyzerVersionRule.RULE_ID);

        // Upgrade SpotBugs in pom.xml and confirm rescan marks SEC-STATIC-002 resolved
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project><modelVersion>4.0.0</modelVersion>
              <properties><java.version>25</java.version></properties>
              <build><plugins><plugin>
                <groupId>com.github.spotbugs</groupId>
                <artifactId>spotbugs-maven-plugin</artifactId>
                <version>4.10.5.0</version>
              </plugin></plugins></build>
            </project>
            """);
        SecurityReport rescanned = staticAdvisor.scan();
        assertThat(rescanned.results()).noneMatch(r -> r.id().equals(SpotBugsAnalyzerVersionRule.RULE_ID));
    }
}
