package io.github.jdubois.bootui.quarkus4;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Verifies that every shared Quarkus 3 -> Quarkus 4 source file in {@code shared-quarkus-sources.txt}
 * exists only in Quarkus 3 (no silent override collision) and never bypasses {@link QuarkusActivation}
 * with direct {@code LaunchMode.NORMAL}, {@code ImageMode}, or {@code BootUiNativeActivation} checks.
 */
class SharedQuarkus4SourcesGuardTest {

    private static final Pattern FORBIDDEN_ACTIVATION_TOKEN =
            Pattern.compile("\\b(?:LaunchMode\\s*\\.\\s*NORMAL|ImageMode|BootUiNativeActivation)\\b");

    @Test
    void sharedSourcesExistWithoutOverridesAndNeverBypassQuarkusActivation() throws Exception {
        Path moduleDir = Path.of("").toAbsolutePath();
        Path manifest = moduleDir.resolve("shared-quarkus-sources.txt");
        Path q3Root = moduleDir.resolve("../bootui-quarkus/src/main/java/io/github/jdubois/bootui/quarkus");
        Path q4Root = moduleDir.resolve("src/main/java/io/github/jdubois/bootui/quarkus4");

        List<String> entries = Files.readAllLines(manifest, StandardCharsets.UTF_8).stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
        assertThat(entries).isNotEmpty().isSorted();

        for (String relative : entries) {
            Path source = q3Root.resolve(relative);
            assertThat(source).isRegularFile();
            assertThat(q4Root.resolve(relative)).doesNotExist();

            String raw = Files.readString(source, StandardCharsets.UTF_8);
            // Strip line/block comments before scanning for activation tokens
            String stripped = raw.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//.*", "");
            assertThat(FORBIDDEN_ACTIVATION_TOKEN.matcher(stripped).find())
                    .as("Shared file %s must route activation checks through QuarkusActivation", relative)
                    .isFalse();
        }
    }
}
