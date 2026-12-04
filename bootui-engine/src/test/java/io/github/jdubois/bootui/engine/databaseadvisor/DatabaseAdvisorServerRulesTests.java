package io.github.jdubois.bootui.engine.databaseadvisor;

import static io.github.jdubois.bootui.engine.databaseadvisor.DatabaseAdvisorFixtures.context;
import static io.github.jdubois.bootui.engine.databaseadvisor.DatabaseAdvisorFixtures.setting;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.DatabaseAdvisorRuleResultDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorFindingIdentity;
import io.github.jdubois.bootui.engine.support.DetailText;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The fire / no-fire / skip matrix of DB-SERVER-001, 003..005, 007: the database server's own settings. */
class DatabaseAdvisorServerRulesTests {

    private static final String EVIDENCE = "Evidence: effective, as seen by the scan connection.";

    private static SchemaSnapshot postgres(int major, ServerSetting... settings) {
        return postgres(
                major,
                VendorAugmentation.available(VendorFindingKinds.POSTGRES_SERVER_SETTINGS, List.of(settings), false));
    }

    private static SchemaSnapshot postgres(int major, VendorAugmentation<ServerSetting> settings) {
        return schema(
                Dialect.POSTGRESQL,
                major,
                VendorFindings.builder().add(settings).build());
    }

    private static SchemaSnapshot postgres(
            int major, List<ServerSetting> settings, VendorAugmentation<PostgresInstalledExtension> extension) {
        return schema(
                Dialect.POSTGRESQL,
                major,
                VendorFindings.builder()
                        .add(VendorAugmentation.available(VendorFindingKinds.POSTGRES_SERVER_SETTINGS, settings, false))
                        .add(extension)
                        .build());
    }

    private static SchemaSnapshot mysql(Dialect dialect, int major, ServerSetting... settings) {
        return schema(
                dialect,
                major,
                VendorFindings.builder()
                        .add(VendorAugmentation.available(
                                VendorFindingKinds.MYSQL_SERVER_SETTINGS, List.of(settings), false))
                        .build());
    }

    private static SchemaSnapshot schema(Dialect dialect, int major, VendorFindings findings) {
        return new SchemaSnapshot(
                "ordersDb",
                dialect,
                dialect.label(),
                DatabaseVersion.of(major, 0, major + ".0"),
                "LOWER",
                List.of(),
                findings,
                List.of(),
                false,
                null);
    }

    private static VendorFindings emptySettings() {
        return VendorFindings.builder()
                .add(VendorAugmentation.available(VendorFindingKinds.POSTGRES_SERVER_SETTINGS, List.of(), false))
                .build();
    }

    private static SchemaSnapshot at(Dialect dialect, int major, int minor, VendorFindings findings) {
        return new SchemaSnapshot(
                "ordersDb",
                dialect,
                dialect.label(),
                DatabaseVersion.of(major, minor, major + "." + minor + ".0"),
                "LOWER",
                List.of(),
                findings,
                List.of(),
                false,
                null);
    }

    private static DatabaseAdvisorRuleResultDto run(DatabaseAdvisorRule rule, SchemaSnapshot schema) {
        return rule.evaluate(context(List.of(schema)));
    }

    private static String reason(DatabaseAdvisorRuleResultDto result) {
        return result.sampleViolations().get(0);
    }

    // --- the single-setting PostgreSQL rules: one matrix -----------------------------------------------------------

    record Case(
            DatabaseAdvisorRule rule,
            String id,
            String severity,
            String setting,
            int since,
            String flagged,
            String ok) {}

    static Stream<Arguments> singleSettingRules() {
        return Stream.of(
                        new Case(
                                new PostgresIdleInTransactionTimeoutRule(),
                                "DB-SERVER-001",
                                "LOW",
                                "idle_in_transaction_session_timeout",
                                9,
                                "0",
                                "60000"),
                        new Case(
                                new PostgresAutovacuumDisabledRule(),
                                "DB-SERVER-003",
                                "MEDIUM",
                                "autovacuum",
                                0,
                                "off",
                                "on"),
                        new Case(
                                new PostgresTrackIoTimingRule(),
                                "DB-SERVER-005",
                                "LOW",
                                "track_io_timing",
                                0,
                                "off",
                                "on"))
                .map(Arguments::of);
    }

    @ParameterizedTest
    @MethodSource("singleSettingRules")
    void aRuleFiresOnlyForTheValueItFlagsAndCarriesItsDefinition(Case c) {
        DatabaseAdvisorRuleResultDto fired = run(c.rule(), postgres(17, setting(c.setting(), c.flagged(), "ms")));

        assertThat(fired.id()).isEqualTo(c.id());
        assertThat(fired.status()).isEqualTo("VIOLATION");
        assertThat(fired.severity()).isEqualTo(c.severity());
        assertThat(fired.category()).isEqualTo("Server");
        assertThat(fired.violationCount()).isEqualTo(1);
        assertThat(fired.learnMoreUrl()).startsWith("https://www.postgresql.org/docs/current/");
        assertThat(fired.recommendation()).contains("PostgreSQL panel");
        assertThat(reason(fired))
                .contains("ordersDb", c.setting(), EVIDENCE)
                .hasSizeLessThanOrEqualTo(DetailText.DEFAULT_MAX_CHARS);

        assertThat(run(c.rule(), postgres(17, setting(c.setting(), c.ok(), "ms")))
                        .status())
                .isEqualTo("PASS");
    }

    @ParameterizedTest
    @MethodSource("singleSettingRules")
    void anUnreadableValueOrAMissingSettingIsSkippedWithAReasonNeverGuessed(Case c) {
        for (String unreadable : List.of("", "abc", "1.5", "unlimited", "-7x")) {
            DatabaseAdvisorRuleResultDto result = run(c.rule(), postgres(17, setting(c.setting(), unreadable)));
            assertThat(result.status())
                    .as(c.id() + " value '" + unreadable + "'")
                    .isEqualTo("SKIPPED");
            assertThat(reason(result)).contains("could not be read");
        }
        // a null value is a setting the server did not report
        assertThat(run(c.rule(), postgres(17, new ServerSetting(c.setting(), null, null)))
                        .status())
                .isEqualTo("SKIPPED");

        DatabaseAdvisorRuleResultDto missing = run(c.rule(), postgres(17));
        assertThat(missing.status()).isEqualTo("SKIPPED");
        assertThat(reason(missing)).contains("did not report `" + c.setting() + "`");
    }

    @ParameterizedTest
    @MethodSource("singleSettingRules")
    void aFailedOrTruncatedSettingsReadIsSkippedNotAPass(Case c) {
        DatabaseAdvisorRuleResultDto failed = run(
                c.rule(),
                postgres(
                        17,
                        VendorAugmentation.failed(VendorFindingKinds.POSTGRES_SERVER_SETTINGS, "permission denied")));
        assertThat(failed.status()).isEqualTo("SKIPPED");
        assertThat(reason(failed)).contains("permission denied");

        DatabaseAdvisorRuleResultDto truncated = run(
                c.rule(),
                postgres(
                        17,
                        VendorAugmentation.available(
                                VendorFindingKinds.POSTGRES_SERVER_SETTINGS,
                                List.of(setting(c.setting(), c.flagged())),
                                true)));
        assertThat(truncated.status()).isEqualTo("SKIPPED");
        assertThat(reason(truncated)).contains("truncated");
    }

    @ParameterizedTest
    @MethodSource("singleSettingRules")
    void theRuleIsNotApplicableToOtherDialects(Case c) {
        for (Dialect dialect : List.of(Dialect.MYSQL, Dialect.MARIADB, Dialect.ORACLE, Dialect.GENERIC)) {
            DatabaseAdvisorRuleResultDto result = run(c.rule(), schema(dialect, 8, VendorFindings.EMPTY));
            assertThat(result.status()).as(c.id() + " " + dialect).isEqualTo("SKIPPED");
            assertThat(reason(result)).startsWith("Not applicable:");
        }
    }

    @Test
    void aSettingAnOldServerLacksIsSkippedAsUnsupportedAndAnUnknownVersionIsAGap() {
        DatabaseAdvisorRuleResultDto old = run(new PostgresIdleInTransactionTimeoutRule(), postgres(9));
        assertThat(old.status()).isEqualTo("SKIPPED");
        assertThat(reason(old)).contains("this server version has no `idle_in_transaction_session_timeout`");

        // 9.6 is the first release that has it: 9.5 is unsupported, 9.6 that does not report it simply did not answer.
        assertThat(reason(
                        run(new PostgresIdleInTransactionTimeoutRule(), at(Dialect.POSTGRESQL, 9, 5, emptySettings()))))
                .contains("this server version has no");
        assertThat(reason(
                        run(new PostgresIdleInTransactionTimeoutRule(), at(Dialect.POSTGRESQL, 9, 6, emptySettings()))))
                .contains("did not report");
        SchemaSnapshot unknownVersion = new SchemaSnapshot(
                "ordersDb",
                Dialect.POSTGRESQL,
                "PostgreSQL",
                DatabaseVersion.UNKNOWN,
                "LOWER",
                List.of(),
                emptySettings(),
                List.of(),
                false,
                null);
        assertThat(reason(run(new PostgresIdleInTransactionTimeoutRule(), unknownVersion)))
                .contains("did not report");
        // An old server that does have the setting is still judged.
        assertThat(run(
                                new PostgresIdleInTransactionTimeoutRule(),
                                postgres(9, setting("idle_in_transaction_session_timeout", "0")))
                        .status())
                .isEqualTo("VIOLATION");
    }

    @Test
    void postgresSettingValuesAreJudgedInTheirOwnUnitAndAtTheirBoundaries() {
        // 0 is disabled whatever the unit; any positive value is a timeout, however small
        assertThat(run(
                                new PostgresIdleInTransactionTimeoutRule(),
                                postgres(17, setting("idle_in_transaction_session_timeout", "1", "ms")))
                        .status())
                .isEqualTo("PASS");
        // On PostgreSQL 17+, a positive transaction_timeout satisfies DB-SERVER-001 even when
        // idle_in_transaction_session_timeout is 0
        assertThat(run(
                                new PostgresIdleInTransactionTimeoutRule(),
                                postgres(
                                        17,
                                        setting("idle_in_transaction_session_timeout", "0", "ms"),
                                        setting("transaction_timeout", "30000", "ms")))
                        .status())
                .isEqualTo("PASS");
        assertThat(run(
                                new PostgresIdleInTransactionTimeoutRule(),
                                postgres(
                                        17,
                                        setting("idle_in_transaction_session_timeout", "0", "ms"),
                                        setting("transaction_timeout", "0", "ms")))
                        .status())
                .isEqualTo("VIOLATION");
        assertThat(run(
                                new PostgresIdleInTransactionTimeoutRule(),
                                postgres(
                                        16,
                                        setting("idle_in_transaction_session_timeout", "0", "ms"),
                                        setting("transaction_timeout", "30000", "ms")))
                        .status())
                .isEqualTo("VIOLATION");
        // a boolean is read in the server's own spelling, case-insensitively, and nothing else
        assertThat(run(new PostgresAutovacuumDisabledRule(), postgres(17, setting("autovacuum", "OFF")))
                        .status())
                .isEqualTo("VIOLATION");
        assertThat(run(new PostgresAutovacuumDisabledRule(), postgres(17, setting("autovacuum", "maybe")))
                        .status())
                .isEqualTo("SKIPPED");
    }

    @ParameterizedTest
    @MethodSource("singleSettingRules")
    void theFindingIdentityNamesTheDatasourceAndTheSettingNeverTheValue(Case c) {
        DatabaseAdvisorRuleResultDto first = run(c.rule(), postgres(17, setting(c.setting(), c.flagged())));
        assertThat(first.status()).isEqualTo("VIOLATION");
        String identity = AbstractServerSettingRule.identity("ordersDb", c.setting());

        assertThat(identity).isEqualTo("v1:ds=ordersDb|server=" + c.setting());
        assertThat(identity).matches(AdvisorFindingIdentity.VALID);
    }

    // --- DB-SERVER-004 ---------------------------------------------------------------------------------------------

    private final DatabaseAdvisorRule statStatements = new PostgresStatStatementsRule();

    private static VendorAugmentation<PostgresInstalledExtension> extension(boolean created) {
        return VendorAugmentation.available(
                VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION,
                created ? List.of(new PostgresInstalledExtension("pg_stat_statements")) : List.of(),
                false);
    }

    private static List<ServerSetting> libraries(String value) {
        return List.of(setting("shared_preload_libraries", value));
    }

    @Test
    void pgStatStatementsPassesWhenTheLibraryIsPreloadedAndTheExtensionCreated() {
        assertThat(run(statStatements, postgres(17, libraries("pg_stat_statements"), extension(true)))
                        .status())
                .isEqualTo("PASS");
    }

    @Test
    void pgStatStatementsFiresWhenEitherHalfIsMissingAndSaysWhich() {
        DatabaseAdvisorRuleResultDto notPreloaded =
                run(statStatements, postgres(17, libraries("auto_explain"), extension(true)));
        assertThat(notPreloaded.status()).isEqualTo("VIOLATION");
        assertThat(notPreloaded.id()).isEqualTo("DB-SERVER-004");
        assertThat(notPreloaded.severity()).isEqualTo("LOW");
        assertThat(notPreloaded.category()).isEqualTo("Server");
        assertThat(reason(notPreloaded))
                .contains("pg_stat_statements is not in shared_preload_libraries", EVIDENCE)
                .doesNotContain("not created");

        DatabaseAdvisorRuleResultDto notCreated =
                run(statStatements, postgres(17, libraries("pg_stat_statements"), extension(false)));
        assertThat(notCreated.status()).isEqualTo("VIOLATION");
        assertThat(reason(notCreated))
                .contains("is not created in this database")
                .doesNotContain("shared_preload_libraries");

        DatabaseAdvisorRuleResultDto neither = run(statStatements, postgres(17, libraries(""), extension(false)));
        assertThat(neither.status()).isEqualTo("VIOLATION");
        assertThat(neither.violationCount()).isEqualTo(1);
        assertThat(reason(neither))
                .contains("is not in shared_preload_libraries and is not created in this database")
                .hasSizeLessThanOrEqualTo(DetailText.DEFAULT_MAX_CHARS);
    }

    @Test
    void aPrefixOfAnotherLibraryNameDoesNotCountAsPgStatStatements() {
        assertThat(run(statStatements, postgres(17, libraries("pg_stat_statements_extra"), extension(true)))
                        .status())
                .isEqualTo("VIOLATION");
    }

    @Test
    void pgStatStatementsIsSkippedWhenEitherReadIsUnknown() {
        // the library list is hidden from this role: no row at all
        DatabaseAdvisorRuleResultDto hidden = run(statStatements, postgres(17, List.of(), extension(true)));
        assertThat(hidden.status()).isEqualTo("SKIPPED");
        assertThat(reason(hidden)).contains("did not report `shared_preload_libraries`");
        // the library list has no value
        assertThat(run(
                                statStatements,
                                postgres(
                                        17,
                                        List.of(new ServerSetting("shared_preload_libraries", null, null)),
                                        extension(true)))
                        .status())
                .isEqualTo("SKIPPED");
        // the extension read failed
        DatabaseAdvisorRuleResultDto failed = run(
                statStatements,
                postgres(
                        17,
                        libraries("pg_stat_statements"),
                        VendorAugmentation.failed(
                                VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION,
                                "The PostgreSQL pg_stat_statements extension could not be read.")));
        assertThat(failed.status()).isEqualTo("SKIPPED");
        assertThat(reason(failed)).contains("could not be read");
        // the extension read was cut short
        assertThat(run(
                                statStatements,
                                postgres(
                                        17,
                                        libraries("pg_stat_statements"),
                                        VendorAugmentation.available(
                                                VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION,
                                                List.of(),
                                                true)))
                        .status())
                .isEqualTo("SKIPPED");
        // the extension read never ran
        assertThat(run(statStatements, postgres(17, setting("shared_preload_libraries", "pg_stat_statements")))
                        .status())
                .isEqualTo("SKIPPED");
        // the settings read failed
        assertThat(run(
                                statStatements,
                                postgres(
                                        17,
                                        VendorAugmentation.failed(
                                                VendorFindingKinds.POSTGRES_SERVER_SETTINGS, "permission denied")))
                        .status())
                .isEqualTo("SKIPPED");
        // an unknown half hides a known-absent other half: the rule stays undecided
        assertThat(run(
                                statStatements,
                                postgres(
                                        17,
                                        libraries("auto_explain"),
                                        VendorAugmentation.failed(
                                                VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION, "refused")))
                        .status())
                .isEqualTo("SKIPPED");
    }

    @Test
    void pgStatStatementsIsNotApplicableToOtherDialects() {
        for (Dialect dialect : List.of(Dialect.MYSQL, Dialect.MARIADB, Dialect.ORACLE, Dialect.GENERIC)) {
            DatabaseAdvisorRuleResultDto result = run(statStatements, schema(dialect, 8, VendorFindings.EMPTY));
            assertThat(result.status()).isEqualTo("SKIPPED");
            assertThat(reason(result)).startsWith("Not applicable:");
        }
    }

    static Stream<Arguments> sharedPreloadLibraries() {
        return Stream.of(
                Arguments.of("pg_stat_statements", true),
                Arguments.of("pg_stat_statements,auto_explain", true),
                Arguments.of("auto_explain,pg_stat_statements", true),
                Arguments.of("$libdir/pg_stat_statements", true),
                Arguments.of("\"$libdir/pg_stat_statements\"", true),
                Arguments.of("\"pg_stat_statements\"", true),
                Arguments.of("'pg_stat_statements'", true),
                Arguments.of("  auto_explain ,  pg_stat_statements  ", true),
                Arguments.of("auto_explain, \"pg_stat_statements\" , pgaudit", true),
                Arguments.of("pg_stat_statements.so", true),
                Arguments.of("$libdir/pg_stat_statements.so", true),
                Arguments.of("/usr/lib/postgresql/17/lib/pg_stat_statements", true),
                Arguments.of("pg_stat_statements_extra,pg_stat_statements", true),
                Arguments.of("pg_stat_statements_extra", false),
                Arguments.of("my_pg_stat_statements", false),
                Arguments.of("pg_stat_statementsx,xpg_stat_statements", false),
                Arguments.of("pg_stat_statements_extra.so", false),
                Arguments.of("$libdir/pg_stat_statements_extra", false),
                Arguments.of("pg_stat_statements.sql", false),
                Arguments.of("auto_explain,pgaudit", false),
                Arguments.of("\"pg_stat_statements", null),
                Arguments.of("", false),
                Arguments.of("  ", false),
                Arguments.of(",,", false),
                Arguments.of(null, false),
                // a comma inside a double-quoted entry belongs to the entry
                Arguments.of("\"/opt/pg,libs/pg_stat_statements.so\"", true),
                Arguments.of("\"/opt/pg_stat_statements,libs/auto_explain.so\"", false),
                Arguments.of("\"/opt/pg_stat_statements,libs/auto_explain.so\",pg_stat_statements", true),
                Arguments.of("\"pg_stat_statements\" , auto_explain", true),
                Arguments.of("\"a\"\"b\",pg_stat_statements", true),
                // a list that cannot be read is unknown, never a guess
                Arguments.of("pg_stat_statements,\"unclosed", null),
                Arguments.of("\"pg_stat_statements\"x", null),
                Arguments.of("pg_stat\"statements", null),
                Arguments.of("\"a\"\"", null));
    }

    @ParameterizedTest
    @MethodSource("sharedPreloadLibraries")
    void sharedPreloadLibrariesAreTokenisedNeverMatchedBySubstring(String value, Boolean listed) {
        assertThat(PostgresStatStatementsRule.isListed(value, "pg_stat_statements"))
                .as("shared_preload_libraries = %s", value)
                .isEqualTo(listed);
    }

    @Test
    void aMalformedLibraryListLeavesPgStatStatementsSkippedEvenWhenTheExtensionIsCreated() {
        DatabaseAdvisorRuleResultDto result =
                run(statStatements, postgres(17, libraries("pg_stat_statements,\"unclosed"), extension(true)));

        assertThat(result.status()).isEqualTo("SKIPPED");
        assertThat(reason(result)).contains("list that could not be read");
    }

    @Test
    void trackIoTimingIsUnsupportedBeforePostgres92AndAGapFromThere() {
        assertThat(reason(run(new PostgresTrackIoTimingRule(), postgres(9))))
                .contains("this server version has no `track_io_timing`");
        SchemaSnapshot nineTwo = new SchemaSnapshot(
                "ordersDb",
                Dialect.POSTGRESQL,
                "PostgreSQL",
                DatabaseVersion.of(9, 2, "9.2.0"),
                "LOWER",
                List.of(),
                postgres(9).vendorFindings(),
                List.of(),
                false,
                null);
        assertThat(reason(run(new PostgresTrackIoTimingRule(), nineTwo))).contains("did not report");
    }

    // --- DB-SERVER-007 ---------------------------------------------------------------------------------------------

    private final DatabaseAdvisorRule performanceSchema = new MySqlPerformanceSchemaDisabledRule();

    @Test
    void performanceSchemaFiresOnlyWhenOffOnMySql() {
        DatabaseAdvisorRuleResultDto off =
                run(performanceSchema, mysql(Dialect.MYSQL, 8, setting("performance_schema", "OFF")));
        assertThat(off.id()).isEqualTo("DB-SERVER-007");
        assertThat(off.status()).isEqualTo("VIOLATION");
        assertThat(off.severity()).isEqualTo("LOW");
        assertThat(off.category()).isEqualTo("Server");
        assertThat(off.recommendation()).contains("MySQL panel");
        assertThat(reason(off)).contains("ordersDb", "performance_schema is OFF", EVIDENCE);

        assertThat(run(performanceSchema, mysql(Dialect.MYSQL, 8, setting("performance_schema", "ON")))
                        .status())
                .isEqualTo("PASS");
        assertThat(run(performanceSchema, mysql(Dialect.MYSQL, 8, setting("performance_schema", "1")))
                        .status())
                .isEqualTo("PASS");
        assertThat(run(performanceSchema, mysql(Dialect.MYSQL, 8, setting("performance_schema", "0")))
                        .status())
                .isEqualTo("VIOLATION");
    }

    @Test
    void performanceSchemaIsSkippedOnMariaDbWhateverItReports() {
        for (String value : List.of("OFF", "ON")) {
            DatabaseAdvisorRuleResultDto result =
                    run(performanceSchema, mysql(Dialect.MARIADB, 11, setting("performance_schema", value)));
            assertThat(result.status()).isEqualTo("SKIPPED");
            assertThat(reason(result)).contains("MariaDB", "best effort");
        }
    }

    @Test
    void performanceSchemaIsSkippedWhenUnreadableOrAbsentAndNotApplicableElsewhere() {
        assertThat(reason(run(performanceSchema, mysql(Dialect.MYSQL, 8, setting("performance_schema", "weird")))))
                .contains("could not be read");
        assertThat(reason(run(performanceSchema, mysql(Dialect.MYSQL, 8))))
                .contains("did not report `performance_schema`");
        SchemaSnapshot failed = schema(
                Dialect.MYSQL,
                8,
                VendorFindings.builder()
                        .add(VendorAugmentation.failed(VendorFindingKinds.MYSQL_SERVER_SETTINGS, "access denied"))
                        .build());
        assertThat(reason(run(performanceSchema, failed))).contains("access denied");
        for (Dialect dialect : List.of(Dialect.POSTGRESQL, Dialect.ORACLE, Dialect.GENERIC)) {
            DatabaseAdvisorRuleResultDto result = run(performanceSchema, schema(dialect, 8, VendorFindings.EMPTY));
            assertThat(result.status()).isEqualTo("SKIPPED");
            assertThat(reason(result)).startsWith("Not applicable:");
        }
    }

    @Test
    void performanceSchemaVersionBoundaryIsMySql55() {
        VendorFindings none = VendorFindings.builder()
                .add(VendorAugmentation.available(VendorFindingKinds.MYSQL_SERVER_SETTINGS, List.of(), false))
                .build();
        assertThat(reason(run(performanceSchema, at(Dialect.MYSQL, 5, 4, none))))
                .contains("this server version has no `performance_schema`");
        assertThat(reason(run(performanceSchema, at(Dialect.MYSQL, 5, 5, none))))
                .contains("did not report `performance_schema`");
    }

    @Test
    void aMySqlServerBeforeThePerformanceSchemaExistedIsSkippedAsUnsupported() {
        SchemaSnapshot old = new SchemaSnapshot(
                "ordersDb",
                Dialect.MYSQL,
                "MySQL",
                DatabaseVersion.of(5, 1, "5.1.73"),
                "LOWER",
                List.of(),
                VendorFindings.builder()
                        .add(VendorAugmentation.available(VendorFindingKinds.MYSQL_SERVER_SETTINGS, List.of(), false))
                        .build(),
                List.of(),
                false,
                null);
        assertThat(reason(run(performanceSchema, old))).contains("this server version has no `performance_schema`");
    }

    // --- the rule set ------------------------------------------------------------------------------------------------

    @Test
    void theFiveServerRulesAreRegisteredWithOneStableIdAndTheServerCategoryEach() {
        List<DatabaseAdvisorRule> server = DatabaseAdvisorRuleRegistry.activeRules().stream()
                .filter(rule -> rule.definition().id().startsWith("DB-SERVER-"))
                .toList();

        assertThat(server)
                .extracting(rule -> rule.definition().id())
                .containsExactly(
                        "DB-SERVER-001",
                        "DB-SERVER-003",
                        "DB-SERVER-004",
                        "DB-SERVER-005",
                        "DB-SERVER-007",
                        "DB-SERVER-008",
                        "DB-SERVER-009");
        assertThat(server).allSatisfy(rule -> {
            assertThat(rule.definition().category()).isEqualTo(DatabaseAdvisorCategory.SERVER);
            assertThat(rule.definition().learnMoreUrl()).startsWith("https://");
        });
        assertThat(server)
                .extracting(rule -> rule.definition().severity())
                .containsExactly("LOW", "MEDIUM", "LOW", "LOW", "LOW", "MEDIUM", "LOW");
    }

    @Test
    void endOfLifeServerVersionRuleFlagsUnsupportedVersionsAndDistinguishesMariaDbFromMysql() {
        DatabaseAdvisorRule eol = new EndOfLifeServerVersionRule();

        DatabaseAdvisorRuleResultDto pg14 = run(eol, at(Dialect.POSTGRESQL, 14, 15, VendorFindings.EMPTY));
        assertThat(pg14.status()).isEqualTo("VIOLATION");
        assertThat(pg14.id()).isEqualTo("DB-SERVER-009");
        assertThat(pg14.severity()).isEqualTo("LOW");
        assertThat(reason(pg14))
                .contains("PostgreSQL 14.15", "extended support", "compatible managed engine")
                .hasSizeLessThanOrEqualTo(DetailText.DEFAULT_MAX_CHARS);
        assertThat(run(eol, at(Dialect.POSTGRESQL, 15, 0, VendorFindings.EMPTY)).status())
                .isEqualTo("PASS");

        // Oracle MySQL 8.0 is EOL, 8.4 LTS passes, and MariaDB 10.11+ is never judged against MySQL 8.4
        assertThat(run(eol, at(Dialect.MYSQL, 8, 0, VendorFindings.EMPTY)).status())
                .isEqualTo("VIOLATION");
        assertThat(run(eol, at(Dialect.MYSQL, 8, 4, VendorFindings.EMPTY)).status())
                .isEqualTo("PASS");
        assertThat(run(eol, at(Dialect.MARIADB, 10, 11, VendorFindings.EMPTY)).status())
                .isEqualTo("PASS");
        assertThat(run(eol, at(Dialect.MARIADB, 10, 6, VendorFindings.EMPTY)).status())
                .isEqualTo("VIOLATION");

        // Oracle < 19c is EOL, 19c+ passes
        assertThat(run(eol, at(Dialect.ORACLE, 18, 0, VendorFindings.EMPTY)).status())
                .isEqualTo("VIOLATION");
        assertThat(run(eol, at(Dialect.ORACLE, 19, 0, VendorFindings.EMPTY)).status())
                .isEqualTo("PASS");

        // Generic H2 is not applicable
        assertThat(run(eol, at(Dialect.GENERIC, 2, 2, VendorFindings.EMPTY)).status())
                .isEqualTo("SKIPPED");
    }

    @Test
    void aMixedInventoryJudgesEachDatasourceAndNamesTheOneThatCouldNotBeRead() {
        SchemaSnapshot readable = postgres(17, setting("autovacuum", "off"));
        SchemaSnapshot hidden = new SchemaSnapshot(
                "reportingDb",
                Dialect.POSTGRESQL,
                "PostgreSQL",
                DatabaseVersion.of(17, 0, "17.0"),
                "LOWER",
                List.of(),
                postgres(17).vendorFindings(),
                List.of(),
                false,
                null);

        DatabaseAdvisorContext context = context(List.of(readable, hidden));
        DatabaseAdvisorRuleResultDto result = new PostgresAutovacuumDisabledRule().evaluate(context);

        assertThat(result.status()).isEqualTo("VIOLATION");
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(reason(result)).contains("ordersDb").doesNotContain("reportingDb");
        // The datasource that could not be read is journaled as a coverage gap, not silently dropped.
        assertThat(context.evaluationDiagnostics())
                .anySatisfy(diagnostic -> assertThat(diagnostic.message()).contains("reportingDb"));
    }

    @Test
    void aSkipIsNotACoverageGapButAMissingSettingIs() {
        SchemaSnapshot mysql = mysql(Dialect.MYSQL, 8, setting("performance_schema", "ON"));
        SchemaSnapshot mariadb = schema(
                Dialect.MARIADB,
                11,
                VendorFindings.builder()
                        .add(VendorAugmentation.available(
                                VendorFindingKinds.MYSQL_SERVER_SETTINGS,
                                List.of(setting("performance_schema", "OFF")),
                                false))
                        .build());
        // MariaDB is a documented skip: the MySQL datasource's PASS stands and nothing is journaled.
        DatabaseAdvisorContext skipped = context(List.of(mysql, mariadb));
        assertThat(performanceSchema.evaluate(skipped).status()).isEqualTo("PASS");
        assertThat(skipped.evaluationDiagnostics()).isEmpty();

        // A MySQL server that did not report the variable is a gap: a clean result cannot hide it, so the rule is not
        // reported as a PASS.
        SchemaSnapshot silent = at(
                Dialect.MYSQL,
                8,
                0,
                VendorFindings.builder()
                        .add(VendorAugmentation.available(VendorFindingKinds.MYSQL_SERVER_SETTINGS, List.of(), false))
                        .build());
        DatabaseAdvisorContext gap = context(List.of(mysql, silent));
        DatabaseAdvisorRuleResultDto incomplete = performanceSchema.evaluate(gap);
        assertThat(incomplete.status()).isEqualTo("SKIPPED");
        assertThat(reason(incomplete)).contains("Coverage is incomplete");
        assertThat(gap.evaluationDiagnostics())
                .anySatisfy(diagnostic -> assertThat(diagnostic.message()).contains("did not report"));
    }

    // --- DB-SERVER-008: MySQL/MariaDB strict sql_mode ---------------------------------------------------------------

    @Test
    void strictSqlModeFiresWhenNeitherStrictTransTablesNorStrictAllTablesIsPresent() {
        DatabaseAdvisorRule strictRule = new MySqlStrictSqlModeRule();
        for (Dialect dialect : List.of(Dialect.MYSQL, Dialect.MARIADB)) {
            DatabaseAdvisorRuleResultDto empty = run(strictRule, mysql(dialect, 8, setting("sql_mode", "")));
            assertThat(empty.status()).isEqualTo("VIOLATION");
            assertThat(empty.id()).isEqualTo("DB-SERVER-008");
            assertThat(empty.severity()).isEqualTo("MEDIUM");
            assertThat(reason(empty))
                    .contains("ordersDb", "`sql_mode` is empty", "STRICT_TRANS_TABLES", EVIDENCE)
                    .hasSizeLessThanOrEqualTo(DetailText.DEFAULT_MAX_CHARS);

            DatabaseAdvisorRuleResultDto nonStrict = run(
                    strictRule, mysql(dialect, 8, setting("sql_mode", "ONLY_FULL_GROUP_BY,NO_ENGINE_SUBSTITUTION")));
            assertThat(nonStrict.status()).isEqualTo("VIOLATION");
            assertThat(reason(nonStrict)).contains("`ONLY_FULL_GROUP_BY,NO_ENGINE_SUBSTITUTION`");

            assertThat(run(strictRule, mysql(dialect, 8, setting("sql_mode", "ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES")))
                            .status())
                    .isEqualTo("PASS");
            assertThat(run(strictRule, mysql(dialect, 8, setting("sql_mode", "STRICT_ALL_TABLES")))
                            .status())
                    .isEqualTo("PASS");
        }
        assertThat(run(strictRule, mysql(Dialect.MYSQL, 8, setting("sql_mode", "bad token")))
                        .status())
                .isEqualTo("SKIPPED");
    }
}
