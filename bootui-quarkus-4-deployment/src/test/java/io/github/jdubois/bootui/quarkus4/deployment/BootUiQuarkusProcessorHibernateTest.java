package io.github.jdubois.bootui.quarkus4.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import io.quarkus.maven.dependency.ResolvedDependency;
import io.quarkus.maven.dependency.ResolvedDependencyBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BootUiQuarkusProcessorHibernateTest {
    @TempDir
    Path tempDir;

    @Test
    void onlyResolvedPanacheExtensionProvesPlatformTransformation() {
        for (String artifact : List.of("quarkus-hibernate-orm-panache", "quarkus-hibernate-orm-panache-kotlin")) {
            assertThat(BootUiQuarkusProcessor.hasPanacheExtension(List.of(dependency(artifact, true))))
                    .isTrue();
            assertThat(BootUiQuarkusProcessor.hasPanacheExtension(List.of(dependency(artifact, false))))
                    .isFalse();
        }
        assertThat(BootUiQuarkusProcessor.hasPanacheExtension(List.of(dependency("quarkus-hibernate-orm", true))))
                .isFalse();
        assertThat(BootUiQuarkusProcessor.hasPanacheExtension(List.of())).isFalse();
    }

    @Test
    void runtimeDependencyInventoryExcludesWorkspaceModules() {
        ResolvedDependency workspaceModule = ResolvedDependencyBuilder.newInstance()
                .setGroupId("com.example")
                .setArtifactId("local-module")
                .setVersion("1.0.0-SNAPSHOT")
                .setWorkspaceModule()
                .build();
        ResolvedDependency thirdParty = dependency("quarkus-core", false);
        java.util.Set<String> coordinates = new java.util.LinkedHashSet<>();

        int skipped =
                BootUiQuarkusProcessor.collectRuntimeDependencies(List.of(workspaceModule, thirdParty), coordinates);

        assertThat(skipped).isZero();
        assertThat(coordinates).containsExactly("io.quarkus:quarkus-core:3.33.3.1");
    }

    @Test
    void capturesLocalLicenseFromResolvedRuntimeJarAndMarksMissingPathsIncomplete() throws Exception {
        Path jar = tempDir.resolve("widget-1.0.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Bundle-License", "MIT");
        try (JarOutputStream ignored = new JarOutputStream(Files.newOutputStream(jar), manifest)) {}
        ResolvedDependency widget = ResolvedDependencyBuilder.newInstance()
                .setGroupId("org.acme")
                .setArtifactId("widget")
                .setVersion("1.0")
                .setResolvedPath(jar)
                .build();
        ResolvedDependency missing = ResolvedDependencyBuilder.newInstance()
                .setGroupId("org.acme")
                .setArtifactId("missing")
                .setVersion("1.0")
                .setResolvedPath(tempDir.resolve("missing.jar"))
                .build();

        var captured = BootUiQuarkusProcessor.collectRuntimeLicenses(
                List.of(widget, missing), Set.of("org.acme:widget:1.0", "org.acme:missing:1.0"));

        assertThat(captured.entries().get("org.acme:widget:1.0").entries())
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.spdxId()).isEqualTo("MIT");
                    assertThat(entry.source()).isEqualTo("JAR manifest");
                });
        assertThat(captured.entries().get("org.acme:missing:1.0").incomplete()).isTrue();
    }

    @Test
    void capturesMatchingAdjacentPomFromResolvedRuntimeJar() throws Exception {
        Path jar = tempDir.resolve("opentelemetry-api-1.0.jar");
        try (JarOutputStream ignored = new JarOutputStream(Files.newOutputStream(jar))) {}
        Files.writeString(jar.resolveSibling("opentelemetry-api-1.0.pom"), """
                <project><groupId>io.opentelemetry</groupId><artifactId>opentelemetry-api</artifactId>
                  <version>1.0</version>
                  <licenses><license><name>The Apache License, Version 2.0</name></license></licenses>
                </project>
                """);
        ResolvedDependency dependency = ResolvedDependencyBuilder.newInstance()
                .setGroupId("io.opentelemetry")
                .setArtifactId("opentelemetry-api")
                .setVersion("1.0")
                .setResolvedPath(jar)
                .build();

        var captured = BootUiQuarkusProcessor.collectRuntimeLicenses(
                List.of(dependency), Set.of("io.opentelemetry:opentelemetry-api:1.0"));

        assertThat(captured.entries()
                        .get("io.opentelemetry:opentelemetry-api:1.0")
                        .entries())
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.spdxId()).isEqualTo("Apache-2.0");
                    assertThat(entry.source()).isEqualTo("Adjacent Maven POM");
                });
    }

    private static ResolvedDependency dependency(String artifact, boolean extension) {
        ResolvedDependencyBuilder builder = ResolvedDependencyBuilder.newInstance()
                .setGroupId("io.quarkus")
                .setArtifactId(artifact)
                .setVersion("3.33.3.1");
        if (extension) builder.setRuntimeExtensionArtifact();
        return builder.build();
    }
}
