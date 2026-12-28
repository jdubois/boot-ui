package io.github.jdubois.bootui.engine.build;

import static io.github.jdubois.bootui.engine.build.GradleDoctorRules.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/** Local data files only. Also compiled into the standalone CLI. */
final class GradleDoctorData {
    private static final String WRAPPER = "gradle/wrapper/gradle-wrapper.properties";
    private static final String PROPERTIES = "gradle.properties";
    private static final String OLD_CACHE = "org.gradle.unsafe.configuration-cache";
    private static final String CACHE = "org.gradle.configuration-cache";
    private static final Pattern DISTRIBUTION =
            Pattern.compile("(?:^|/)gradle-([0-9]{1,4}\\.[0-9]{1,4}(?:\\.[0-9]{1,4})?)-(?:bin|all)\\.zip$");
    private static final Pattern HEAP = Pattern.compile("(?i)-Xmx(\\d{1,18})([kmgt]?)");
    private static final Pattern BOOT = Pattern.compile("(\\d+\\.\\d+)(?:\\.\\d+)?(?:-(?:M|RC)\\d+|-SNAPSHOT)?");
    private static final Set<String> QUARKUS_KEYS = Set.of(
            "quarkusPluginVersion", "quarkusPlatformGroupId", "quarkusPlatformArtifactId", "quarkusPlatformVersion");

    private GradleDoctorData() {}

    static void read(GradleDoctorModel model) throws IOException {
        wrapper(model);
        for (var file : model.files.entrySet()) {
            String path = file.getKey();
            if (path.equals(PROPERTIES) || path.endsWith("/" + PROPERTIES)) {
                projectProperties(model, path, properties(file.getValue()));
            } else if (path.startsWith(".github/workflows/") && (path.endsWith(".yml") || path.endsWith(".yaml"))) {
                GradleDoctorDataWorkflow.read(model, path, file.getValue());
            }
        }
        GradleDoctorDataVerification.read(model);
        GradleDoctorDataCatalog.read(model);
    }

    static void finish(GradleDoctorModel model) throws IOException {
        GradleDoctorDataCatalog.finish(model);
        if (model.unverifiedRoot) return;
        var root = new Properties();
        try {
            root.load(new StringReader(model.files.getOrDefault(PROPERTIES, "")));
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Cannot parse local Gradle properties.");
        }
        if (model.projects > 1) {
            model.check(SPEED_004, !root.containsKey("org.gradle.parallel"), PROPERTIES, 1, "org.gradle.parallel");
            String settings =
                    model.files.containsKey("settings.gradle.kts") ? "settings.gradle.kts" : "settings.gradle";
            model.check(REACTOR_001, true, settings, 1, "include");
        }
        model.check(CACHE_005, !root.containsKey("org.gradle.caching"), PROPERTIES, 1, "org.gradle.caching");
        model.check(SPEED_102, !root.containsKey(CACHE) && !root.containsKey(OLD_CACHE), PROPERTIES, 1, CACHE);
    }

    static GradleDoctorModel.Floor floor(String bootVersion, int gradleMajor) throws IOException {
        var matcher = BOOT.matcher(bootVersion);
        if (!matcher.matches()) return null;
        var data = new Properties();
        try (var stream = GradleDoctorData.class.getResourceAsStream("/bootui-gradle-floors.properties")) {
            if (stream == null) throw new IOException("The Spring Boot requirements table is missing.");
            data.load(stream);
        }
        String line = matcher.group(1);
        String entry = data.getProperty(line + "." + gradleMajor, data.getProperty(line));
        if (entry == null) return null;
        String[] floors = entry.split(",");
        return new GradleDoctorModel.Floor(floors[0], Integer.parseInt(floors[1]));
    }

    private static void wrapper(GradleDoctorModel model) throws IOException {
        if (!model.files.containsKey(WRAPPER) && !model.wrapper) return;
        var props = properties(model.files.getOrDefault(WRAPPER, ""));
        var url = props.getOrDefault("distributionUrl", new Property("", 1));
        model.check(WRAPPER_001, url.value.isBlank(), WRAPPER, url.line, "distributionUrl");
        if (model.wrapper && !model.wrapperJar) {
            model.check(WRAPPER_001, true, "gradle/wrapper/gradle-wrapper.jar", 1, "wrapper JAR");
        }
        if (url.value.isBlank()) return;
        if (computed(model, url, WRAPPER_004, WRAPPER_101, WRAPPER_002)) return;
        var digest = props.getOrDefault("distributionSha256Sum", new Property("", 1));
        if (!computed(model, digest, WRAPPER_002)) {
            model.check(
                    WRAPPER_002, !digest.value.matches("[a-f0-9]{64}"), WRAPPER, digest.line, "distributionSha256Sum");
        }
        boolean insecure =
                url.value.regionMatches(true, 0, "http:", 0, 5) || url.value.matches("[\\w+.-]+://[^/?#]*@.*");
        model.check(WRAPPER_004, insecure, WRAPPER, url.line, "distributionUrl");
        String path = url.value.split("[?#]", 2)[0];
        model.check(WRAPPER_101, path.endsWith("-all.zip"), WRAPPER, url.line, "distributionUrl");
        var match = DISTRIBUTION.matcher(path);
        if (match.find()) {
            model.gradleVersion = match.group(1);
            model.major = Integer.parseInt(model.gradleVersion.substring(0, model.gradleVersion.indexOf('.')));
        } else {
            model.limit("The Gradle version could not be read from the wrapper distribution URL.");
        }
    }

    private static void projectProperties(GradleDoctorModel model, String file, Map<String, Property> props) {
        boolean root = PROPERTIES.equals(file);
        if (!model.unverifiedRoot) model.check(CONFIG_105, !root, file, 1, PROPERTIES);
        if (root
                && (QUARKUS_KEYS.stream().anyMatch(props::containsKey)
                        || "io.quarkus".equals(props.getOrDefault("quarkusPluginId", new Property("", 1)).value))) {
            model.quarkus = true;
        }
        model.check(CONFIG_101, false, file, 1, OLD_CACHE);
        model.check(CONFIG_104, false, file, 1, "credentials");
        props.forEach((key, property) -> {
            String value = property.value;
            if (key.startsWith(OLD_CACHE)) model.check(CONFIG_101, true, file, property.line, OLD_CACHE);
            if (key.equals("org.gradle.cache.cleanup") && model.major > 0) {
                model.check(
                        model.major >= 9 ? MODEL_101 : MODEL_103,
                        true,
                        file,
                        property.line,
                        "org.gradle.cache.cleanup");
            }
            if (!value.isBlank()) credentials(model, file, property, key.toLowerCase(Locale.ROOT));
            switch (key) {
                case CACHE + ".problems", OLD_CACHE + ".problems" ->
                    option(model, CONFIG_102, file, property, CACHE + ".problems", "warn".equalsIgnoreCase(value));
                case "org.gradle.debug" ->
                    option(model, CONFIG_103, file, property, "org.gradle.debug", "true".equalsIgnoreCase(value));
                case "org.gradle.daemon" ->
                    option(model, SPEED_101, file, property, "org.gradle.daemon", "false".equalsIgnoreCase(value));
                case "org.gradle.dependency.verification" ->
                    option(
                            model,
                            SUPPLY_005,
                            file,
                            property,
                            "org.gradle.dependency.verification",
                            "off".equalsIgnoreCase(value) || "lenient".equalsIgnoreCase(value));
                case "org.gradle.jvmargs" -> jvm(model, file, property);
                default -> {}
            }
        });
    }

    private static void credentials(GradleDoctorModel model, String file, Property property, String key) {
        boolean wrapper = key.startsWith("systemprop.gradle.wrapper");
        String label;
        if (wrapper) label = "systemProp.gradle.wrapper*";
        else if (key.endsWith("password")) label = "*password";
        else if (key.endsWith("token")) label = "*token";
        else if (key.endsWith("secretkey")) label = "*secretKey";
        else if (key.endsWith("secret")) label = "*secret";
        else return;
        if (!computed(model, property, CONFIG_104)) model.check(CONFIG_104, true, file, property.line, label);
        if (wrapper && (key.endsWith("password") || key.endsWith("token")) && !computed(model, property, WRAPPER_004)) {
            model.check(WRAPPER_004, true, file, property.line, label);
        }
    }

    private static void option(
            GradleDoctorModel model,
            GradleDoctorRules rule,
            String file,
            Property property,
            String key,
            boolean problem) {
        if (!computed(model, property, rule)) model.check(rule, problem, file, property.line, key);
    }

    private static boolean computed(GradleDoctorModel model, Property property, GradleDoctorRules... rules) {
        String value = property.value;
        if (!value.contains("${")
                && !value.startsWith("$")
                && !value.startsWith("System.getenv(")
                && !value.startsWith("providers.")) return false;
        for (var rule : rules) model.skip(rule);
        return true;
    }

    private static void jvm(GradleDoctorModel model, String file, Property property) {
        if (computed(model, property, CONFIG_106, CONFIG_107)) return;
        boolean utf8 = false;
        boolean lowHeap = false;
        for (String arg : property.value.split("\\s+")) {
            if (arg.equalsIgnoreCase("-Dfile.encoding=UTF-8")) utf8 = true;
            var match = HEAP.matcher(arg);
            if (match.matches()) {
                long size = Long.parseLong(match.group(1));
                lowHeap = switch (match.group(2).toLowerCase(Locale.ROOT)) {
                    case "k" -> size < 512 * 1024;
                    case "m" -> size < 512;
                    case "g", "t" -> size == 0;
                    default -> size < 512 * 1024 * 1024;
                };
            }
        }
        model.check(CONFIG_106, !utf8, file, property.line, "org.gradle.jvmargs -Dfile.encoding");
        model.check(CONFIG_107, lowHeap, file, property.line, "org.gradle.jvmargs -Xmx");
    }

    private record Property(String value, int line) {}

    // Delegate escapes, separators and continuations to the JDK while retaining the first physical line.
    private static Map<String, Property> properties(String text) throws IOException {
        var result = new LinkedHashMap<String, Property>();
        var parsed = new Properties();
        var reader = new BufferedReader(new StringReader(text));
        int line = 0;
        try {
            for (String part; (part = reader.readLine()) != null; ) {
                int start = ++line;
                String trimmed = part.stripLeading();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
                var entry = new StringBuilder(part);
                while (continued(part) && (part = reader.readLine()) != null) {
                    line++;
                    entry.append('\n').append(part);
                }
                parsed.clear();
                parsed.load(new StringReader(entry.toString()));
                parsed.forEach((key, value) ->
                        result.put((String) key, new Property(value.toString().strip(), start)));
                if (result.size() > 60_000) throw new IOException("Too many Gradle properties.");
            }
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Cannot parse local Gradle properties.");
        }
        return result;
    }

    private static boolean continued(String line) {
        int i = line.length();
        while (i > 0 && line.charAt(i - 1) == '\\') i--;
        return (line.length() - i) % 2 != 0;
    }
}
