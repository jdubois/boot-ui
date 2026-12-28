package io.github.jdubois.bootui.engine.build;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** A bounded token stream, not a Groovy/Kotlin evaluator. Strings never become executable tokens. */
class GradleDoctorScriptTokens {
    private static final int MAX_DEPTH = 64;
    private static final int MAX_TOKENS = 131_072;
    private static final Token END = new Token("", null, 0, -1);

    private record Token(String code, String literal, int line, int parent) {}

    private final List<Token> tokens = new ArrayList<>();
    private final int[] pairs;

    private final boolean kotlin;

    GradleDoctorScriptTokens(String source, String file) throws IOException {
        kotlin = file.endsWith(".kt") || file.endsWith(".kts");
        pairs = new int[Math.min(source.length(), MAX_TOKENS)];
        int line = 1;
        int parent = -1;
        int depth = 0;
        for (int i = 0; i < source.length(); ) {
            int start = i;
            char c = source.charAt(i);
            String code = null;
            String literal = null;
            if (Character.isWhitespace(c) || c == '\ufeff') {
                i++;
            } else if (source.startsWith("//", i) || i == 0 && source.startsWith("#!", i)) {
                i = lineEnd(source, i);
            } else if (source.startsWith("/*", i)) {
                i = commentEnd(source, i);
            } else if (c == '"'
                    || c == '\''
                    || c == '`'
                    || !kotlin && source.startsWith("$/", i)
                    || !kotlin && c == '/' && slashy(size() - 1)) {
                String delimiter = delimiter(source, i);
                i = stringEnd(source, i, delimiter, 1);
                code = "<string>";
                String value = source.substring(start + delimiter.length(), i - delimiter.length());
                // Escapes and interpolation are intentionally opaque, including in nested templates.
                if (delimiter.equals("`")) {
                    if (value.chars().allMatch(Character::isJavaIdentifierPart)) code = value;
                } else if (value.indexOf('\\') < 0 && (c == '\'' || value.indexOf('$') < 0)) {
                    literal = value;
                }
            } else if (Character.isJavaIdentifierPart(c)) {
                while (i < source.length() && Character.isJavaIdentifierPart(source.charAt(i))) i++;
                code = source.substring(start, i);
            } else {
                code = String.valueOf(c);
                i++;
            }
            if (code != null) {
                int index = size();
                if (index == MAX_TOKENS) throw new IOException("Gradle script token limit exceeded.");
                if (")]}".indexOf(c) >= 0) {
                    if (parent < 0 || "([{".indexOf(code(parent)) != ")]}".indexOf(c)) throw malformed();
                    pairs[parent] = index;
                    pairs[index] = parent;
                    parent = parent(parent);
                    depth--;
                }
                tokens.add(new Token(code, literal, line, parent));
                if ("([{".indexOf(c) >= 0) {
                    if (++depth > MAX_DEPTH) throw tooDeep();
                    parent = index;
                }
            }
            for (int j = start; j < i; j++) {
                if (source.charAt(j) == '\n' || source.charAt(j) == '\r' && !source.startsWith("\r\n", j)) line++;
            }
        }
        if (parent != -1) throw malformed();
    }

    private boolean slashy(int previous) {
        return switch (code(previous)) {
            case "", "=", "~", "(", "[", "{", ",", ":", ";", "return", "println", "print", "!", "?", ">", "|" -> true;
            default -> false;
        };
    }

    private static String delimiter(String source, int i) {
        if (source.startsWith("$/", i)) return "/$";
        if (source.startsWith("\"\"\"", i)) return "\"\"\"";
        if (source.startsWith("'''", i)) return "'''";
        return source.substring(i, i + 1);
    }

    private int stringEnd(String source, int start, String delimiter, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw tooDeep();
        boolean dollarSlashy = delimiter.equals("/$");
        boolean template = !delimiter.startsWith("'") && !delimiter.equals("`");
        for (int i = start + delimiter.length(); i < source.length(); ) {
            if (source.startsWith(delimiter, i)) return i + delimiter.length();
            if (template && source.startsWith("${", i)) {
                i = templateEnd(source, i + 2, depth + 1);
            } else if (dollarSlashy
                    ? source.startsWith("$$", i) || source.startsWith("$/", i)
                    : source.charAt(i) == '\\' && !delimiter.equals("\"\"\"")) {
                i += 2;
            } else {
                i++;
            }
        }
        throw malformed();
    }

    private int templateEnd(String source, int i, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw tooDeep();
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '}') return i + 1;
            if (c == '{') i = templateEnd(source, i + 1, depth + 1);
            else if (source.startsWith("//", i)) i = lineEnd(source, i);
            else if (source.startsWith("/*", i)) i = commentEnd(source, i);
            else if (c == '"' || c == '\'' || c == '`' || source.startsWith("$/", i))
                i = stringEnd(source, i, delimiter(source, i), depth + 1);
            else i++;
        }
        throw malformed();
    }

    private static int lineEnd(String source, int i) {
        while (i < source.length() && source.charAt(i) != '\n' && source.charAt(i) != '\r') i++;
        return i;
    }

    private int commentEnd(String source, int start) throws IOException {
        int depth = 1;
        for (int i = start + 2; i < source.length(); i++) {
            if (kotlin && source.startsWith("/*", i)) {
                if (++depth > MAX_DEPTH) throw tooDeep();
                i++;
            } else if (source.startsWith("*/", i)) {
                if (--depth == 0) return i + 2;
                i++;
            }
        }
        throw malformed();
    }

    private static IOException malformed() {
        return new IOException("Unbalanced Gradle script delimiters.");
    }

    private static IOException tooDeep() {
        return new IOException("Gradle script nesting limit exceeded.");
    }

    int size() {
        return tokens.size();
    }

    private Token token(int i) {
        return i < 0 || i >= size() ? END : tokens.get(i);
    }

    String code(int i) {
        return token(i).code();
    }

    String literal(int i) {
        return token(i).literal();
    }

    int line(int i) {
        return token(i).line();
    }

    int parent(int i) {
        return token(i).parent();
    }

    int pair(int i) {
        return i >= 0 && i < size() ? pairs[i] : -1;
    }

    boolean at(int i, String... words) {
        for (String word : words) {
            if (!word.equals(code(i++))) return false;
        }
        return true;
    }

    /** Name before a closure, stripping optional call arguments and a simple Kotlin type argument. */
    int owner(int brace) {
        int i = brace - 1;
        if (at(i, ")")) i = pair(i) - 1;
        if (at(i, ">") && at(i - 2, "<")) i -= 3;
        return i;
    }

    int block(int i, String name) {
        for (int p = parent(i); p >= 0; p = parent(p)) {
            if (at(p, "{") && at(owner(p), name)) return p;
        }
        return -1;
    }

    boolean inside(int i, String name) {
        return block(i, name) >= 0;
    }

    boolean conditional(int i) {
        if (at(i - 1, ")") && at(pair(i - 1) - 1, "if")) return true;
        for (int p = parent(i); p >= 0; p = parent(p)) {
            if (!at(p, "{")) continue;
            switch (code(owner(p))) {
                case "if", "else", "when", "for", "while" -> {
                    return true;
                }
                default -> {}
            }
        }
        return false;
    }

    boolean end(int i) {
        return switch (code(i)) {
            case "", ";", "}", ")", ",", "{" -> true;
            case ".", "+", "-", "*", "/", "%", "?", ":", "&", "|", "=", "!", "<", ">", "[", "(" -> false;
            default -> line(i) != line(i - 1);
        };
    }

    /** Accept a single argument or assignment, never the first token of a computed expression. */
    int value(int key) {
        int i = key + 1;
        if (at(i, "=")) i++;
        else if (at(i, ".", "set")) i += 2;
        if (at(i, "(")) return pair(i) == i + 2 && end(i + 3) ? i + 1 : -1;
        return end(i + 1) ? i : -1;
    }
}
