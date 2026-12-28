package io.github.jdubois.bootui.conformance;

import io.github.jdubois.bootui.engine.build.BuildService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** A real checkout for adapter tests, isolated from the reactor and the developer's environment. */
public final class GradleBuildFixture {
    private GradleBuildFixture() {}

    public static BuildService create(Path root, String buildFile) throws IOException {
        Files.createDirectory(root.resolve(".git"));
        Files.writeString(root.resolve("gradle.properties"), "fixturePassword=fixture-property-not-for-display\n");
        Files.writeString(root.resolve(buildFile), """
                plugins { id("java") }
                repositories {
                    maven {
                        url = uri("https://example.invalid/repository")
                        credentials { password = "fixture-password-not-for-display" }
                    }
                }
                """);
        return new BuildService(root, Map.of());
    }
}
