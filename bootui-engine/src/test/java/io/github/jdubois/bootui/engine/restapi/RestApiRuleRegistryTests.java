package io.github.jdubois.bootui.engine.restapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RestApiRuleRegistryTests {

    @Test
    void registersFiftyThreeRulesWithUniqueIds() {
        List<RestApiRule> rules = RestApiRuleRegistry.activeRules();

        assertThat(rules).hasSize(53);

        List<String> ids = rules.stream().map(rule -> rule.definition().id()).toList();
        assertThat(ids).doesNotHaveDuplicates();
        assertThat(ids).allMatch(id -> id.startsWith("RAPI-"));
        assertThat(ids)
                .contains(
                        "RAPI-MAP-009",
                        "RAPI-MAP-010",
                        "RAPI-MAP-011",
                        "RAPI-MAP-012",
                        "RAPI-MAP-013",
                        "RAPI-MAP-014",
                        "RAPI-RESP-009",
                        "RAPI-RESP-010",
                        "RAPI-RESP-011",
                        "RAPI-VER-006",
                        "RAPI-VER-007",
                        "RAPI-VER-008",
                        "RAPI-ERR-003",
                        "RAPI-ERR-005",
                        "RAPI-ERR-006",
                        "RAPI-ERR-007",
                        "RAPI-ERR-008",
                        "RAPI-ERR-009",
                        "RAPI-ERR-010",
                        "RAPI-VALID-004",
                        "RAPI-VALID-006",
                        "RAPI-VALID-007",
                        "RAPI-VALID-008",
                        "RAPI-DTO-005",
                        "RAPI-PAGE-003",
                        "RAPI-PAGE-004",
                        "RAPI-PAGE-005");
        assertThat(ids).doesNotContain("RAPI-DTO-003");
    }

    @Test
    void everyRuleHasCompleteMetadata() {
        Set<String> severities = Set.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO");

        for (RestApiRule rule : RestApiRuleRegistry.activeRules()) {
            RestApiRuleDefinition definition = rule.definition();
            assertThat(definition.name()).isNotBlank();
            assertThat(definition.description()).isNotBlank();
            assertThat(definition.recommendation()).isNotBlank();
            assertThat(definition.category()).isNotNull();
            assertThat(definition.severity()).isIn(severities);
        }
    }

    @Test
    void retiredRuleIdsAreNeverRegisteredAgain() {
        assertThat(RestApiRuleRegistry.RETIRED_RULE_IDS)
                .hasSize(15)
                .containsExactlyInAnyOrder(
                        "RAPI-MAP-004",
                        "RAPI-MAP-008",
                        "RAPI-NAME-002",
                        "RAPI-NAME-004",
                        "RAPI-RESP-004",
                        "RAPI-RESP-008",
                        "RAPI-VALID-005",
                        "RAPI-DTO-004",
                        "RAPI-VER-002",
                        "RAPI-VER-005",
                        "RAPI-ERR-002",
                        "RAPI-ERR-011",
                        "RAPI-DOC-001",
                        "RAPI-DOC-002",
                        "RAPI-DOC-003");
        assertThat(RestApiRuleRegistry.activeRules())
                .extracting(rule -> rule.definition().id())
                .doesNotContainAnyElementsOf(RestApiRuleRegistry.RETIRED_RULE_IDS);
    }

    @Test
    void weakDeclarationSignalsHaveCalibratedSeverity() {
        Map<String, String> expected = Map.ofEntries(
                Map.entry("RAPI-MAP-003", "LOW"),
                Map.entry("RAPI-MAP-005", "INFO"),
                Map.entry("RAPI-MAP-010", "INFO"),
                Map.entry("RAPI-MAP-014", "MEDIUM"),
                Map.entry("RAPI-NAME-001", "INFO"),
                Map.entry("RAPI-NAME-003", "INFO"),
                Map.entry("RAPI-RESP-001", "LOW"),
                Map.entry("RAPI-RESP-006", "MEDIUM"),
                Map.entry("RAPI-RESP-009", "INFO"),
                Map.entry("RAPI-VALID-001", "MEDIUM"),
                Map.entry("RAPI-VALID-008", "HIGH"),
                Map.entry("RAPI-DTO-002", "LOW"),
                Map.entry("RAPI-PAGE-005", "LOW"),
                Map.entry("RAPI-VER-001", "INFO"),
                Map.entry("RAPI-VER-003", "INFO"),
                Map.entry("RAPI-VER-004", "INFO"),
                Map.entry("RAPI-ERR-001", "INFO"),
                Map.entry("RAPI-ERR-003", "INFO"));
        assertThat(RestApiRuleRegistry.activeRules())
                .filteredOn(rule -> expected.containsKey(rule.definition().id()))
                .hasSize(expected.size())
                .allSatisfy(rule -> assertThat(rule.definition().severity())
                        .as(rule.definition().id())
                        .isEqualTo(expected.get(rule.definition().id())));
    }

    @Test
    void paginationVocabularyRuleUsesTheDocumentedGuideline() {
        RestApiRule paginationVocabularyRule = RestApiRuleRegistry.activeRules().stream()
                .filter(rule -> rule.definition().id().equals("RAPI-PAGE-003"))
                .findFirst()
                .orElseThrow();

        assertThat(paginationVocabularyRule.definition().learnMoreUrl())
                .isEqualTo("https://opensource.zalando.com/restful-api-guidelines/#pagination");
    }
}
