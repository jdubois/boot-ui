package io.github.jdubois.bootui.engine.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.OracleDataSourceDto;
import io.github.jdubois.bootui.core.dto.OracleInsightReport;
import io.github.jdubois.bootui.core.dto.OracleSectionDto;
import io.github.jdubois.bootui.spi.DatabaseAdvisorDataSourceDiscovery;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import io.github.jdubois.bootui.spi.NamedDataSource;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class OracleInsightServiceTests {

    @Test
    void initialReportAndPolicyInvalidationNeverBorrowConnection() {
        AtomicInteger connectionsOpened = new AtomicInteger();
        AtomicReference<ValueExposure> mode = new AtomicReference<>(ValueExposure.MASKED);
        ExposurePolicy livePolicy = new ExposurePolicy() {
            @Override
            public ValueExposure valueExposure() {
                return mode.get();
            }

            @Override
            public boolean maskSecrets() {
                return true;
            }
        };

        FakeOracleServer server = FakeOracleServer.privileged("APP", "APP");
        DataSource ds = server.asDataSource("jdbc:oracle:thin:@//localhost:1521/FREEPDB1", connectionsOpened);
        AtomicLong millis = new AtomicLong(1_000L);
        Clock clock = new MutableClock(millis);

        OracleInsightService service = OracleInsightService.using(
                () -> new DatabaseAdvisorDataSourceDiscovery(List.of(new NamedDataSource("primary", ds)), List.of()),
                livePolicy,
                clock);

        assertThat(service.initialReport().status()).isEqualTo("NOT_READ");
        assertThat(connectionsOpened.get()).isZero();

        millis.set(2_000L);
        OracleInsightReport firstRead = service.read();
        assertThat(firstRead.status()).isEqualTo("READ");
        assertThat(connectionsOpened.get()).isEqualTo(1);
        assertThat(service.report().status()).isEqualTo("READ");
        assertThat(connectionsOpened.get()).isEqualTo(1);

        // Changing exposure policy invalidates cached report without opening a new JDBC connection.
        mode.set(ValueExposure.METADATA_ONLY);
        OracleInsightReport invalidated = service.report();
        assertThat(invalidated.status()).isEqualTo("NOT_READ");
        assertThat(invalidated.message()).contains("Exposure policy changed");
        assertThat(connectionsOpened.get()).isEqualTo(1);
    }

    @Test
    void collectsPrivilegedSectionsComputesDeltasAndRedactsStatementLiterals() {
        AtomicInteger connectionsOpened = new AtomicInteger();
        FakeOracleServer server = FakeOracleServer.privileged("APP", "APP");
        DataSource ds = server.asDataSource("jdbc:oracle:thin:@//localhost:1521/FREEPDB1", connectionsOpened);
        AtomicLong millis = new AtomicLong(10_000L);
        OracleInsightService service = OracleInsightService.using(
                () -> new DatabaseAdvisorDataSourceDiscovery(List.of(new NamedDataSource("primary", ds)), List.of()),
                new OracleValues.Policy(ValueExposure.FULL, true),
                new MutableClock(millis));

        OracleInsightReport first = service.read();
        assertThat(first.status()).isEqualTo("READ");
        assertThat(server.executedStatements().get(0)).isEqualTo(OracleSql.SET_READ_ONLY_TRANSACTION);
        assertThat(server.rolledBackCount()).isEqualTo(1);
        assertThat(server.autoCommitRestored()).isTrue();

        OracleDataSourceDto source1 = first.dataSources().get(0);
        assertThat(source1.containerName()).isEqualTo("FREEPDB1");
        assertThat(source1.schemaName()).isEqualTo("APP");
        assertThat(source1.changes()).isEmpty();
        assertThat(source1.statements()).hasSize(2);
        assertThat(source1.statements().get(0).sqlText())
                .isEqualTo("SELECT * FROM ORDERS WHERE SECRET = ? AND CODE = ?")
                .doesNotContain("hunter2")
                .doesNotContain("O'Brien");
        assertThat(source1.statements().get(0).literalVariantCount()).isEqualTo(2);
        assertThat(source1.statements().get(0).rowsPerFetch()).isEqualTo(10.0);
        assertThat(source1.sessions()).hasSize(1);
        assertThat(source1.sessions().get(0).openCursors()).isEqualTo("42");
        assertThat(source1.indexes()).hasSize(1);
        assertThat(source1.indexes().get(0).supportsForeignKey()).isTrue();

        // Advance server counters and clock; second read computes deltas across Vital signs, Time Model, and Waits.
        server.logicalReads = "1500";
        server.dbTimeUs = "900000";
        server.txLockWaits = "9";
        server.txLockWaitUs = "450000";
        millis.set(20_000L);

        OracleInsightReport second = service.read();
        OracleDataSourceDto source2 = second.dataSources().get(0);
        assertThat(source2.changes())
                .anySatisfy(change -> {
                    assertThat(change.metric()).isEqualTo("session logical reads");
                    assertThat(change.delta()).isEqualTo("500");
                })
                .anySatisfy(change -> {
                    assertThat(change.metric()).isEqualTo("DB time");
                    assertThat(change.delta()).isEqualTo("300000");
                });
        assertThat(source2.waitEvents()).singleElement().satisfies(wait -> {
            assertThat(wait.deltaWaits()).isEqualTo("4");
            assertThat(wait.deltaTimeWaitedMs()).isEqualTo(200.0);
        });

        // Simulate PDB reopen: baseline resets instead of computing cross-epoch deltas.
        server.pdbOpenTime = "2026-12-10T12:30:00";
        millis.set(30_000L);
        OracleInsightReport afterReopen = service.read();
        assertThat(afterReopen.dataSources().get(0).changes()).isEmpty();
    }

    @Test
    void degradesGracefullyForTier1UserAndSkipsUserViewsWhenLoginDiffersFromCurrentSchema() {
        FakeOracleServer splitSchemaTier1 = FakeOracleServer.unprivileged("APP_RUNTIME", "APP_OWNER");
        DataSource ds =
                splitSchemaTier1.asDataSource("jdbc:oracle:thin:@//localhost:1521/FREEPDB1", new AtomicInteger());
        OracleInsightService service = OracleInsightService.using(
                () -> new DatabaseAdvisorDataSourceDiscovery(List.of(new NamedDataSource("primary", ds)), List.of()),
                new OracleValues.Policy(ValueExposure.MASKED, true),
                Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC));

        OracleInsightReport report = service.read();
        assertThat(report.status()).isEqualTo("PARTIAL");
        OracleDataSourceDto source = report.dataSources().get(0);
        assertThat(source.schemaName()).isEqualTo("APP_OWNER");
        assertThat(source.sessionUser()).isEqualTo("APP_RUNTIME");

        Map<String, OracleSectionDto> byId = new LinkedHashMap<>();
        source.sections().forEach(s -> byId.put(s.id(), s));

        assertThat(byId.get("sessions").status()).isEqualTo("SKIPPED");
        assertThat(byId.get("sessions").hint()).contains("GRANT READ ON SYS.V_$SESSION");
        assertThat(byId.get("statements").status()).isEqualTo("SKIPPED");
        assertThat(byId.get("waits").status()).isEqualTo("SKIPPED");
        assertThat(byId.get("tables").status()).isEqualTo("AVAILABLE");
        assertThat(byId.get("tables").reason()).contains("SESSION_USER differs from CURRENT_SCHEMA");
        assertThat(byId.get("indexes").status()).isEqualTo("AVAILABLE");
        assertThat(byId.get("storage").status()).isEqualTo("SKIPPED");
        assertThat(byId.get("storage").reason()).contains("SESSION_USER differs from CURRENT_SCHEMA");
        assertThat(splitSchemaTier1.executedStatements())
                .noneMatch(sql -> sql.contains("SYS.USER_SEGMENTS") || sql.contains("SYS.USER_TS_QUOTAS"));
    }

    @Test
    void refusesManualCommitSkipsImpostorServersAndQuarantinesUnrestorableConnection() {
        FakeOracleServer manualCommit = FakeOracleServer.privileged("APP", "APP");
        manualCommit.initialAutoCommit = false;
        OracleInsightService manualService = OracleInsightService.using(
                () -> new DatabaseAdvisorDataSourceDiscovery(
                        List.of(new NamedDataSource(
                                "manual",
                                manualCommit.asDataSource(
                                        "jdbc:oracle:thin:@//localhost:1521/FREEPDB1", new AtomicInteger()))),
                        List.of()),
                null,
                Clock.systemUTC());
        OracleInsightReport manualReport = manualService.read();
        assertThat(manualReport.status()).isEqualTo("ERROR");
        assertThat(manualReport.dataSources().get(0).message()).contains("manual-commit");
        assertThat(manualCommit.rolledBackCount()).isZero();

        // OceanBase compatibility banner ("Database" before "Oracle") is rejected cleanly.
        FakeOracleServer oceanBase = FakeOracleServer.privileged("APP", "APP");
        oceanBase.banner = "OceanBase Database 4.2.1 (Oracle Compatible Mode)";
        OracleInsightService impostorService = OracleInsightService.using(
                () -> new DatabaseAdvisorDataSourceDiscovery(
                        List.of(new NamedDataSource(
                                "ocean",
                                oceanBase.asDataSource(
                                        "jdbc:oracle:thin:@//localhost:1521/FREEPDB1", new AtomicInteger()))),
                        List.of()),
                null,
                Clock.systemUTC());
        OracleInsightReport impostorReport = impostorService.read();
        assertThat(impostorReport.status()).isEqualTo("DISABLED");
        assertThat(impostorReport.diagnostics())
                .singleElement()
                .satisfies(d -> assertThat(d.message()).contains("genuine Oracle Database 19c+"));

        // Quarantine when both restore (rollback) and abort fail.
        FakeOracleServer brokenRestore = FakeOracleServer.privileged("APP", "APP");
        brokenRestore.failRollbackOnClose = true;
        brokenRestore.failAbort = true;
        OracleInsightService quarantineService = OracleInsightService.using(
                () -> new DatabaseAdvisorDataSourceDiscovery(
                        List.of(new NamedDataSource(
                                "broken",
                                brokenRestore.asDataSource(
                                        "jdbc:oracle:thin:@//localhost:1521/FREEPDB1", new AtomicInteger()))),
                        List.of()),
                null,
                Clock.systemUTC());
        OracleInsightReport firstBroken = quarantineService.read();
        assertThat(firstBroken.status()).isEqualTo("ERROR");
        OracleInsightReport subsequent = quarantineService.read();
        assertThat(subsequent.status()).isEqualTo("DISABLED");
        assertThat(subsequent.message()).contains("Restart its pool");
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        MutableClock(AtomicLong millis) {
            this.millis = millis;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }

    private static final class FakeOracleServer {
        final boolean privileged;
        final String sessionUser;
        final String currentSchema;
        boolean initialAutoCommit = true;
        boolean failRollbackOnClose;
        boolean failAbort;
        String banner = "Oracle AI Database 26ai Free Release 23.26.0.0.0 - Develop, Learn, and Run for Free";
        String pdbOpenTime = "2026-12-10T08:00:00";
        String logicalReads = "1000";
        String dbTimeUs = "600000";
        String txLockWaits = "5";
        String txLockWaitUs = "250000";

        private final List<String> executed = new ArrayList<>();
        private int rolledBack;
        private boolean autoCommitCurrent = true;

        private FakeOracleServer(boolean privileged, String sessionUser, String currentSchema) {
            this.privileged = privileged;
            this.sessionUser = sessionUser;
            this.currentSchema = currentSchema;
        }

        static FakeOracleServer privileged(String sessionUser, String currentSchema) {
            return new FakeOracleServer(true, sessionUser, currentSchema);
        }

        static FakeOracleServer unprivileged(String sessionUser, String currentSchema) {
            return new FakeOracleServer(false, sessionUser, currentSchema);
        }

        List<String> executedStatements() {
            return executed;
        }

        int rolledBackCount() {
            return rolledBack;
        }

        boolean autoCommitRestored() {
            return autoCommitCurrent;
        }

        DataSource asDataSource(String url, AtomicInteger counter) {
            return new OracleDataSourceDetectionTests.StubUrlDataSource(url) {
                @Override
                public Connection getConnection() {
                    counter.incrementAndGet();
                    autoCommitCurrent = initialAutoCommit;
                    return proxyConnection();
                }
            };
        }

        private Connection proxyConnection() {
            DatabaseMetaData meta = (DatabaseMetaData) Proxy.newProxyInstance(
                    FakeOracleServer.class.getClassLoader(),
                    new Class<?>[] {DatabaseMetaData.class},
                    (p, method, args) -> switch (method.getName()) {
                        case "getDatabaseProductName" -> "Oracle";
                        case "getDatabaseMajorVersion" -> 23;
                        default -> defaultPrimitive(method.getReturnType());
                    });

            return (Connection) Proxy.newProxyInstance(
                    FakeOracleServer.class.getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (connProxy, method, args) -> switch (method.getName()) {
                        case "getAutoCommit" -> autoCommitCurrent;
                        case "setAutoCommit" -> {
                            autoCommitCurrent = (Boolean) args[0];
                            yield null;
                        }
                        case "getNetworkTimeout" -> 0;
                        case "setNetworkTimeout", "close" -> null;
                        case "rollback" -> {
                            if (failRollbackOnClose) {
                                throw new SQLException("Simulated rollback failure", "08003", 17008);
                            }
                            rolledBack++;
                            yield null;
                        }
                        case "abort" -> {
                            if (failAbort) {
                                throw new SQLException("Simulated abort failure");
                            }
                            yield null;
                        }
                        case "unwrap" -> connProxy;
                        case "getMetaData" -> meta;
                        case "createStatement" -> proxyStatement(null);
                        case "prepareStatement" -> proxyStatement((String) args[0]);
                        case "equals" -> connProxy == args[0];
                        case "hashCode" -> System.identityHashCode(connProxy);
                        default -> defaultPrimitive(method.getReturnType());
                    });
        }

        private PreparedStatement proxyStatement(String preparedSql) {
            return (PreparedStatement) Proxy.newProxyInstance(
                    FakeOracleServer.class.getClassLoader(),
                    new Class<?>[] {PreparedStatement.class, Statement.class},
                    (stmtProxy, method, args) -> switch (method.getName()) {
                        case "execute" -> {
                            String sql = preparedSql != null ? preparedSql : (String) args[0];
                            executed.add(sql);
                            yield false;
                        }
                        case "executeQuery" -> {
                            String sql = preparedSql != null ? preparedSql : (String) args[0];
                            executed.add(sql);
                            yield answerQuery(sql);
                        }
                        case "setPoolable",
                                "setQueryTimeout",
                                "setMaxRows",
                                "setFetchSize",
                                "setObject",
                                "setInt",
                                "close" -> null;
                        default -> defaultPrimitive(method.getReturnType());
                    });
        }

        private ResultSet answerQuery(String sql) throws SQLException {
            if (sql.equals(OracleSql.VERSION_V_DOLLAR)) {
                if (!privileged) {
                    throw new SQLException("ORA-00942", "42000", 942);
                }
                return resultSet(List.of("banner"), List.of(List.of(banner)));
            }
            if (sql.equals(OracleSql.VERSION_PRODUCT_COMPONENT)) {
                return resultSet(
                        List.of("product", "version", "version_full"),
                        List.of(List.of(banner, "23.0.0.0.0", "23.26.0.0.0")));
            }
            if (sql.equals(OracleSql.SESSION_CONTEXT)) {
                return resultSet(
                        List.of(
                                "current_schema",
                                "session_user",
                                "con_name",
                                "con_id",
                                "instance_number",
                                "instance_name",
                                "db_name",
                                "service_name",
                                "database_role",
                                "sid",
                                "is_dba"),
                        List.of(List.of(
                                currentSchema,
                                sessionUser,
                                "FREEPDB1",
                                "3",
                                "1",
                                "FREE",
                                "FREE",
                                "freepdb1",
                                "PRIMARY",
                                "99",
                                "FALSE")));
            }
            if (!privileged && (sql.contains("SYS.V_$") || sql.contains("SYS.DBA_"))) {
                throw new SQLException("ORA-00942", "42000", 942);
            }
            if (sql.equals(OracleSql.PARAMETERS)) {
                return resultSet(
                        List.of("name", "value", "isdefault", "ismodified", "ispdb_modifiable"),
                        List.of(
                                List.of("statistics_level", "TYPICAL", "TRUE", "FALSE", "TRUE"),
                                List.of("open_cursors", "300", "TRUE", "FALSE", "TRUE"),
                                List.of("cursor_sharing", "EXACT", "TRUE", "FALSE", "TRUE")));
            }
            if (sql.equals(OracleSql.NLS_PARAMETERS)) {
                return resultSet(
                        List.of("name", "session_value", "database_value"),
                        List.of(List.of("NLS_SORT", "BINARY", "BINARY")));
            }
            if (sql.equals(OracleSql.INSTANCE_INFO)) {
                return resultSet(
                        List.of(
                                "instance_number",
                                "instance_name",
                                "version",
                                "startup_time_iso",
                                "status",
                                "parallel",
                                "database_status",
                                "edition"),
                        List.of(List.of(
                                "1", "FREE", "23.0.0.0.0", "2026-12-10T07:00:00", "OPEN", "NO", "ACTIVE", "FREE")));
            }
            if (sql.equals(OracleSql.CONTAINER_INFO)) {
                return resultSet(
                        List.of("con_id", "name", "open_mode", "restricted", "open_time_iso", "total_size"),
                        List.of(List.of("3", "FREEPDB1", "READ WRITE", "NO", pdbOpenTime, "1073741824")));
            }
            if (sql.equals(OracleSql.RESOURCE_LIMITS)) {
                return resultSet(
                        List.of(
                                "resource_name",
                                "current_utilization",
                                "max_utilization",
                                "initial_allocation",
                                "limit_value",
                                "con_id"),
                        List.of(List.of("sessions", "18", "25", "400", "400", "0")));
            }
            if (sql.equals(OracleSql.TIME_MODEL_CONTAINER)) {
                return resultSet(
                        List.of("stat_name", "value"),
                        List.of(List.of("DB time", dbTimeUs), List.of("DB CPU", "200000")));
            }
            if (sql.equals(OracleSql.SYSSTAT_CONTAINER)) {
                return resultSet(
                        List.of("name", "value"),
                        List.of(
                                List.of("session logical reads", logicalReads),
                                List.of("parse count (total)", "200"),
                                List.of("parse count (hard)", "10")));
            }
            if (sql.equals(OracleSql.SGA_INFO)) {
                return resultSet(
                        List.of("name", "bytes", "resizeable", "con_id"),
                        List.of(List.of("Buffer Cache Size", "536870912", "Yes", "0")));
            }
            if (sql.equals(OracleSql.PGA_STAT)) {
                return resultSet(
                        List.of("name", "value", "unit", "con_id"),
                        List.of(List.of("total PGA allocated", "134217728", "bytes", "0")));
            }
            if (sql.equals(OracleSql.SCHEMA_INVALID_OBJECTS)) {
                return resultSet(List.of("invalid_count"), List.of(List.of("0")));
            }
            if (sql.equals(OracleSql.SESSIONS)) {
                return resultSet(
                        List.of(
                                "sid",
                                "serial#",
                                "username",
                                "schemaname",
                                "status",
                                "state",
                                "wait_class",
                                "event",
                                "wait_time_micro",
                                "last_call_et",
                                "sql_id",
                                "taddr",
                                "module",
                                "action",
                                "client_identifier",
                                "program",
                                "machine",
                                "service_name",
                                "blocking_session_status",
                                "blocking_instance",
                                "blocking_session",
                                "final_blocking_instance",
                                "final_blocking_session",
                                "row_wait_obj#"),
                        List.of(List.of(
                                "99",
                                "1234",
                                sessionUser,
                                currentSchema,
                                "ACTIVE",
                                "WAITED SHORT TIME",
                                "Other",
                                "SQL*Net message to client",
                                "0",
                                "1",
                                "abc123def4567",
                                "0000000099",
                                "bootui-sample",
                                "orders",
                                "",
                                "JDBC Thin Client",
                                "localhost",
                                "freepdb1",
                                "NO HOLDER",
                                "",
                                "",
                                "",
                                "",
                                "-1")));
            }
            if (sql.equals(OracleSql.TRANSACTIONS)) {
                return resultSet(
                        List.of("addr", "status", "age_seconds", "used_ublk", "used_urec"),
                        List.of(List.of("0000000099", "ACTIVE", "4", "2", "12")));
            }
            if (sql.equals(OracleSql.OPEN_CURSORS_STAT_ID)) {
                return resultSet(List.of("stat_id"), List.of(List.of("5")));
            }
            if (sql.equals(OracleSql.SESSION_OPEN_CURSORS)) {
                return resultSet(List.of("sid", "open_cursors"), List.of(List.of("99", "42")));
            }
            if (sql.equals(OracleSql.CONTENDING_LOCKS)) {
                return resultSet(
                        List.of("sid", "lock_type", "id1", "id2", "lmode", "request", "block", "ctime"), List.of());
            }
            if (sql.equals(OracleSql.STATEMENTS_SCHEMA_SCOPED)) {
                return resultSet(
                        List.of(
                                "sql_id",
                                "plan_hash_value",
                                "force_matching_signature",
                                "version_count",
                                "sql_text",
                                "executions",
                                "parse_calls",
                                "fetches",
                                "rows_processed",
                                "elapsed_time",
                                "cpu_time",
                                "user_io_wait_time",
                                "concurrency_wait_time",
                                "application_wait_time",
                                "buffer_gets",
                                "disk_reads",
                                "sorts"),
                        List.of(
                                List.of(
                                        "sql0000000001",
                                        "111222333",
                                        new BigDecimal("18446744073709551610"),
                                        "1",
                                        "SELECT * FROM ORDERS WHERE SECRET = 'hunter2' AND CODE = q'[O'Brien]'",
                                        "50",
                                        "50",
                                        "100",
                                        "1000",
                                        "250000",
                                        "120000",
                                        "80000",
                                        "0",
                                        "50000",
                                        "4000",
                                        "25",
                                        "2"),
                                List.of(
                                        "sql0000000002",
                                        "111222333",
                                        new BigDecimal("18446744073709551610"),
                                        "1",
                                        "SELECT * FROM ORDERS WHERE SECRET = 'other' AND CODE = 'Smith'",
                                        "10",
                                        "10",
                                        "10",
                                        "100",
                                        "50000",
                                        "30000",
                                        "20000",
                                        "0",
                                        "0",
                                        "800",
                                        "5",
                                        "0")));
            }
            if (sql.equals(OracleSql.WAIT_EVENTS_CONTAINER)) {
                return resultSet(
                        List.of("wait_class", "event", "total_waits", "total_timeouts", "time_waited_micro"),
                        List.of(List.of(
                                "Application", "enq: TX - row lock contention", txLockWaits, "0", txLockWaitUs)));
            }
            if (sql.equals(OracleSql.INDEXES_CATALOG)) {
                return resultSet(
                        List.of(
                                "schema_name",
                                "table_name",
                                "index_name",
                                "index_type",
                                "uniqueness",
                                "status",
                                "visibility",
                                "partitioned",
                                "orphaned_entries",
                                "blevel",
                                "leaf_blocks",
                                "distinct_keys",
                                "clustering_factor",
                                "last_analyzed_iso"),
                        List.of(List.of(
                                currentSchema,
                                "ORDERS",
                                "IX_ORDERS_CUSTOMER",
                                "NORMAL",
                                "NONUNIQUE",
                                "VALID",
                                "VISIBLE",
                                "NO",
                                "NO",
                                "1",
                                "24",
                                "500",
                                "120",
                                "2026-12-10T07:05:00")));
            }
            if (sql.equals(OracleSql.UNUSABLE_INDEX_PARTITIONS)) {
                return resultSet(List.of("index_name", "unusable_partitions"), List.of());
            }
            if (sql.equals(OracleSql.FOREIGN_KEY_COLUMNS)) {
                return resultSet(
                        List.of("table_name", "constraint_name", "column_name", "position"),
                        List.of(List.of("ORDERS", "FK_ORDERS_CUSTOMER", "CUSTOMER_ID", "1")));
            }
            if (sql.equals(OracleSql.INDEX_LEADING_COLUMNS)) {
                return resultSet(
                        List.of("table_name", "index_name", "column_name", "column_position"),
                        List.of(List.of("ORDERS", "IX_ORDERS_CUSTOMER", "CUSTOMER_ID", "1")));
            }
            if (sql.equals(OracleSql.DBA_INDEX_USAGE_BY_OWNER)) {
                return resultSet(
                        List.of(
                                "index_name",
                                "total_access_count",
                                "total_exec_count",
                                "total_rows_returned",
                                "last_used_iso"),
                        List.of(List.of("IX_ORDERS_CUSTOMER", "120", "80", "450", "2026-12-10T09:45:00")));
            }
            if (sql.equals(OracleSql.INDEX_USAGE_INFO)) {
                return resultSet(
                        List.of("index_stats_enabled", "index_stats_collection_type", "last_flush_iso"),
                        List.of(List.of("1", "1", "2026-12-10T09:45:00")));
            }
            if (sql.equals(OracleSql.TABLES_CATALOG)) {
                return resultSet(
                        List.of(
                                "schema_name",
                                "table_name",
                                "iot_type",
                                "temporary",
                                "partitioned",
                                "num_rows",
                                "blocks",
                                "last_analyzed_iso",
                                "inserts",
                                "updates",
                                "deletes",
                                "truncated"),
                        List.of(List.of(
                                currentSchema,
                                "ORDERS",
                                "",
                                "N",
                                "NO",
                                "1000",
                                "64",
                                "2026-12-10T07:05:00",
                                "15",
                                "3",
                                "0",
                                "NO")));
            }
            if (sql.equals(OracleSql.SCHEMA_LOBS)) {
                return resultSet(List.of("table_name", "segment_name", "index_name"), List.of());
            }
            if (sql.equals(OracleSql.DBA_SEGMENT_SIZES) || sql.equals(OracleSql.USER_SEGMENT_SIZES)) {
                return resultSet(
                        List.of("segment_name", "segment_type", "total_bytes"),
                        List.of(
                                List.of("ORDERS", "TABLE", "524288"),
                                List.of("IX_ORDERS_CUSTOMER", "INDEX", "131072")));
            }
            if (sql.equals(OracleSql.SEGMENT_STATISTICS)) {
                return resultSet(
                        List.of("object_name", "object_type", "statistic_name", "stat_value"),
                        List.of(List.of("ORDERS", "TABLE", "logical reads", "800")));
            }
            if (sql.equals(OracleSql.DBA_TABLESPACES_METRICS)) {
                return resultSet(
                        List.of(
                                "tablespace_name",
                                "contents",
                                "status",
                                "block_size",
                                "used_blocks",
                                "max_blocks",
                                "used_percent"),
                        List.of(List.of("USERS", "PERMANENT", "ONLINE", "8192", "128", "10240", "1.25")));
            }
            if (sql.equals(OracleSql.DBA_DATA_FILES_ROLLUP)) {
                return resultSet(
                        List.of("tablespace_name", "allocated_bytes", "max_bytes", "any_autoextensible"),
                        List.of(List.of("USERS", "10485760", "83886080", "1")));
            }
            if (sql.equals(OracleSql.DBA_TEMP_SPACE)) {
                return resultSet(
                        List.of("tablespace_name", "allocated_bytes", "allocated_space", "free_space"), List.of());
            }
            if (sql.equals(OracleSql.UNDO_INTERVALS)) {
                return resultSet(
                        List.of(
                                "begin_time_iso",
                                "end_time_iso",
                                "undoblks",
                                "txncount",
                                "maxquerylen",
                                "maxqueryid",
                                "ssolderrcnt",
                                "nospaceerrcnt",
                                "tuned_undoretention"),
                        List.of(List.of(
                                "2026-12-10T09:50:00",
                                "2026-12-10T10:00:00",
                                "20",
                                "55",
                                "3",
                                "sql0000000001",
                                "0",
                                "0",
                                "900")));
            }
            return resultSet(List.of("dummy"), List.of());
        }

        private static ResultSet resultSet(List<String> columns, List<List<Object>> rows) {
            AtomicInteger cursor = new AtomicInteger(-1);
            ResultSetMetaData rsMeta = (ResultSetMetaData) Proxy.newProxyInstance(
                    FakeOracleServer.class.getClassLoader(),
                    new Class<?>[] {ResultSetMetaData.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "getColumnCount" -> columns.size();
                        case "getColumnLabel", "getColumnName" -> columns.get(((Integer) args[0]) - 1);
                        default -> defaultPrimitive(m.getReturnType());
                    });
            return (ResultSet) Proxy.newProxyInstance(
                    FakeOracleServer.class.getClassLoader(),
                    new Class<?>[] {ResultSet.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "getMetaData" -> rsMeta;
                        case "next" -> cursor.incrementAndGet() < rows.size();
                        case "getObject" -> {
                            Object val = rows.get(cursor.get()).get(((Integer) args[0]) - 1);
                            yield "".equals(val) ? null : val;
                        }
                        case "getString" -> {
                            Object val = rows.get(cursor.get()).get(((Integer) args[0]) - 1);
                            yield val == null || "".equals(val) ? null : String.valueOf(val);
                        }
                        case "close" -> null;
                        default -> defaultPrimitive(m.getReturnType());
                    });
        }

        private static Object defaultPrimitive(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            return null;
        }
    }
}
