package io.github.jdubois.bootui.engine.build;

import static io.github.jdubois.bootui.engine.build.GradleDoctorRules.*;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Literal entries in the default version catalog. Do not infer resolved versions from plugin code. */
final class GradleDoctorDataCatalog {
    private static final String FILE = "gradle/libs.versions.toml";
    private static final Pattern QUOTED = Pattern.compile("\"([^\"\\\\]*)\"|'([^']*)'");
    private static final Pattern FIELD = Pattern.compile("([\\w.\\-]+)\\s*=\\s*");
    private static final Pattern ALIAS = Pattern.compile("[\\w.\\-]{1,256}");

    private GradleDoctorDataCatalog() {}

    static void read(GradleDoctorModel model) throws IOException {
        if (!model.files.containsKey(FILE)) return;
        Map<String, String> versions = new HashMap<>();
        var declarations = new HashMap<String, String>();
        var plugins = new HashMap<String, String>();
        entries(model, (section, key, value, line) -> {
            switch (section) {
                case "[versions]" -> {
                    String version = literal(value);
                    if (version == null) version = version(fields(value));
                    if (version != null) versions.put(key, version);
                }
                case "[libraries]" -> declarations.put(key, value);
                case "[plugins]" -> plugins.put(key, value);
                default -> {}
            }
        });
        declarations.forEach((alias, value) -> resolve(model, versions, alias, value, false));
        plugins.forEach((alias, value) -> resolve(model, versions, alias, value, true));
    }

    // Keep the declaration line as evidence, but defer suppression until script locking facts are known.
    static void finish(GradleDoctorModel model) throws IOException {
        if (!model.files.containsKey(FILE)) return;
        entries(model, (section, key, value, line) -> {
            boolean library = section.equals("[libraries]");
            String alias = normalize(key);
            String version;
            if (library) {
                String coordinate = model.libraries.get(alias);
                if (coordinate == null) return;
                String[] parts = coordinate.split(":", 3);
                if (parts.length < 3) return;
                version = parts[2];
            } else if (section.equals("[plugins]")) {
                version = model.versions.get(alias);
            } else return;
            if (version == null) return;
            boolean floating = GradleDoctorScript.floating(version);
            if (floating && model.crossProjectLocking) {
                model.skip(MODEL_002);
                return;
            }
            model.check(
                    MODEL_002,
                    floating && (model.projectScripts.isEmpty() || model.lockedProjects < model.projectScripts.size()),
                    FILE,
                    line,
                    library ? "library version" : "plugin version");
            if (library && model.locking)
                model.check(SUPPLY_007, version.endsWith("-SNAPSHOT"), FILE, line, "library version");
        });
    }

    private static void resolve(
            GradleDoctorModel model, Map<String, String> versions, String key, String value, boolean plugin) {
        String shorthand = literal(value);
        String id;
        String version;
        if (shorthand != null) {
            int split = shorthand.lastIndexOf(':');
            id = split < 0 ? null : shorthand.substring(0, split);
            version = split < 0 ? null : shorthand.substring(split + 1);
        } else {
            var fields = fields(value);
            id = fields.get(plugin ? "id" : "module");
            if (!plugin && id == null && fields.containsKey("group") && fields.containsKey("name")) {
                id = fields.get("group") + ":" + fields.get("name");
            }
            version = fields.containsKey("version.ref") ? versions.get(fields.get("version.ref")) : version(fields);
            if (version == null && fields.containsKey("version.ref")) model.skip(MODEL_002);
        }
        if (id == null || id.contains("$") || (!plugin && !id.contains(":"))) {
            model.skip(MODEL_002);
            return;
        }
        if (version != null && version.contains("$")) {
            model.skip(MODEL_002);
            version = null;
        }
        String alias = normalize(key);
        if (plugin) {
            model.aliases.put(alias, id);
            if (version != null) model.versions.put(alias, version);
        } else {
            model.libraries.put(alias, version == null ? id : id + ":" + version);
        }
    }

    private static String normalize(String key) {
        return key.replace('-', '.').replace('_', '.');
    }

    private static String version(Map<String, String> fields) {
        return fields.getOrDefault(
                "version", fields.getOrDefault("strictly", fields.getOrDefault("require", fields.get("prefer"))));
    }

    private static String literal(String value) {
        var match = QUOTED.matcher(value);
        if (value.length() > 1024 || !match.matches()) return null;
        return match.group(1) != null ? match.group(1) : match.group(2);
    }

    private static Map<String, String> fields(String value) {
        if (!value.startsWith("{") || !value.endsWith("}")) return Map.of();
        var fields = new HashMap<String, String>();
        var field = FIELD.matcher(value);
        var quoted = QUOTED.matcher(value);
        int i = 1;
        boolean nested = false;
        while (i < value.length() - 1) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || c == ',') {
                i++;
                continue;
            }
            if (nested && c == '}') {
                nested = false;
                i++;
                continue;
            }
            if (!field.region(i, value.length()).lookingAt()) return Map.of();
            String key = field.group(1);
            i = field.end();
            if (!nested && key.equals("version") && value.charAt(i) == '{') {
                nested = true;
                i++;
                continue;
            }
            if (!quoted.region(i, value.length()).lookingAt() || quoted.end() - i > 1024) return Map.of();
            String text = quoted.group(1) != null ? quoted.group(1) : quoted.group(2);
            fields.put(nested && key.equals("ref") ? "version.ref" : key, text);
            i = quoted.end();
        }
        return fields;
    }

    @FunctionalInterface
    private interface Entry {
        void accept(String section, String key, String value, int line);
    }

    private static void entries(GradleDoctorModel model, Entry entry) throws IOException {
        String section = "";
        int line = 0;
        int count = 0;
        var lines = model.files.get(FILE).lines().iterator();
        while (lines.hasNext()) {
            line++;
            String text = uncomment(lines.next()).strip();
            if (text.startsWith("[")) {
                section = text;
                continue;
            }
            int separator = text.indexOf('=');
            if (separator < 1) continue;
            if (++count > 60_000) throw new IOException("Too many Gradle catalog entries.");
            String key = text.substring(0, separator).strip();
            if (key.startsWith("\"") || key.startsWith("'")) key = literal(key);
            if (key == null || !ALIAS.matcher(key).matches()) {
                model.skip(MODEL_002);
                continue;
            }
            String value = text.substring(separator + 1).strip();
            if (value.startsWith("\"\"\"") || value.startsWith("'''")) {
                model.skip(MODEL_002);
                return;
            }
            entry.accept(section, key, value, line);
        }
    }

    private static String uncomment(String raw) {
        char quote = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote == '"' && c == '\\') i++;
            else if (quote != 0 && c == quote) quote = 0;
            else if (quote == 0 && (c == '"' || c == '\'')) quote = c;
            else if (quote == 0 && c == '#') return raw.substring(0, i);
        }
        return raw;
    }
}
