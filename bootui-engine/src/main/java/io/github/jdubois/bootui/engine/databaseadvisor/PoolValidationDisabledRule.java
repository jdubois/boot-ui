package io.github.jdubois.bootui.engine.databaseadvisor;

import io.github.jdubois.bootui.engine.databaseadvisor.PoolServerCompatibility.Result;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.PoolSettings;

/**
 * A datasource whose connection pool itself is disabled (Agroal {@code pooling-enabled=false}) or whose stale
 * connection validation is disabled or misconfigured (Agroal {@code background-validation-interval=0} without borrow
 * or foreground validation; HikariCP {@code validationTimeout} below its 250 ms minimum, exceeding
 * {@code connectionTimeout}, or a blank {@code connectionTestQuery}).
 */
final class PoolValidationDisabledRule extends AbstractDriverRule {

    static final String ID = "DB-POOL-006";
    static final long HIKARI_MIN_VALIDATION_TIMEOUT_MS = 250L;

    PoolValidationDisabledRule() {
        super(
                new DatabaseAdvisorRuleDefinition(
                        ID,
                        "Connection pool or connection validation is disabled",
                        DatabaseAdvisorCategory.CONNECTION_POOL,
                        DatabaseAdvisorRuleSupport.MEDIUM,
                        "Detects a HikariCP or Agroal datasource whose connection pooling is disabled (Agroal"
                                + " pooling-enabled=false, opening a physical JDBC connection per operation) or whose"
                                + " connection validation is disabled or misconfigured: Agroal"
                                + " background-validation-interval=0 without validate-on-borrow=true or a positive"
                                + " foreground-validation-interval, or HikariCP with a validationTimeout below 250 ms,"
                                + " exceeding connectionTimeout, or a blank connectionTestQuery.",
                        "Keep connection pooling enabled (quarkus.datasource.jdbc.pooling-enabled=true) and ensure"
                                + " stale connections are validated: on Agroal, keep a positive"
                                + " background-validation-interval (default 2M) or configure"
                                + " foreground-validation-interval / validate-on-borrow=true; on HikariCP, keep"
                                + " validationTimeout between 250 ms and connectionTimeout (default 5s) and omit"
                                + " connectionTestQuery so JDBC4 Connection.isValid() is used.",
                        "https://quarkus.io/guides/datasource/#jdbc-configuration-reference"),
                "No PostgreSQL, MySQL or MariaDB datasource, or attributed HikariCP/Agroal pool, was detected.");
    }

    @Override
    Outcome assess(DatabaseAdvisorContext context, SchemaSnapshot schema, DatabaseFindings findings) {
        if (!PoolServerCompatibility.applies(schema) && context.poolOf(schema.dataSourceName()) == null) {
            return Outcome.notApplicable();
        }
        Result<PoolSettings> poolResult = PoolServerCompatibility.pool(context, schema);
        if (poolResult.unresolved() != null) {
            return poolResult.unresolved();
        }
        PoolSettings pool = poolResult.value();
        if (PoolServerCompatibility.agroal(pool)) {
            return assessAgroal(schema.dataSourceName(), pool, findings);
        }
        return assessHikari(schema.dataSourceName(), pool, findings);
    }

    private Outcome assessAgroal(String dataSourceName, PoolSettings pool, DatabaseFindings findings) {
        if (Boolean.FALSE.equals(pool.poolingEnabled())) {
            findings.add(
                    "Datasource `" + dataSourceName
                            + "`: Agroal connection pooling is disabled (pooling-enabled=false), opening a physical"
                            + " JDBC connection per operation. Evidence: effective.",
                    identity(dataSourceName));
            return Outcome.assessed();
        }
        if (pool.poolingEnabled() == null
                && pool.backgroundValidationMs() == null
                && pool.foregroundValidationMs() == null
                && pool.validateOnBorrow() == null) {
            return Outcome.skip("the pool's validation settings were not reported, so validation is not evaluated.");
        }
        Long backgroundMs = pool.backgroundValidationMs();
        if (backgroundMs == null || backgroundMs < 0) {
            return Outcome.gap("Agroal `backgroundValidationInterval` could not be read, so it is not evaluated.");
        }
        if (backgroundMs == 0) {
            boolean borrowValidated = Boolean.TRUE.equals(pool.validateOnBorrow());
            boolean foregroundValidated = pool.foregroundValidationMs() != null && pool.foregroundValidationMs() > 0;
            if (!borrowValidated && !foregroundValidated) {
                if (pool.validateOnBorrow() == null
                        || pool.foregroundValidationMs() == null
                        || pool.foregroundValidationMs() < 0) {
                    return Outcome.gap(
                            "Agroal background validation is 0, and borrow/foreground validation could not be read.");
                }
                findings.add(
                        "Datasource `" + dataSourceName
                                + "`: Agroal background-validation-interval is 0 without validate-on-borrow or"
                                + " foreground-validation-interval, disabling validation. Evidence: effective.",
                        identity(dataSourceName));
            }
        }
        return Outcome.assessed();
    }

    private Outcome assessHikari(String dataSourceName, PoolSettings pool, DatabaseFindings findings) {
        if (pool.validationTimeoutMs() == null && pool.connectionTestQueryInvalid() == null) {
            return Outcome.skip("the pool's validation settings were not reported, so validation is not evaluated.");
        }
        if (Boolean.TRUE.equals(pool.connectionTestQueryInvalid())) {
            findings.add(
                    "Datasource `" + dataSourceName
                            + "`: HikariCP connectionTestQuery is blank, misconfiguring connection validation."
                            + " Evidence: effective.",
                    identity(dataSourceName));
            return Outcome.assessed();
        }
        Long validationTimeoutMs = pool.validationTimeoutMs();
        if (validationTimeoutMs == null || validationTimeoutMs < 0) {
            return Outcome.gap("the pool's `validationTimeout` could not be read, so it is not evaluated.");
        }
        Long connectionTimeoutMs = pool.connectionTimeoutMs();
        if (validationTimeoutMs < HIKARI_MIN_VALIDATION_TIMEOUT_MS) {
            findings.add(
                    "Datasource `" + dataSourceName + "`: HikariCP validationTimeout is " + validationTimeoutMs
                            + " ms (below the 250 ms minimum), disabling valid connection timeout enforcement."
                            + " Evidence: effective.",
                    identity(dataSourceName));
        } else if (connectionTimeoutMs == null || connectionTimeoutMs < 0) {
            return Outcome.gap("the pool's `connectionTimeout` could not be read to compare with `validationTimeout`.");
        } else if (connectionTimeoutMs >= HIKARI_MIN_VALIDATION_TIMEOUT_MS
                && connectionTimeoutMs < Integer.MAX_VALUE
                && validationTimeoutMs > connectionTimeoutMs) {
            findings.add(
                    "Datasource `" + dataSourceName + "`: HikariCP validationTimeout ("
                            + PoolServerCompatibility.duration(validationTimeoutMs) + ") exceeds connectionTimeout ("
                            + PoolServerCompatibility.duration(connectionTimeoutMs)
                            + "), misconfiguring connection validation. Evidence: effective.",
                    identity(dataSourceName));
        } else if (pool.connectionTestQueryInvalid() == null) {
            return Outcome.gap("the pool's `connectionTestQuery` could not be checked for a blank value.");
        }
        return Outcome.assessed();
    }

    static String identity(String dataSourceName) {
        return DatabaseIdentities.of(dataSourceName, "pool=validation");
    }
}
