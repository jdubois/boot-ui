package io.github.jdubois.bootui.engine.build;

import static io.github.jdubois.bootui.engine.build.GradleDoctorRules.*;

import java.util.regex.Pattern;

/** Heuristic GitHub Actions checks, restricted to literal action references and Gradle run commands. */
final class GradleDoctorDataWorkflow {
    private static final Pattern STEP = Pattern.compile("(?:-\\s+)?(uses|cache|run):\\s+(.*)");
    private static final Pattern SETUP = Pattern.compile("gradle/actions/setup-gradle@v([0-9]{1,4})(?:\\.\\d+){0,2}");
    private static final Pattern COMMAND =
            Pattern.compile("(?i)^(?:(?:bash|sh|call|&)\\s+)?(?:\\.[/\\\\])?gradle(w)?(?:\\.bat)?(?:\\s+|$)");
    private static final Pattern PUBLISH = Pattern.compile(":?(?:[\\w.-]+:)*+publish");
    private static final Pattern COMMENT = Pattern.compile("\\s#");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*+\"|'[^']*+'");

    private GradleDoctorDataWorkflow() {}

    private enum Validation {
        NONE,
        UNKNOWN,
        ENABLED
    }

    // A step's condition and inputs can appear before or after its uses: line.
    private static final class Step {
        Validation validation = Validation.NONE;
        boolean setup;
        boolean disabled;
        boolean conditional;
        String validateWrappers = "true";

        Validation effective() {
            if (disabled || setup && validateWrappers.equals("false")) return Validation.NONE;
            if (validation != Validation.NONE && (conditional || setup && !validateWrappers.equals("true")))
                return Validation.UNKNOWN;
            return validation;
        }
    }

    static void read(GradleDoctorModel model, String file, String content) {
        boolean validation = false;
        boolean cached = false;
        boolean unknownValidation = false;
        int blockIndent = -1;
        int line = 0;
        int commandLine = 0;
        Step action = new Step();
        var pending = new StringBuilder();
        var lines = content.lines().iterator();
        while (lines.hasNext()) {
            String raw = lines.next();
            line++;
            String text = raw.stripLeading();
            if (text.isBlank() || text.startsWith("#")) continue;
            int indent = raw.length() - text.length();
            if (indent <= blockIndent) {
                blockIndent = -1;
                pending.setLength(0);
            }
            String value = COMMENT.split(text, 2)[0].strip();
            if (blockIndent < 0) {
                if (value.equals("steps:")) {
                    action = new Step();
                    validation = false;
                    unknownValidation = false;
                    cached = false;
                }
                if (value.startsWith("- ")) {
                    validation |= action.effective() == Validation.ENABLED;
                    unknownValidation |= action.effective() == Validation.UNKNOWN;
                    action = new Step();
                }
                String field = value.startsWith("- ") ? value.substring(2).stripLeading() : value;
                if (field.startsWith("if:")) {
                    String condition = unquote(field.substring(3).strip());
                    action.disabled = condition.equalsIgnoreCase("false");
                    action.conditional = !condition.equalsIgnoreCase("true");
                } else if (field.startsWith("validate-wrappers:")) {
                    action.validateWrappers = unquote(
                            field.substring("validate-wrappers:".length()).strip());
                } else if (field.startsWith("with:") && field.contains("validate-wrappers")) {
                    action.validateWrappers = "unknown";
                }
                var step = STEP.matcher(value);
                if (!step.matches()) continue;
                value = unquote(step.group(2));
                if (step.group(1).equals("uses")) {
                    if (value.startsWith("gradle/actions/setup-gradle@")) {
                        var version = SETUP.matcher(value);
                        action.setup = true;
                        cached = true;
                        if (!version.matches()) action.validation = Validation.UNKNOWN;
                        else if (Integer.parseInt(version.group(1)) >= 4) action.validation = Validation.ENABLED;
                    } else if (value.startsWith("gradle/actions/wrapper-validation@")
                            || value.startsWith("gradle/wrapper-validation-action@")) {
                        action.validation = Validation.ENABLED;
                    } else if (value.startsWith("actions/cache@")
                            || value.startsWith("actions/cache/restore@")
                            || value.startsWith("gradle/gradle-build-action@")) {
                        cached = true;
                    }
                    continue;
                }
                if (step.group(1).equals("cache")) {
                    cached |= value.equals("gradle");
                    continue;
                }
                if (value.matches("[|>][-+]?")) {
                    blockIndent = indent + (text.startsWith("- ") ? 2 : 0);
                    continue;
                }
            }
            if (pending.isEmpty()) commandLine = line;
            if (value.endsWith("\\")) {
                pending.append(value, 0, value.length() - 1).append(' ');
                continue;
            }
            String command = pending.append(value).toString();
            pending.setLength(0);
            var match = COMMAND.matcher(command);
            if (!match.find()) continue;
            if (match.group(1) != null) {
                if (unknownValidation && !validation) {
                    model.skip(WRAPPER_003);
                    model.limit("The setup-gradle action version could not be determined.");
                } else {
                    model.check(WRAPPER_003, !validation, file, commandLine, "gradlew");
                }
            }
            boolean publish = false;
            boolean cache = cached;
            String arguments = QUOTED.matcher(command.substring(match.end())).replaceAll(" ");
            for (String token : arguments.split("\\s+")) {
                if (token.equals("&&") || token.equals("||") || token.equals(";") || token.equals("|")) break;
                if (model.major > 0 && (token.equals("-b") || token.equals("-c"))) {
                    model.check(
                            model.major >= 9 ? MODEL_101 : MODEL_103,
                            true,
                            file,
                            commandLine,
                            token.equals("-b") ? "gradle -b" : "gradle -c");
                }
                if (token.equals("--build-cache")) cache = true;
                if (token.equals("--no-build-cache")) cache = false;
                publish |= PUBLISH.matcher(token).matches();
            }
            if (publish) model.check(CACHE_103, cache, file, commandLine, "publish");
        }
    }

    private static String unquote(String value) {
        if (value.length() >= 2
                && (value.startsWith("\"") || value.startsWith("'"))
                && value.charAt(0) == value.charAt(value.length() - 1)) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
