package io.github.jdubois.bootui.engine.oracle;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.engine.support.CredentialRedaction;

/**
 * Sanitizes and literal-redacts Oracle {@code V$SQLSTATS.SQL_TEXT} values.
 *
 * <p>Unlike PostgreSQL {@code pg_stat_statements} and MySQL {@code DIGEST_TEXT}, Oracle retains literal values
 * inside {@code SQL_TEXT} whenever {@code CURSOR_SHARING = EXACT}. Every literal — including Oracle's
 * {@code q'[...]'} / {@code nq'{...}'} alternative quoting, {@code N'...'} national literals, standard
 * single-quoted strings where {@code \} is never an escape character, numeric literals, boolean literals, and
 * non-identifier double-quoted runs — is therefore replaced with {@code ?} in every non-{@code METADATA_ONLY}
 * mode, and truncated/unclosed literals or comments mask to the end of the text. In {@code METADATA_ONLY}
 * mode, statement text is withheld ({@code null}).</p>
 */
final class OracleQueryText {

    private static final SecretMasker MASKER = new SecretMasker();
    private static final int MAX_DISPLAY_LENGTH = 400;

    private OracleQueryText() {}

    static String sanitize(String sql, OracleValues.Policy policy) {
        if (sql == null || sql.isBlank()) {
            return null;
        }
        if (policy.valueExposure() == ValueExposure.METADATA_ONLY) {
            return null;
        }
        String normalized = normalizeLiterals(CredentialRedaction.redact(sql));
        if (normalized.isEmpty()) {
            return null;
        }
        String masked = policy.maskSecrets() ? String.valueOf(MASKER.mask("oracle.statement", normalized)) : normalized;
        return truncate(masked, MAX_DISPLAY_LENGTH);
    }

    static String normalizeLiterals(String source) {
        if (source == null || source.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder(source.length());
        int index = 0;
        int length = source.length();
        while (index < length) {
            char c = source.charAt(index);
            if (c == '-' && index + 1 < length && source.charAt(index + 1) == '-') {
                index = skipLineComment(source, index + 2);
                appendSpace(out);
                continue;
            }
            if (c == '/' && index + 1 < length && source.charAt(index + 1) == '*') {
                int end = skipBlockComment(source, index + 2);
                if (end < 0) {
                    // Truncated mid-comment (or mid-hint carrying literals): drop to end rather than publish tail.
                    break;
                }
                index = end;
                appendSpace(out);
                continue;
            }
            int altQuoteEnd = oracleAlternativeQuoteEnd(source, index);
            if (altQuoteEnd > 0) {
                out.append('?');
                index = altQuoteEnd;
                continue;
            }
            int nationalEnd = nationalStringEnd(source, index);
            if (nationalEnd > 0) {
                out.append('?');
                index = nationalEnd;
                continue;
            }
            if (c == '\'') {
                out.append('?');
                index = skipOracleSingleQuoted(source, index);
                continue;
            }
            if (c == '"') {
                int end = skipOracleDoubleQuoted(source, index);
                if (end < 0) {
                    // Unclosed double-quoted token from 1000-char SQL_TEXT truncation: mask rather than leak.
                    out.append('?');
                    break;
                }
                if (isSafeOracleQuotedIdentifier(source, index + 1, end - 1)) {
                    out.append(source, index, end);
                } else {
                    out.append('?');
                }
                index = end;
                continue;
            }
            if (isKeywordLiteral(source, index, out)) {
                out.append('?');
                index += matchesIgnoreCase(source, index, "true") ? 4 : 5;
                continue;
            }
            if (isNumberStart(source, index, out)) {
                out.append('?');
                index = skipNumber(source, index);
                continue;
            }
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                appendSpace(out);
                index++;
                continue;
            }
            out.append(c);
            index++;
        }
        return foldInPlaceholderLists(out.toString().strip());
    }

    private static int oracleAlternativeQuoteEnd(String source, int index) {
        if (index > 0 && isIdentifierChar(source.charAt(index - 1))) {
            return -1;
        }
        int cursor = index;
        char first = source.charAt(cursor);
        if (first == 'n' || first == 'N') {
            cursor++;
            if (cursor >= source.length()) {
                return -1;
            }
            first = source.charAt(cursor);
        }
        if (first != 'q' && first != 'Q') {
            return -1;
        }
        cursor++;
        if (cursor >= source.length() || source.charAt(cursor) != '\'') {
            return -1;
        }
        cursor++;
        if (cursor >= source.length()) {
            return source.length();
        }
        char openDelim = source.charAt(cursor);
        char closeDelim = matchingDelimiter(openDelim);
        cursor++;
        while (cursor < source.length()) {
            if (source.charAt(cursor) == closeDelim
                    && cursor + 1 < source.length()
                    && source.charAt(cursor + 1) == '\'') {
                return cursor + 2;
            }
            cursor++;
        }
        return source.length();
    }

    private static char matchingDelimiter(char open) {
        return switch (open) {
            case '[' -> ']';
            case '{' -> '}';
            case '<' -> '>';
            case '(' -> ')';
            default -> open;
        };
    }

    private static int nationalStringEnd(String source, int index) {
        if (index > 0 && isIdentifierChar(source.charAt(index - 1))) {
            return -1;
        }
        char c = source.charAt(index);
        if ((c == 'n' || c == 'N') && index + 1 < source.length() && source.charAt(index + 1) == '\'') {
            return skipOracleSingleQuoted(source, index + 1);
        }
        return -1;
    }

    /** In Oracle SQL, {@code \} never escapes {@code '}; only {@code ''} escapes an embedded apostrophe. */
    private static int skipOracleSingleQuoted(String source, int quoteIndex) {
        int cursor = quoteIndex + 1;
        while (cursor < source.length()) {
            if (source.charAt(cursor) == '\'') {
                if (cursor + 1 < source.length() && source.charAt(cursor + 1) == '\'') {
                    cursor += 2;
                    continue;
                }
                return cursor + 1;
            }
            cursor++;
        }
        return source.length();
    }

    private static int skipOracleDoubleQuoted(String source, int quoteIndex) {
        int cursor = quoteIndex + 1;
        while (cursor < source.length()) {
            if (source.charAt(cursor) == '"') {
                if (cursor + 1 < source.length() && source.charAt(cursor + 1) == '"') {
                    cursor += 2;
                    continue;
                }
                return cursor + 1;
            }
            cursor++;
        }
        return -1;
    }

    private static boolean isSafeOracleQuotedIdentifier(String source, int contentStart, int contentEnd) {
        if (contentEnd <= contentStart || contentEnd - contentStart > 128) {
            return false;
        }
        if (precededByKeyword(source, contentStart - 1, "by")) {
            return false;
        }
        for (int i = contentStart; i < contentEnd; i++) {
            char c = source.charAt(i);
            boolean ok = (c < 128 && Character.isLetterOrDigit(c)) || c == '_' || c == '$' || c == '#';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean precededByKeyword(String source, int indexBeforeToken, String keyword) {
        int cursor = indexBeforeToken - 1;
        while (cursor >= 0 && Character.isWhitespace(source.charAt(cursor))) {
            cursor--;
        }
        int start = cursor - keyword.length() + 1;
        if (start < 0) {
            return false;
        }
        for (int i = 0; i < keyword.length(); i++) {
            if (Character.toLowerCase(source.charAt(start + i)) != keyword.charAt(i)) {
                return false;
            }
        }
        return start == 0 || !isIdentifierChar(source.charAt(start - 1));
    }

    private static int skipLineComment(String source, int cursor) {
        while (cursor < source.length() && source.charAt(cursor) != '\n' && source.charAt(cursor) != '\r') {
            cursor++;
        }
        return cursor;
    }

    private static int skipBlockComment(String source, int cursor) {
        while (cursor + 1 < source.length()) {
            if (source.charAt(cursor) == '*' && source.charAt(cursor + 1) == '/') {
                return cursor + 2;
            }
            cursor++;
        }
        return -1;
    }

    private static boolean isKeywordLiteral(String source, int index, StringBuilder out) {
        char c = source.charAt(index);
        if (c != 't' && c != 'T' && c != 'f' && c != 'F') {
            return false;
        }
        if (out.length() > 0 && isIdentifierOrDot(out.charAt(out.length() - 1))) {
            return false;
        }
        return matchesIgnoreCase(source, index, "true") || matchesIgnoreCase(source, index, "false");
    }

    private static boolean matchesIgnoreCase(String source, int index, String keyword) {
        if (index + keyword.length() > source.length()) {
            return false;
        }
        for (int i = 0; i < keyword.length(); i++) {
            if (Character.toLowerCase(source.charAt(index + i)) != keyword.charAt(i)) {
                return false;
            }
        }
        int after = index + keyword.length();
        return after >= source.length() || !isIdentifierChar(source.charAt(after));
    }

    private static boolean isNumberStart(String source, int index, StringBuilder out) {
        if (!Character.isDigit(source.charAt(index))) {
            return false;
        }
        return out.length() == 0 || !isIdentifierOrDot(out.charAt(out.length() - 1));
    }

    private static int skipNumber(String source, int index) {
        int cursor = index;
        int length = source.length();
        while (cursor < length && (Character.isDigit(source.charAt(cursor)) || source.charAt(cursor) == '.')) {
            cursor++;
        }
        if (cursor < length && (source.charAt(cursor) == 'e' || source.charAt(cursor) == 'E')) {
            int exp = cursor + 1;
            if (exp < length && (source.charAt(exp) == '+' || source.charAt(exp) == '-')) {
                exp++;
            }
            if (exp < length && Character.isDigit(source.charAt(exp))) {
                cursor = exp;
                while (cursor < length && Character.isDigit(source.charAt(cursor))) {
                    cursor++;
                }
            }
        }
        if (cursor < length
                && (source.charAt(cursor) == 'f'
                        || source.charAt(cursor) == 'F'
                        || source.charAt(cursor) == 'd'
                        || source.charAt(cursor) == 'D')) {
            if (cursor + 1 >= length || !isIdentifierChar(source.charAt(cursor + 1))) {
                cursor++;
            }
        }
        return cursor;
    }

    private static String foldInPlaceholderLists(String sql) {
        if (sql.indexOf('?') < 0) {
            return sql;
        }
        return sql.replaceAll("(?i)\\b(IN)\\s*\\(\\s*\\?(?:\\s*,\\s*\\?)+\\s*\\)", "$1 (?)");
    }

    private static boolean isIdentifierChar(char c) {
        return c >= 128 || Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '#';
    }

    private static boolean isIdentifierOrDot(char c) {
        return isIdentifierChar(c) || c == '.' || c == ':';
    }

    private static void appendSpace(StringBuilder out) {
        if (out.length() > 0 && out.charAt(out.length() - 1) != ' ') {
            out.append(' ');
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, Math.max(1, maxLength - 1)) + "…";
    }
}
