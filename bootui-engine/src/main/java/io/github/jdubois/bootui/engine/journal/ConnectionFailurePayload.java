package io.github.jdubois.bootui.engine.journal;

/**
 * A failed JDBC {@code DataSource.getConnection} attempt ({@code docs/PLAN-v2.md} §5.2, #1855): the data source it
 * targeted, how long the attempt waited before throwing, when the attempt started on {@link System#nanoTime()} (or
 * {@code -1} when unknown), the thrown exception's class name, and a sanitized {@code SQLState} code when a
 * {@code SQLException} supplied one.
 *
 * <p>Never stores exception messages, stack traces, JDBC URLs, hosts, usernames, or passwords. Its {@link RuntimeEvent}
 * carries {@code durationNanos = 0L} because no connection was held; {@link #waitNanos()} carries the acquisition wait.</p>
 */
public record ConnectionFailurePayload(
        String dataSource, long waitNanos, long startNanos, String exceptionClass, String sqlState)
        implements RuntimeEventPayload {

    private static final int MAX_CLASS_LENGTH = 256;

    public ConnectionFailurePayload {
        waitNanos = Math.max(0L, waitNanos);
        exceptionClass = sanitizeExceptionClass(exceptionClass);
        sqlState = sanitizeSqlState(sqlState);
    }

    @Override
    public RuntimeEventPayload interned(JournalDictionary dictionary) {
        return new ConnectionFailurePayload(
                dictionary.shared(dataSource),
                waitNanos,
                startNanos,
                dictionary.shared(exceptionClass),
                dictionary.shared(sqlState));
    }

    @Override
    public int estimatedBytes() {
        return estimatedBytes(null);
    }

    @Override
    public int estimatedBytes(JournalDictionary dictionary) {
        return 24
                + JournalDictionary.retained(dictionary, dataSource)
                + JournalDictionary.retained(dictionary, exceptionClass)
                + JournalDictionary.retained(dictionary, sqlState);
    }

    /** Retains only standard 2..5 character ASCII alphanumeric SQLState codes. */
    public static String sanitizeSqlState(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.length() < 2 || trimmed.length() > 5) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            boolean alphaNum = (ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z');
            if (!alphaNum) {
                return null;
            }
        }
        return trimmed;
    }

    private static String sanitizeExceptionClass(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch)) {
                return null;
            }
        }
        return trimmed.length() > MAX_CLASS_LENGTH ? trimmed.substring(0, MAX_CLASS_LENGTH) : trimmed;
    }
}
