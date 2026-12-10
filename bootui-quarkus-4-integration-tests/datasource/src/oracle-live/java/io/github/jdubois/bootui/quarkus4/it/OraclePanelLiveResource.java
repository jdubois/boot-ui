package io.github.jdubois.bootui.quarkus4.it;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.testcontainers.oracle.OracleContainer;

/**
 * Opt-in disposable Oracle Database Free server; compiled only by {@code -Poracle-live}.
 * A missing Docker daemon is a test failure, never a skip.
 */
public final class OraclePanelLiveResource implements QuarkusTestResourceLifecycleManager {

    public static final String IMAGE =
            System.getProperty("bootui.oracle.image", "gvenzl/oracle-free:23-slim-faststart");
    private static final String PASSWORD = "DisposableFixture123";

    private OracleContainer oracle;

    @Override
    public Map<String, String> start() {
        oracle = new OracleContainer(IMAGE)
                .withUsername("bootui_oracle")
                .withPassword(PASSWORD)
                .withStartupTimeout(Duration.ofMinutes(3));
        try {
            oracle.start();
            prepareFixture();
            Map<String, String> config = new LinkedHashMap<>();
            config.put("quarkus.datasource.oracle.db-kind", "oracle");
            config.put("quarkus.datasource.oracle.jdbc.url", oracle.getJdbcUrl());
            config.put("quarkus.datasource.oracle.username", "bootui_reader");
            config.put("quarkus.datasource.oracle.password", PASSWORD);
            config.put(
                    "quarkus.datasource.oracle.jdbc.new-connection-sql",
                    "ALTER SESSION SET CURRENT_SCHEMA = BOOTUI_ORACLE");
            config.put("quarkus.datasource.oracle.devservices.enabled", "false");
            config.put("quarkus.datasource.oracle.jdbc.min-size", "0");
            config.put("quarkus.datasource.oracle.jdbc.max-size", "1");
            config.put("quarkus.datasource.oracle.jdbc.metrics.enabled", "true");
            config.put("quarkus.datasource.oracle.jdbc.acquisition-timeout", "10S");
            config.put("bootui.mcp.enabled", "ON");
            config.put("bootui.mcp.max-payload-bytes", "1048576");
            return config;
        } catch (Exception failure) {
            stop();
            throw new IllegalStateException("Required Oracle live fixture could not start or initialize", failure);
        }
    }

    private void prepareFixture() throws Exception {
        Properties props = new Properties();
        props.setProperty("user", "sys");
        props.setProperty("password", oracle.getPassword());
        props.setProperty("internal_logon", "sysdba");
        try (Connection sys = DriverManager.getConnection(oracle.getJdbcUrl(), props);
                Statement st = sys.createStatement()) {
            st.execute("CREATE USER bootui_reader IDENTIFIED BY \"" + PASSWORD + "\"");
            st.execute("GRANT CREATE SESSION TO bootui_reader");
            for (String view : List.of(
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
                    "SYS.V_$PARAMETER")) {
                st.execute("GRANT READ ON " + view + " TO bootui_reader");
            }
        }

        try (Connection app =
                        DriverManager.getConnection(oracle.getJdbcUrl(), oracle.getUsername(), oracle.getPassword());
                Statement st = app.createStatement()) {
            st.execute(
                    "CREATE TABLE fixture_products (id NUMBER(19) PRIMARY KEY, category VARCHAR2(30) NOT NULL, quantity NUMBER(10))");
            st.execute("CREATE INDEX ix_fixture_category ON fixture_products(category)");
            st.execute("INSERT INTO fixture_products VALUES (1, 'synthetic', 3)");
            st.execute("INSERT INTO fixture_products VALUES (2, 'demo', 7)");
            st.execute("GRANT SELECT ON fixture_products TO bootui_reader");
        }
    }

    @Override
    public void stop() {
        if (oracle != null) {
            oracle.stop();
            oracle = null;
        }
    }
}
