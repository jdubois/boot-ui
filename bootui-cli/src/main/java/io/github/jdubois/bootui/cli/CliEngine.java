package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * Minimal, reflection-free, zero-dependency command-line parser and help renderer for {@code bootui-cli}.
 */
final class CliEngine {

    private static final int DEFAULT_WIDTH = 100;
    private static final int MIN_WIDTH = 60;
    private static final int MAX_ARGFILE_BYTES = 1024 * 1024;
    private static final int MAX_ARGFILE_DEPTH = 16;

    private CliEngine() {}

    @FunctionalInterface
    interface Converter<T> {
        T convert(String value);
    }

    static final class ConversionException extends RuntimeException {
        ConversionException(String message) {
            super(message);
        }
    }

    static final class Spec {
        private final String name;
        private Spec parent;
        private String version;
        private final Callable<Integer> action;
        private final List<String> description = new ArrayList<>();
        private final List<String> footer = new ArrayList<>();
        private final List<Option> options = new ArrayList<>();
        private Positional positional;
        private final Map<String, Spec> subcommands = new LinkedHashMap<>();
        private IntFunction<String> customCommandList;
        private boolean standardHelpOptions;

        private Spec(String name, Callable<Integer> action) {
            this.name = name;
            this.action = action;
        }

        static Spec group(String name) {
            return new Spec(name, null);
        }

        static Spec command(String name, Callable<Integer> action) {
            return new Spec(name, action);
        }

        String name() {
            return name;
        }

        Spec parent() {
            return parent;
        }

        Map<String, Spec> subcommands() {
            return subcommands;
        }

        Spec version(String versionText) {
            this.version = versionText;
            return this;
        }

        Spec description(String... lines) {
            this.description.clear();
            this.description.addAll(Arrays.asList(lines));
            return this;
        }

        Spec footer(String... lines) {
            this.footer.clear();
            this.footer.addAll(Arrays.asList(lines));
            return this;
        }

        Spec addOption(Option option) {
            this.options.add(option);
            return this;
        }

        Spec positional(Positional param) {
            this.positional = param;
            return this;
        }

        Spec addSubcommand(Spec child) {
            child.parent = this;
            this.subcommands.put(child.name, child);
            return this;
        }

        Spec commandList(IntFunction<String> renderer) {
            this.customCommandList = renderer;
            return this;
        }

        Spec standardHelpOptions() {
            this.standardHelpOptions = true;
            return this;
        }
    }

    static final class Option {
        private final List<String> names;
        private final String paramLabel;
        private final boolean booleanFlag;
        private final boolean required;
        private final boolean hidden;
        private final String defaultValue;
        private final String description;
        private final Converter<?> converter;
        private final Consumer<Object> setter;

        private <T> Option(
                List<String> names,
                String paramLabel,
                boolean booleanFlag,
                boolean required,
                boolean hidden,
                String defaultValue,
                String description,
                Converter<T> converter,
                Consumer<T> setter) {
            this.names = List.copyOf(names);
            this.paramLabel = paramLabel;
            this.booleanFlag = booleanFlag;
            this.required = required;
            this.hidden = hidden;
            this.defaultValue = defaultValue;
            this.description = description == null ? "" : description;
            this.converter = converter;
            this.setter = value -> {
                @SuppressWarnings("unchecked")
                T typed = (T) value;
                if (typed != null) {
                    setter.accept(typed);
                }
            };
        }

        String longestName() {
            String best = names.get(0);
            for (String candidate : names) {
                if (candidate.length() > best.length()) {
                    best = candidate;
                }
            }
            return best;
        }

        static Option flag(String name, String description, Consumer<Boolean> setter) {
            return flag(List.of(name), description, setter);
        }

        static Option flag(List<String> names, String description, Consumer<Boolean> setter) {
            return new Option(names, null, true, false, false, null, description, CliEngine::parseBoolean, setter);
        }

        static Option string(String name, String paramLabel, String description, Consumer<String> setter) {
            return string(List.of(name), paramLabel, false, null, description, setter);
        }

        static Option string(
                List<String> names,
                String paramLabel,
                boolean required,
                String defaultValue,
                String description,
                Consumer<String> setter) {
            return new Option(
                    names, paramLabel, false, required, false, defaultValue, description, value -> value, setter);
        }

        static Option integer(
                List<String> names, String paramLabel, boolean hidden, String description, Consumer<Integer> setter) {
            return new Option(
                    names, paramLabel, false, false, hidden, null, description, CliEngine::parseInteger, setter);
        }

        static Option path(
                String name, String paramLabel, boolean required, String description, Consumer<Path> setter) {
            return new Option(
                    List.of(name), paramLabel, false, required, false, null, description, CliEngine::parsePath, setter);
        }

        static <T> Option typed(
                List<String> names,
                String paramLabel,
                boolean required,
                String defaultValue,
                String description,
                Converter<T> converter,
                Consumer<T> setter) {
            return new Option(names, paramLabel, false, required, false, defaultValue, description, converter, setter);
        }
    }

    static final class Positional {
        private final String paramLabel;
        private final boolean required;
        private final String description;
        private final Consumer<String> setter;

        Positional(String paramLabel, boolean required, String description, Consumer<String> setter) {
            this.paramLabel = paramLabel;
            this.required = required;
            this.description = description == null ? "" : description;
            this.setter = setter;
        }
    }

    static int execute(
            Spec root,
            String[] rawArgs,
            Map<String, String> environment,
            PrintWriter out,
            PrintWriter err,
            Predicate<Boolean> verboseLookup,
            Runnable beforeRemoteAction) {
        int width = resolveWidth(environment);
        List<String> tokens;
        try {
            tokens = expandAtFiles(Arrays.asList(rawArgs), 0);
        } catch (IOException | ConversionException failure) {
            err.println(failure.getMessage());
            err.flush();
            return ExitCodes.ERROR;
        }

        Spec current = root;
        List<Spec> chain = new ArrayList<>();
        chain.add(root);
        Set<Option> provided = new HashSet<>();
        List<String> positionals = new ArrayList<>();
        boolean helpRequested = false;
        boolean versionRequested = false;
        boolean endOfOptions = false;

        int index = 0;
        while (index < tokens.size()) {
            String token = tokens.get(index++);
            if (!endOfOptions && "--".equals(token)) {
                endOfOptions = true;
                continue;
            }
            if (!endOfOptions && current.standardHelpOptions) {
                if ("-h".equals(token) || "--help".equals(token)) {
                    helpRequested = true;
                    continue;
                }
                if ("-V".equals(token) || "--version".equals(token)) {
                    versionRequested = true;
                    continue;
                }
            }
            if (!endOfOptions && token.startsWith("-") && token.length() > 1) {
                int eq = token.indexOf('=');
                String optName = eq >= 0 ? token.substring(0, eq) : token;
                String inlineValue = eq >= 0 ? token.substring(eq + 1) : null;
                Option option = findOption(current, optName);
                if (option == null && !token.startsWith("--") && eq < 0 && token.length() > 2) {
                    String shortName = token.substring(0, 2);
                    Option candidate = findOption(current, shortName);
                    if (candidate != null && !candidate.booleanFlag) {
                        option = candidate;
                        optName = shortName;
                        inlineValue = token.substring(2);
                    }
                }
                if (option == null) {
                    err.println("Unknown option: '" + optName + "'");
                    renderUsage(current, chain, err, width);
                    err.flush();
                    return ExitCodes.ERROR;
                }
                if (option.booleanFlag) {
                    try {
                        Boolean parsed = inlineValue == null ? Boolean.TRUE : parseBoolean(inlineValue);
                        option.setter.accept(parsed);
                        provided.add(option);
                    } catch (ConversionException invalid) {
                        err.println("Invalid value for option '" + optName + "': " + invalid.getMessage());
                        err.flush();
                        return ExitCodes.ERROR;
                    }
                } else {
                    String rawValue = inlineValue;
                    if (rawValue == null) {
                        if (index >= tokens.size()) {
                            err.println("Missing required parameter for option '" + optName + "' (" + option.paramLabel
                                    + ")");
                            renderUsage(current, chain, err, width);
                            err.flush();
                            return ExitCodes.ERROR;
                        }
                        rawValue = tokens.get(index++);
                    }
                    try {
                        Object converted = option.converter.convert(rawValue);
                        option.setter.accept(converted);
                        provided.add(option);
                    } catch (ConversionException invalid) {
                        err.println("Invalid value for option '" + optName + "': " + invalid.getMessage());
                        err.flush();
                        return ExitCodes.ERROR;
                    }
                }
                continue;
            }

            if (!endOfOptions && current.subcommands.containsKey(token)) {
                if (!positionals.isEmpty()) {
                    err.println("Unmatched argument: '" + token + "'");
                    renderUsage(current, chain, err, width);
                    err.flush();
                    return ExitCodes.ERROR;
                }
                current = current.subcommands.get(token);
                chain.add(current);
                continue;
            }

            if (current.positional != null && positionals.isEmpty()) {
                positionals.add(token);
                continue;
            }

            err.println("Unmatched argument: '" + token + "'");
            renderUsage(current, chain, err, width);
            err.flush();
            return ExitCodes.ERROR;
        }

        if (helpRequested) {
            renderUsage(current, chain, out, width);
            out.flush();
            return ExitCodes.SUCCESS;
        }
        if (versionRequested) {
            out.println(root.version == null ? "bootui dev" : root.version);
            out.flush();
            return ExitCodes.SUCCESS;
        }
        if (current.action == null) {
            renderUsage(current, chain, err, width);
            err.flush();
            return ExitCodes.ERROR;
        }

        for (Spec node : chain) {
            for (Option option : node.options) {
                if (provided.contains(option)) {
                    continue;
                }
                if (option.defaultValue != null) {
                    option.setter.accept(option.converter.convert(option.defaultValue));
                } else if (option.required) {
                    err.println("Missing required option: '" + option.longestName() + "=" + option.paramLabel + "'");
                    renderUsage(current, chain, err, width);
                    err.flush();
                    return ExitCodes.ERROR;
                }
            }
        }

        if (current.positional != null) {
            if (!positionals.isEmpty()) {
                current.positional.setter.accept(positionals.get(0));
            } else if (current.positional.required) {
                err.println("Missing required parameter: '" + current.positional.paramLabel + "'"
                        + (current.positional.description.isEmpty()
                                ? ""
                                : " (" + current.positional.description + ")"));
                renderUsage(current, chain, err, width);
                err.flush();
                return ExitCodes.ERROR;
            }
        }

        boolean local = false;
        for (Spec node : chain) {
            local |= switch (node.name) {
                case "docs", "update", "ci", "init", "instances", "run", "maven", "gradle" -> true;
                default -> false;
            };
        }
        if (!local && beforeRemoteAction != null) {
            beforeRemoteAction.run();
        }

        try {
            return current.action.call();
        } catch (Exception exception) {
            err.println(exception.getMessage() == null ? exception.toString() : exception.getMessage());
            if (verboseLookup.test(Boolean.TRUE)) {
                exception.printStackTrace(err);
            }
            err.flush();
            return ExitCodes.ERROR;
        }
    }

    private static Option findOption(Spec spec, String name) {
        for (Option option : spec.options) {
            if (option.names.contains(name)) {
                return option;
            }
        }
        return null;
    }

    private static Boolean parseBoolean(String value) {
        if ("true".equalsIgnoreCase(value)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(value)) {
            return Boolean.FALSE;
        }
        throw new ConversionException("'" + value + "' is not a boolean (expected true or false)");
    }

    private static Integer parseInteger(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException invalid) {
            throw new ConversionException("'" + value + "' is not an integer");
        }
    }

    private static Path parsePath(String value) {
        try {
            return Path.of(value);
        } catch (InvalidPathException invalid) {
            throw new ConversionException("'" + value + "' is not a valid path");
        }
    }

    private static List<String> expandAtFiles(List<String> args, int depth) throws IOException {
        if (depth > MAX_ARGFILE_DEPTH) {
            throw new ConversionException("Argument file nesting exceeds maximum depth of " + MAX_ARGFILE_DEPTH);
        }
        List<String> expanded = new ArrayList<>(args.size());
        boolean endOfOptions = false;
        for (String arg : args) {
            if (!endOfOptions && "--".equals(arg)) {
                endOfOptions = true;
                expanded.add(arg);
                continue;
            }
            if (!endOfOptions && arg.startsWith("@") && arg.length() > 1) {
                Path file = parsePath(arg.substring(1));
                if (!Files.isRegularFile(file)) {
                    throw new IOException("Cannot read argument file '" + file + "'");
                }
                long size = Files.size(file);
                if (size > MAX_ARGFILE_BYTES) {
                    throw new IOException("Argument file exceeds " + MAX_ARGFILE_BYTES + " bytes: " + file);
                }
                String content = Files.readString(file, StandardCharsets.UTF_8);
                if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
                    content = content.substring(1);
                }
                List<String> nested = tokenizeArgFile(content);
                expanded.addAll(expandAtFiles(nested, depth + 1));
            } else {
                expanded.add(arg);
            }
        }
        return expanded;
    }

    private static List<String> tokenizeArgFile(String content) {
        List<String> tokens = new ArrayList<>();
        for (String rawLine : content.lines().toList()) {
            String trimmed = rawLine.stripLeading();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            StringBuilder current = new StringBuilder();
            boolean inToken = false;
            char quote = 0;
            for (int i = 0; i < rawLine.length(); i++) {
                char c = rawLine.charAt(i);
                if (quote != 0) {
                    if (c == '\\' && quote == '"' && i + 1 < rawLine.length()) {
                        current.append(rawLine.charAt(++i));
                    } else if (c == quote) {
                        quote = 0;
                    } else {
                        current.append(c);
                    }
                    inToken = true;
                } else if (c == '\'' || c == '"') {
                    quote = c;
                    inToken = true;
                } else if (c == '\\' && i + 1 < rawLine.length()) {
                    current.append(rawLine.charAt(++i));
                    inToken = true;
                } else if (Character.isWhitespace(c)) {
                    if (inToken) {
                        tokens.add(current.toString());
                        current.setLength(0);
                        inToken = false;
                    }
                } else {
                    current.append(c);
                    inToken = true;
                }
            }
            if (inToken) {
                tokens.add(current.toString());
            }
        }
        return tokens;
    }

    private static int resolveWidth(Map<String, String> environment) {
        if (environment != null) {
            String columns = environment.get("COLUMNS");
            if (columns != null && !columns.isBlank()) {
                try {
                    return Math.max(MIN_WIDTH, Integer.parseInt(columns.trim()));
                } catch (NumberFormatException ignored) {
                    // Use default width.
                }
            }
        }
        return DEFAULT_WIDTH;
    }

    private static void renderUsage(Spec spec, List<Spec> chain, PrintWriter out, int width) {
        StringBuilder synopsis = new StringBuilder("Usage: ");
        for (int i = 0; i < chain.size(); i++) {
            if (i > 0) {
                synopsis.append(' ');
            }
            synopsis.append(chain.get(i).name);
        }
        boolean hasVisibleOptions =
                spec.standardHelpOptions || spec.options.stream().anyMatch(option -> !option.hidden);
        if (hasVisibleOptions) {
            synopsis.append(" [OPTIONS]");
        }
        if (spec.positional != null) {
            synopsis.append(' ');
            if (!spec.positional.required) {
                synopsis.append('[').append(spec.positional.paramLabel).append(']');
            } else {
                synopsis.append(spec.positional.paramLabel);
            }
        }
        if (!spec.subcommands.isEmpty()) {
            synopsis.append(" COMMAND");
        }
        out.println(synopsis);

        for (String line : spec.description) {
            if (line.isEmpty()) {
                out.println();
            } else {
                printWrapped(out, "", line, width);
            }
        }

        List<String[]> rows = new ArrayList<>();
        if (spec.positional != null) {
            rows.add(new String[] {"      " + spec.positional.paramLabel, spec.positional.description});
        }
        if (spec.standardHelpOptions) {
            rows.add(new String[] {"  -h, --help", "Show this help message and exit."});
            rows.add(new String[] {"  -V, --version", "Print version information and exit."});
        }
        for (Option option : spec.options) {
            if (option.hidden) {
                continue;
            }
            rows.add(new String[] {formatOptionLabel(option), option.description});
        }

        int padColumn = 24;
        for (String[] row : rows) {
            if (row[0].length() + 2 <= 30) {
                padColumn = Math.max(padColumn, row[0].length() + 2);
            }
        }
        for (String[] row : rows) {
            printColumnRow(out, row[0], row[1], padColumn, width);
        }

        if (spec.customCommandList != null) {
            out.print(spec.customCommandList.apply(width));
        } else if (!spec.subcommands.isEmpty()) {
            out.println("Commands:");
            int subPad = 12;
            for (String subName : spec.subcommands.keySet()) {
                subPad = Math.max(subPad, subName.length() + 4);
            }
            for (Map.Entry<String, Spec> entry : spec.subcommands.entrySet()) {
                String subSummary = entry.getValue().description.isEmpty()
                        ? ""
                        : entry.getValue().description.get(0);
                printColumnRow(out, "  " + entry.getKey(), subSummary, Math.min(28, subPad), width);
            }
        }

        for (String line : spec.footer) {
            if (line.isEmpty()) {
                out.println();
            } else {
                int leading = 0;
                while (leading < line.length() && line.charAt(leading) == ' ') {
                    leading++;
                }
                printWrapped(out, " ".repeat(leading), line.substring(leading), width);
            }
        }
    }

    private static String formatOptionLabel(Option option) {
        String shortName = null;
        List<String> longNames = new ArrayList<>();
        for (String name : option.names) {
            if (name.startsWith("--")) {
                longNames.add(name);
            } else if (shortName == null) {
                shortName = name;
            } else {
                longNames.add(name);
            }
        }
        StringBuilder label = new StringBuilder();
        if (shortName != null) {
            label.append("  ").append(shortName);
            if (!longNames.isEmpty()) {
                label.append(", ").append(String.join(", ", longNames));
            }
        } else {
            label.append("      ").append(String.join(", ", longNames));
        }
        if (!option.booleanFlag && option.paramLabel != null && !option.paramLabel.isEmpty()) {
            label.append(' ').append(option.paramLabel);
        }
        return label.toString();
    }

    private static void printColumnRow(PrintWriter out, String left, String right, int padColumn, int width) {
        if (right == null || right.isEmpty()) {
            out.println(left);
            return;
        }
        String indent = " ".repeat(padColumn);
        if (left.length() + 2 > padColumn) {
            out.println(left);
            printWrapped(out, indent, right, width);
            return;
        }
        List<String> lines = wrapWords(right, Math.max(20, width - padColumn));
        out.println(left + " ".repeat(padColumn - left.length()) + lines.get(0));
        for (int i = 1; i < lines.size(); i++) {
            out.println(indent + lines.get(i));
        }
    }

    private static void printWrapped(PrintWriter out, String indent, String text, int width) {
        for (String line : wrapWords(text, Math.max(20, width - indent.length()))) {
            out.println(indent + line);
        }
    }

    private static List<String> wrapWords(String text, int maxLineLength) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String word : text.split(" ")) {
            if (word.isEmpty()) {
                continue;
            }
            if (!current.isEmpty() && current.length() + 1 + word.length() > maxLineLength) {
                lines.add(current.toString());
                current.setLength(0);
            }
            if (!current.isEmpty()) {
                current.append(' ');
            }
            current.append(word);
        }
        if (!current.isEmpty() || lines.isEmpty()) {
            lines.add(current.toString());
        }
        return lines;
    }
}
