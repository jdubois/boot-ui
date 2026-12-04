package io.github.jdubois.bootui.engine.databaseadvisor;

/**
 * Flags datasources whose JDBC-reported major/minor server version has reached upstream community end of life:
 * PostgreSQL {@code < 15}, Oracle MySQL {@code < 8.4} (never MariaDB), MariaDB {@code < 10.11}, and Oracle
 * {@code < 19}. Executes zero SQL queries beyond the {@link DatabaseVersion} already captured in
 * {@link SchemaSnapshot}.
 */
final class EndOfLifeServerVersionRule extends AbstractDriverRule {

    static final String ID = "DB-SERVER-009";

    EndOfLifeServerVersionRule() {
        super(
                new DatabaseAdvisorRuleDefinition(
                        ID,
                        "Database server major version has reached end of life",
                        DatabaseAdvisorCategory.SERVER,
                        DatabaseAdvisorRuleSupport.LOW,
                        "Detects PostgreSQL (< 15, PG 14 EOL Nov 2026), Oracle MySQL (< 8.4, MySQL 8.0 EOL Apr 2026;"
                                + " MariaDB is checked separately), MariaDB (< 10.11 LTS), and Oracle Database (< 19c)"
                                + " datasources running a server version past upstream end of life, using the version"
                                + " already reported by JDBC DatabaseMetaData. Vendor extended-support contracts and"
                                + " wire-compatible managed engines (for example Amazon Aurora) can intentionally"
                                + " report older protocol/engine versions.",
                        "Plan an upgrade to an actively supported LTS or current release (PostgreSQL 15+, MySQL 8.4+,"
                                + " MariaDB 10.11+, Oracle 19c+), or dismiss this finding for the datasource if the"
                                + " deployment is covered by vendor extended support or a wire-compatible managed"
                                + " database service.",
                        "https://www.postgresql.org/support/versioning/"),
                "No PostgreSQL, MySQL, MariaDB or Oracle datasource was detected.");
    }

    @Override
    Outcome assess(DatabaseAdvisorContext context, SchemaSnapshot schema, DatabaseFindings findings) {
        Dialect dialect = schema.dialect();
        if (dialect != Dialect.POSTGRESQL
                && dialect != Dialect.MYSQL
                && dialect != Dialect.MARIADB
                && dialect != Dialect.ORACLE) {
            return Outcome.notApplicable();
        }
        DatabaseVersion version = schema.version();
        if (version == null || !version.known()) {
            return Outcome.gap("the database server version could not be determined, so end-of-life status is not"
                    + " evaluated.");
        }
        switch (dialect) {
            case POSTGRESQL -> {
                if (!version.atLeast(15, 0)) {
                    findings.add(
                            findingText(
                                    schema.dataSourceName(),
                                    "PostgreSQL " + formatVersion(version),
                                    "PostgreSQL 15 (PG 14 reached EOL Nov 2026)"),
                            identity(schema.dataSourceName()));
                }
            }
            case MYSQL -> {
                if (version.major() == 8 && version.minor() < 0) {
                    return Outcome.gap("the MySQL minor version could not be determined, so 8.0 vs 8.4 LTS cannot be"
                            + " distinguished.");
                }
                if (!version.atLeast(8, 4)) {
                    findings.add(
                            findingText(
                                    schema.dataSourceName(),
                                    "MySQL " + formatVersion(version),
                                    "MySQL 8.4 LTS (8.0 reached EOL Apr 2026)"),
                            identity(schema.dataSourceName()));
                }
            }
            case MARIADB -> {
                if (version.major() == 10 && version.minor() < 0) {
                    return Outcome.gap("the MariaDB minor version could not be determined, so pre-10.11 EOL status"
                            + " cannot be evaluated.");
                }
                if (!version.atLeast(10, 11)) {
                    findings.add(
                            findingText(
                                    schema.dataSourceName(),
                                    "MariaDB " + formatVersion(version),
                                    "MariaDB 10.11 LTS (pre-10.11 reached EOL)"),
                            identity(schema.dataSourceName()));
                }
            }
            case ORACLE -> {
                if (!version.atLeast(19, 0)) {
                    findings.add(
                            findingText(schema.dataSourceName(), "Oracle " + formatVersion(version), "Oracle 19c"),
                            identity(schema.dataSourceName()));
                }
            }
            default -> {
                return Outcome.notApplicable();
            }
        }
        return Outcome.assessed();
    }

    private static String formatVersion(DatabaseVersion version) {
        return version.minor() >= 0 ? version.major() + "." + version.minor() : Integer.toString(version.major());
    }

    private static String findingText(String dataSourceName, String observed, String minimum) {
        return "Datasource `" + dataSourceName + "`: " + observed + " is below " + minimum
                + "; upgrade or dismiss if covered by extended support or a compatible managed engine."
                + " Evidence: effective.";
    }

    static String identity(String dataSourceName) {
        return DatabaseIdentities.of(dataSourceName, "server=version");
    }
}
