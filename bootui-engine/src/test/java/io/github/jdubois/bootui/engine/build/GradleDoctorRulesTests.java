package io.github.jdubois.bootui.engine.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class GradleDoctorRulesTests {

    @Test
    void onlySharedConceptsReuseMavenDismissalIds() {
        var gradle =
                Arrays.stream(GradleDoctorRules.values()).map(BuildRule::id).toList();
        assertThat(gradle).hasSize(61).doesNotHaveDuplicates();
        assertThat(Arrays.stream(MavenDoctorRules.values()).map(BuildRule::id).filter(gradle::contains))
                .containsExactlyInAnyOrder(
                        "BUILD-WRAPPER-001",
                        "BUILD-WRAPPER-002",
                        "BUILD-WRAPPER-003",
                        "BUILD-WRAPPER-004",
                        "BUILD-TEST-001",
                        "BUILD-TEST-002",
                        "BUILD-TEST-005",
                        "BUILD-TEST-009",
                        "BUILD-MODEL-002",
                        "BUILD-MODEL-005",
                        "BUILD-SPEED-001",
                        "BUILD-SPEED-004",
                        "BUILD-CACHE-003",
                        "BUILD-CACHE-005",
                        "BUILD-REACTOR-001");
    }

    @Test
    void documentedGradleRulesMatchTheCatalogIncludingUnscoredTipsAndHeuristics() throws IOException {
        Path checks = Path.of("docs/BUILD-CHECKS.md");
        String document = Files.readString(
                Files.isRegularFile(checks) ? checks : Path.of("..").resolve(checks));
        String gradle = document.substring(document.indexOf("## Gradle build checks"));
        var rows = Pattern.compile("(?m)^\\| (BUILD-[A-Z]+-\\d{3}) \\| (\\w+) \\| ([AB]) \\|")
                .matcher(gradle)
                .results()
                .map(row -> row.group(1) + ":" + row.group(2).toUpperCase(Locale.ROOT) + ":" + row.group(3))
                .toList();
        assertThat(rows)
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(GradleDoctorRules.values())
                        .map(rule -> rule.id() + ":" + (rule.tip() ? "TIP" : rule.severity()) + ":"
                                + (rule.heuristic() ? "B" : "A"))
                        .toList());
        assertThat(GradleDoctorRules.values())
                .filteredOn(BuildRule::tip)
                .hasSize(10)
                .allMatch(rule -> rule.severity().equals("INFO"));
    }

    @Test
    void sourcesAndCommandsAreFixedAndOnlyTheLauncherChanges() {
        for (BuildRule rule : GradleDoctorRules.values()) {
            URI source = URI.create(rule.url());
            assertThat(source.getScheme()).as(rule.id()).isEqualTo("https");
            assertThat(source.getAuthority()).as(rule.id()).isIn("docs.gradle.org", "docs.spring.io", "quarkus.io");
            assertThat(source.getPath()).as(rule.id()).isNotBlank();
            assertThat(source.getQuery()).as(rule.id()).isNull();
            String wrapped = rule.snippet(true);
            assertThat(wrapped.lines())
                    .as(rule.id())
                    .isNotEmpty()
                    .allSatisfy(line -> assertThat(line)
                            .matches("\\./gradlew [a-zA-Z0-9.:= -]+")
                            .doesNotContain("publish", "--scan"));
            assertThat(rule.snippet(false)).as(rule.id()).isEqualTo(wrapped.replace("./gradlew ", "gradle "));
        }
    }
}
