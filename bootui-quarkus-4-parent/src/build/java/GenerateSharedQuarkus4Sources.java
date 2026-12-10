import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Generates {@code bootui-quarkus-4} and {@code bootui-quarkus-4-deployment} sources for the
 * explicit allowlist of classes that are byte-for-byte identical to Quarkus 3 modulo the root
 * package name ({@code io.github.jdubois.bootui.quarkus} -> {@code io.github.jdubois.bootui.quarkus4}).
 *
 * <p>Fails closed if a listed file is missing in Quarkus 3, also exists as a manual override in
 * Quarkus 4, or directly references {@code LaunchMode.NORMAL}, {@code ImageMode}, or
 * {@code BootUiNativeActivation} outside {@code QuarkusActivation}.</p>
 */
public final class GenerateSharedQuarkus4Sources {

    private static final Pattern FORBIDDEN_ACTIVATION_TOKEN =
            Pattern.compile("\\b(?:LaunchMode\\s*\\.\\s*NORMAL|ImageMode|BootUiNativeActivation)\\b");

    private GenerateSharedQuarkus4Sources() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 4) {
            throw new IllegalArgumentException(
                    "Usage: GenerateSharedQuarkus4Sources <manifest> <q3Root> <q4OverrideRoot> <generatedRoot>");
        }
        Path manifest = Path.of(args[0]);
        Path q3Root = Path.of(args[1]);
        Path q4OverrideRoot = Path.of(args[2]);
        Path generatedRoot = Path.of(args[3]);

        List<String> entries = readManifest(manifest);
        cleanDirectory(generatedRoot);
        for (String relative : entries) {
            Path source = q3Root.resolve(relative).normalize();
            if (!source.startsWith(q3Root.normalize()) || !Files.isRegularFile(source)) {
                throw new IllegalStateException("Shared Quarkus source missing: " + source);
            }
            Path override = q4OverrideRoot.resolve(relative).normalize();
            if (Files.exists(override)) {
                throw new IllegalStateException(
                        "Shared Quarkus source also exists as a Quarkus 4 override (remove from manifest or delete duplicate): "
                                + override);
            }
            String content = Files.readString(source, StandardCharsets.UTF_8);
            verifyDarknessBoundary(relative, content);
            String rewritten = content.replace("io.github.jdubois.bootui.quarkus", "io.github.jdubois.bootui.quarkus4");
            Path target = generatedRoot.resolve(relative).normalize();
            Files.createDirectories(target.getParent());
            Files.writeString(target, rewritten, StandardCharsets.UTF_8);
        }
    }

    static List<String> readManifest(Path manifest) throws IOException {
        Set<String> unique = new LinkedHashSet<>();
        String previous = null;
        for (String raw : Files.readAllLines(manifest, StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (!line.endsWith(".java") || line.contains("..") || line.startsWith("/")) {
                throw new IllegalStateException("Invalid shared Quarkus source entry: " + line);
            }
            if (!unique.add(line)) {
                throw new IllegalStateException("Duplicate shared Quarkus source entry: " + line);
            }
            if (previous != null && previous.compareTo(line) > 0) {
                throw new IllegalStateException(
                        "Shared Quarkus manifest must stay sorted (" + previous + " > " + line + ")");
            }
            previous = line;
        }
        if (unique.isEmpty()) {
            throw new IllegalStateException("Shared Quarkus manifest is empty: " + manifest);
        }
        return new ArrayList<>(unique);
    }

    static void verifyDarknessBoundary(String relative, String javaSource) {
        String codeOnly = stripCommentsAndStrings(javaSource);
        var matcher = FORBIDDEN_ACTIVATION_TOKEN.matcher(codeOnly);
        if (matcher.find()) {
            throw new IllegalStateException("Shared Quarkus source "
                    + relative
                    + " references '"
                    + matcher.group()
                    + "' directly; route activation checks through QuarkusActivation or keep a Quarkus 4 override.");
        }
    }

    static String stripCommentsAndStrings(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    if (source.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i = Math.min(n, i + 2);
            } else if (c == '"' && i + 2 < n && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                out.append("\"\"");
                i += 3;
                while (i + 2 < n
                        && !(source.charAt(i) == '"' && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"')) {
                    if (source.charAt(i) == '\\') {
                        i = Math.min(n, i + 2);
                    } else {
                        if (source.charAt(i) == '\n') {
                            out.append('\n');
                        }
                        i++;
                    }
                }
                i = Math.min(n, i + 3);
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(quote);
                i++;
                while (i < n && source.charAt(i) != quote) {
                    if (source.charAt(i) == '\\') {
                        i = Math.min(n, i + 2);
                    } else {
                        i++;
                    }
                }
                out.append(quote);
                i = Math.min(n, i + 1);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static void cleanDirectory(Path dir) throws IOException {
        if (Files.exists(dir)) {
            try (var walk = Files.walk(dir)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
        Files.createDirectories(dir);
    }
}
