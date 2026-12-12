package io.github.jdubois.bootui.engine.hypersistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OptimizerDescriptionsTests {

    @Test
    void keepsNamedSettingsAndMappingTermsInBrackets() {
        assertThat(OptimizerDescriptions.sanitize(
                        "The [random_page_cost] setting is [4], but it should be [1.1] for SSD storage."))
                .isEqualTo("The [random_page_cost] setting is [4], but it should be [1.1] for SSD storage.");
    }

    @Test
    void replacesLiteralsInBracketedStatements() {
        String sanitized = OptimizerDescriptions.sanitize(
                "The [select * from users where email = 'alice@example.com' and id = 42] query returned a List with"
                        + " [300] entries.");

        assertThat(sanitized)
                .doesNotContain("alice@example.com")
                .doesNotContain("42")
                .startsWith("The [select * from users where email = ? and id = ?] query")
                .endsWith("a List with [300] entries.");
    }

    @Test
    void handlesNestedBracketsAndBracketsInsideLiterals() {
        assertThat(OptimizerDescriptions.sanitize(
                        "The [SELECT [name] FROM [users] WHERE note = 'a]b'] query ran [2] times."))
                .doesNotContain("a]b")
                .endsWith("] query ran [2] times.");
    }

    @Test
    void normalizesAnUnclosedStatementToTheEndOfTheText() {
        assertThat(OptimizerDescriptions.sanitize("The [UPDATE accounts SET password = 'hunter2'"))
                .doesNotContain("hunter2")
                .startsWith("The [UPDATE accounts SET password = ?");
    }

    @Test
    void collapsesWhitespaceAndCapsTheLength() {
        assertThat(OptimizerDescriptions.sanitize("first\n\n   second\tthird")).isEqualTo("first second third");
        String capped = OptimizerDescriptions.sanitize("x".repeat(5_000));
        assertThat(capped).hasSize(OptimizerDescriptions.MAX_LENGTH).endsWith("…");
    }

    @Test
    void rejectsAnythingButNonBlankText() {
        assertThat(OptimizerDescriptions.sanitize(null)).isNull();
        assertThat(OptimizerDescriptions.sanitize(" \n ")).isNull();
        assertThat(OptimizerDescriptions.sanitize(42)).isNull();
    }

    @Test
    void acceptsOnlyBoundedHttpsLinks() {
        String docs = "https://vladmihalcea.com/hypersistence-optimizer/docs/user-guide/#EagerFetchingEvent";
        assertThat(OptimizerDescriptions.infoUrl(docs)).isEqualTo(docs);
        assertThat(OptimizerDescriptions.infoUrl("http://vladmihalcea.com/docs"))
                .isNull();
        assertThat(OptimizerDescriptions.infoUrl("javascript:alert(1)")).isNull();
        assertThat(OptimizerDescriptions.infoUrl("https://example.com/a b")).isNull();
        assertThat(OptimizerDescriptions.infoUrl("https://example.com/\"onmouseover=x"))
                .isNull();
        assertThat(OptimizerDescriptions.infoUrl("https://example.com/" + "a".repeat(300)))
                .isNull();
        assertThat(OptimizerDescriptions.infoUrl(42)).isNull();
    }
}
