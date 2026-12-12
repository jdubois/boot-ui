package io.github.jdubois.bootui.engine.databaseadvisor;

import static io.github.jdubois.bootui.engine.databaseadvisor.DatabaseAdvisorFixtures.hikariValidation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mockStatic;

import io.github.jdubois.bootui.core.dto.AdvisorRuleChangeDto;
import io.github.jdubois.bootui.core.dto.DatabaseAdvisorDataSourceDto;
import io.github.jdubois.bootui.core.dto.DatabaseAdvisorReport;
import io.github.jdubois.bootui.engine.advisor.AdvisorRuleRefusals;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.hibernate.EntityDiscovery;
import io.github.jdubois.bootui.engine.hibernate.HibernateAttributeModel;
import io.github.jdubois.bootui.engine.hibernate.HibernateEntityModel;
import io.github.jdubois.bootui.spi.DatabaseAdvisorDataSourceDiscovery;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.DataSourceConfiguration;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.JdbcBatching;
import io.github.jdubois.bootui.spi.NamedDataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * End-to-end scanner behavior against a live in-memory H2 database, plus the failure paths that must never be
 * presented as a clean scan.
 */
class DatabaseAdvisorScannerTests {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2024-01-01T00:00:00Z"), ZoneOffset.UTC);

    private H2DataSource dataSource;

    @BeforeEach
    void setUp() throws SQLException {
        dataSource =
                new H2DataSource("jdbc:h2:mem:database-advisor-scanner-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("create table customers (id bigint primary key, name varchar(255) not null)");
            statement.execute("create table orders (id bigint primary key, customer_id bigint not null, "
                    + "constraint fk_orders_customer foreign key (customer_id) references customers(id))");
            statement.execute("create table audit_log (message varchar(255))");
        }
    }

    @AfterEach
    void tearDown() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop all objects");
        }
    }

    private DatabaseAdvisorScanner scannerFor(List<NamedDataSource> dataSources) {
        return DatabaseAdvisorScanner.using(() -> dataSources, () -> EntityDiscovery.absent(null), FIXED_CLOCK);
    }

    private DatabaseAdvisorScanner scannerWith(DatabaseAdvisorEvidenceProvider evidence) {
        return DatabaseAdvisorScanner.usingDiscovery(
                () -> new DatabaseAdvisorDataSourceDiscovery(
                        List.of(new NamedDataSource("primary", dataSource)), List.of()),
                () -> EntityDiscovery.absent(null),
                List::of,
                evidence,
                FIXED_CLOCK);
    }

    private static DatabaseAdvisorEvidenceProvider evidence(
            List<DataSourceConfiguration> configurations, Map<String, JdbcBatching> batching) {
        return new DatabaseAdvisorEvidenceProvider() {
            @Override
            public List<DataSourceConfiguration> dataSourceConfigurations() {
                return configurations;
            }

            @Override
            public Map<String, JdbcBatching> jdbcBatching() {
                return batching;
            }
        };
    }

    @Test
    void theServerSettingRulesJudgeTheCatalogReadAndTheirFindingsCanBeSuppressedByIdentity() {
        SchemaSnapshot postgres = new SchemaSnapshot(
                "primary",
                Dialect.POSTGRESQL,
                "PostgreSQL",
                DatabaseVersion.of(17, 0, "17.0"),
                "LOWER",
                List.of(),
                VendorFindings.builder()
                        .add(VendorAugmentation.available(
                                VendorFindingKinds.POSTGRES_SERVER_SETTINGS,
                                List.of(
                                        DatabaseAdvisorFixtures.setting("idle_in_transaction_session_timeout", "0"),
                                        DatabaseAdvisorFixtures.setting("autovacuum", "on"),
                                        DatabaseAdvisorFixtures.setting("track_io_timing", "on"),
                                        DatabaseAdvisorFixtures.setting("shared_preload_libraries", "auto_explain")),
                                false))
                        .add(VendorAugmentation.available(
                                VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION, List.of(), false))
                        .build(),
                List.of(),
                false,
                null);
        DatabaseAdvisorScanner scanner = scannerWith(evidence(List.of(), Map.of()));
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() ->
                            SchemaIntrospector.introspect(eq("primary"), any(DataSource.class), any(), any(), any()))
                    .thenReturn(postgres);

            DatabaseAdvisorReport report = scanner.scan();

            assertThat(report.results())
                    .filteredOn(result -> result.id().startsWith("DB-SERVER-"))
                    .extracting(result -> result.id() + ":" + result.status())
                    .containsExactly("DB-SERVER-001:VIOLATION", "DB-SERVER-004:VIOLATION");
            // a PostgreSQL-only inventory makes the MySQL rule not applicable
            assertThat(report.diagnostics())
                    .filteredOn(diagnostic -> diagnostic.source().equals("DB-SERVER-007"))
                    .singleElement()
                    .satisfies(diagnostic -> assertThat(diagnostic.message()).startsWith("Not applicable:"));
            String scanId = report.violationDetails().scanId();
            assertThat(scanner.ruleViolations("DB-SERVER-001", scanId, 0, 100).violations())
                    .singleElement()
                    .asString()
                    .contains("idle_in_transaction_session_timeout is 0");

            String identity = "v1:ds=primary|server=idle_in_transaction_session_timeout";
            DatabaseAdvisorReport dismissed = scanner.dismissedReport(
                    java.util.Set.of(),
                    List.of(new io.github.jdubois.bootui.core.dto.DismissedFindingDto(
                            "DB-SERVER-001", identity, null)));
            assertThat(dismissed.results())
                    .filteredOn(result -> result.id().equals("DB-SERVER-001"))
                    .singleElement()
                    .satisfies(result -> {
                        assertThat(result.violationCount()).isZero();
                        assertThat(result.suppressedCount()).isEqualTo(1);
                    });
            assertThat(dismissed.results())
                    .filteredOn(result -> result.id().equals("DB-SERVER-004"))
                    .singleElement()
                    .satisfies(result -> assertThat(result.violationCount()).isEqualTo(1));
        }
    }

    @Test
    void driverEvidenceAndBatchingReachTheDriverRulesAndThePoolPropertiesReachTheIntrospector() {
        SchemaSnapshot postgres = DatabaseAdvisorFixtures.driverSchema(
                "primary",
                Dialect.POSTGRESQL,
                DatabaseAdvisorFixtures.driverEvidence("PostgreSQL JDBC Driver", Map.of()));
        DatabaseAdvisorScanner scanner = scannerWith(evidence(
                List.of(new DataSourceConfiguration("primary", null, Map.of("useAffectedRows", "true"), true)),
                Map.of("primary", JdbcBatching.enabled(30))));
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() -> SchemaIntrospector.introspect(
                            eq("primary"), any(DataSource.class), any(), any(), eq(Map.of("useAffectedRows", "true"))))
                    .thenReturn(postgres);

            DatabaseAdvisorReport report = scanner.scan();

            assertThat(report.results())
                    .filteredOn(result -> result.id().equals("DB-DRIVER-001"))
                    .singleElement()
                    .satisfies(result -> {
                        assertThat(result.status()).isEqualTo("VIOLATION");
                        assertThat(result.sampleViolations().get(0)).contains("batch size 30");
                    });
        }
    }

    @Test
    void poolPropertiesThatWereNotReadReachTheIntrospectorAsUnknownNotAsEmpty() {
        DatabaseAdvisorScanner scanner =
                scannerWith(evidence(List.of(new DataSourceConfiguration("primary", null, Map.of(), false)), Map.of()));
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() -> SchemaIntrospector.introspect(
                            eq("primary"), any(DataSource.class), any(), any(), org.mockito.ArgumentMatchers.isNull()))
                    .thenReturn(DatabaseAdvisorFixtures.schema("primary", Dialect.GENERIC, List.of()));

            assertThat(scanner.scan().dataSources()).hasSize(1);
        }
    }

    @Test
    void aFailingEvidenceProviderDegradesTheDriverRulesWithAWarningAndNeverTheScan() {
        DatabaseAdvisorEvidenceProvider failing = new DatabaseAdvisorEvidenceProvider() {
            @Override
            public List<DataSourceConfiguration> dataSourceConfigurations() {
                throw new IllegalStateException("jdbc:postgresql://h/db?password=hunter2");
            }

            @Override
            public Map<String, JdbcBatching> jdbcBatching() {
                throw new LinkageError("hunter2");
            }
        };

        DatabaseAdvisorReport report = scannerWith(failing).scan();

        assertThat(report.dataSources())
                .singleElement()
                .satisfies(source -> assertThat(source.status()).isEqualTo("AVAILABLE"));
        assertThat(report.diagnostics())
                .filteredOn(diagnostic -> diagnostic.source().equals("JDBC driver evidence"))
                .hasSize(2)
                .allSatisfy(diagnostic -> {
                    assertThat(diagnostic.level()).isEqualTo("WARNING");
                    assertThat(diagnostic.message()).doesNotContain("hunter2", "password");
                });
        assertThat(report.diagnostics())
                .filteredOn(diagnostic -> diagnostic.source().startsWith("DB-DRIVER"))
                .hasSize(10)
                .allSatisfy(diagnostic -> assertThat(diagnostic.level()).isEqualTo("INFO"));
        assertThat(report.rulesSkipped()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void anAmbiguousOrUnknownConfigurationNameYieldsNoConfiguration() {
        DatabaseAdvisorEvidenceProvider twice = evidence(
                List.of(
                        new DataSourceConfiguration("primary", null, Map.of("useAffectedRows", "true"), true),
                        new DataSourceConfiguration("primary", null, Map.of("useAffectedRows", "false"), true),
                        new DataSourceConfiguration("ghost", null, Map.of("useAffectedRows", "true"), true)),
                Map.of());
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() -> SchemaIntrospector.introspect(
                            eq("primary"), any(DataSource.class), any(), any(), org.mockito.ArgumentMatchers.isNull()))
                    .thenReturn(DatabaseAdvisorFixtures.schema("primary", Dialect.GENERIC, List.of()));

            assertThat(scannerWith(twice).scan().dataSources()).hasSize(1);
        }
    }

    @Test
    void poolSettingsReachThePoolRulesAndAreReadAfterTheSchemaSoALazyPoolIsAlreadyValidated() {
        SchemaSnapshot mysql = DatabaseAdvisorFixtures.serverSchema(
                "primary",
                Dialect.MYSQL,
                8,
                VendorFindingKinds.MYSQL_SERVER_SETTINGS,
                DatabaseAdvisorFixtures.setting("wait_timeout", "600"),
                DatabaseAdvisorFixtures.setting("max_connections", "151"));
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean introspected = new java.util.concurrent.atomic.AtomicBoolean();
        DatabaseAdvisorEvidenceProvider lazyPool = new DatabaseAdvisorEvidenceProvider() {
            @Override
            public List<DataSourceConfiguration> dataSourceConfigurations() {
                reads.incrementAndGet();
                // Before the pool started HikariCP still reports the raw 10 s lifetime it will later replace with 30
                // min.
                var pool = introspected.get()
                        ? DatabaseAdvisorFixtures.hikari(10, 10, 600_000, 0, 0)
                        : DatabaseAdvisorFixtures.hikari(10, 10, 600_000, 10_000, 0);
                return List.of(new DataSourceConfiguration("primary", pool, Map.of(), true));
            }

            @Override
            public Map<String, JdbcBatching> jdbcBatching() {
                return Map.of();
            }
        };
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() ->
                            SchemaIntrospector.introspect(eq("primary"), any(DataSource.class), any(), any(), any()))
                    .thenAnswer(call -> {
                        introspected.set(true);
                        return mysql;
                    });

            DatabaseAdvisorReport report = scannerWith(lazyPool).scan();

            assertThat(reads.get()).isEqualTo(2);
            assertThat(report.results())
                    .filteredOn(result -> result.id().equals("DB-POOL-001"))
                    .singleElement()
                    .satisfies(result -> {
                        assertThat(result.status()).isEqualTo("VIOLATION");
                        assertThat(result.sampleViolations().get(0)).contains("maxLifetime 0 (none)");
                    });
        }
    }

    private DatabaseAdvisorScanner scannerWithPools(List<DataSourceConfiguration> pools) {
        var sources = List.of(new NamedDataSource("orders", dataSource), new NamedDataSource("stock", dataSource));
        return DatabaseAdvisorScanner.usingDiscovery(
                () -> new DatabaseAdvisorDataSourceDiscovery(sources, List.of()),
                () -> EntityDiscovery.absent(null),
                List::of,
                evidence(pools, Map.of()),
                FIXED_CLOCK);
    }

    @Test
    void poolComparisonsDistinguishAFixFromMissingSettingsOnAnotherDatasource() {
        var invalid = hikariValidation(0L, 0L, false);
        var fixed = hikariValidation(30_000L, 5_000L, false);
        var missing = hikariValidation(null, null, null);
        var pools = new ArrayList<>(List.of(
                new DataSourceConfiguration("orders", invalid, Map.of()),
                new DataSourceConfiguration("stock", invalid, Map.of())));
        var scanner = scannerWithPools(pools);
        scanner.scan();
        pools.set(0, new DataSourceConfiguration("orders", fixed, Map.of()));
        pools.set(1, new DataSourceConfiguration("stock", missing, Map.of()));

        var changes = scanner.scan().violationDetails().changes();
        assertThat(changes.rules())
                .contains(
                        new AdvisorRuleChangeDto("DB-POOL-005", 0, 1, 1),
                        new AdvisorRuleChangeDto("DB-POOL-006", 0, 1, 1));
        assertThat(changes.resolved())
                .hasSize(2)
                .allSatisfy(finding -> assertThat(finding.text()).contains("`orders`"));
    }

    @Test
    void losingEitherTimeoutDoesNotResolveAHikariValidationFinding() {
        var invalid = hikariValidation(1_000L, 5_000L, false);
        var pools = new ArrayList<>(List.of(
                new DataSourceConfiguration("orders", invalid, Map.of()),
                new DataSourceConfiguration("stock", invalid, Map.of())));
        var scanner = scannerWithPools(pools);
        scanner.scan();

        pools.set(0, new DataSourceConfiguration("orders", hikariValidation(null, 5_000L, false), Map.of()));
        pools.set(1, new DataSourceConfiguration("stock", hikariValidation(1_000L, null, false), Map.of()));
        var changes = scanner.scan().violationDetails().changes();
        assertThat(changes.rules()).contains(new AdvisorRuleChangeDto("DB-POOL-006", 0, 0, 2));
        assertThat(changes.resolved()).noneMatch(finding -> finding.ruleId().equals("DB-POOL-006"));
    }

    @Test
    void serverSettingFixesRequireUniqueNamesAndAnAssessedServerVersion() {
        var sources = new ArrayList<>(List.of(
                new NamedDataSource("shared", dataSource),
                new NamedDataSource("legacy", dataSource),
                new NamedDataSource("fixed", dataSource)));
        var scanner = DatabaseAdvisorScanner.usingDiscovery(
                () -> new DatabaseAdvisorDataSourceDiscovery(sources, List.of()),
                () -> EntityDiscovery.absent(null),
                List::of,
                evidence(List.of(), Map.of()),
                FIXED_CLOCK);
        var kind = VendorFindingKinds.POSTGRES_SERVER_SETTINGS;
        var off = DatabaseAdvisorFixtures.setting("idle_in_transaction_session_timeout", "0");
        var on = DatabaseAdvisorFixtures.setting("idle_in_transaction_session_timeout", "60000");
        var collision = new FailingDataSource("not used by this fixture");
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            for (var source : sources) {
                var name = source.name();
                var before = DatabaseAdvisorFixtures.serverSchema(name, Dialect.POSTGRESQL, 16, kind, off);
                var after = name.equals("legacy")
                        ? DatabaseAdvisorFixtures.serverSchema(name, Dialect.POSTGRESQL, 9, kind)
                        : DatabaseAdvisorFixtures.serverSchema(name, Dialect.POSTGRESQL, 16, kind, on);
                introspector
                        .when(() -> SchemaIntrospector.introspect(eq(name), same(dataSource), any(), any(), any()))
                        .thenReturn(before, after);
            }
            introspector
                    .when(() -> SchemaIntrospector.introspect(eq("shared"), same(collision), any(), any(), any()))
                    .thenReturn(DatabaseAdvisorFixtures.serverSchema("shared", Dialect.POSTGRESQL, 16, kind, on));
            scanner.scan();
            sources.add(new NamedDataSource("shared", collision));
            var changes = scanner.scan().violationDetails().changes();
            assertThat(changes.rules()).contains(new AdvisorRuleChangeDto("DB-SERVER-001", 0, 1, 2));
            assertThat(changes.resolved())
                    .filteredOn(finding -> finding.ruleId().equals("DB-SERVER-001"))
                    .singleElement()
                    .satisfies(finding -> assertThat(finding.text()).contains("`fixed`"));
        }
    }

    @Test
    void aFailingPoolReadAfterTheSchemaLeavesThePoolUnknownAndTheScanIntact() {
        SchemaSnapshot mysql = DatabaseAdvisorFixtures.serverSchema(
                "primary",
                Dialect.MYSQL,
                8,
                VendorFindingKinds.MYSQL_SERVER_SETTINGS,
                DatabaseAdvisorFixtures.setting("wait_timeout", "600"));
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        DatabaseAdvisorEvidenceProvider flaky = new DatabaseAdvisorEvidenceProvider() {
            @Override
            public List<DataSourceConfiguration> dataSourceConfigurations() {
                if (reads.incrementAndGet() > 1) {
                    throw new IllegalStateException("jdbc:mysql://h/db?******");
                }
                return List.of(new DataSourceConfiguration(
                        "primary", DatabaseAdvisorFixtures.hikari(10, 10, 0, 0, 0), Map.of(), true));
            }

            @Override
            public Map<String, JdbcBatching> jdbcBatching() {
                return Map.of();
            }
        };
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() ->
                            SchemaIntrospector.introspect(eq("primary"), any(DataSource.class), any(), any(), any()))
                    .thenReturn(mysql);

            DatabaseAdvisorReport report = scannerWith(flaky).scan();

            assertThat(report.diagnostics())
                    .filteredOn(diagnostic -> diagnostic.source().equals("Connection pool"))
                    .singleElement()
                    .satisfies(diagnostic -> {
                        assertThat(diagnostic.level()).isEqualTo("WARNING");
                        assertThat(diagnostic.message()).doesNotContain("jdbc:mysql", "******");
                    });
            assertThat(report.results()).noneMatch(result -> result.id().equals("DB-POOL-001"));
            assertThat(report.diagnostics())
                    .filteredOn(diagnostic -> diagnostic.source().equals("DB-POOL-001"))
                    .singleElement()
                    .satisfies(diagnostic -> assertThat(diagnostic.message()).contains("no HikariCP or Agroal"));
        }
    }

    @Test
    void theDriverRulesAreNotApplicableToAnH2DatasourceAndTheScanNeverExposesAUrl() {
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();

        assertThat(report.diagnostics())
                .filteredOn(diagnostic -> diagnostic.source().startsWith("DB-DRIVER"))
                .hasSize(10)
                .allSatisfy(diagnostic -> {
                    assertThat(diagnostic.level()).isEqualTo("INFO");
                    assertThat(diagnostic.message()).startsWith("Not applicable:");
                });
        assertThat(report.toString()).doesNotContain("jdbc:h2");
    }

    @Test
    void rescanningReportsANewTableAndAResolvedTableAgainstThePreviousScan() throws SQLException {
        DatabaseAdvisorScanner scanner = scannerFor(List.of(new NamedDataSource("primary", dataSource)));
        DatabaseAdvisorReport first = scanner.scan();
        assertThat(first.violationDetails().changes()).isNull();

        DatabaseAdvisorReport unchanged = scanner.scan();
        var same = unchanged.violationDetails().changes();
        assertThat(same.previousScanId()).isEqualTo(first.violationDetails().scanId());
        assertThat(same.newCount()).isZero();
        assertThat(same.resolvedCount()).isZero();
        assertThat(same.unchangedCount()).isPositive();
        assertThat(same.unverifiedCount()).isZero();
        assertThat(same.complete()).isTrue();

        execute("create table staging (note varchar(255))");
        var added = scanner.scan().violationDetails().changes();
        assertThat(added.newCount()).isEqualTo(1);
        assertThat(added.resolvedCount()).isZero();

        execute("drop table staging");
        DatabaseAdvisorReport removed = scanner.scan();
        var fixed = removed.violationDetails().changes();
        assertThat(fixed.resolvedCount()).isEqualTo(1);
        assertThat(fixed.resolved()).singleElement().satisfies(resolved -> {
            assertThat(resolved.ruleId()).isEqualTo("DB-SCHEMA-001");
            assertThat(resolved.text()).contains("STAGING");
        });
        var page = scanner.ruleViolations(
                "DB-SCHEMA-001", removed.violationDetails().scanId(), 0, 10);
        assertThat(page.identities()).doesNotContainNull();
        assertThat(page.changes()).containsOnly("UNCHANGED");
    }

    @ParameterizedTest
    @CsvSource({
        "DB-DRIVER-001, POSTGRESQL, PostgreSQL JDBC Driver, reWriteBatchedInserts, false, false",
        "DB-DRIVER-002, MYSQL, MySQL Connector/J, rewriteBatchedStatements, false, false",
        "DB-DRIVER-001, POSTGRESQL, PostgreSQL JDBC Driver, reWriteBatchedInserts, true, false",
        "DB-DRIVER-002, MYSQL, MySQL Connector/J, rewriteBatchedStatements, true, false",
        "DB-DRIVER-001, POSTGRESQL, PostgreSQL JDBC Driver, reWriteBatchedInserts, false, true",
        "DB-DRIVER-002, MYSQL, MySQL Connector/J, rewriteBatchedStatements, true, true"
    })
    void unreadableBatchingDoesNotHideAResolvedRewriteFindingOnAnotherDatasource(
            String ruleId, Dialect dialect, String driverName, String setting, boolean longName, boolean unattributed) {
        String fixedName = "fixed|pool" + (longName ? "/tenant".repeat(27) : "");
        var driver = DatabaseAdvisorFixtures.driverEvidence(driverName, Map.of());
        var fixedDriver = DatabaseAdvisorFixtures.driverEvidence(
                driverName, DatabaseAdvisorFixtures.urlSettings(setting, "true"));
        var batching = new HashMap<String, JdbcBatching>();
        var sources = List.of(fixedName, "unreadable", "peer").stream()
                .map(name -> new NamedDataSource(name, new FailingDataSource("not used by this fixture")))
                .toList();
        DatabaseAdvisorScanner scanner = DatabaseAdvisorScanner.usingDiscovery(
                () -> new DatabaseAdvisorDataSourceDiscovery(sources, List.of()),
                () -> EntityDiscovery.absent(null),
                List::of,
                evidence(List.of(), batching),
                FIXED_CLOCK);
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            for (NamedDataSource source : sources) {
                batching.put(source.name(), JdbcBatching.enabled(30));
                var before = DatabaseAdvisorFixtures.driverSchema(source.name(), dialect, driver);
                var after = source.name().equals(fixedName)
                        ? DatabaseAdvisorFixtures.driverSchema(source.name(), dialect, fixedDriver)
                        : before;
                introspector
                        .when(() -> SchemaIntrospector.introspect(
                                eq(source.name()), any(DataSource.class), any(), any(), any()))
                        .thenReturn(before, after);
            }

            DatabaseAdvisorReport first = scanner.scan();
            assertThat(first.results())
                    .filteredOn(result -> result.id().equals(ruleId))
                    .singleElement()
                    .satisfies(result -> assertThat(result.violationCount()).isEqualTo(3));

            if (unattributed) {
                batching.remove("unreadable");
            } else {
                batching.put("unreadable", JdbcBatching.unknown());
            }
            DatabaseAdvisorReport second = scanner.scan();
            var changes = second.violationDetails().changes();
            assertThat(changes.previousScanId())
                    .isEqualTo(first.violationDetails().scanId());
            assertThat(changes.rules())
                    .filteredOn(change -> change.ruleId().equals(ruleId))
                    .containsExactly(new AdvisorRuleChangeDto(ruleId, 0, 1, 1));
            assertThat(changes.resolved())
                    .filteredOn(finding -> finding.ruleId().equals(ruleId))
                    .singleElement()
                    .satisfies(finding -> assertThat(finding.text()).contains("`" + fixedName + "`"));
            assertThat(second.results())
                    .filteredOn(result -> result.id().equals(ruleId))
                    .singleElement()
                    .satisfies(result -> {
                        assertThat(result.violationCount()).isEqualTo(1);
                        assertThat(result.sampleViolations())
                                .singleElement()
                                .asString()
                                .contains("`peer`");
                    });

            batching.put("unreadable", JdbcBatching.enabled(30));
            assertThat(scanner.scan().violationDetails().changes().rules())
                    .filteredOn(change -> change.ruleId().equals(ruleId))
                    .containsExactly(new AdvisorRuleChangeDto(ruleId, 0, 0, 1));
        }
    }

    @ParameterizedTest
    @CsvSource({
        "DB-DRIVER-001, POSTGRESQL, PostgreSQL JDBC Driver, reWriteBatchedInserts",
        "DB-DRIVER-002, MYSQL, MySQL Connector/J, rewriteBatchedStatements"
    })
    void collidingDatasourceNamesDoNotResolveAnAmbiguousRewriteFinding(
            String ruleId, Dialect dialect, String driverName, String setting) {
        String routingName = "routing[tenant]";
        var primary = new NamedDataSource(routingName, new FailingDataSource("not used by this fixture"));
        var collision = new NamedDataSource(routingName, new FailingDataSource("not used by this fixture"));
        var peer = new NamedDataSource("peer", new FailingDataSource("not used by this fixture"));
        var sources = new ArrayList<>(List.of(primary, peer));
        var batching = new HashMap<>(Map.of(routingName, JdbcBatching.enabled(30), "peer", JdbcBatching.enabled(30)));
        var driver = DatabaseAdvisorFixtures.driverEvidence(driverName, Map.of());
        var fixedDriver = DatabaseAdvisorFixtures.driverEvidence(
                driverName, DatabaseAdvisorFixtures.urlSettings(setting, "true"));
        var scanner = DatabaseAdvisorScanner.usingDiscovery(
                () -> new DatabaseAdvisorDataSourceDiscovery(sources, List.of()),
                () -> EntityDiscovery.absent(null),
                List::of,
                evidence(List.of(), batching),
                FIXED_CLOCK);
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() -> SchemaIntrospector.introspect(
                            eq(routingName), same(primary.dataSource()), any(), any(), any()))
                    .thenReturn(DatabaseAdvisorFixtures.driverSchema(routingName, dialect, driver));
            introspector
                    .when(() -> SchemaIntrospector.introspect(
                            eq(routingName), same(collision.dataSource()), any(), any(), any()))
                    .thenReturn(DatabaseAdvisorFixtures.driverSchema(
                            routingName,
                            Dialect.GENERIC,
                            DatabaseAdvisorFixtures.driverEvidence("H2 JDBC Driver", Map.of())));
            introspector
                    .when(() -> SchemaIntrospector.introspect(eq("peer"), any(DataSource.class), any(), any(), any()))
                    .thenReturn(
                            DatabaseAdvisorFixtures.driverSchema("peer", dialect, driver),
                            DatabaseAdvisorFixtures.driverSchema("peer", dialect, fixedDriver));

            var first = scanner.scan();
            assertThat(first.results())
                    .filteredOn(result -> result.id().equals(ruleId))
                    .singleElement()
                    .satisfies(result -> assertThat(result.violationCount()).isEqualTo(2));

            sources.add(collision);
            // The default provider leaves duplicate datasource names out of its batching evidence.
            batching.remove(routingName);
            var second = scanner.scan();
            var changes = second.violationDetails().changes();
            assertThat(changes.rules())
                    .filteredOn(change -> change.ruleId().equals(ruleId))
                    .containsExactly(new AdvisorRuleChangeDto(ruleId, 0, 1, 1));
            assertThat(changes.resolved())
                    .filteredOn(finding -> finding.ruleId().equals(ruleId))
                    .singleElement()
                    .satisfies(finding -> assertThat(finding.text()).contains("`peer`"));
            assertThat(second.diagnostics()).anySatisfy(diagnostic -> {
                assertThat(diagnostic.source()).isEqualTo(ruleId);
                assertThat(diagnostic.level()).isEqualTo("WARNING");
                assertThat(diagnostic.message()).contains(routingName, "share this name");
            });
        }
    }

    @Test
    void anUnreadableDatasourceNeverMakesItsFindingsLookResolved() {
        java.util.concurrent.atomic.AtomicReference<List<NamedDataSource>> sources =
                new java.util.concurrent.atomic.AtomicReference<>(List.of(new NamedDataSource("primary", dataSource)));
        DatabaseAdvisorScanner scanner =
                DatabaseAdvisorScanner.using(sources::get, () -> EntityDiscovery.absent(null), FIXED_CLOCK);
        scanner.scan();

        sources.set(List.of(new NamedDataSource("primary", new FailingDataSource("connection refused"))));
        DatabaseAdvisorReport outage = scanner.scan();
        var notCompared = outage.violationDetails().changes();
        assertThat(notCompared.complete()).isFalse();
        assertThat(notCompared.resolvedCount()).isZero();

        sources.set(List.of(new NamedDataSource("primary", dataSource)));
        var recovered = scanner.scan().violationDetails().changes();
        assertThat(recovered.newCount()).isZero();
        assertThat(recovered.resolvedCount()).isZero();
        assertThat(recovered.unchangedCount()).isPositive();
    }

    @Test
    void aDatasourceThatIsUnreadableOrAbsentNeverMakesItsFindingsLookResolved() throws SQLException {
        H2DataSource second =
                new H2DataSource("jdbc:h2:mem:database-advisor-second-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (Connection connection = second.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("create table second_log (message varchar(255))");
        }
        java.util.concurrent.atomic.AtomicReference<List<NamedDataSource>> sources =
                new java.util.concurrent.atomic.AtomicReference<>(
                        List.of(new NamedDataSource("primary", dataSource), new NamedDataSource("second", second)));
        DatabaseAdvisorScanner scanner =
                DatabaseAdvisorScanner.using(sources::get, () -> EntityDiscovery.absent(null), FIXED_CLOCK);
        scanner.scan();

        sources.set(List.of(
                new NamedDataSource("primary", dataSource),
                new NamedDataSource("second", new FailingDataSource("connection refused"))));
        var unreadable = scanner.scan().violationDetails().changes();
        assertThat(unreadable.resolvedCount()).isZero();
        assertThat(unreadable.unverifiedCount()).isPositive();
        assertThat(unreadable.unchangedCount()).isPositive();
        assertThat(unreadable.complete()).isFalse();

        // Recovery: the findings the unreadable scan lost are not new either, because that scan could not see them.
        sources.set(List.of(new NamedDataSource("primary", dataSource), new NamedDataSource("second", second)));
        var recovered = scanner.scan().violationDetails().changes();
        assertThat(recovered.newCount()).isZero();
        assertThat(recovered.unverifiedCount()).isPositive();

        sources.set(List.of(new NamedDataSource("primary", dataSource), new NamedDataSource("second", second)));
        DatabaseAdvisorScanner fresh =
                DatabaseAdvisorScanner.using(sources::get, () -> EntityDiscovery.absent(null), FIXED_CLOCK);
        fresh.scan();
        sources.set(List.of(new NamedDataSource("primary", dataSource)));
        var absent = fresh.scan().violationDetails().changes();
        assertThat(absent.resolvedCount()).isZero();
        assertThat(absent.unverifiedCount()).isPositive();
        assertThat(absent.complete()).isFalse();
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    @Test
    void retainsEveryCountedTableBeforeSamplingWithoutQueryingAgain() {
        var tables = java.util.stream.IntStream.range(0, 16)
                .mapToObj(index ->
                        DatabaseAdvisorFixtures.table("events_" + index, List.of(), List.of(), List.of(), List.of()))
                .toList();
        var schema = DatabaseAdvisorFixtures.schema("primary", Dialect.GENERIC, tables);
        var expected = tables.stream()
                .map(table -> DatabaseAdvisorRuleSupport.detail("primary: table " + table.qualifiedName()
                        + " has no primary key reported by JDBC; verify driver/privilege coverage before a migration."))
                .toList();
        java.util.concurrent.atomic.AtomicInteger discoveries = new java.util.concurrent.atomic.AtomicInteger();
        DatabaseAdvisorScanner scanner = DatabaseAdvisorScanner.using(
                () -> {
                    discoveries.incrementAndGet();
                    return List.of(new NamedDataSource("primary", dataSource));
                },
                () -> EntityDiscovery.absent(null),
                FIXED_CLOCK);
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() ->
                            SchemaIntrospector.introspect(eq("primary"), any(DataSource.class), any(), any(), any()))
                    .thenReturn(schema);
            DatabaseAdvisorReport report = scanner.scan();
            String scanId = report.violationDetails().scanId();
            String id = "DB-SCHEMA-001";
            AdvisorRuleRefusals.assertKnownAndUnknownRulesAreToldApart(
                    AdvisorScanState.ruleIds(
                            DatabaseAdvisorRuleRegistry.activeRules(),
                            rule -> rule.definition().id()),
                    report.results().stream().map(evaluated -> evaluated.id()).toList(),
                    report.violationDetails().scanId(),
                    (asked, scan) -> scanner.ruleViolations(asked, scan, 0, 1));
            assertThat(report.results())
                    .filteredOn(result -> result.id().equals(id))
                    .singleElement()
                    .satisfies(result -> {
                        assertThat(result.violationCount()).isEqualTo(16);
                        assertThat(result.sampleViolations()).containsExactlyElementsOf(expected.subList(0, 10));
                    });
            assertThat(scanner.ruleViolations(id, scanId, 0, 11).violations())
                    .containsExactlyElementsOf(expected.subList(0, 11));
            var last = scanner.ruleViolations(id, scanId, 11, 11);
            assertThat(last.violations()).containsExactlyElementsOf(expected.subList(11, 16));
            assertThat(last.page().hasMore()).isFalse();
            assertThat(last.truncated()).isFalse();
            assertThat(scanner.applyDismissals(report, Set.of(id)).violationDetails())
                    .isEqualTo(report.violationDetails());
            assertThat(scanner.lastReport()).isSameAs(report);
            assertThat(discoveries).hasValue(1);
            introspector.verify(
                    () -> SchemaIntrospector.introspect(eq("primary"), any(DataSource.class), any(), any(), any()));

            scanner.setViolationRetentionLimit(() -> 7);
            DatabaseAdvisorReport bounded = scanner.scan();
            assertThat(bounded.results()).isEqualTo(report.results());
            assertThat(bounded.evidence()).isEqualTo(report.evidence());
            assertThat(bounded.truncated()).isEqualTo(report.truncated());
            assertThat(bounded.violationDetails().retained()).isEqualTo(7);
            assertThat(scanner.ruleViolations(id, bounded.violationDetails().scanId(), 0, null)
                            .truncated())
                    .isTrue();
        }
    }

    @Test
    void postgresScanKeepsMysqlAndOracleSkipsNeutralWithoutCompletionCredit() {
        var findings = VendorFindings.builder()
                .add(VendorAugmentation.available(VendorFindingKinds.POSTGRES_INVALID_INDEXES, List.of(), false))
                .add(VendorAugmentation.available(VendorFindingKinds.POSTGRES_SEQUENCES, List.of(), false))
                .add(VendorAugmentation.available(
                        VendorFindingKinds.POSTGRES_UNVALIDATED_CONSTRAINTS, List.of(), false))
                .add(VendorAugmentation.available(
                        VendorFindingKinds.POSTGRES_REPLICA_IDENTITY_CANDIDATES, List.of(), false))
                .add(VendorAugmentation.available(VendorFindingKinds.POSTGRES_UNLOGGED_TABLES, List.of(), false))
                .add(VendorAugmentation.available(VendorFindingKinds.POSTGRES_PARTITIONS, List.of(), false))
                .build();
        var postgres = DatabaseAdvisorFixtures.schema("primary", Dialect.POSTGRESQL, List.of(), findings);
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() ->
                            SchemaIntrospector.introspect(eq("primary"), any(DataSource.class), any(), any(), any()))
                    .thenReturn(postgres);
            var report = scannerFor(List.of(new NamedDataSource("primary", dataSource)))
                    .scan();
            assertThat(report.scan().status()).isEqualTo("SCANNED");
            assertThat(report.evidence().coverageComplete()).isTrue();
            assertThat(report.evidence().limitations()).isEmpty();
            assertThat(report.rulesSkipped()).isPositive();
            assertThat(report.evidence().usable()).isTrue();
            assertThat(report.diagnostics())
                    .filteredOn(diagnostic -> diagnostic.source().startsWith("DB-MYSQL-")
                            || diagnostic.source().startsWith("DB-ORACLE-"))
                    .hasSize(8)
                    .allSatisfy(diagnostic -> {
                        assertThat(diagnostic.level()).isEqualTo("INFO");
                        assertThat(diagnostic.message()).startsWith("Not applicable:");
                    });
        }
    }

    @Test
    void initialReportIsNotScannedAndHasNoResults() {
        DatabaseAdvisorReport report = scannerFor(List.of()).initialReport();
        assertThat(report.scan().status()).isEqualTo("NOT_SCANNED");
        assertThat(report.results()).isEmpty();
        assertThat(report.diagnostics()).isEmpty();
        assertThat(report.dataSources()).isEmpty();
        assertThat(report.truncated()).isFalse();
        assertThat(report.disclaimer()).contains("PostgreSQL, MySQL/MariaDB, and Oracle catalog augmentation");
    }

    @Test
    void scanReportsDisabledWhenNoDataSourceIsAvailable() {
        DatabaseAdvisorReport report = scannerFor(List.of()).scan();
        assertThat(report.scan().status()).isEqualTo("DISABLED");
        assertThat(report.evidence().usable()).isFalse();
        assertThat(report.dataSourceNames()).isEmpty();
        assertThat(report.results()).isEmpty();
    }

    @Test
    void readableEmptySchemaDoesNotTurnSkippedRulesIntoCompletedChecks() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop all objects");
        }
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("empty", dataSource))).scan();
        assertThat(report.tablesAnalyzed()).isZero();
        assertThat(report.rulesSkipped()).isPositive();
        assertThat(report.evidence().usable()).isFalse();
    }

    @Test
    void scanReportsErrorWithRedactedDiagnosticsWhenEveryDataSourceFailsToIntrospect() {
        DataSource broken = new FailingDataSource(
                "connection refused for jdbc:postgresql://app:sup3rs3cret@db.internal:5432/orders");
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("broken", broken))).scan();

        assertThat(report.scan().status()).isEqualTo("ERROR");
        assertThat(report.evidence().usable()).isFalse();
        assertThat(report.evidence().coverageComplete()).isFalse();
        assertThat(report.dataSourceNames()).containsExactly("broken");
        assertThat(report.results()).isEmpty();
        assertThat(report.dataSources())
                .singleElement()
                .satisfies(status -> assertThat(status.status()).isEqualTo("FAILED"));
        assertThat(report.diagnostics()).isNotEmpty();
        assertThat(report.diagnostics().get(0).message())
                .doesNotContain("sup3rs3cret")
                .contains("******@db.internal");
    }

    @Test
    void scanIntrospectsThePhysicalSchemaAndFlagsAMissingPrimaryKey() {
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();

        assertThat(report.scan().status()).isEqualTo("SCANNED");
        assertThat(report.evidence().coverageComplete()).isTrue();
        assertThat(report.diagnostics())
                .noneMatch(diagnostic -> diagnostic.source().equals("DB-SCHEMA-002"));
        assertThat(report.dataSourceNames()).containsExactly("primary");
        assertThat(report.tablesAnalyzed()).isEqualTo(3);
        assertThat(report.results()).isNotEmpty();
        assertThat(report.evidence().usable()).isTrue();

        // The H2 catalog establishes the ordinary index H2 creates for orders.customer_id; the independent
        // keyless-table finding survives that completed access-path check.
        assertThat(report.results()).anySatisfy(result -> {
            assertThat(result.id()).isEqualTo("DB-SCHEMA-001");
            assertThat(result.status()).isEqualTo("VIOLATION");
            assertThat(result.sampleViolations().get(0)).containsIgnoringCase("audit_log");
        });
    }

    @Test
    void h2AccessPathEvidenceDoesNotCompleteUnmodelledIndexComparisons() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("create index extra_fk_review on orders(customer_id)");
        }

        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();

        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.evidence().usable()).isTrue();
        assertThat(report.evidence().coverageComplete()).isFalse();
        assertThat(report.diagnostics())
                .noneMatch(diagnostic -> diagnostic.source().equals("DB-SCHEMA-002"));
        assertThat(report.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.source()).isEqualTo("DB-SCHEMA-003");
            assertThat(diagnostic.level()).isEqualTo("WARNING");
        });
        assertThat(report.results()).anySatisfy(result -> {
            assertThat(result.id()).isEqualTo("DB-SCHEMA-001");
            assertThat(result.violationCount()).isEqualTo(1);
        });
    }

    @Test
    void h2OrdinaryIndexEvidenceRetainsThreeKnownHighReferentialActionFindings() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop all objects");
            statement.execute("create table parent (id int primary key)");
            statement.execute("""
                    create table child (id int primary key, first_parent int not null, second_parent int not null,
                    third_parent int not null,
                    constraint fk_first foreign key(first_parent) references parent(id) on delete set null,
                    constraint fk_second foreign key(second_parent) references parent(id) on delete set null,
                    constraint fk_third foreign key(third_parent) references parent(id) on delete set null)
                    """);
        }
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();

        assertThat(report.evidence().coverageComplete()).isTrue();
        assertThat(report.scan().status()).isEqualTo("SCANNED");
        assertThat(report.results()).singleElement().satisfies(result -> {
            assertThat(result.id()).isEqualTo("DB-SCHEMA-011");
            assertThat(result.severity()).isEqualTo("HIGH");
            assertThat(result.violationCount()).isEqualTo(3);
        });
        assertThat(report.violationDetails().total()).isEqualTo(3);
        assertThat(report.violationDetails().retained()).isEqualTo(3);
        assertThat(report.severityCounts())
                .filteredOn(count -> count.severity().equals("HIGH"))
                .singleElement()
                .satisfies(count -> assertThat(count.count()).isEqualTo(3));
    }

    @ParameterizedTest
    @ValueSource(strings = {"VIEW", "MATERIALIZED VIEW"})
    void viewNullabilityIsAnInformationalSkipWhileRealTableDriftRemainsAFinding(String type) throws Exception {
        List<ColumnModel> columns = List.of(DatabaseAdvisorFixtures.column("file_url", "varchar", Types.VARCHAR));
        TableModel physical = DatabaseAdvisorFixtures.table("stored_files", columns, List.of(), List.of(), List.of());
        TableModel viewTable = new TableModel(
                "app",
                "public",
                "stored_file_references",
                type,
                columns,
                null,
                List.of(),
                List.of(),
                List.of(),
                false,
                false,
                false,
                TableMetadata.COMPLETE);
        SchemaSnapshot snapshot =
                DatabaseAdvisorFixtures.schema("primary", Dialect.GENERIC, List.of(physical, viewTable));
        HibernateEntityModel view = fileEntity(StoredFileReference.class);
        DatabaseAdvisorReport viewOnly = scanWithEntities(snapshot, List.of(view));

        assertThat(viewOnly.results()).noneMatch(result -> result.id().equals("DB-HIB-003"));
        assertThat(viewOnly.diagnostics())
                .filteredOn(diagnostic -> diagnostic.source().equals("DB-HIB-003"))
                .singleElement()
                .satisfies(diagnostic -> {
                    assertThat(diagnostic.level()).isEqualTo("INFO");
                    assertThat(diagnostic.message()).contains("No applicable targets");
                });
        assertThat(viewOnly.evidence().limitations()).noneMatch(limitation -> limitation.contains("DB-HIB-003"));
        assertThat(viewOnly.rulesErrored()).isZero();
        assertThat(viewOnly.tablesAnalyzed()).isEqualTo(1);

        DatabaseAdvisorReport mixed = scanWithEntities(snapshot, List.of(view, fileEntity(StoredFile.class)));

        assertThat(mixed.results())
                .filteredOn(result -> result.id().equals("DB-HIB-003"))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.status()).isEqualTo("VIOLATION");
                    assertThat(result.severity()).isEqualTo("MEDIUM");
                    assertThat(result.violationCount()).isEqualTo(1);
                    assertThat(result.sampleViolations())
                            .singleElement()
                            .asString()
                            .containsIgnoringCase("stored_files.file_url")
                            .doesNotContain("StoredFileReference", "stored_file_references");
                });
        assertThat(mixed.diagnostics())
                .noneMatch(diagnostic -> diagnostic.source().equals("DB-HIB-003"));
        assertThat(mixed.rulesSkipped()).isEqualTo(viewOnly.rulesSkipped() - 1);
        assertThat(mixed.violationsFound()).isEqualTo(viewOnly.violationsFound() + 1);
        assertThat(mixed.rulesErrored()).isZero();
    }

    private DatabaseAdvisorReport scanWithEntities(SchemaSnapshot snapshot, List<HibernateEntityModel> entities) {
        try (var introspector = mockStatic(SchemaIntrospector.class)) {
            introspector
                    .when(() ->
                            SchemaIntrospector.introspect(eq("primary"), any(DataSource.class), any(), any(), any()))
                    .thenReturn(snapshot);
            return DatabaseAdvisorScanner.using(
                            () -> List.of(new NamedDataSource("primary", dataSource)),
                            () -> new EntityDiscovery(entities, List.of(), List.of()),
                            FIXED_CLOCK)
                    .scan();
        }
    }

    private static HibernateEntityModel fileEntity(Class<?> type) throws NoSuchFieldException {
        var field = type.getDeclaredField("fileUrl");
        return new HibernateEntityModel(
                type.getName(),
                type,
                List.of(new HibernateAttributeModel(
                        type.getName(),
                        field.getName(),
                        field.getType(),
                        field.getGenericType(),
                        "BASIC",
                        false,
                        true,
                        List.of(field.getAnnotations()))));
    }

    @jakarta.persistence.Entity
    @jakarta.persistence.Table(name = "stored_file_references")
    private static class StoredFileReference {
        @jakarta.persistence.Id
        @jakarta.persistence.Column(name = "file_url", nullable = false)
        private String fileUrl;
    }

    @jakarta.persistence.Entity
    @jakarta.persistence.Table(name = "stored_files")
    private static class StoredFile {
        @jakarta.persistence.Id
        @jakarta.persistence.Column(name = "file_url", nullable = false)
        private String fileUrl;
    }

    @Test
    void scanReportsTheDatasourceProductAndDialectItRead() {
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();

        assertThat(report.dataSources()).singleElement().satisfies(status -> {
            assertThat(status.name()).isEqualTo("primary");
            assertThat(status.status()).isEqualTo("AVAILABLE");
            assertThat(status.product()).containsIgnoringCase("H2");
            assertThat(status.dialect()).isEqualTo("Generic JDBC");
            assertThat(status.tablesAnalyzed()).isEqualTo(3);
        });
    }

    @Test
    void scanReportsPartialWhenOnlySomeDatasourcesCouldBeRead() {
        DatabaseAdvisorReport report = scannerFor(List.of(
                        new NamedDataSource("primary", dataSource),
                        new NamedDataSource("secondary", new FailingDataSource("connection refused"))))
                .scan();

        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.scan().message()).contains("1 datasource(s) could not be read");
        assertThat(report.evidence().usable()).isTrue();
        assertThat(report.evidence().coverageComplete()).isFalse();
        assertThat(report.results()).isNotEmpty();
        assertThat(report.dataSources())
                .extracting(DatabaseAdvisorDataSourceDto::status)
                .containsExactlyInAnyOrder("AVAILABLE", "FAILED");
        assertThat(report.diagnostics())
                .anySatisfy(diagnostic -> assertThat(diagnostic.source()).isEqualTo("secondary"));
    }

    @Test
    void scanReportsTruncationAsPartialInsteadOfSilentlyDroppingTables() {
        DatabaseAdvisorLimits tightLimits =
                new DatabaseAdvisorLimits(1, 300, 100, 500, Duration.ofSeconds(20), Duration.ofSeconds(5));
        DatabaseAdvisorScanner scanner = DatabaseAdvisorScanner.using(
                () -> List.of(new NamedDataSource("primary", dataSource)),
                () -> EntityDiscovery.absent(null),
                FIXED_CLOCK,
                tightLimits);

        DatabaseAdvisorReport report = scanner.scan();

        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.truncated()).isTrue();
        // H2 returns a filtered system relation first; rejected rows still consume the raw-row bound.
        assertThat(report.tablesAnalyzed()).isZero();
        assertThat(report.diagnostics())
                .anySatisfy(diagnostic -> assertThat(diagnostic.message())
                        .contains("table metadata row bound", "0 scoped relations", "coverage is incomplete"));
        assertThat(report.dataSources()).singleElement().satisfies(status -> {
            assertThat(status.truncated()).isTrue();
            assertThat(status.status()).isEqualTo("PARTIAL");
        });
    }

    @Test
    void scanNeverIncludesPassingOrSkippedRulesInTheResultsList() {
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();
        assertThat(report.results())
                .allSatisfy(result -> assertThat(result.status()).isEqualTo("VIOLATION"));
        assertThat(report.rulesEvaluated())
                .isEqualTo(DatabaseAdvisorRuleRegistry.activeRules().size());
    }

    @Test
    void scanReportsSkippedRulesAsDiagnosticsWithoutCountingThemAsViolations() {
        DatabaseAdvisorReport report =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();

        // The PostgreSQL/MySQL vendor rules cannot run against H2, and the Hibernate cross-reference rules
        // have no metamodel here: all of them must be visible as skipped, none as findings.
        assertThat(report.rulesSkipped()).isGreaterThan(0);
        assertThat(report.rulesErrored()).isZero();
        assertThat(report.diagnostics())
                .anySatisfy(diagnostic -> assertThat(diagnostic.source()).isEqualTo("DB-PG-001"));
        assertThat(report.diagnostics())
                .filteredOn(diagnostic -> diagnostic.source().startsWith("DB-"))
                .allSatisfy(diagnostic -> assertThat(diagnostic.level()).isIn("INFO", "WARNING"));
        assertThat(report.violationsFound()).isEqualTo(report.results().size());
    }

    @Test
    void applyDismissalsMarksDismissedResultsAndPreservesDiagnostics() {
        DatabaseAdvisorScanner scanner = scannerFor(List.of(new NamedDataSource("primary", dataSource)));
        DatabaseAdvisorReport report = scanner.scan();
        String dismissedId = report.results().get(0).id();

        DatabaseAdvisorReport updated = scanner.applyDismissals(report, Set.of(dismissedId));

        assertThat(updated.results())
                .filteredOn(result -> result.id().equals(dismissedId))
                .allSatisfy(result -> assertThat(result.dismissed()).isTrue());
        assertThat(updated.violationsFound()).isEqualTo(report.violationsFound() - 1);
        assertThat(updated.diagnostics()).isEqualTo(report.diagnostics());
        assertThat(updated.evidence()).isEqualTo(report.evidence());
        assertThat(updated.evidence().usable()).isTrue();
        assertThat(updated.dataSources()).isEqualTo(report.dataSources());
        assertThat(updated.rulesSkipped()).isEqualTo(report.rulesSkipped());
    }

    @Test
    void scanSurvivesADataSourceSupplierThatThrows() {
        DatabaseAdvisorScanner scanner = DatabaseAdvisorScanner.using(
                () -> {
                    throw new IllegalStateException("bean factory unavailable");
                },
                () -> EntityDiscovery.absent(null),
                FIXED_CLOCK);
        DatabaseAdvisorReport report = scanner.scan();
        assertThat(report.scan().status()).isEqualTo("ERROR");
        assertThat(report.diagnostics())
                .anySatisfy(diagnostic -> assertThat(diagnostic.message()).contains("Datasource discovery failed"));
    }

    @Test
    void nullDiscoveryIsNotASuccessfullyEmptyInventory() {
        DatabaseAdvisorReport report = DatabaseAdvisorScanner.using(
                        () -> null, () -> EntityDiscovery.absent(null), FIXED_CLOCK)
                .scan();
        assertThat(report.scan().status()).isEqualTo("ERROR");
    }

    @Test
    void partialBeanDiscoveryRetainsReadableSchemasAndFailedNames() {
        DatabaseAdvisorReport report = DatabaseAdvisorScanner.usingDiscovery(
                        () -> new DatabaseAdvisorDataSourceDiscovery(
                                List.of(new NamedDataSource("primary", dataSource)),
                                List.of(new DatabaseAdvisorDataSourceDiscovery.Failure(
                                        "secondary", "Bean initialization failed"))),
                        () -> EntityDiscovery.absent(null),
                        List::of,
                        FIXED_CLOCK)
                .scan();

        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.dataSourceNames()).containsExactly("primary", "secondary");
        assertThat(report.dataSources())
                .extracting(DatabaseAdvisorDataSourceDto::status)
                .containsExactly("AVAILABLE", "FAILED");
        assertThat(report.results()).anyMatch(result -> result.id().equals("DB-SCHEMA-001"));
    }

    @Test
    void failingOptionalEvidenceDoesNotEraseSchemaFindingsOrClaimACompleteScan() {
        DatabaseAdvisorReport report = DatabaseAdvisorScanner.using(
                        () -> List.of(new NamedDataSource("primary", dataSource)),
                        () -> {
                            throw new IllegalStateException("metamodel unavailable");
                        },
                        () -> {
                            throw new IllegalStateException("trace unavailable");
                        },
                        FIXED_CLOCK)
                .scan();

        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.results()).anyMatch(result -> result.id().equals("DB-SCHEMA-001"));
        assertThat(report.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.source()).isEqualTo("Hibernate metadata");
            assertThat(diagnostic.level()).isEqualTo("WARNING");
        });
        assertThat(report.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.source()).isEqualTo("SQL Trace");
            assertThat(diagnostic.level()).isEqualTo("WARNING");
        });
    }

    @Test
    void distinguishesAbsentJpaFromAZeroEntityDiscoveryFailure() {
        DatabaseAdvisorReport absent =
                scannerFor(List.of(new NamedDataSource("primary", dataSource))).scan();
        assertThat(absent.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.source()).isEqualTo("Hibernate metadata");
            assertThat(diagnostic.level()).isEqualTo("INFO");
        });

        DatabaseAdvisorReport failed = DatabaseAdvisorScanner.using(
                        () -> List.of(new NamedDataSource("primary", dataSource)),
                        () -> EntityDiscovery.empty("metamodel unavailable"),
                        FIXED_CLOCK)
                .scan();
        assertThat(failed.scan().status()).isEqualTo("PARTIAL");
        assertThat(failed.evidence().coverageComplete()).isFalse();
        assertThat(failed.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.source()).isEqualTo("Hibernate metadata");
            assertThat(diagnostic.level()).isEqualTo("WARNING");
        });
    }

    @Test
    void retiredIdsAreNotRegisteredOrReusedAndOldDismissalsAreHarmless() {
        assertThat(DatabaseAdvisorRuleRegistry.RETIRED_RULE_IDS)
                .containsExactlyInAnyOrder(
                        "DB-SCHEMA-008",
                        "DB-SCHEMA-009",
                        "DB-HIB-001",
                        "DB-HIB-008",
                        "DB-POOL-004",
                        "DB-SERVER-002",
                        "DB-SERVER-006");
        assertThat(DatabaseAdvisorRuleRegistry.activeRules()).hasSize(59);
        assertThat(DatabaseAdvisorRuleRegistry.activeRules())
                .extracting(rule -> rule.definition().id())
                .doesNotContainAnyElementsOf(DatabaseAdvisorRuleRegistry.RETIRED_RULE_IDS);
        DatabaseAdvisorScanner scanner = scannerFor(List.of(new NamedDataSource("primary", dataSource)));
        DatabaseAdvisorReport report = scanner.scan();
        DatabaseAdvisorReport dismissed = scanner.applyDismissals(report, DatabaseAdvisorRuleRegistry.RETIRED_RULE_IDS);
        assertThat(dismissed.results()).isEqualTo(report.results());
        assertThat(dismissed.severityCounts()).isEqualTo(report.severityCounts());
        assertThat(dismissed.scan().status()).isEqualTo(report.scan().status());

        DatabaseAdvisorReport withRetiredFindings = scanner.dismissedReport(
                Set.of(),
                List.of(
                        new io.github.jdubois.bootui.core.dto.DismissedFindingDto(
                                "DB-POOL-004", "v1:ds=primary|pool=maximum-size", null),
                        new io.github.jdubois.bootui.core.dto.DismissedFindingDto(
                                "DB-SERVER-002", "v1:ds=primary|server=statement_timeout", null),
                        new io.github.jdubois.bootui.core.dto.DismissedFindingDto(
                                "DB-SERVER-006", "v1:ds=primary|server=log_min_duration_statement", null)));
        assertThat(withRetiredFindings.results()).isEqualTo(report.results());
        assertThat(withRetiredFindings.suppression().suppressedFindings()).isZero();
        assertThat(withRetiredFindings.suppression().findings())
                .hasSize(3)
                .allSatisfy(finding -> assertThat(finding.state())
                        .isEqualTo(io.github.jdubois.bootui.engine.advisor.AdvisorSuppression.UNKNOWN_RULE));
    }

    /** Minimal H2-backed {@link DataSource} that opens a fresh connection per call, like a real pool. */
    private static final class H2DataSource extends TestDataSource {

        private final String url;

        private H2DataSource(String url) {
            this.url = url;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(url);
        }
    }

    /** A datasource that always refuses to hand out a connection. */
    private static final class FailingDataSource extends TestDataSource {

        private final String message;

        private FailingDataSource(String message) {
            this.message = message;
        }

        @Override
        public Connection getConnection() throws SQLException {
            throw new SQLException(message);
        }
    }

    private abstract static class TestDataSource implements DataSource {

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {}

        @Override
        public void setLoginTimeout(int seconds) {}

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }

        @Override
        public <T> T unwrap(Class<T> iface) {
            return iface.cast(this);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return iface.isInstance(this);
        }
    }
}
