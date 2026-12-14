package io.github.jdubois.bootui.engine.hypersistence;

import io.github.jdubois.bootui.engine.sqltrace.SqlStatementNormalizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes the free text of an Optimizer event safer to retain: bounded, single-line, and without SQL string literals.
 *
 * <p>Optimizer descriptions name entities, attributes, and settings in square brackets, and runtime events quote the
 * executed JPQL or SQL the same way. A bracketed statement, even one that opens with a comment or a parenthesis, is
 * normalized as SQL Trace normalizes statements. Outside recognized statements, mask single-quoted runs starting at
 * a word boundary, preserving apostrophes in prose. A bare number
 * outside a bracketed statement stays, since setting values such as {@code [0]} are the point of many findings. Secret
 * masking and the live exposure policy are applied when the text is read, not here, so a policy change applies to
 * retained events too.</p>
 */
public final class OptimizerDescriptions {

    /** Upper bound on a retained description, so one event cannot dominate a report or a Live Activity row. */
    public static final int MAX_LENGTH = 1_000;

    private static final int MAX_INPUT = 4_000;
    private static final int MAX_URL_LENGTH = 300;
    private static final Pattern STATEMENT_START = Pattern.compile(
            "(?i)(?:select|insert|update|delete|with|merge|call|from|values|upsert|replace|exec|execute|explain)\\b");
    /** Leading text a statement may open with: whitespace, opening parentheses, and SQL comments. */
    private static final Pattern STATEMENT_PREFIX =
            Pattern.compile("(?:\\s|\\(|/\\*.*?\\*/|--[^\\n]*)*", Pattern.DOTALL);

    private static final Pattern LITERAL_START = Pattern.compile("(?<![\\p{L}\\p{N}])[eEnNxXbB]?'");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern INFO_URL = Pattern.compile("https://[A-Za-z0-9.-]+(?::\\d{1,5})?"
            + "(?:/[A-Za-z0-9._~!$&'()*+,;=:@%/-]*)?(?:#[A-Za-z0-9._~!$&'()*+,;=:@%/?-]*)?");

    private OptimizerDescriptions() {}

    /** The retained form of {@code text}, or {@code null} for anything that is not non-blank text. */
    public static String sanitize(Object text) {
        if (!(text instanceof String value) || value.isBlank()) {
            return null;
        }
        String input = value.length() > MAX_INPUT ? value.substring(0, MAX_INPUT) : value;
        String literalFree = maskQuotedValues(normalizeStatements(input));
        String normalized = WHITESPACE.matcher(literalFree).replaceAll(" ").strip();
        if (normalized.isEmpty()) {
            return null;
        }
        return normalized.length() > MAX_LENGTH
                ? normalized.substring(0, MAX_LENGTH - 1).stripTrailing() + "…"
                : normalized;
    }

    private static String maskQuotedValues(String text) {
        Matcher start = LITERAL_START.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int index = 0;
        while (start.find(index)) {
            out.append(text, index, start.start()).append('?');
            index = SqlStatementNormalizer.skipQuoted(text, start.end() - 1, '\'');
        }
        return out.append(text, index, text.length()).toString();
    }

    /** {@code value} when it is a bounded HTTPS link, otherwise {@code null}; BootUI never fetches it. */
    public static String infoUrl(Object value) {
        if (value instanceof String url
                && url.length() <= MAX_URL_LENGTH
                && INFO_URL.matcher(url).matches()) {
            return url;
        }
        return null;
    }

    /** Replaces every bracketed statement with its literal-free normalized form. */
    private static String normalizeStatements(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length()) {
            int open = text.indexOf('[', index);
            if (open < 0) {
                out.append(text, index, text.length());
                break;
            }
            out.append(text, index, open + 1);
            Matcher prefix = STATEMENT_PREFIX.matcher(text).region(open + 1, text.length());
            int bodyStart = prefix.lookingAt() ? prefix.end() : open + 1;
            if (!STATEMENT_START.matcher(text).region(bodyStart, text.length()).lookingAt()) {
                index = open + 1;
                continue;
            }
            int close = closingBracket(text, open + 1);
            int end = close < 0 ? text.length() : close;
            String statement = SqlStatementNormalizer.normalize(text.substring(open + 1, end))
                    .sql();
            out.append(statement == null ? "" : statement);
            if (close < 0) {
                break;
            }
            out.append(']');
            index = close + 1;
        }
        return out.toString();
    }

    /**
     * The index of the bracket that closes a statement starting at {@code from}, honoring nested brackets such as SQL
     * Server quoted identifiers and ignoring brackets inside quoted literals; {@code -1} when the vendor truncated the
     * statement before it closed.
     */
    private static int closingBracket(String text, int from) {
        int depth = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"') {
                i = SqlStatementNormalizer.skipQuoted(text, i, c) - 1;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                if (depth == 0) {
                    return i;
                }
                depth--;
            }
        }
        return -1;
    }
}
