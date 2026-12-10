package io.github.jdubois.bootui.engine.oracle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class OracleDataSourceDetectionTests {

    @Test
    void recognizesDirectAndWrappedOracleSubprotocolsAndRejectsFalseMatches() {
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:oracle:thin:@//localhost:1521/FREEPDB1"))
                .isTrue();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:oracle:thin:scott/tiger@localhost:1521:XE"))
                .isTrue();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl(
                        "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=db)(PORT=1521)))"))
                .isTrue();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:aws-wrapper:oracle:thin:@//db:1521/svc"))
                .isTrue();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:p6spy:oracle:thin:@//db:1521/svc"))
                .isTrue();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:otel:oracle:thin:@//db:1521/svc"))
                .isTrue();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:tc:oracle:23-slim-faststart:///test"))
                .isTrue();

        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:h2:mem:oracle;MODE=Oracle"))
                .isFalse();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:postgresql://localhost:5432/oracle"))
                .isFalse();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("jdbc:mysql://oracle:3306/app"))
                .isFalse();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl(null)).isFalse();
        assertThat(OracleDataSourceDetection.isOracleJdbcUrl("  ")).isFalse();
    }

    @Test
    void recognizesDbKindAndReflectiveJdbcUrlAccessors() {
        assertThat(OracleDataSourceDetection.isOracleDbKind("oracle")).isTrue();
        assertThat(OracleDataSourceDetection.isOracleDbKind(" ORACLE ")).isTrue();
        assertThat(OracleDataSourceDetection.isOracleDbKind("postgresql")).isFalse();
        assertThat(OracleDataSourceDetection.isOracleDbKind(null)).isFalse();

        DataSource withJdbcUrl = new StubUrlDataSource("jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
        assertThat(OracleDataSourceDetection.jdbcUrlOf(withJdbcUrl))
                .isEqualTo("jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
        assertThat(OracleDataSourceDetection.jdbcUrlOf(null)).isNull();
    }

    @Test
    void rowLimitsRejectNonPositiveAndMaxIntValues() {
        OracleRowLimits defaults = OracleRowLimits.defaults();
        assertThat(defaults.maxSessions()).isEqualTo(100);
        assertThat(defaults.maxStatements()).isEqualTo(100);
        assertThat(defaults.maxWaits()).isEqualTo(50);

        assertThatThrownBy(() -> OracleRowLimits.requireValid("bootui.oracle.max-sessions", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bootui.oracle.max-sessions");
        assertThatThrownBy(() -> OracleRowLimits.requireValid("bootui.oracle.max-sessions", -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OracleRowLimits.requireValid("bootui.oracle.max-sessions", Integer.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    public static class StubUrlDataSource implements DataSource {
        private final String url;

        StubUrlDataSource(String url) {
            this.url = url;
        }

        public String getJdbcUrl() {
            return url;
        }

        @Override
        public Connection getConnection() throws SQLException {
            throw new UnsupportedOperationException();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new UnsupportedOperationException();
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
            return null;
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}
