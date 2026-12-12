package io.github.jdubois.bootui.engine.databaseadvisor;

import io.github.jdubois.bootui.core.dto.DatabaseAdvisorRuleResultDto;

interface DatabaseAdvisorRule {

    DatabaseAdvisorRuleDefinition definition();

    DatabaseAdvisorRuleResultDto evaluate(DatabaseAdvisorContext context);

    /** Which scopes a completed evaluation can conclude for the next scan comparison. */
    enum Comparison {
        ALL_SCOPES,
        PER_DATASOURCE,
        NONE
    }

    default Comparison comparison() {
        return Comparison.ALL_SCOPES;
    }

    /** Whether this rule reads the application's mapped entities, so a mapping lost from a scan loses its findings. */
    default boolean readsMappings() {
        return false;
    }
}
