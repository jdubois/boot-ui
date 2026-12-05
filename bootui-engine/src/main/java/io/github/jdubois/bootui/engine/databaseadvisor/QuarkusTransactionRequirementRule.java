package io.github.jdubois.bootui.engine.databaseadvisor;

import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.PoolSettings;
import java.util.Locale;

/**
 * A Quarkus Agroal datasource running under a production profile whose {@code transaction-requirement} is {@code OFF}
 * (the default), so connections can be acquired accidentally outside an active JTA transaction.
 */
final class QuarkusTransactionRequirementRule extends AbstractDriverRule {

    static final String ID = "DB-POOL-007";

    QuarkusTransactionRequirementRule() {
        super(
                new DatabaseAdvisorRuleDefinition(
                        ID,
                        "Quarkus jdbc.transaction-requirement is not enabled in production",
                        DatabaseAdvisorCategory.CONNECTION_POOL,
                        DatabaseAdvisorRuleSupport.INFO,
                        "Detects a Quarkus Agroal datasource running under a production profile whose"
                                + " quarkus.datasource.jdbc.transaction-requirement is OFF (the default), allowing"
                                + " connections to be borrowed outside an active JTA transaction. Skipped as not"
                                + " applicable on Spring.",
                        "Consider setting quarkus.datasource.jdbc.transaction-requirement to warn or strict in"
                                + " production so accidental non-transactional JDBC connection acquisitions are"
                                + " surfaced early. Note that strict rejects non-transactional startup schema"
                                + " migrations or validation tools that borrow connections outside JTA; use warn when"
                                + " such extensions share the datasource.",
                        "https://quarkus.io/guides/datasource/#quarkus-agroal_quarkus.datasource.jdbc.transaction-requirement"),
                "No Quarkus Agroal datasource was detected.");
    }

    @Override
    Outcome assess(DatabaseAdvisorContext context, SchemaSnapshot schema, DatabaseFindings findings) {
        PoolSettings pool = context.poolOf(schema.dataSourceName());
        if (pool == null || !ConnectionPoolInfo.AGROAL.equals(pool.implementation())) {
            return Outcome.notApplicable();
        }
        if (!context.isProductionProfileActive()) {
            return Outcome.skip(
                    "not running under a production profile, so `quarkus.datasource.jdbc.transaction-requirement` is"
                            + " not evaluated.");
        }
        String requirement = pool.transactionRequirement();
        if (requirement == null || requirement.isBlank()) {
            return Outcome.gap("Agroal `transactionRequirement` could not be read, so it is not evaluated.");
        }
        String normalized = requirement.trim().toUpperCase(Locale.ROOT);
        if ("STRICT".equals(normalized) || "WARN".equals(normalized) || "WARNING".equals(normalized)) {
            return Outcome.assessed();
        }
        if ("OFF".equals(normalized)) {
            String property = "default".equals(schema.dataSourceName())
                    ? "quarkus.datasource.jdbc.transaction-requirement"
                    : "quarkus.datasource.\"" + schema.dataSourceName() + "\".jdbc.transaction-requirement";
            findings.add(
                    "Datasource `" + schema.dataSourceName() + "`: `" + property
                            + "` is OFF in a production profile; consider `warn` or `strict` to catch"
                            + " non-transactional connection acquisitions. Evidence: effective.",
                    identity(schema.dataSourceName()));
            return Outcome.assessed();
        }
        return Outcome.gap("Agroal reported an unrecognized `transactionRequirement`, so it is not evaluated.");
    }

    static String identity(String dataSourceName) {
        return DatabaseIdentities.of(dataSourceName, "pool=transaction-requirement");
    }
}
