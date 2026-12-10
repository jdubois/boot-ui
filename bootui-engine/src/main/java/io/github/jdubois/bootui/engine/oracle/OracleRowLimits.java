package io.github.jdubois.bootui.engine.oracle;

/** Immutable startup row caps per datasource; zero is never unlimited. */
public record OracleRowLimits(
        int maxSessions,
        int maxStatements,
        int maxWaits,
        int maxIndexes,
        int maxTables,
        int maxTablespaces,
        int maxLocks,
        int maxSettings) {

    public OracleRowLimits {
        requireValid("bootui.oracle.max-sessions", maxSessions);
        requireValid("bootui.oracle.max-statements", maxStatements);
        requireValid("bootui.oracle.max-waits", maxWaits);
        requireValid("bootui.oracle.max-indexes", maxIndexes);
        requireValid("bootui.oracle.max-tables", maxTables);
        requireValid("bootui.oracle.max-tablespaces", maxTablespaces);
        requireValid("bootui.oracle.max-locks", maxLocks);
        requireValid("bootui.oracle.max-settings", maxSettings);
    }

    public static OracleRowLimits defaults() {
        return new OracleRowLimits(100, 100, 50, 500, 200, 50, 100, 40);
    }

    public static int requireValid(String property, int value) {
        if (value <= 0 || value == Integer.MAX_VALUE) {
            throw new IllegalArgumentException(property + " must be between 1 and 2147483646.");
        }
        return value;
    }
}
