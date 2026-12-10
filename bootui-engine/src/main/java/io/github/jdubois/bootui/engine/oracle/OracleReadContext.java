package io.github.jdubois.bootui.engine.oracle;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;

/**
 * Owns only an initially auto-commit connection.
 *
 * <p>Never calls {@link Connection#setReadOnly(boolean)}: on Oracle 12c+ it does not enforce a server-side
 * read-only transaction, and on Oracle 23ai/26ai True Cache connections it can silently reroute reads away
 * from the primary. Instead, {@code setAutoCommit(false)} is followed immediately — before any metadata call
 * or {@code SELECT} that would open a read-write transaction in {@code ojdbc} — by
 * {@code SET TRANSACTION READ ONLY}. Failed individual queries are rolled back automatically at statement
 * level by Oracle without ending the read-only transaction, and {@link #finish()} always rolls back, restores
 * {@code autoCommit} and network timeout, and aborts/quarantines on cleanup failure.</p>
 */
final class OracleReadContext {

    private final Connection connection;
    private final OracleReadBudget budget;
    private int originalNetworkTimeout;
    private boolean networkChanged;
    private boolean autoCommitChanged;
    private boolean readOnlyTransactionActive;
    private String readOnlyQualification;

    OracleReadContext(Connection connection, OracleReadBudget budget) throws SQLException {
        this.connection = connection;
        this.budget = budget;
        if (!connection.getAutoCommit()) {
            throw new SQLException("MANUAL_COMMIT", "BUI01");
        }
        budget.statementSeconds();
    }

    void open() throws SQLException {
        try {
            originalNetworkTimeout = connection.getNetworkTimeout();
            int networkMillis = originalNetworkTimeout > 0 ? Math.min(originalNetworkTimeout, 7000) : 7000;
            connection.setNetworkTimeout(Runnable::run, networkMillis);
            networkChanged = true;
        } catch (SQLFeatureNotSupportedException | AbstractMethodError | UnsupportedOperationException ignored) {
            networkChanged = false;
        }

        connection.setAutoCommit(false);
        autoCommitChanged = true;

        try {
            executeSetReadOnly();
            readOnlyTransactionActive = true;
        } catch (SQLException first) {
            if (first.getErrorCode() == 1453) {
                connection.rollback();
                try {
                    executeSetReadOnly();
                    readOnlyTransactionActive = true;
                    return;
                } catch (SQLException retryFailure) {
                    first = retryFailure;
                }
            }
            if (OracleQuery.fatal(first) || OracleQuery.timedOut(first)) {
                throw first;
            }
            readOnlyTransactionActive = false;
            readOnlyQualification =
                    "Server did not accept SET TRANSACTION READ ONLY; read continued in manual-commit mode over"
                            + " BootUI's static SELECT-only allow-list and rolled back on completion.";
        }
    }

    boolean readOnlyTransactionActive() {
        return readOnlyTransactionActive;
    }

    String readOnlyQualification() {
        return readOnlyQualification;
    }

    private void executeSetReadOnly() throws SQLException {
        int seconds = budget.statementSeconds();
        try (Statement statement = connection.createStatement()) {
            try {
                statement.setPoolable(false);
            } catch (SQLException | AbstractMethodError ignored) {
                // Optional on minimal test doubles.
            }
            statement.setQueryTimeout(seconds);
            statement.execute(OracleSql.SET_READ_ONLY_TRANSACTION);
        }
    }

    Cleanup finish() {
        Connection abortTarget = abortTarget();
        try {
            if (autoCommitChanged) {
                connection.rollback();
                connection.setAutoCommit(true);
            }
            if (networkChanged) {
                connection.setNetworkTimeout(Runnable::run, originalNetworkTimeout);
            }
            connection.close();
            return new Cleanup(null, false);
        } catch (SQLException | RuntimeException restoreFailure) {
            try {
                abortTarget.abort(Runnable::run);
            } catch (SQLException | RuntimeException abortFailure) {
                return new Cleanup(
                        "Session restoration and JDBC abort failed. The connection is quarantined; restart the pool.",
                        true);
            }
            try {
                connection.close();
            } catch (SQLException | RuntimeException closeFailure) {
                // Physical abort already succeeded; pool eviction handles the closed wrapper.
            }
            return new Cleanup("Session restoration failed; the JDBC connection was aborted and discarded.", false);
        }
    }

    private Connection abortTarget() {
        try {
            Connection physical = connection.unwrap(Connection.class);
            return physical == null ? connection : physical;
        } catch (SQLException | RuntimeException unsupported) {
            return connection;
        }
    }

    record Cleanup(String reason, boolean quarantined) {}
}
