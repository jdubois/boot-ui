package io.github.jdubois.bootui.engine.architecture;

import static io.github.jdubois.bootui.engine.architecture.ArchitectureGeneratedCodeFixtures.compile;
import static io.github.jdubois.bootui.engine.architecture.ArchitecturePlatform.STANDALONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.core.dto.ArchitectureRuleResultDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StandaloneArchitectureTests {

    @TempDir
    Path root;

    @Test
    void onlyPackageAndPlainJavaChecksAreSelected() {
        assertThat(ArchitectureRuleRegistry.activeRules(STANDALONE))
                .extracting(rule -> rule.definition().id())
                .containsExactlyInAnyOrder(
                        "ARCH-PKG-001",
                        "ARCH-MOD-001",
                        "ARCH-CODE-001",
                        "ARCH-CODE-002",
                        "ARCH-CODE-006",
                        "ARCH-CODE-007",
                        "ARCH-CODE-008",
                        "ARCH-CODE-009",
                        "ARCH-CODE-010",
                        "ARCH-CODE-012",
                        "ARCH-CODE-013",
                        "ARCH-CODE-014",
                        "ARCH-CODE-015",
                        "ARCH-CODE-017",
                        "ARCH-CODE-019");
        for (var platform : List.of(ArchitecturePlatform.SPRING, ArchitecturePlatform.QUARKUS)) {
            assertThat(ArchitectureRuleRegistry.activeRules(platform))
                    .isEqualTo(ArchitectureRuleRegistry.activeRules());
        }
    }

    @Test
    void classpathScanDoesNotInferAContainerFromAnnotations() throws IOException {
        compile(root, "target/classes", Map.of("src/main/java/plainfixture/Example.java", """
                package plainfixture;
                @org.springframework.stereotype.Service
                class Example {
                    @jakarta.inject.Inject java.util.logging.Logger log = java.util.logging.Logger.getLogger("example");
                    java.util.regex.Matcher instanceMatcher;
                    private static java.util.regex.Matcher staticMatcher;
                    void main() { System.out.println("example"); invoke(); System.exit(0); }
                    @jakarta.transaction.Transactional private void invoke() {}
                    java.util.concurrent.CompletionStage<Void> observe(
                            @jakarta.enterprise.event.ObservesAsync String event) { return null; }
                }
                @org.springframework.stereotype.Service
                class Helpers {
                    static void work() {}
                }
                """));
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(
                new URL[] {root.resolve("target/classes").toUri().toURL()}, previous)) {
            thread.setContextClassLoader(loader);
            var scanner =
                    ArchitectureScanner.usingClasspath(() -> List.of("plainfixture"), STANDALONE, Clock.systemUTC());
            var initial = scanner.lastReport();
            assertThat(initial.scan().status()).isEqualTo("NOT_SCANNED");
            assertThat(initial.disclaimer()).contains("Plain Java");
            assertThat(initial.scan().message()).doesNotContain("architecture_scan", "bootui architecture");

            var report = scanner.scan();
            assertThat(scanner.lastReport()).isSameAs(report);
            assertThat(report.scan().status()).as(report.scan().message()).isEqualTo("SCANNED");
            assertThat(report.classesAnalyzed()).isEqualTo(2);
            assertThat(report.rulesEvaluated()).isEqualTo(15);
            assertThat(report.analysisErrors()).isEmpty();
            assertThat(report.evidence().usable()).isTrue();
            assertThat(report.evidence().coverageComplete()).isTrue();
            assertThat(report.evidence().limitations()).isEmpty();
            assertThat(report.results())
                    .extracting(ArchitectureRuleResultDto::id)
                    .containsExactlyInAnyOrder("ARCH-CODE-001", "ARCH-CODE-012", "ARCH-CODE-015", "ARCH-CODE-019");
            assertThat(report.results())
                    .allSatisfy(
                            result -> assertThat(result.description() + result.recommendation() + result.learnMoreUrl())
                                    .doesNotContain("Spring", "spring.io", "Quarkus", "CDI"));

            String scanId = report.violationDetails().scanId();
            assertThat(scanner.ruleViolations("ARCH-CODE-019", scanId, null, null)
                            .violations())
                    .singleElement()
                    .asString()
                    .contains("staticMatcher")
                    .doesNotContain("instanceMatcher");
            assertThatThrownBy(() -> scanner.ruleViolations("ARCH-SPRING-010", scanId, null, null))
                    .isInstanceOf(AdvisorViolationException.class)
                    .hasMessage(AdvisorScanState.UNKNOWN_RULE_MESSAGE);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test
    void generatedOnlyCodeCannotSupplyEvidenceThroughFrameworkAnnotations() throws IOException {
        var classes =
                compile(root, "target/classes", Map.of("target/generated-sources/plainfixture/Generated.java", """
                package plainfixture;
                @org.springframework.stereotype.Service
                class Generated {
                    @org.springframework.beans.factory.annotation.Autowired Object injected;
                    @jakarta.transaction.Transactional private void invoke() { System.out.println("generated"); }
                }
                """));
        var context = new ArchitectureContext(classes, List.of("plainfixture"), STANDALONE);
        for (var rule : ArchitectureRuleRegistry.activeRules()) {
            if (rule.definition().category() == ArchitectureCategory.SPRING_STEREOTYPES) {
                assertThat(rule.evaluate(context).status())
                        .as(rule.definition().id())
                        .isEqualTo("SKIPPED");
                assertThat(context.evidence().evaluated()).isTrue();
                assertThat(context.evidence().usable()).isFalse();
            }
        }

        var report = new ArchitectureScanner(
                        () -> List.of("plainfixture"), ignored -> classes, STANDALONE, Clock.systemUTC())
                .scan();
        assertThat(report.classesAnalyzed()).isEqualTo(1);
        assertThat(report.results()).isEmpty();
        assertThat(report.evidence().usable()).isFalse();
        assertThat(report.evidence().coverageComplete()).isTrue();
        assertThat(report.evidence().limitations()).isEmpty();
    }
}
