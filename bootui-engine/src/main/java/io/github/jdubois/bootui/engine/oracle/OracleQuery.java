package io.github.jdubois.bootui.engine.oracle;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Executes fixed {@link OracleSql} SELECTs with bounded row count, fetch size, query timeout, and
 * {@code setPoolable(false)} so BootUI never pollutes the application's statement cache or cursor quota.
 */
final class OracleQuery {

    private static final String MATERIALIZATION_BUDGET_REASON =
            "Read budget exhausted while consuming results; completed rows are retained and remaining rows are"
                    + " unknown.";

    private OracleQuery() {}

    static Rows read(Connection connection, OracleReadBudget budget, String sql, int cap, Object... arguments)
            throws SQLException {
        int seconds = budget.statementSeconds();
        if (!sql.startsWith(OracleSql.MARKER + "SELECT ") || !sql.endsWith(" FETCH FIRST ? ROWS ONLY")) {
            throw new IllegalArgumentException("Oracle collectors require a bounded fixed OracleSql SELECT.");
        }
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            configureStatement(statement, seconds, cap + 1);
            int parameter = 1;
            for (Object argument : arguments) {
                statement.setObject(parameter++, argument);
            }
            statement.setInt(parameter, cap + 1);
            try (ResultSet rows = statement.executeQuery()) {
                return rows(rows, cap, budget);
            }
        }
    }

    static Map<String, String> requiredRow(
            Connection connection, OracleReadBudget budget, String sql, Object... arguments) throws SQLException {
        Rows rows = read(connection, budget, sql, 1, arguments);
        if (rows.reason() != null) {
            throw new SQLTimeoutException(rows.reason(), "HYT00");
        }
        if (rows.values().size() != 1 || rows.truncated()) {
            throw new SQLException("Required server metadata did not contain exactly one row.", "BUI04");
        }
        return rows.values().get(0);
    }

    private static void configureStatement(PreparedStatement statement, int timeoutSeconds, int maxRows)
            throws SQLException {
        try {
            statement.setPoolable(false);
        } catch (SQLException | AbstractMethodError ignored) {
            // Optional on minimal test stubs; real ojdbc/pool wrappers honor setPoolable(false).
        }
        statement.setQueryTimeout(timeoutSeconds);
        statement.setMaxRows(maxRows);
        statement.setFetchSize(Math.min(maxRows, 200));
    }

    private static Rows rows(ResultSet rows, int cap, OracleReadBudget budget) throws SQLException {
        List<Map<String, String>> result = new ArrayList<>();
        ResultSetMetaData metadata = rows.getMetaData();
        int columns = metadata.getColumnCount();
        while (true) {
            if (budget.exhausted()) {
                return new Rows(result, false, MATERIALIZATION_BUDGET_REASON);
            }
            if (!rows.next()) {
                return new Rows(result, false, null);
            }
            if (result.size() == cap) {
                return new Rows(result, true, budget.exhausted() ? MATERIALIZATION_BUDGET_REASON : null);
            }
            if (budget.exhausted()) {
                return new Rows(result, false, MATERIALIZATION_BUDGET_REASON);
            }
            Map<String, String> row = new LinkedHashMap<>();
            for (int column = 1; column <= columns; column++) {
                String label = metadata.getColumnLabel(column).toLowerCase(Locale.ROOT);
                row.put(label, readScalar(rows, column));
            }
            result.add(Collections.unmodifiableMap(row));
        }
    }

    /** Reads numeric columns without scientific-notation loss for 64-bit unsigned signatures and byte totals. */
    private static String readScalar(ResultSet rows, int column) throws SQLException {
        Object raw = rows.getObject(column);
        if (raw == null) {
            return null;
        }
        if (raw instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros().scale() <= 0
                    ? decimal.toBigInteger().toString()
                    : decimal.toPlainString();
        }
        return rows.getString(column);
    }

    static String reason(SQLException error, String objectName) {
        if ("BUI04".equals(error.getSQLState())) {
            return "Required Oracle metadata was not reported; no safety or identity value was inferred.";
        }
        if (timedOut(error)) {
            return "Time budget or statement timeout reached while reading " + objectName
                    + "; missing rows are unknown.";
        }
        if (denied(error)) {
            return "Object " + objectName + " is missing or inaccessible to the connected account.";
        }
        if (unsupportedColumnOrSyntax(error)) {
            return "Object " + objectName + " does not expose a column required on this Oracle version.";
        }
        if (fatal(error)) {
            return "The Oracle connection became unusable; remaining sections were not queried.";
        }
        return "Could not read " + objectName + " on this server. Raw driver error text and SQL are withheld.";
    }

    static boolean timedOut(SQLException error) {
        return error instanceof SQLTimeoutException
                || error.getErrorCode() == 1013
                || "HYT00".equals(error.getSQLState());
    }

    static boolean denied(SQLException error) {
        return error.getErrorCode() == 942 || error.getErrorCode() == 1031;
    }

    static boolean unsupportedColumnOrSyntax(SQLException error) {
        return error.getErrorCode() == 904 || error.getErrorCode() == 2003;
    }

    static boolean fatal(SQLException error) {
        int code = error.getErrorCode();
        return error instanceof SQLRecoverableException
                || (error.getSQLState() != null && error.getSQLState().startsWith("08"))
                || code == 28
                || code == 1012
                || code == 3113
                || code == 3114
                || code == 17002
                || code == 17008
                || code == 17410;
    }

    record Rows(List<Map<String, String>> values, boolean truncated, String reason) {
        Rows {
            values = List.copyOf(values);
        }
    }
}
