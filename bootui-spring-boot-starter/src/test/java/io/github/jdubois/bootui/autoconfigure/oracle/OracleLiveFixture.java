package io.github.jdubois.bootui.autoconfigure.oracle;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.jdubois.bootui.engine.oracle.OracleInsightService;
import io.github.jdubois.bootui.engine.oracle.OracleRowLimits;
import io.github.jdubois.bootui.spi.DatabaseAdvisorDataSourceDiscovery;
import io.github.jdubois.bootui.spi.NamedDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import javax.sql.DataSource;
import org.testcontainers.oracle.OracleContainer;

/**
 * Disposable Oracle Database Free fixture provisioning strict Tier-1, split-schema, and least-privilege
 * Tier-2 accounts without production {@code ojdbc} dependencies in {@code bootui-engine}.
 */
final class OracleLiveFixture {

    static final String IMAGE = System.getProperty("bootui.oracle.image", "gvenzl/oracle-free:23-slim-faststart");
    static final String PASSWORD = "SyntheticFixturePwd123";

    private static final List<String> TIER2_READ_GRANTS = List.of(
            "SYS.V_$VERSION",
            "SYS.V_$INSTANCE",
            "SYS.V_$CONTAINERS",
            "SYS.V_$RESOURCE_LIMIT",
            "SYS.V_$CON_SYS_TIME_MODEL",
            "SYS.V_$SYS_TIME_MODEL",
            "SYS.V_$CON_SYSSTAT",
            "SYS.V_$SYSSTAT",
            "SYS.V_$SGAINFO",
            "SYS.V_$PGASTAT",
            "SYS.V_$SESSION",
            "SYS.V_$TRANSACTION",
            "SYS.V_$STATNAME",
            "SYS.V_$SESSTAT",
            "SYS.V_$LOCK",
            "SYS.V_$SQLSTATS",
            "SYS.V_$SQL",
            "SYS.V_$SQLAREA",
            "SYS.V_$CON_SYSTEM_EVENT",
            "SYS.V_$SYSTEM_EVENT",
            "SYS.DBA_SEGMENTS",
            "SYS.V_$SEGMENT_STATISTICS",
            "SYS.DBA_INDEX_USAGE",
            "SYS.V_$INDEX_USAGE_INFO",
            "SYS.DBA_TABLESPACES",
            "SYS.DBA_TABLESPACE_USAGE_METRICS",
            "SYS.DBA_DATA_FILES",
            "SYS.DBA_TEMP_FREE_SPACE",
            "SYS.V_$UNDOSTAT",
            "SYS.V_$PARAMETER");

    private OracleLiveFixture() {}

    static OracleContainer container() {
        return new OracleContainer(IMAGE).withPassword(PASSWORD).withStartupTimeout(Duration.ofMinutes(3));
    }

    static Connection sysdbaPdb(OracleContainer container) throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", "sys");
        props.setProperty("password", container.getPassword());
        props.setProperty("internal_logon", "sysdba");
        return DriverManager.getConnection(container.getJdbcUrl(), props);
    }

    static String rootJdbcUrl(OracleContainer container) {
        // Replace trailing /freepdb1 service with /FREE (CDB$ROOT service on gvenzl/oracle-free).
        return container.getJdbcUrl().replaceAll("(?i)/freepdb1$", "/FREE");
    }

    static void initialize(OracleContainer container) throws SQLException {
        try (Connection sys = sysdbaPdb(container);
                Statement st = sys.createStatement()) {
            // 1. Schema owner with tables, CLOB, FK, valid + unusable indexes, analyzed stats, and post-analyze DML.
            st.execute("CREATE USER bootui_owner IDENTIFIED BY \"" + PASSWORD
                    + "\" DEFAULT TABLESPACE users QUOTA 50M ON users");
            st.execute("GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE TO bootui_owner");

            // 2. Strict Tier-1 user: CREATE SESSION + own table quota ONLY (no DB_DEVELOPER_ROLE, no V_$ grants).
            st.execute("CREATE USER bootui_tier1 IDENTIFIED BY \"" + PASSWORD
                    + "\" DEFAULT TABLESPACE users QUOTA 10M ON users");
            st.execute("GRANT CREATE SESSION, CREATE TABLE TO bootui_tier1");

            // 3. Split login user: logs in as BOOTUI_SPLIT and switches CURRENT_SCHEMA to BOOTUI_OWNER.
            st.execute("CREATE USER bootui_split IDENTIFIED BY \"" + PASSWORD + "\"");
            st.execute("GRANT CREATE SESSION TO bootui_split");

            // 4. Tier-2 least-privilege reader: explicit GRANT READ ON SYS.V_$* / SYS.DBA_* (no SELECT_CATALOG_ROLE).
            st.execute("CREATE USER bootui_reader IDENTIFIED BY \"" + PASSWORD + "\"");
            st.execute("GRANT CREATE SESSION TO bootui_reader");
            for (String view : TIER2_READ_GRANTS) {
                st.execute("GRANT READ ON " + view + " TO bootui_reader");
            }
        }

        try (HikariDataSource ownerPool = pool(container.getJdbcUrl(), "bootui_owner", null);
                Connection conn = ownerPool.getConnection();
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE customers (id NUMBER(19) PRIMARY KEY, email VARCHAR2(120) NOT NULL)");
            st.execute("CREATE TABLE orders ("
                    + "id NUMBER(19) PRIMARY KEY,"
                    + " customer_id NUMBER(19) NOT NULL,"
                    + " status VARCHAR2(32) NOT NULL,"
                    + " notes CLOB,"
                    + " CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES customers(id)"
                    + ")");
            st.execute("CREATE INDEX ix_orders_customer ON orders(customer_id)");
            st.execute("CREATE INDEX ix_orders_unusable ON orders(status)");
            st.execute("ALTER INDEX ix_orders_unusable UNUSABLE");

            st.execute("INSERT INTO customers(id, email) VALUES (1, 'synthetic@example.test')");
            st.execute("INSERT INTO orders(id, customer_id, status, notes) VALUES (10, 1, 'PAID', 'synthetic-note')");
            // Gather stats, then insert one more row so ALL_TAB_MODIFICATIONS records post-analyze DML.
            st.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, 'CUSTOMERS'); END;");
            st.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, 'ORDERS'); END;");
            st.execute("INSERT INTO orders(id, customer_id, status, notes) VALUES (11, 1, 'NEW', q'[O'Brien secret]')");

            st.execute("GRANT SELECT ON customers TO bootui_split");
            st.execute("GRANT SELECT ON orders TO bootui_split");
            st.execute("GRANT SELECT ON customers TO bootui_reader");
            st.execute("GRANT SELECT ON orders TO bootui_reader");
        }

        try (Connection sys = sysdbaPdb(container);
                Statement st = sys.createStatement()) {
            st.execute("BEGIN DBMS_STATS.FLUSH_DATABASE_MONITORING_INFO; END;");
        }

        try (HikariDataSource tier1Pool = pool(container.getJdbcUrl(), "bootui_tier1", null);
                Connection conn = tier1Pool.getConnection();
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE tier1_items (id NUMBER(19) PRIMARY KEY, code VARCHAR2(40) NOT NULL)");
            st.execute("INSERT INTO tier1_items(id, code) VALUES (1, 'ITEM-1')");
            st.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS(USER, 'TIER1_ITEMS'); END;");
        }
    }

    static HikariDataSource pool(String jdbcUrl, String username, String initSql) {
        return pool(jdbcUrl, username, PASSWORD, initSql, true);
    }

    static HikariDataSource pool(String jdbcUrl, String username, String password, String initSql, boolean autoCommit) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(username);
        config.setPassword(password);
        config.setDriverClassName("oracle.jdbc.OracleDriver");
        config.setMaximumPoolSize(2);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(10_000);
        config.setAutoCommit(autoCommit);
        if (initSql != null && !initSql.isBlank()) {
            config.setConnectionInitSql(initSql);
        }
        return new HikariDataSource(config);
    }

    static OracleInsightService service(String name, DataSource source) {
        return OracleInsightService.using(
                () -> new DatabaseAdvisorDataSourceDiscovery(List.of(new NamedDataSource(name, source)), List.of()),
                null,
                Clock.systemUTC(),
                OracleRowLimits.defaults());
    }
}
