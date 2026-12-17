package io.github.jdubois.bootui.autoconfigure.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.core.dto.DependencyAssessmentDto;
import io.github.jdubois.bootui.core.dto.DependencyCoverageDto;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.core.dto.DependencyLicenseDto;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.javaagent.AgentJars;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyInventory;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyProvider;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyReports;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.reactive.config.EnableWebFlux;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class DependencyCatalogTests {

    @TempDir
    Path tempDir;

    // -----------------------------------------------------------------------------------------------
    // Coordinate resolution
    // -----------------------------------------------------------------------------------------------

    @Test
    void discoversMavenCoordinatesFromJavaClassPathJarsWithoutPomProperties() {
        List<DependencyDto> dependencies = withClassPath(
                emptyResolver(),
                "/home/user/.m2/repository/org/apache/tomcat/embed/tomcat-embed-core/11.0.21/tomcat-embed-core-11.0.21.jar",
                "/home/user/.m2/repository/org/postgresql/postgresql/42.7.10/postgresql-42.7.10.jar");

        assertThat(dependencies)
                .extracting(DependencyDto::packageName, DependencyDto::version)
                .contains(
                        tuple("org.apache.tomcat.embed:tomcat-embed-core", "11.0.21"),
                        tuple("org.postgresql:postgresql", "42.7.10"));
    }

    @Test
    void discoversCoordinatesFromAnAdjacentPomInANonstandardRepositoryPath() throws Exception {
        Path versionDirectory = tempDir.resolve("custom-cache/acme-widget/2.1.0");
        Files.createDirectories(versionDirectory);
        Path jar = Files.createFile(versionDirectory.resolve("acme-widget-2.1.0.jar"));
        Files.writeString(versionDirectory.resolve("acme-widget-2.1.0.pom"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme.libs</groupId>
                  <artifactId>acme-widget</artifactId>
                  <version>2.1.0</version>
                </project>
                """);

        List<DependencyDto> dependencies = withClassPath(emptyResolver(), jar.toString());

        assertThat(dependencies)
                .extracting(DependencyDto::packageName, DependencyDto::version, DependencyDto::source)
                .containsExactly(tuple("com.acme.libs:acme-widget", "2.1.0", "Adjacent Maven POM"));
    }

    @Test
    void doesNotInventAGroupIdForANonstandardPathWithoutMavenMetadata() throws Exception {
        Path versionDirectory = tempDir.resolve("custom-cache/acme-widget/2.1.0");
        Files.createDirectories(versionDirectory);
        Path jar = Files.createFile(versionDirectory.resolve("acme-widget-2.1.0.jar"));

        assertThat(withClassPath(emptyResolver(), jar.toString())).isEmpty();
    }

    @Test
    void skipsUnreadableMavenMetadataWithoutDiscardingReadableEntries() {
        Resource readable = new ByteArrayResource(
                "groupId=com.acme\nartifactId=widget\nversion=1.2.3\n".getBytes(StandardCharsets.UTF_8));
        Resource unreadable = failingResource("unreadable pom.properties");
        ResourcePatternResolver resolver =
                patternResolver(Map.of("classpath*:META-INF/maven/*/*/pom.properties", List.of(readable, unreadable)));

        List<DependencyDto> dependencies = new DependencyCatalog(resolver).dependencies();

        assertThat(dependencies)
                .extracting(DependencyDto::packageName, DependencyDto::version)
                .contains(tuple("com.acme:widget", "1.2.3"));
    }

    @Test
    void rejectsJarNamesWhoseVersionOnlySharesAStringPrefix() throws Exception {
        Path versionDirectory = tempDir.resolve("repository/org/example/widget/1.0");
        Files.createDirectories(versionDirectory);
        Path wrongVersionJar = Files.createFile(versionDirectory.resolve("widget-1.0.1.jar"));

        assertThat(withClassPath(emptyResolver(), wrongVersionJar.toString())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void discoversGradleCacheCoordinatesFromActiveLoader(boolean shortenedHash) throws Exception {
        Path jar = gradleJar(tempDir, "com.acme", "widget", "1.2.3", shortenedHash, Map.of());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            assertThat(loader.loadClass(GradleCacheMarker.class.getName())
                            .getMethod("identity")
                            .invoke(null))
                    .isEqualTo("gradle-cache-marker");
            DependencyProvider provider = DependencyCatalog.forApplication(List::of, loader);
            DependencyInventory loaderOnly = withClassPathInventory(provider, "");
            DependencyInventory alsoOnClassPath = withClassPathInventory(provider, jar.toString());

            assertThat(loaderOnly.dependencies())
                    .extracting(DependencyDto::packageName, DependencyDto::version, DependencyDto::source)
                    .containsExactly(tuple("com.acme:widget", "1.2.3", "Gradle module cache"));
            assertThat(loaderOnly.coverage()).isEqualTo(DependencyCoverageDto.of(1, 0, List.of()));
            assertThat(loaderOnly.dependencies().get(0).assessment()).isEqualTo(DependencyAssessmentDto.unknown());
            assertThat(loaderOnly.dependencies().get(0).vulnerabilities()).isEmpty();
            assertThat(alsoOnClassPath).isEqualTo(loaderOnly);
        }
    }

    @Test
    void gradleCacheFallbackPreservesAuthoritativeSourcesAndRejectsEmbeddedDescriptorGuesses() throws Exception {
        Path jar = gradleJar(tempDir, "com.acme", "widget", "1.2.3", false, Map.of());
        var sbom = sbomResolver("""
                {"components":[{"purl":"pkg:maven/another.group/widget@1.2.3"}]}
                """);
        assertThat(withClassPath(sbom, jar.toString()))
                .extracting(DependencyDto::packageName, DependencyDto::source)
                .containsExactly(tuple("another.group:widget", "CycloneDX SBOM"));

        for (byte[] descriptor : List.of(WIDGET_DESCRIPTOR, "invalid descriptor".getBytes(StandardCharsets.UTF_8))) {
            Path described = gradleJar(
                    tempDir.resolve(Integer.toString(descriptor.length)),
                    "untrusted.group",
                    "widget",
                    "1.2.3",
                    false,
                    Map.of("META-INF/maven/com.acme/widget/pom.properties", descriptor));
            assertThat(withClassPath(emptyResolver(), described.toString())).isEmpty();
            if (descriptor == WIDGET_DESCRIPTOR) {
                try (URLClassLoader loader =
                        new URLClassLoader(new URL[] {described.toUri().toURL()}, null)) {
                    var resolver = new PathMatchingResourcePatternResolver(loader);
                    resolver.setUseCaches(false);
                    assertThat(withClassPath(resolver, described.toString()))
                            .extracting(DependencyDto::packageName, DependencyDto::source)
                            .containsExactly(tuple("com.acme:widget", "Maven metadata"));
                }
            }
        }
    }

    @Test
    void gradleCacheIdentityPreventsExcludedSbomRescueFromInventingAnotherGroup() throws Exception {
        byte[] sbom = """
                {"components":[
                  {"purl":"pkg:maven/packaging.group/widget@1.2.3","scope":"excluded"},
                  {"purl":"pkg:maven/packaging.group/unrelated@2.0","scope":"excluded"}
                ]}
                """.getBytes(StandardCharsets.UTF_8);
        Path jar = gradleJar(
                tempDir, "runtime.group", "widget", "1.2.3", false, Map.of("META-INF/sbom/application.cdx.json", sbom));
        Path unrelated = plainJar("unrelated-2.0.jar");
        var connection = (JarURLConnection)
                URI.create("jar:" + jar.toUri() + "!/").toURL().openConnection();
        // Spring's SBOM resource read caches this JAR separately from the class loader.
        try (JarFile cachedJar = connection.getJarFile();
                URLClassLoader loader = new URLClassLoader(
                        new URL[] {jar.toUri().toURL(), unrelated.toUri().toURL()}, null)) {
            Class<?> marker = loader.loadClass(GradleCacheMarker.class.getName());
            assertThat(marker.getClassLoader()).isSameAs(loader);
            assertThat(marker.getMethod("identity").invoke(null)).isEqualTo("gradle-cache-marker");
            DependencyInventory inventory =
                    withClassPathInventory(DependencyCatalog.forApplication(List::of, loader), "");

            assertThat(inventory.dependencies())
                    .filteredOn(dependency -> dependency.packageName().equals("runtime.group:widget"))
                    .singleElement()
                    .satisfies(dependency -> {
                        assertThat(dependency.source()).isEqualTo("Gradle module cache");
                        assertThat(dependency.assessment()).isEqualTo(DependencyAssessmentDto.unknown());
                        assertThat(dependency.vulnerabilities()).isEmpty();
                    });
            assertThat(inventory.dependencies())
                    .extracting(DependencyDto::packageName, DependencyDto::source)
                    .containsExactly(
                            tuple("packaging.group:unrelated", "CycloneDX SBOM"),
                            tuple("runtime.group:widget", "Gradle module cache"));
            assertThat(DependencyReports.scanCandidates(inventory.dependencies(), 500))
                    .extracting(DependencyDto::packageName, DependencyDto::version)
                    .containsExactly(tuple("packaging.group:unrelated", "2.0"), tuple("runtime.group:widget", "1.2.3"));
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(2, 0, List.of()));
        }
        Files.delete(jar);
    }

    @Test
    void rejectsMisleadingGradleCachePathsWithoutDroppingARealDependency() throws Exception {
        Path real = gradleJar(tempDir, "com.acme", "widget", "1.2.3", false, Map.of());
        String hash = real.getParent().getFileName().toString();
        List<String> invalidSuffixes = List.of(
                "custom-cache/com.acme/widget/1.2.3/" + hash + "/widget-1.2.3.jar",
                "modules-2/files-2.0/com.acme/widget/1.2.3/" + hash + "/widget-1.2.3.jar",
                "modules-2/files-2.1/com/acme/widget/1.2.3/" + hash + "/widget-1.2.3.jar",
                "modules-2/files-2.1/com..acme/widget/1.2.3/" + hash + "/widget-1.2.3.jar",
                "modules-2/files-2.1/com acme/widget/1.2.3/" + hash + "/widget-1.2.3.jar",
                "modules-2/files-2.1/com.acme/widget/${version}/" + hash + "/widget-${version}.jar",
                "modules-2/files-2.1/com.acme/widget/1.2.3/not-a-hash/widget-1.2.3.jar",
                "modules-2/files-2.1/com.acme/widget/1.2.3/0" + hash + "/widget-1.2.3.jar",
                "modules-2/files-2.1/com.acme/widget/1.2.3/" + "a".repeat(41) + "/widget-1.2.3.jar",
                "modules-2/files-2.1/com.acme/widget/1.2.3/" + hash + "/widget-1.2.30.jar",
                "modules-2/files-2.1/com.acme/widget/1.2.3/" + hash + "/widget-1.2.3-linux.jar");
        for (int i = 0; i < invalidSuffixes.size(); i++) {
            Path invalid = tempDir.resolve("negative-" + i).resolve(invalidSuffixes.get(i));
            Files.createDirectories(invalid.getParent());
            Files.copy(real, invalid);
            assertThat(withClassPath(emptyResolver(), invalid.toString()))
                    .as("unrecognized cache suffix %s", invalidSuffixes.get(i))
                    .isEmpty();
        }
        Path corrupt = tempDir.resolve("modules-2/files-2.1/com.acme/corrupt/1.0/abcdef/corrupt-1.0.jar");
        Files.createDirectories(corrupt.getParent());
        Files.writeString(corrupt, "not a ZIP");
        DependencyInventory inventory = withClassPathInventory(emptyResolver(), real.toString(), corrupt.toString());
        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName)
                .containsExactly("com.acme:widget");
        assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(2, 1, List.of("corrupt-1.0.jar")));
    }

    @Test
    void rejectsGradleCacheSymlinkIdentityChangesAndShadowedArchives() throws Exception {
        Path real = gradleJar(tempDir, "com.acme", "widget", "1.2.3", false, Map.of());
        Path misleading = tempDir.resolve("alias/modules-2/files-2.1/another.group/widget/1.2.3")
                .resolve(real.getParent().getFileName())
                .resolve(real.getFileName());
        Files.createDirectories(misleading.getParent());
        Files.createSymbolicLink(misleading, real);
        assertThat(withClassPath(emptyResolver(), misleading.toString())).isEmpty();

        Path arbitrary = tempDir.resolve("arbitrary.jar");
        Files.copy(real, arbitrary);
        Path cacheShaped = tempDir.resolve("alias/modules-2/files-2.1/com.acme/widget/1.2.3/abcdef/widget-1.2.3.jar");
        Files.createDirectories(cacheShaped.getParent());
        Files.createSymbolicLink(cacheShaped, arbitrary);
        assertThat(withClassPath(emptyResolver(), cacheShaped.toString())).isEmpty();

        Path alias = tempDir.resolve("root-alias");
        Files.createSymbolicLink(alias, tempDir.toRealPath());
        Path aliased = alias.resolve("modules-2/files-2.1/com.acme/widget/1.2.3")
                .resolve(real.getParent().getFileName())
                .resolve(real.getFileName());
        assertThat(withClassPath(emptyResolver(), aliased.toString()))
                .extracting(DependencyDto::packageName)
                .containsExactly("com.acme:widget");

        Path other = gradleJar(tempDir.resolve("other"), "another.group", "widget", "1.2.3", false, Map.of());
        DependencyInventory shadowed = withClassPathInventory(emptyResolver(), real.toString(), other.toString());
        assertThat(shadowed.dependencies()).isEmpty();
        assertThat(shadowed.coverage()).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("widget-1.2.3.jar")));
    }

    @Test
    void rejectsBundledGradleArchivesAndDoesNotInterpretManifestDisplayValuesAsCoordinates() throws Exception {
        Path bundled = gradleJar(
                tempDir, "com.acme", "widget", "1.2.3", false, Map.of("lib/embedded.jar", new byte[] {1, 2, 3}));
        assertThat(withClassPath(emptyResolver(), bundled.toString())).isEmpty();
        Path manifestOnly = writeJar(
                tempDir.resolve("display-1.0.jar"),
                manifest(Map.of(
                        "Implementation-Title", "display",
                        "Implementation-Version", "1.0",
                        "Implementation-Vendor-Id", "com.acme")),
                List.of(GradleCacheMarker.class.getName().replace('.', '/') + ".class"));
        assertThat(withClassPath(emptyResolver(), manifestOnly.toString())).isEmpty();
        Path jarmode = gradleJar(
                tempDir.resolve("jarmode"),
                "org.springframework.boot",
                DependencyCatalog.JARMODE_TOOLS_ARTIFACT_ID,
                "4.2.0",
                false,
                Map.of());
        DependencyInventory inventory = withClassPathInventory(emptyResolver(), jarmode.toString());
        assertThat(inventory.dependencies()).isEmpty();
        assertThat(inventory.coverage().unidentifiedArchives()).containsExactly("spring-boot-jarmode-tools-4.2.0.jar");
    }

    @Test
    void resolvesRelativeGradleEntriesAndEscapedUrlsWithoutOpeningRemoteUrls(
            @TempDir(factory = WorkingDirectoryTempDirFactory.class) Path tempDir) throws Exception {
        Path jar = gradleJar(tempDir.resolve("cache root+literal"), "com.acme", "widget", "1.2.3", false, Map.of());
        Path relative = Path.of("").toAbsolutePath().relativize(jar);
        assertThat(withClassPath(emptyResolver(), relative.toString()))
                .extracting(DependencyDto::packageName)
                .containsExactly("com.acme:widget");
        URL remote = new URL(null, "https://example.invalid/widget-1.2.3.jar", new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
                throw new AssertionError("Gradle fallback must not open remote URLs");
            }
        });
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {
                    remote,
                    new URL("file:relative.jar"),
                    new URL("file://remote.invalid/widget-1.2.3.jar"),
                    new URL("file:/invalid%zz.jar"),
                    jar.toUri().toURL()
                },
                null)) {
            DependencyInventory inventory = withClassPathInventory(patternResolver(Map.of(), loader), "");
            assertThat(inventory.dependencies())
                    .extracting(DependencyDto::packageName)
                    .containsExactly("com.acme:widget");
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 0, List.of()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nativeSpringGetReadsGradleJarFromApplicationLoaderWithoutScanning(boolean reactive) throws Exception {
        Path jar = gradleJar(tempDir, "com.acme", "widget", "1.2.3", false, Map.of());
        String previousClassPath = System.getProperty("java.class.path");
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {jar.toUri().toURL()}, getClass().getClassLoader()) {
            @Override
            protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(GradleCacheMarker.class.getName())) {
                    return super.loadClass(name, resolve);
                }
                Class<?> marker = findLoadedClass(name);
                if (marker == null) {
                    marker = findClass(name);
                }
                if (resolve) {
                    resolveClass(marker);
                }
                return marker;
            }
        }) {
            Class<?> marker = loader.loadClass(GradleCacheMarker.class.getName());
            assertThat(marker.getClassLoader()).isSameAs(loader);
            assertThat(marker.getMethod("identity").invoke(null)).isEqualTo("gradle-cache-marker");
            System.setProperty("java.class.path", "");
            if (reactive) {
                new ReactiveWebApplicationContextRunner()
                        .withClassLoader(loader)
                        .withUserConfiguration(NativeInventoryConfiguration.class, ReactiveInventoryConfiguration.class)
                        .run(context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context.getClassLoader()).isSameAs(loader);
                            byte[] body = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                                    .build()
                                    .get()
                                    .uri("/bootui/api/vulnerabilities")
                                    .exchange()
                                    .expectStatus()
                                    .isOk()
                                    .expectBody()
                                    .returnResult()
                                    .getResponseBody();
                            assertNativeGradleReport(
                                    new String(java.util.Objects.requireNonNull(body), StandardCharsets.UTF_8));
                        });
            } else {
                new WebApplicationContextRunner()
                        .withClassLoader(loader)
                        .withUserConfiguration(NativeInventoryConfiguration.class, MvcInventoryConfiguration.class)
                        .run(context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context.getClassLoader()).isSameAs(loader);
                            var response = MockMvcBuilders.webAppContextSetup(context.getSourceApplicationContext())
                                    .build()
                                    .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                            "/bootui/api/vulnerabilities"))
                                    .andReturn()
                                    .getResponse();
                            assertThat(response.getStatus()).isEqualTo(200);
                            assertNativeGradleReport(response.getContentAsString());
                        });
            }
        } finally {
            if (previousClassPath == null) {
                System.clearProperty("java.class.path");
            } else {
                System.setProperty("java.class.path", previousClassPath);
            }
        }
    }

    private static void assertNativeGradleReport(String body) {
        JsonNode report = new ObjectMapper().readTree(body);
        assertThat(report.path("scan").path("status").asString()).isEqualTo("NOT_SCANNED");
        List<JsonNode> matching = new ArrayList<>();
        for (JsonNode dependency : report.path("dependencies")) {
            if ("com.acme:widget".equals(dependency.path("packageName").asString())) {
                matching.add(dependency);
            }
        }
        assertThat(matching).hasSize(1);
        JsonNode widget = matching.get(0);
        assertThat(widget.path("source").asString()).isEqualTo("Gradle module cache");
        assertThat(widget.path("version").asString()).isEqualTo("1.2.3");
        assertThat(widget.path("assessment").path("queryComplete").asBoolean()).isFalse();
        assertThat(widget.path("assessment").path("detailAssessmentComplete").asBoolean())
                .isFalse();
        assertThat(widget.path("vulnerabilities").isEmpty()).isTrue();
        assertThat(body).doesNotContain("modules-2", "files-2.1");
    }

    @Configuration(proxyBeanMethods = false)
    static class NativeInventoryConfiguration {
        @Bean
        VulnerabilitiesController vulnerabilitiesController(ApplicationContext context) {
            DismissedRulesStore dismissed = mock(DismissedRulesStore.class);
            when(dismissed.vulnerabilitySnapshot())
                    .thenReturn(new DismissedRulesStore.VulnerabilitySnapshot(Set.of(), Map.of()));
            return new VulnerabilitiesController(
                    new BootUiProperties(),
                    DependencyCatalog.forApplication(List::of, context.getClassLoader()),
                    inventory -> {
                        throw new AssertionError("A local inventory GET must not invoke the external scanner");
                    },
                    dismissed);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class MvcInventoryConfiguration {}

    @Configuration(proxyBeanMethods = false)
    @EnableWebFlux
    static class ReactiveInventoryConfiguration {}

    static final class WorkingDirectoryTempDirFactory implements TempDirFactory {
        @Override
        public Path createTempDirectory(AnnotatedElementContext elementContext, ExtensionContext extensionContext)
                throws IOException {
            return Files.createTempDirectory(Path.of("target").toAbsolutePath(), "dependency-catalog-");
        }
    }

    private Path gradleJar(
            Path root,
            String group,
            String artifact,
            String version,
            boolean shortenedHash,
            Map<String, byte[]> extraEntries)
            throws Exception {
        String marker = GradleCacheMarker.class.getName().replace('.', '/') + ".class";
        byte[] markerBytes;
        try (InputStream input = GradleCacheMarker.class.getResourceAsStream("/" + marker)) {
            markerBytes = java.util.Objects.requireNonNull(input).readAllBytes();
        }
        for (int nonce = 0; nonce < 4096; nonce++) {
            var bytes = new java.io.ByteArrayOutputStream();
            try (JarOutputStream jar = new JarOutputStream(bytes)) {
                Map<String, byte[]> entries = new java.util.LinkedHashMap<>(extraEntries);
                entries.put(marker, markerBytes);
                entries.put("nonce", Integer.toString(nonce).getBytes(StandardCharsets.UTF_8));
                Set<String> directories = new java.util.HashSet<>();
                for (var entry : entries.entrySet()) {
                    for (int slash = entry.getKey().indexOf('/');
                            slash >= 0;
                            slash = entry.getKey().indexOf('/', slash + 1)) {
                        String directory = entry.getKey().substring(0, slash + 1);
                        if (directories.add(directory)) {
                            ZipEntry directoryEntry = new ZipEntry(directory);
                            directoryEntry.setTime(0);
                            jar.putNextEntry(directoryEntry);
                            jar.closeEntry();
                        }
                    }
                    ZipEntry zipEntry = new ZipEntry(entry.getKey());
                    zipEntry.setTime(0);
                    jar.putNextEntry(zipEntry);
                    jar.write(entry.getValue());
                    jar.closeEntry();
                }
            }
            String hash =
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes.toByteArray()));
            if (hash.startsWith("0") != shortenedHash) {
                continue;
            }
            Path jar = root.resolve("modules-2/files-2.1")
                    .resolve(group)
                    .resolve(artifact)
                    .resolve(version)
                    .resolve(hash.replaceFirst("^0+", ""))
                    .resolve(artifact + "-" + version + ".jar");
            Files.createDirectories(jar.getParent());
            Files.write(jar, bytes.toByteArray());
            return jar;
        }
        throw new AssertionError("Could not construct a bounded SHA-1 cache fixture");
    }

    public static class GradleCacheMarker {
        public static String identity() {
            return "gradle-cache-marker";
        }
    }

    @Test
    void discoversMavenRepositoryCoordinatesFromActiveLoaderWithoutPomProperties() throws Exception {
        Path versionDir = tempDir.resolve("repository/io/micrometer/micrometer-core/1.16.0");
        Files.createDirectories(versionDir);
        Path jar = versionDir.resolve("micrometer-core-1.16.0.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("io/micrometer/core/Marker.txt"));
            out.write("ok".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Files.writeString(versionDir.resolve("micrometer-core-1.16.0.pom"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>io.micrometer</groupId>
                  <artifactId>micrometer-core</artifactId>
                  <version>1.16.0</version>
                </project>
                """);

        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            DependencyProvider provider = DependencyCatalog.forApplication(List::of, loader);
            DependencyInventory loaderOnly = withClassPathInventory(provider, "");

            assertThat(loaderOnly.dependencies())
                    .extracting(DependencyDto::packageName, DependencyDto::version, DependencyDto::source)
                    .containsExactly(tuple("io.micrometer:micrometer-core", "1.16.0", "Adjacent Maven POM"));
            assertThat(loaderOnly.coverage()).isEqualTo(DependencyCoverageDto.of(1, 0, List.of()));
        }
    }

    @Test
    void rejectsSpoofedOrAmbiguousMavenRepositoryArchivesOnActiveLoader() throws Exception {
        Path realDir = tempDir.resolve("real/repository/com/acme/widget/1.0");
        Files.createDirectories(realDir);
        Path realJar = realDir.resolve("widget-1.0.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(realJar))) {
            out.putNextEntry(new ZipEntry("com/acme/Marker.txt"));
            out.write("ok".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }

        // 1. Symlink claiming a different repository groupId must be rejected.
        Path spoofedDir = tempDir.resolve("alias/repository/evil/group/widget/1.0");
        Files.createDirectories(spoofedDir);
        Path spoofedJar = Files.createSymbolicLink(spoofedDir.resolve("widget-1.0.jar"), realJar);
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {spoofedJar.toUri().toURL()}, null)) {
            DependencyInventory inventory =
                    withClassPathInventory(DependencyCatalog.forApplication(List::of, loader), "");
            assertThat(inventory.dependencies()).isEmpty();
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("widget-1.0.jar")));
        }

        // 2. Adjacent POM disagreeing with the repository/<groupPath> directory must be rejected.
        Path mismatchDir = tempDir.resolve("mismatch/repository/com/acme/other/1.0");
        Files.createDirectories(mismatchDir);
        Path mismatchJar = Files.copy(realJar, mismatchDir.resolve("other-1.0.jar"));
        Files.writeString(mismatchDir.resolve("other-1.0.pom"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>different.group</groupId>
                  <artifactId>other</artifactId>
                  <version>1.0</version>
                </project>
                """);
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {mismatchJar.toUri().toURL()}, null)) {
            DependencyInventory inventory =
                    withClassPathInventory(DependencyCatalog.forApplication(List::of, loader), "");
            assertThat(inventory.dependencies()).isEmpty();
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("other-1.0.jar")));
        }

        // 3. Archive carrying embedded pom.properties must not receive a second path-derived identity.
        Path shadedDir = tempDir.resolve("shaded/repository/wrapper/group/shaded/1.0");
        Files.createDirectories(shadedDir);
        Path shadedJar = shadedDir.resolve("shaded-1.0.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(shadedJar))) {
            for (String dir : List.of(
                    "META-INF/",
                    "META-INF/maven/",
                    "META-INF/maven/inner.group/",
                    "META-INF/maven/inner.group/inner/")) {
                out.putNextEntry(new ZipEntry(dir));
                out.closeEntry();
            }
            out.putNextEntry(new ZipEntry("META-INF/maven/inner.group/inner/pom.properties"));
            out.write("groupId=inner.group\nartifactId=inner\nversion=2.0\n".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {shadedJar.toUri().toURL()}, null)) {
            // Spring's default cached JarURLConnection keeps the scanned jar open after the loader closes, which
            // locks it on Windows and fails @TempDir cleanup.
            PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(loader);
            resolver.setUseCaches(false);
            DependencyInventory inventory = withClassPathInventory(new DependencyCatalog(resolver, List::of), "");
            assertThat(inventory.dependencies())
                    .extracting(DependencyDto::packageName, DependencyDto::version)
                    .containsExactly(tuple("inner.group:inner", "2.0"));
        }

        // 4. Legitimate groupId containing a 'repository' segment must still resolve when its POM matches.
        Path nestedRepoGroupDir = tempDir.resolve("m2/repository/org/eclipse/aether/repository/aether-repo/1.2.0");
        Files.createDirectories(nestedRepoGroupDir);
        Path nestedRepoJar = Files.copy(realJar, nestedRepoGroupDir.resolve("aether-repo-1.2.0.jar"));
        Files.writeString(nestedRepoGroupDir.resolve("aether-repo-1.2.0.pom"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>org.eclipse.aether.repository</groupId>
                  <artifactId>aether-repo</artifactId>
                  <version>1.2.0</version>
                </project>
                """);
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {nestedRepoJar.toUri().toURL()}, null)) {
            DependencyInventory inventory =
                    withClassPathInventory(DependencyCatalog.forApplication(List::of, loader), "");
            assertThat(inventory.dependencies())
                    .extracting(DependencyDto::packageName, DependencyDto::version)
                    .containsExactly(tuple("org.eclipse.aether.repository:aether-repo", "1.2.0"));
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 0, List.of()));
        }
    }

    // -----------------------------------------------------------------------------------------------
    // CycloneDX SBOM
    // -----------------------------------------------------------------------------------------------

    @Test
    void resolvesCoordinatesFromTheEmbeddedCycloneDxSbom() {
        ResourcePatternResolver resolver = sbomResolver("""
                {
                  "bomFormat": "CycloneDX",
                  "metadata": {"component": {"purl": "pkg:maven/com.example/demo-app@0.0.1"}},
                  "components": [
                    {"purl": "pkg:maven/org.springframework/spring-core@7.0.9"},
                    {"purl": "pkg:maven/org.hibernate.orm/hibernate-core@7.4.5.Final"},
                    {"purl": "pkg:npm/left-pad@1.3.0"},
                    {"name": "no purl at all"}
                  ]
                }
                """);

        List<DependencyDto> dependencies = withClassPath(resolver, "");

        assertThat(dependencies)
                .extracting(DependencyDto::packageName, DependencyDto::version, DependencyDto::source)
                .containsExactly(
                        tuple("org.hibernate.orm:hibernate-core", "7.4.5.Final", "CycloneDX SBOM"),
                        tuple("org.springframework:spring-core", "7.0.9", "CycloneDX SBOM"));
    }

    @Test
    void readsCycloneDxLicensesWithoutGuessingExpressions() {
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/com.example/widget@1.0", "licenses": [
                    {"license": {"id": "MIT"}},
                    {"license": {"name": "Mozilla Public License 2.0"}},
                    {"expression": "MIT OR GPL-3.0-only"},
                    {"license": {"name": "Custom licence"}}
                  ]},
                  {"purl": "pkg:maven/com.example/unknown@1.0"}
                ]}
                """);

        List<DependencyDto> dependencies = withClassPath(resolver, "");

        assertThat(dependencies.get(0).license().entries()).isEmpty();
        assertThat(dependencies.get(1).license().entries())
                .extracting(
                        DependencyLicenseDto::value,
                        DependencyLicenseDto::spdxId,
                        DependencyLicenseDto::category,
                        DependencyLicenseDto::source)
                .containsExactly(
                        tuple("MIT", "MIT", "PERMISSIVE", "CycloneDX SBOM"),
                        tuple("Mozilla Public License 2.0", "MPL-2.0", "WEAK_COPYLEFT", "CycloneDX SBOM"),
                        tuple("MIT OR GPL-3.0-only", null, "OTHER_UNKNOWN", "CycloneDX SBOM"),
                        tuple("Custom licence", null, "OTHER_UNKNOWN", "CycloneDX SBOM"));
    }

    @Test
    void retainsLicenseAndRepositoryEvidenceAcrossRepeatedCycloneDxComponents() {
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/com.example/widget@1.0?repository_url=https://maven.google.com"},
                  {"purl": "pkg:maven/com.example/widget@1.0?repository_url=https://maven.google.com",
                   "licenses": [{"license": {"id": "MIT"}}]}
                ]}
                """);

        DependencyInventory inventory = withClassPathInventory(resolver, "");

        assertThat(inventory.dependencies()).hasSize(1);
        DependencyDto dependency = inventory.dependencies().get(0);
        assertThat(inventory.repositoryUrl(dependency)).isEqualTo("https://maven.google.com");
        assertThat(dependency.license().entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("MIT", "CycloneDX SBOM"));
    }

    @Test
    void marksUnexaminedCycloneDxLicencesIncompleteEvenWhenEarlyEntriesAreDuplicates() {
        String repeated = "{\"license\":{\"id\":\"MIT\"}},".repeat(9);
        ResourcePatternResolver resolver =
                sbomResolver("{\"components\":[{\"purl\":\"pkg:maven/com.example/widget@1.0\",\"licenses\":[" + repeated
                        + "{\"license\":{\"id\":\"GPL-3.0-only\"}}]}]}");

        var evidence = withClassPath(resolver, "").get(0).license();
        assertThat(evidence.entries()).extracting(DependencyLicenseDto::spdxId).containsExactly("MIT");
        assertThat(evidence.incomplete()).isTrue();
    }

    @Test
    void preservesValidCycloneDxEvidenceButMarksMalformedOrConflictingFieldsIncomplete() {
        ResourcePatternResolver resolver = sbomResolver("""
                {"components":[{"purl":"pkg:maven/com.example/widget@1.0","licenses":[
                  {"license":{"id":17,"name":"MIT"}},
                  {"expression":"AGPL-3.0-only","license":{"id":"MIT"}},
                  {"license":{"id":"MIT","name":"GNU General Public License"}}
                ]}]}
                """);

        var evidence = withClassPath(resolver, "").get(0).license();
        assertThat(evidence.incomplete()).isTrue();
        assertThat(evidence.entries())
                .extracting(DependencyLicenseDto::value, DependencyLicenseDto::spdxId, DependencyLicenseDto::category)
                .containsExactly(
                        tuple("MIT", "MIT", "PERMISSIVE"),
                        tuple("AGPL-3.0-only", "AGPL-3.0-only", "NETWORK_COPYLEFT"),
                        tuple("GNU General Public License", "MIT", "OTHER_UNKNOWN"));
    }

    @Test
    void boundsCycloneDxLicenceInspectionEvenWhenEntriesAreMalformed() {
        String malformed = "{\"expression\":42},".repeat(8);
        ResourcePatternResolver resolver =
                sbomResolver("{\"components\":[{\"purl\":\"pkg:maven/com.example/widget@1.0\",\"licenses\":["
                        + malformed + "{\"license\":{\"id\":\"AGPL-3.0-only\"}}]}]}");

        var evidence = withClassPath(resolver, "").get(0).license();
        assertThat(evidence.entries()).isEmpty();
        assertThat(evidence.incomplete()).isTrue();
    }

    @Test
    void readsPlainAndNestedJarLicensesButPrefersSbom() throws Exception {
        byte[] jar = licenseJar("""
                <project><licenses><license><name>Apache License, Version 2.0</name></license></licenses></project>
                """, "MIT");
        Path plain = tempDir.resolve("repository/com/example/widget/1.0/widget-1.0.jar");
        Files.createDirectories(plain.getParent());
        Files.write(plain, jar);

        DependencyDto fromPlain =
                withClassPath(emptyResolver(), plain.toString()).get(0);
        assertThat(fromPlain.license().entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("Apache-2.0", "Maven POM"));

        Path fatJar = repackagedJarWithContents(Map.of("widget-1.0.jar", jar));
        ResourcePatternResolver withoutLicenses =
                sbomResolver("{\"components\":[{\"purl\":\"pkg:maven/com.example/widget@1.0\"}]}");
        DependencyDto nested = withClassPath(withoutLicenses, fatJar.toString()).get(0);
        assertThat(nested.license().entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("Apache-2.0", "Maven POM"));

        ResourcePatternResolver withLicenses = sbomResolver("""
                {"components":[{"purl":"pkg:maven/com.example/widget@1.0","licenses":[{"license":{"id":"MIT"}}]}]}
                """);
        DependencyDto preferred = withClassPath(withLicenses, fatJar.toString()).get(0);
        assertThat(preferred.license().entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("MIT", "CycloneDX SBOM"));
    }

    @Test
    void readsMatchingAdjacentPomOnlyForAnUnambiguousRuntimeJar() throws Exception {
        Path jar = tempDir.resolve("repository/io/opentelemetry/opentelemetry-api/1.68.0/opentelemetry-api-1.68.0.jar");
        Files.createDirectories(jar.getParent());
        Files.write(jar, licenseJar(null, null));
        Files.writeString(jar.resolveSibling("opentelemetry-api-1.68.0.pom"), """
                <project>
                  <groupId>io.opentelemetry</groupId><artifactId>opentelemetry-api</artifactId><version>1.68.0</version>
                  <licenses><license><name>The Apache License, Version 2.0</name></license></licenses>
                </project>
                """);

        DependencyDto dependency =
                withClassPath(emptyResolver(), jar.toString()).get(0);
        assertThat(dependency.license().entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("Apache-2.0", "Adjacent Maven POM"));

        ResourcePatternResolver conflicting =
                sbomResolver("{\"components\":[{\"purl\":\"pkg:maven/other.group/opentelemetry-api@1.68.0\"}]}");
        assertThat(withClassPath(conflicting, jar.toString()).get(0).license().entries())
                .isEmpty();
    }

    @Test
    void neverAssignsAnAmbiguousOrShadowedArchivesLicense() throws Exception {
        byte[] jar = licenseJar(null, "MIT");
        Path first = tempDir.resolve("a/widget-1.0.jar");
        Path second = tempDir.resolve("b/widget-1.0.jar");
        Files.createDirectories(first.getParent());
        Files.createDirectories(second.getParent());
        Files.write(first, jar);
        Files.write(second, licenseJar(null, "Apache-2.0"));

        ResourcePatternResolver oneCoordinate =
                sbomResolver("{\"components\":[{\"purl\":\"pkg:maven/com.example/widget@1.0\"}]}");
        assertThat(withClassPath(oneCoordinate, first.toString(), second.toString())
                        .get(0)
                        .license()
                        .entries())
                .isEmpty();

        ResourcePatternResolver conflictingCoordinates = sbomResolver("""
                {"components":[{"purl":"pkg:maven/com.example/widget@1.0"},
                               {"purl":"pkg:maven/other.group/widget@1.0"}]}
                """);
        assertThat(withClassPath(conflictingCoordinates, first.toString()))
                .allSatisfy(
                        dependency -> assertThat(dependency.license().entries()).isEmpty());
    }

    @Test
    void doesNotAttributeGradleCacheEvidenceToADifferentSbomGroup() throws Exception {
        Path jar = gradleJar(
                tempDir,
                "com.acme",
                "widget",
                "1.2.3",
                false,
                Map.of(
                        "META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\r\nBundle-License: MIT\r\n\r\n".getBytes(StandardCharsets.UTF_8)));
        // The filename matches, but the verified cache path identifies a different Maven coordinate.
        ResourcePatternResolver resolver =
                sbomResolver("{\"components\":[{\"purl\":\"pkg:maven/other.group/widget@1.2.3\"}]}");
        assertThat(withClassPath(resolver, jar.toString()).get(0).license().entries())
                .isEmpty();
    }

    @Test
    void sbomCoordinatesTakePrecedenceOverOtherSourcesForTheSameArtifact() {
        Resource pomProperties =
                new ByteArrayResource("groupId=org.springframework\nartifactId=spring-core\nversion=7.0.9\n"
                        .getBytes(StandardCharsets.UTF_8));
        ResourcePatternResolver resolver = patternResolver(Map.of(
                "classpath*:META-INF/sbom/application.cdx.json",
                List.of(sbomResource("""
                        {"components": [{"purl": "pkg:maven/org.springframework/spring-core@7.0.9"}]}
                        """)),
                "classpath*:META-INF/maven/*/*/pom.properties",
                List.of(pomProperties)));

        List<DependencyDto> dependencies = withClassPath(resolver, "");

        assertThat(dependencies)
                .extracting(DependencyDto::packageName, DependencyDto::source)
                .containsExactly(tuple("org.springframework:spring-core", "CycloneDX SBOM"));
    }

    @Test
    void aMalformedSbomIsSkippedWithoutDiscardingTheRestOfTheInventory() {
        Resource pomProperties = new ByteArrayResource(
                "groupId=com.acme\nartifactId=widget\nversion=1.2.3\n".getBytes(StandardCharsets.UTF_8));
        ResourcePatternResolver resolver = patternResolver(Map.of(
                "classpath*:META-INF/sbom/application.cdx.json",
                List.of(sbomResource("{ this is not json")),
                "classpath*:META-INF/sbom/bom.json",
                List.of(failingResource("unreadable bom.json")),
                "classpath*:META-INF/maven/*/*/pom.properties",
                List.of(pomProperties)));

        List<DependencyDto> dependencies = withClassPath(resolver, "");

        assertThat(dependencies).extracting(DependencyDto::packageName).containsExactly("com.acme:widget");
    }

    @Test
    void leavesOutComponentsTheSbomDeclaresNotShipped() {
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/com.example/runtime@1.0"},
                  {"purl": "pkg:maven/com.example/required@1.0", "scope": "required"},
                  {"purl": "pkg:maven/com.example/optional@1.0", "scope": "optional"},
                  {"purl": "pkg:maven/com.example/excluded@1.0", "scope": " Excluded "},
                  {"purl": "pkg:maven/org.freemarker/freemarker@2.3.34",
                   "properties": [{"name": "cdx:maven:package:test", "value": "true"}]},
                  {"purl": "pkg:maven/com.example/not-test@1.0",
                   "properties": [{"name": "cdx:maven:package:test", "value": "false"}]},
                  {"purl": "pkg:maven/com.example/test-parent@1.0", "scope": "excluded",
                   "components": [{"purl": "pkg:maven/com.example/nested-in-test@1.0"}]}
                ]}
                """);

        List<DependencyDto> dependencies = withClassPath(resolver, "");

        assertThat(dependencies)
                .extracting(DependencyDto::packageName)
                .containsExactly(
                        "com.example:not-test", "com.example:optional", "com.example:required", "com.example:runtime");
    }

    @Test
    void doesNotScanTestOnlySbomComponentsWhoseArchiveIsNotShipped() throws Exception {
        // The CycloneDX Gradle plugin lists test-classpath libraries by default (#1177): here a newer
        // jackson-databind and freemarker that only tests resolve, while the image ships 2.21.6 alone.
        Path fatJar = repackagedJar("app.jar", "BOOT-INF/lib/", List.of("jackson-databind-2.21.6.jar"));
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.21.6"},
                  {"purl": "pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.22.0",
                   "properties": [{"name": "cdx:maven:package:test", "value": "true"}]},
                  {"purl": "pkg:maven/org.freemarker/freemarker@2.3.34",
                   "properties": [{"name": "cdx:maven:package:test", "value": "true"}]}
                ]}
                """);

        DependencyInventory inventory = withClassPathInventory(resolver, fatJar.toString());

        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName, DependencyDto::version)
                .containsExactly(tuple("com.fasterxml.jackson.core:jackson-databind", "2.21.6"));
        assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 0, List.of()));
    }

    @Test
    void stillScansANotShippedSbomComponentWhenItsArchiveIsOnTheClasspath() throws Exception {
        // A mislabeled SBOM must not hide a library the application really ships.
        Path fatJar = repackagedJar("app.jar", "BOOT-INF/lib/", List.of("freemarker-2.3.34.jar", "excluded-1.0.jar"));
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/org.freemarker/freemarker@2.3.34",
                   "properties": [{"name": "cdx:maven:package:test", "value": "true"}]},
                  {"purl": "pkg:maven/com.example/excluded@1.0", "scope": "excluded"}
                ]}
                """);

        DependencyInventory inventory = withClassPathInventory(resolver, fatJar.toString());

        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName, DependencyDto::source)
                .containsExactly(
                        tuple("com.example:excluded", "CycloneDX SBOM"),
                        tuple("org.freemarker:freemarker", "CycloneDX SBOM"));
        assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(2, 0, List.of()));
    }

    @Test
    void reconcilesDuplicateCoordinateSbomConflictsAndUnshippedOptionalComponentsWhenCensusIsComplete()
            throws Exception {
        Path fatJar = repackagedJar(
                "app.jar", "BOOT-INF/lib/", List.of("jackson-databind-2.21.6.jar", "shipped-optional-1.2.0.jar"));
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.21.5"},
                  {"purl": "pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.21.6"},
                  {"purl": "pkg:maven/com.example/compile-only-optional@1.0.0", "scope": "optional",
                   "components": [{"purl": "pkg:maven/com.example/nested-under-optional@1.0.0"}]},
                  {"purl": "pkg:maven/com.example/shipped-optional@1.2.0", "scope": "optional"}
                ]}
                """);

        DependencyInventory inventory = withClassPathInventory(resolver, fatJar.toString());

        assertThat(inventory.coverage().status()).isEqualTo(DependencyCoverageDto.COMPLETE);
        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName, DependencyDto::version)
                .containsExactly(
                        tuple("com.example:shipped-optional", "1.2.0"),
                        tuple("com.fasterxml.jackson.core:jackson-databind", "2.21.6"));
    }

    @Test
    void retainsOptionalAndConflictingSbomComponentsWhenArchiveCensusIsIncomplete() throws Exception {
        Path fatJar = repackagedJar(
                "app.jar", "BOOT-INF/lib/", List.of("jackson-databind-2.21.6.jar", "shaded-mystery-1.0.jar"));
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.21.5"},
                  {"purl": "pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.21.6"},
                  {"purl": "pkg:maven/com.example/compile-only-optional@1.0.0", "scope": "optional"}
                ]}
                """);

        DependencyInventory inventory = withClassPathInventory(resolver, fatJar.toString());

        assertThat(inventory.coverage().status()).isEqualTo(DependencyCoverageDto.INCOMPLETE);
        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName, DependencyDto::version)
                .containsExactly(
                        tuple("com.example:compile-only-optional", "1.0.0"),
                        tuple("com.fasterxml.jackson.core:jackson-databind", "2.21.5"),
                        tuple("com.fasterxml.jackson.core:jackson-databind", "2.21.6"));
    }

    // -----------------------------------------------------------------------------------------------
    // Coverage
    // -----------------------------------------------------------------------------------------------

    @Test
    void reportsUnidentifiedNestedLibrariesOfARepackagedArchiveInsteadOfHidingThem() throws Exception {
        Path fatJar = repackagedJar(
                "app.jar", "BOOT-INF/lib/", List.of("resolved-1.0.0.jar", "mystery-2.0.0.jar", "other-3.0.0.jar"));
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [{"purl": "pkg:maven/com.example/resolved@1.0.0"}]}
                """);

        DependencyInventory inventory = withClassPathInventory(resolver, fatJar.toString());

        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName)
                .containsExactly("com.example:resolved");
        DependencyCoverageDto coverage = inventory.coverage();
        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.INCOMPLETE);
        assertThat(coverage.archivesFound()).isEqualTo(3);
        assertThat(coverage.archivesIdentified()).isEqualTo(1);
        assertThat(coverage.archivesUnidentified()).isEqualTo(2);
        assertThat(coverage.unidentifiedArchives()).containsExactly("mystery-2.0.0.jar", "other-3.0.0.jar");
        assertThat(coverage.unidentifiedArchivesTruncated()).isFalse();
        // The outer application archive is not a dependency, so it is never counted as an unscanned JAR.
        assertThat(coverage.unidentifiedArchives()).doesNotContain("app.jar");
    }

    @Test
    void reportsCompleteCoverageWhenEveryNestedLibraryResolves() throws Exception {
        Path fatJar = repackagedJar("app.jar", "BOOT-INF/lib/", List.of("resolved-1.0.0.jar", "other-3.0.0.jar"));
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [
                  {"purl": "pkg:maven/com.example/resolved@1.0.0"},
                  {"purl": "pkg:maven/com.example/other@3.0.0"}
                ]}
                """);

        DependencyCoverageDto coverage =
                withClassPathInventory(resolver, fatJar.toString()).coverage();

        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.COMPLETE);
        assertThat(coverage.archivesFound()).isEqualTo(2);
        assertThat(coverage.archivesUnidentified()).isZero();
        assertThat(coverage.unidentifiedArchives()).isEmpty();
    }

    @Test
    void honoursTheSpringBootLibManifestAttributeWhenLocatingNestedLibraries() throws Exception {
        Path warLikeJar = repackagedJar("app.war", "WEB-INF/lib/", List.of("mystery-2.0.0.jar"));

        DependencyCoverageDto coverage =
                withClassPathInventory(emptyResolver(), warLikeJar.toString()).coverage();

        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.INCOMPLETE);
        assertThat(coverage.unidentifiedArchives()).containsExactly("mystery-2.0.0.jar");
    }

    @Test
    void countsPlainClasspathJarsWhenTheApplicationRunsExploded() throws Exception {
        Path resolvedJar = plainJar("resolved-1.0.0.jar");
        Path mysteryJar = plainJar("mystery-2.0.0.jar");
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [{"purl": "pkg:maven/com.example/resolved@1.0.0"}]}
                """);

        DependencyCoverageDto coverage = withClassPathInventory(
                        resolver,
                        resolvedJar.toString(),
                        mysteryJar.toString(),
                        tempDir.resolve("classes").toString())
                .coverage();

        assertThat(coverage.archivesFound()).isEqualTo(2);
        assertThat(coverage.unidentifiedArchives()).containsExactly("mystery-2.0.0.jar");
    }

    @Test
    void countsExplodedLauncherArchivesSeparatelyFromTheCompleteSbomInventory() throws Exception {
        List<String> archives = IntStream.range(0, 325)
                .mapToObj(i -> "library-" + i + "-1.0.jar")
                .toList();
        String components = IntStream.range(0, 520)
                .mapToObj(i -> "{\"purl\":\"pkg:maven/com.example/library-" + i + "@1.0\"}")
                .collect(Collectors.joining(","));
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = explodedLoader("{\"components\":[" + components + "]}", archives)) {
            Thread.currentThread().setContextClassLoader(loader);

            DependencyInventory inventory = withClassPathInventory(new DependencyCatalog(), ".");

            assertThat(inventory.dependencies())
                    .hasSize(520)
                    .allMatch(d -> d.source().equals("CycloneDX SBOM"));
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(325, 0, List.of()));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    @Test
    void reportsUnidentifiedExplodedLibrariesEvenWhenTheSbomWasRead() throws Exception {
        try (URLClassLoader loader = explodedLoader(
                "{\"components\":[{\"purl\":\"pkg:maven/com.example/resolved@1.0\"}]}",
                List.of("resolved-1.0.jar", "mystery-2.0.jar"))) {
            DependencyInventory inventory =
                    withClassPathInventory(new PathMatchingResourcePatternResolver(loader), ".");

            assertThat(inventory.dependencies())
                    .extracting(DependencyDto::packageName)
                    .containsExactly("com.example:resolved");
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(2, 1, List.of("mystery-2.0.jar")));
        }
    }

    @Test
    void applicationCatalogueKeepsItsLoaderWhenReadWithoutAThreadContextLoader() throws Exception {
        Path root = tempDir.resolve("application-loader");
        Path descriptor = root.resolve("META-INF/maven/com.acme/widget/pom.properties");
        Files.createDirectories(descriptor.getParent());
        Files.write(descriptor, WIDGET_DESCRIPTOR);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, null)) {
            var catalogue = DependencyCatalog.forApplication(List::of, loader);
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            try {
                thread.setContextClassLoader(null);
                assertThat(catalogue.inventory().dependencies())
                        .extracting(DependencyDto::packageName)
                        .contains("com.acme:widget");
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    @Test
    void identifiesExplodedLibrariesFromMavenDescriptorsWithoutAnSbom() throws Exception {
        Path described = tempDir.resolve("BOOT-INF/lib/renamed-bundle.jar");
        Files.createDirectories(described.getParent());
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(described))) {
            for (String directory : List.of(
                    "META-INF/", "META-INF/maven/", "META-INF/maven/com.acme/", "META-INF/maven/com.acme/widget/")) {
                jar.putNextEntry(new ZipEntry(directory));
                jar.closeEntry();
            }
            jar.putNextEntry(new ZipEntry("META-INF/maven/com.acme/widget/pom.properties"));
            jar.write(WIDGET_DESCRIPTOR);
            jar.closeEntry();
        }
        Path mystery = plainJar("BOOT-INF/lib/mystery-1.0.jar");
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {described.toUri().toURL(), mystery.toUri().toURL()}, null)) {
            var resolver = new PathMatchingResourcePatternResolver(loader);
            // The temporary JAR must not outlive the loader in Spring's URL connection cache.
            resolver.setUseCaches(false);
            DependencyInventory inventory = withClassPathInventory(resolver, ".");

            assertThat(inventory.dependencies())
                    .extracting(DependencyDto::packageName)
                    .containsExactly("com.acme:widget");
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(2, 1, List.of("mystery-1.0.jar")));
        }
        Files.delete(described);
        Files.delete(mystery);
    }

    @Test
    void traversesNonUrlWrappersAndParentLoadersEvenWithABlankClassPath() throws Exception {
        Path parentJar = plainJar("parent-1.0.jar");
        Path childJar = plainJar("child-1.0.jar");
        try (URLClassLoader parent =
                        new URLClassLoader(new URL[] {parentJar.toUri().toURL()}, null);
                URLClassLoader child =
                        new URLClassLoader(new URL[] {childJar.toUri().toURL()}, parent)) {
            ClassLoader wrapper = new ClassLoader(child) {};
            DependencyInventory inventory = withClassPathInventory(patternResolver(Map.of(), wrapper), "");

            assertThat(inventory.coverage())
                    .isEqualTo(DependencyCoverageDto.of(2, 2, List.of("child-1.0.jar", "parent-1.0.jar")));
        }
    }

    @Test
    void countsTheSameArchiveOnlyOnceAcrossClassPathAndLoaderEntries() throws Exception {
        Path jar = plainJar("library-1.0.jar");
        try (URLClassLoader parent = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null);
                URLClassLoader child = new URLClassLoader(new URL[] {jar.toUri().toURL()}, parent)) {
            DependencyInventory inventory = withClassPathInventory(patternResolver(Map.of(), child), jar.toString());

            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("library-1.0.jar")));
        }
    }

    @Test
    void decodesLocalUrlsWithoutTurningLiteralPlusCharactersIntoSpaces() throws Exception {
        try (URLClassLoader loader = explodedLoader(
                "{\"components\":[{\"group\":\"com.example\",\"purl\":\"pkg:maven/com.example/lib@1.0%2Bbuild\"}]}",
                List.of("lib-1.0+build.jar", "name with spaces.jar"))) {
            DependencyInventory inventory =
                    withClassPathInventory(new PathMatchingResourcePatternResolver(loader), ".");

            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(2, 1, List.of("name with spaces.jar")));
        }
    }

    @Test
    void ignoresNonFileUrlsAndPreservesLocalArchivesAfterAMalformedFileUrl() throws Exception {
        URL remote = new URL(null, "https://example.invalid/library.jar", new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
                throw new AssertionError("The archive census must not open remote URLs");
            }
        });
        Path local = plainJar("local-1.0.jar");
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {
                    remote, new URL("file:/invalid%zz.jar"), local.toUri().toURL()
                },
                null)) {
            DependencyInventory inventory = withClassPathInventory(patternResolver(Map.of(), loader), "");

            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("local-1.0.jar")));
        }
    }

    @Test
    void inspectsRepackagedArchivesFoundOnlyInTheLoader() throws Exception {
        Path jar = repackagedJar("app.war", "WEB-INF/lib/", List.of("nested-1.0.jar"));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            DependencyInventory inventory = withClassPathInventory(patternResolver(Map.of(), loader), ".");

            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("nested-1.0.jar")));
        }
    }

    @Test
    void anUnreadableLoaderArchiveIsStillReportedAsUnidentified() throws Exception {
        Path corrupt = Files.writeString(tempDir.resolve("corrupt-1.0.jar"), "not a zip file");
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {corrupt.toUri().toURL()}, null)) {
            DependencyInventory inventory = withClassPathInventory(patternResolver(Map.of(), loader), ".");

            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("corrupt-1.0.jar")));
        }
    }

    @Test
    void anSbomAndClassesDirectoryAloneDoNotProveArchiveCoverage() throws Exception {
        try (URLClassLoader loader =
                explodedLoader("{\"components\":[{\"purl\":\"pkg:maven/com.example/resolved@1.0\"}]}", List.of())) {
            DependencyInventory inventory =
                    withClassPathInventory(new PathMatchingResourcePatternResolver(loader), ".");

            assertThat(inventory.dependencies()).hasSize(1);
            assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.unavailable());
        }
        DependencyInventory noLoader = withClassPathInventory(
                sbomResolver("{\"components\":[{\"purl\":\"pkg:maven/com.example/resolved@1.0\"}]}"), "");
        assertThat(noLoader.dependencies()).hasSize(1);
        assertThat(noLoader.coverage()).isEqualTo(DependencyCoverageDto.unavailable());
    }

    @Test
    void attributesAnArchiveByTheDescriptorReadFromInsideItEvenWhenTheNameDoesNotMatch() throws Exception {
        // A shaded archive's file name need not match the coordinates of the descriptor inside it, so
        // attribution follows the descriptor's owning-archive location rather than guessing from the name.
        Path fatJar = repackagedJar("app.jar", "BOOT-INF/lib/", List.of("shaded-bundle-9.9.9.jar"));
        Resource descriptor = descriptorAtUrl(
                "jar:file:/app/app.jar!/BOOT-INF/lib/shaded-bundle-9.9.9.jar!/META-INF/maven/com.acme/widget/pom.properties");
        ResourcePatternResolver resolver =
                patternResolver(Map.of("classpath*:META-INF/maven/*/*/pom.properties", List.of(descriptor)));

        DependencyCoverageDto coverage =
                withClassPathInventory(resolver, fatJar.toString()).coverage();

        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.COMPLETE);
        assertThat(coverage.archivesIdentified()).isEqualTo(1);
    }

    @Test
    void attributesAnArchiveFromABoot32NestedResourceUri() throws Exception {
        // Spring Boot 3.2+ addresses nested entries with jar:nested:, which is only URL-resolvable while
        // Boot's protocol handler is registered, so attribution must also work from the URI alone.
        Path fatJar = repackagedJar("app.jar", "BOOT-INF/lib/", List.of("shaded-bundle-9.9.9.jar"));
        Resource descriptor = descriptorAtUri(
                "jar:nested:/app/app.jar/!BOOT-INF/lib/shaded-bundle-9.9.9.jar!/META-INF/maven/com.acme/widget/pom.properties");
        ResourcePatternResolver resolver =
                patternResolver(Map.of("classpath*:META-INF/maven/*/*/pom.properties", List.of(descriptor)));

        DependencyCoverageDto coverage =
                withClassPathInventory(resolver, fatJar.toString()).coverage();

        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.COMPLETE);
    }

    @Test
    void reportsUnavailableCoverageWhenTheArchivesCannotBeEnumerated() {
        DependencyCoverageDto coverage =
                withClassPathInventory(emptyResolver(), "").coverage();

        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.UNAVAILABLE);
        assertThat(coverage.archivesFound()).isZero();
        assertThat(coverage.unidentifiedArchives()).isEmpty();
    }

    @Test
    void anUnreadableArchiveIsCountedRatherThanSilentlyDropped() throws Exception {
        Path corrupt = Files.writeString(tempDir.resolve("corrupt-1.0.0.jar"), "not a zip file");

        DependencyCoverageDto coverage =
                withClassPathInventory(emptyResolver(), corrupt.toString()).coverage();

        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.INCOMPLETE);
        assertThat(coverage.unidentifiedArchives()).containsExactly("corrupt-1.0.0.jar");
    }

    @Test
    void boundsTheReportedArchiveNamesWhileKeepingTheCountExact() throws Exception {
        int total = DependencyCatalog.MAX_UNIDENTIFIED_ARCHIVES + 5;
        List<String> nested = new java.util.ArrayList<>();
        for (int i = 0; i < total; i++) {
            nested.add("mystery-%04d-1.0.0.jar".formatted(i));
        }
        Path fatJar = repackagedJar("app.jar", "BOOT-INF/lib/", nested);

        DependencyCoverageDto coverage =
                withClassPathInventory(emptyResolver(), fatJar.toString()).coverage();

        assertThat(coverage.archivesUnidentified()).isEqualTo(total);
        assertThat(coverage.unidentifiedArchives()).hasSize(DependencyCatalog.MAX_UNIDENTIFIED_ARCHIVES);
        assertThat(coverage.unidentifiedArchivesTruncated()).isTrue();
    }

    // -----------------------------------------------------------------------------------------------
    // First-party module archives and Spring Boot packaging artifacts
    // -----------------------------------------------------------------------------------------------

    @Test
    void reportsExplodedModuleJarsAsFirstPartyAndIdentifiesJarmodeToolsFromItsManifest() throws Exception {
        Path lib = Files.createDirectories(tempDir.resolve("app/BOOT-INF/lib"));
        Path classes = Files.createDirectories(tempDir.resolve("app/BOOT-INF/classes/META-INF/sbom"));
        Files.writeString(
                classes.resolve("application.cdx.json"),
                "{\"components\":[{\"purl\":\"pkg:maven/com.example/resolved@1.0\"}]}");
        List<URL> urls = new ArrayList<>();
        urls.add(classes.getParent().getParent().toUri().toURL());
        urls.add(writeJar(lib.resolve("resolved-1.0.jar"), null, List.of("com/example/Resolved.class"))
                .toUri()
                .toURL());
        for (String module : List.of("cart", "order")) {
            urls.add(writeJar(
                            lib.resolve(module + ".jar"),
                            manifest(Map.of()),
                            List.of("com/boosting/" + module + "/", "com/boosting/" + module + "/Service.class"))
                    .toUri()
                    .toURL());
        }
        urls.add(writeJar(
                        lib.resolve("spring-boot-jarmode-tools-4.1.1.jar"),
                        jarmodeManifest("4.1.1"),
                        List.of("org/springframework/boot/jarmode/tools/ToolsJarMode.class"))
                .toUri()
                .toURL());
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), null)) {
            DependencyInventory inventory = withClassPathInventory(
                    new DependencyCatalog(
                            new PathMatchingResourcePatternResolver(loader), () -> List.of("com.boosting")),
                    ".");

            assertThat(inventory.dependencies())
                    .extracting(DependencyDto::packageName, DependencyDto::version, DependencyDto::source)
                    .containsExactly(
                            tuple("com.example:resolved", "1.0", "CycloneDX SBOM"),
                            tuple(
                                    "org.springframework.boot:spring-boot-jarmode-tools",
                                    "4.1.1",
                                    "Spring Boot manifest"));
            assertThat(inventory.coverage())
                    .isEqualTo(DependencyCoverageDto.of(4, 0, List.of(), 2, List.of("cart.jar", "order.jar")));
            assertThat(inventory.coverage().archivesIdentified()).isEqualTo(2);
        }
    }

    @Test
    void recognizesFirstPartyAndJarmodeArchivesNestedInARepackagedJar() throws Exception {
        Path fatJar = repackagedJarWithContents(Map.of(
                "users.jar",
                jarBytes(manifest(Map.of()), List.of("com/boosting/user/User.class")),
                "spring-boot-jarmode-tools-4.1.1.jar",
                jarBytes(jarmodeManifest("4.1.1"), List.of("org/springframework/boot/jarmode/tools/Tools.class")),
                "shaded-1.0.jar",
                jarBytes(null, List.of("com/boosting/Shaded.class", "org/relocated/Library.class"))));

        DependencyInventory inventory = withClassPathInventory(
                new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")), fatJar.toString());

        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName)
                .containsExactly("org.springframework.boot:spring-boot-jarmode-tools");
        assertThat(inventory.coverage())
                .isEqualTo(DependencyCoverageDto.of(3, 1, List.of("shaded-1.0.jar"), 1, List.of("users.jar")));
    }

    @Test
    void keepsArchivesUnidentifiedWhenTheyAreNotProvablyFirstPartyOrBootArtifacts() throws Exception {
        Path lib = Files.createDirectories(tempDir.resolve("strict/BOOT-INF/lib"));
        Path shaded = writeJar(
                lib.resolve("module-with-shaded.jar"),
                null,
                List.of("com/boosting/Module.class", "com/google/common/Lists.class"));
        Path resources = writeJar(lib.resolve("assets.jar"), null, List.of("static/app.js"));
        Path sibling = writeJar(lib.resolve("sibling.jar"), null, List.of("com/boostingextra/Other.class"));
        Path wrongVersion = writeJar(
                lib.resolve("spring-boot-jarmode-tools-4.1.1.jar"),
                jarmodeManifest("4.1.0"),
                List.of("org/springframework/boot/jarmode/tools/Tools.class"));
        Path wrongTitle = writeJar(
                lib.resolve("spring-boot-jarmode-tools-4.2.0.jar"),
                manifest(Map.of("Implementation-Title", "Something Else", "Implementation-Version", "4.2.0")),
                List.of("org/example/Tools.class"));
        Path corrupt = Files.writeString(lib.resolve("broken.jar"), "not a zip file");
        String classPath = String.join(
                File.pathSeparator,
                shaded.toString(),
                resources.toString(),
                sibling.toString(),
                wrongVersion.toString(),
                wrongTitle.toString(),
                corrupt.toString());

        DependencyInventory inventory = withClassPathInventory(
                new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")), classPath);

        assertThat(inventory.dependencies()).isEmpty();
        assertThat(inventory.coverage())
                .isEqualTo(DependencyCoverageDto.of(
                        6,
                        6,
                        List.of(
                                "assets.jar",
                                "broken.jar",
                                "module-with-shaded.jar",
                                "sibling.jar",
                                "spring-boot-jarmode-tools-4.1.1.jar",
                                "spring-boot-jarmode-tools-4.2.0.jar")));
    }

    @Test
    void withoutBasePackagesModuleJarsStayUnidentified() throws Exception {
        Path module = writeJar(tempDir.resolve("cart.jar"), manifest(Map.of()), List.of("com/boosting/Cart.class"));

        assertThat(withClassPathInventory(new DependencyCatalog(emptyResolver(), List::of), module.toString())
                        .coverage())
                .isEqualTo(DependencyCoverageDto.of(1, 1, List.of("cart.jar")));
        assertThat(withClassPathInventory(
                                new DependencyCatalog(emptyResolver(), () -> {
                                    throw new IllegalStateException("no context");
                                }),
                                module.toString())
                        .coverage())
                .isEqualTo(DependencyCoverageDto.of(1, 1, List.of("cart.jar")));
    }

    @Test
    void boundsTheReportedFirstPartyNamesWhileKeepingTheCountExact() throws Exception {
        int total = DependencyCatalog.MAX_UNIDENTIFIED_ARCHIVES + 3;
        Map<String, byte[]> nested = new java.util.LinkedHashMap<>();
        byte[] module = jarBytes(null, List.of("com/boosting/Module.class"));
        for (int i = 0; i < total; i++) {
            nested.put("module-%04d.jar".formatted(i), module);
        }
        Path fatJar = repackagedJarWithContents(nested);

        DependencyCoverageDto coverage = withClassPathInventory(
                        new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")), fatJar.toString())
                .coverage();

        assertThat(coverage.status()).isEqualTo(DependencyCoverageDto.COMPLETE);
        assertThat(coverage.archivesFirstParty()).isEqualTo(total);
        assertThat(coverage.firstPartyArchives()).hasSize(DependencyCatalog.MAX_UNIDENTIFIED_ARCHIVES);
        assertThat(coverage.firstPartyArchivesTruncated()).isTrue();
    }

    /** As Spring Boot writes it: every library listed individually, the project module in {@code application}. */
    private static final String LAYERS_INDEX = """
            - "dependencies":
              - "BOOT-INF/lib/boosting-sdk.jar"
            - "spring-boot-loader":
              - "org/"
            - "snapshot-dependencies":
            - "application":
              - "BOOT-INF/classes/"
              - "BOOT-INF/classpath.idx"
              - "BOOT-INF/layers.idx"
              - "BOOT-INF/lib/users.jar"
              - "META-INF/"
            """;

    @Test
    void aLayersIndexKeepsDependencyLayerArchivesUnidentifiedEvenInTheApplicationNamespace() throws Exception {
        byte[] sdk = jarBytes(null, List.of("com/boosting/sdk/Client.class"));
        Path fatJar = repackagedJarWithContents(
                Map.of("users.jar", jarBytes(null, List.of("com/boosting/user/User.class")), "boosting-sdk.jar", sdk),
                LAYERS_INDEX,
                true);

        DependencyCoverageDto coverage = withClassPathInventory(
                        new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")), fatJar.toString())
                .coverage();

        assertThat(coverage)
                .isEqualTo(DependencyCoverageDto.of(2, 1, List.of("boosting-sdk.jar"), 1, List.of("users.jar")));
    }

    @Test
    void anExtractedLayersIndexKeepsDependencyLayerArchivesUnidentified() throws Exception {
        Path bootInf = Files.createDirectories(tempDir.resolve("extracted/BOOT-INF"));
        Files.writeString(bootInf.resolve("layers.idx"), LAYERS_INDEX);
        Path users = writeJar(bootInf.resolve("lib/users.jar"), null, List.of("com/boosting/user/User.class"));
        Path sdk = writeJar(bootInf.resolve("lib/boosting-sdk.jar"), null, List.of("com/boosting/sdk/Client.class"));

        DependencyCoverageDto coverage = withClassPathInventory(
                        new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")),
                        users.toString(),
                        sdk.toString())
                .coverage();

        assertThat(coverage)
                .isEqualTo(DependencyCoverageDto.of(2, 1, List.of("boosting-sdk.jar"), 1, List.of("users.jar")));
    }

    @Test
    void anInPlaceLayeredExtractionResolvesDependencyLayerArchivesThroughTheApplicationLayerIndex() throws Exception {
        // jarmode=tools extract --layers --launcher writes each layer to its own <layer>/BOOT-INF/ tree, and only
        // the application layer carries the index.
        Path root = tempDir.resolve("in-place");
        Path application = Files.createDirectories(root.resolve("application/BOOT-INF"));
        Files.writeString(application.resolve("layers.idx"), LAYERS_INDEX);
        Path users = writeJar(application.resolve("lib/users.jar"), null, List.of("com/boosting/user/User.class"));
        Path sdk = writeJar(
                root.resolve("dependencies/BOOT-INF/lib/boosting-sdk.jar"),
                null,
                List.of("com/boosting/sdk/Client.class"));

        DependencyCoverageDto coverage = withClassPathInventory(
                        new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")),
                        users.toString(),
                        sdk.toString())
                .coverage();

        assertThat(coverage)
                .isEqualTo(DependencyCoverageDto.of(2, 1, List.of("boosting-sdk.jar"), 1, List.of("users.jar")));
    }

    @Test
    void anApplicationLayerModuleMayLiveBesideTheLauncherPackage() throws Exception {
        // The launcher is in com.boosting.gateway; its sibling modules are in com.boosting.*. Only the archive the
        // index places in the application layer is widened to the parent package.
        Path bootInf = Files.createDirectories(tempDir.resolve("merged/BOOT-INF"));
        Files.writeString(bootInf.resolve("layers.idx"), LAYERS_INDEX);
        Path users = writeJar(bootInf.resolve("lib/users.jar"), null, List.of("com/boosting/user/User.class"));
        Path sdk = writeJar(bootInf.resolve("lib/boosting-sdk.jar"), null, List.of("com/boosting/sdk/Client.class"));
        Path loose = writeJar(tempDir.resolve("loose.jar"), null, List.of("com/boosting/loose/Loose.class"));

        DependencyCoverageDto coverage = withClassPathInventory(
                        new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting.gateway")),
                        users.toString(),
                        sdk.toString(),
                        loose.toString())
                .coverage();

        assertThat(coverage)
                .isEqualTo(DependencyCoverageDto.of(
                        3, 2, List.of("boosting-sdk.jar", "loose.jar"), 1, List.of("users.jar")));
    }

    @Test
    void aBareNameCarriedByTwoDifferentArchivesIsNeverFirstParty() throws Exception {
        // The census counts one users.jar; vouching for the first copy must not hide the second one's code.
        Path first = writeJar(tempDir.resolve("a/users.jar"), null, List.of("com/boosting/user/User.class"));
        Path second = writeJar(tempDir.resolve("b/users.jar"), null, List.of("org/vendor/Library.class"));

        DependencyCoverageDto coverage = withClassPathInventory(
                        new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")),
                        first.toString(),
                        second.toString())
                .coverage();

        assertThat(coverage).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("users.jar")));
    }

    @Test
    void aShadowedDuplicateArchiveIsNeverMarkedIdentifiedEvenWhenItsNameMatchesAResolvedCoordinate() throws Exception {
        Path first = plainJar("a/resolved-1.0.0.jar");
        Path second = plainJar("b/resolved-1.0.0.jar");
        ResourcePatternResolver resolver = sbomResolver("""
                {"components": [{"purl": "pkg:maven/com.example/resolved@1.0.0"}]}
                """);

        DependencyCoverageDto coverage = withClassPathInventory(resolver, first.toString(), second.toString())
                .coverage();

        assertThat(coverage).isEqualTo(DependencyCoverageDto.of(1, 1, List.of("resolved-1.0.0.jar")));
    }

    @Test
    void excludesTheHostApplicationFromMavenDescriptorsWhileKeepingShadedAndLibrarySbomDependencies() throws Exception {
        Path fatJar =
                repackagedJar("app.jar", "BOOT-INF/lib/", List.of("widget-1.2.3.jar", "embedded-sbom-lib-1.0.jar"));
        Resource appFromSbom = new ByteArrayResource(
                "groupId=com.example\nartifactId=demo-app\nversion=0.0.1\n".getBytes(StandardCharsets.UTF_8));
        Resource appFromBootInfClasses = descriptorAtUrl(
                "jar:file:/app/app.jar!/BOOT-INF/classes/META-INF/maven/com.example/app/pom.properties",
                "com.example",
                "app",
                "0.0.1");
        Resource appFromNestedBootInfClasses = descriptorAtUri(
                "jar:nested:/app/app.jar/!BOOT-INF/classes/!/META-INF/maven/com.example/app/pom.properties",
                "com.example",
                "app",
                "0.0.1");
        Resource appFromOuterJarRoot = descriptorAtUrl(
                "jar:file:/app/app.jar!/META-INF/maven/com.example/app/pom.properties", "com.example", "app", "0.0.1");
        Resource shadedIntoAppClasses = descriptorAtUrl(
                "jar:file:/app/app.jar!/BOOT-INF/classes/META-INF/maven/org.yaml/snakeyaml/pom.properties",
                "org.yaml",
                "snakeyaml",
                "1.26");
        Resource widgetDescriptor = descriptorAtUrl(
                "jar:file:/app/app.jar!/BOOT-INF/lib/widget-1.2.3.jar!/META-INF/maven/com.acme/widget/pom.properties",
                "com.acme",
                "widget",
                "1.2.3");
        Resource libraryWithOwnSbomDescriptor = descriptorAtUrl(
                "jar:file:/app/app.jar!/BOOT-INF/lib/embedded-sbom-lib-1.0.jar!/META-INF/maven/org.thirdparty/embedded-sbom-lib/pom.properties",
                "org.thirdparty",
                "embedded-sbom-lib",
                "1.0");
        Resource libraryOwnedSbom = sbomResourceAtUrl(
                "jar:file:/app/app.jar!/BOOT-INF/lib/embedded-sbom-lib-1.0.jar!/META-INF/sbom/bom.json", """
                {
                  "metadata": {"component": {"purl": "pkg:maven/org.thirdparty/embedded-sbom-lib@1.0"}},
                  "components": []
                }
                """);
        ResourcePatternResolver resolver = patternResolver(Map.of(
                "classpath*:META-INF/sbom/application.cdx.json",
                List.of(sbomResource("""
                        {
                          "metadata": {"component": {"purl": "pkg:maven/com.example/demo-app@0.0.1"}},
                          "components": []
                        }
                        """)),
                "classpath*:META-INF/sbom/bom.json",
                List.of(libraryOwnedSbom),
                "classpath*:META-INF/maven/*/*/pom.properties",
                List.of(
                        appFromSbom,
                        appFromBootInfClasses,
                        appFromNestedBootInfClasses,
                        appFromOuterJarRoot,
                        shadedIntoAppClasses,
                        widgetDescriptor,
                        libraryWithOwnSbomDescriptor)));

        DependencyInventory inventory = withClassPathInventory(resolver, fatJar.toString());

        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName)
                .containsExactly("com.acme:widget", "org.thirdparty:embedded-sbom-lib", "org.yaml:snakeyaml");
        assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(2, 0, List.of()));
    }

    @Test
    void anExplodedWarHonorsItsLayersIndex() throws Exception {
        Path webInf = Files.createDirectories(tempDir.resolve("war/WEB-INF"));
        Files.writeString(webInf.resolve("layers.idx"), """
                - "dependencies":
                  - "WEB-INF/lib/boosting-sdk.jar"
                - "application":
                  - "WEB-INF/lib/users.jar"
                """);
        Path users = writeJar(webInf.resolve("lib/users.jar"), null, List.of("com/boosting/user/User.class"));
        Path sdk = writeJar(webInf.resolve("lib/boosting-sdk.jar"), null, List.of("com/boosting/sdk/Client.class"));

        DependencyCoverageDto coverage = withClassPathInventory(
                        new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")),
                        users.toString(),
                        sdk.toString())
                .coverage();

        assertThat(coverage)
                .isEqualTo(DependencyCoverageDto.of(2, 1, List.of("boosting-sdk.jar"), 1, List.of("users.jar")));
    }

    @Test
    void anUnreadableLayersIndexPlacesNoArchiveInTheApplicationLayer() throws Exception {
        Path fatJar = repackagedJarWithContents(
                Map.of("users.jar", jarBytes(null, List.of("com/boosting/user/User.class"))),
                "this is not a layers index\n",
                true);

        assertThat(withClassPathInventory(
                                new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")),
                                fatJar.toString())
                        .coverage())
                .isEqualTo(DependencyCoverageDto.of(1, 1, List.of("users.jar")));
    }

    @Test
    void aJarmodeToolsManifestWithoutTheToolsClassesIsNotIdentified() throws Exception {
        Path forged = writeJar(
                tempDir.resolve("spring-boot-jarmode-tools-4.1.1.jar"),
                jarmodeManifest("4.1.1"),
                List.of("org/example/Payload.class"));
        Path mixed = writeJar(
                tempDir.resolve("mixed/spring-boot-jarmode-tools-4.1.2.jar"),
                jarmodeManifest("4.1.2"),
                List.of("org/springframework/boot/jarmode/tools/Tools.class", "org/example/Payload.class"));

        DependencyInventory inventory = withClassPathInventory(
                new DependencyCatalog(emptyResolver(), () -> List.of()), forged.toString(), mixed.toString());

        assertThat(inventory.coverage())
                .isEqualTo(DependencyCoverageDto.of(
                        2, 2, List.of("spring-boot-jarmode-tools-4.1.1.jar", "spring-boot-jarmode-tools-4.1.2.jar")));
        assertThat(inventory.dependencies()).isEmpty();
    }

    @Test
    void compressedNestedArchivesAndTooBroadBasePackagesAreNotInspectedForFirstParty() throws Exception {
        Path deflated = repackagedJarWithContents(
                Map.of("users.jar", jarBytes(null, List.of("com/boosting/user/User.class"))), null, false);
        assertThat(withClassPathInventory(
                                new DependencyCatalog(emptyResolver(), () -> List.of("com.boosting")),
                                deflated.toString())
                        .coverage())
                .isEqualTo(DependencyCoverageDto.of(1, 1, List.of("users.jar")));

        Path vendor = writeJar(tempDir.resolve("vendor.jar"), null, List.of("com/vendor/Library.class"));
        assertThat(withClassPathInventory(
                                new DependencyCatalog(emptyResolver(), () -> List.of("com")), vendor.toString())
                        .coverage())
                .isEqualTo(DependencyCoverageDto.of(1, 1, List.of("vendor.jar")));
    }

    // -----------------------------------------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------------------------------------

    private URLClassLoader explodedLoader(String sbom, List<String> archives) throws IOException {
        Path root = tempDir.resolve("exploded app+layout");
        Path classes = Files.createDirectories(root.resolve("BOOT-INF/classes"));
        Path sbomFile = classes.resolve("META-INF/sbom/application.cdx.json");
        Files.createDirectories(sbomFile.getParent());
        Files.writeString(sbomFile, sbom);
        List<URL> urls = new ArrayList<>();
        urls.add(classes.toUri().toURL());
        for (String archive : archives) {
            urls.add(plainJar("exploded app+layout/BOOT-INF/lib/" + archive)
                    .toUri()
                    .toURL());
        }
        return new URLClassLoader(urls.toArray(new URL[0]), null);
    }

    private Path repackagedJar(String name, String libraryPrefix, List<String> nestedArchives) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Spring-Boot-Lib", libraryPrefix);
        Path jar = tempDir.resolve(name);
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream jarOut = new JarOutputStream(out, manifest)) {
            jarOut.putNextEntry(new ZipEntry("BOOT-INF/classes/com/example/App.class"));
            jarOut.closeEntry();
            for (String nested : nestedArchives) {
                jarOut.putNextEntry(new ZipEntry(libraryPrefix + nested));
                jarOut.closeEntry();
            }
        }
        return jar;
    }

    private static Manifest manifest(Map<String, String> attributes) {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.forEach(manifest.getMainAttributes()::putValue);
        return manifest;
    }

    private static Manifest jarmodeManifest(String version) {
        return manifest(Map.of(
                "Implementation-Title",
                "Spring Boot Jarmode Tools",
                "Implementation-Version",
                version,
                "Automatic-Module-Name",
                "spring.boot.jarmode.tools"));
    }

    private static byte[] jarBytes(Manifest manifest, List<String> entries) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (JarOutputStream jarOut =
                manifest == null ? new JarOutputStream(bytes) : new JarOutputStream(bytes, manifest)) {
            for (String entry : entries) {
                jarOut.putNextEntry(new ZipEntry(entry));
                jarOut.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] licenseJar(String pom, String bundleLicense) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        Manifest manifest = manifest(bundleLicense == null ? Map.of() : Map.of("Bundle-License", bundleLicense));
        try (JarOutputStream jar = new JarOutputStream(bytes, manifest)) {
            if (pom != null) {
                jar.putNextEntry(new ZipEntry("META-INF/maven/com.example/widget/pom.xml"));
                jar.write(pom.getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static Path writeJar(Path jar, Manifest manifest, List<String> entries) throws IOException {
        Files.createDirectories(jar.getParent());
        Files.write(jar, jarBytes(manifest, entries));
        return jar;
    }

    /** A repackaged JAR whose {@code BOOT-INF/lib/} entries are real, stored archives, as Boot writes them. */
    private Path repackagedJarWithContents(Map<String, byte[]> nestedArchives) throws IOException {
        return repackagedJarWithContents(nestedArchives, null, true);
    }

    private Path repackagedJarWithContents(Map<String, byte[]> nestedArchives, String layersIndex, boolean stored)
            throws IOException {
        Manifest manifest = manifest(Map.of("Spring-Boot-Lib", "BOOT-INF/lib/"));
        Path jar = tempDir.resolve("repackaged-app.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream jarOut = new JarOutputStream(out, manifest)) {
            jarOut.putNextEntry(new ZipEntry("BOOT-INF/classes/com/boosting/App.class"));
            jarOut.closeEntry();
            if (layersIndex != null) {
                jarOut.putNextEntry(new ZipEntry("BOOT-INF/layers.idx"));
                jarOut.write(layersIndex.getBytes(StandardCharsets.UTF_8));
                jarOut.closeEntry();
            }
            for (Map.Entry<String, byte[]> nested : nestedArchives.entrySet()) {
                byte[] content = nested.getValue();
                ZipEntry entry = new ZipEntry("BOOT-INF/lib/" + nested.getKey());
                if (!stored) {
                    jarOut.putNextEntry(entry);
                    jarOut.write(content);
                    jarOut.closeEntry();
                    continue;
                }
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(content.length);
                entry.setCompressedSize(content.length);
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(content);
                entry.setCrc(crc.getValue());
                jarOut.putNextEntry(entry);
                jarOut.write(content);
                jarOut.closeEntry();
            }
        }
        return jar;
    }

    @Test
    void theBootUiAgentJarIsNeitherALibraryNorAnUnidentifiedArchive() throws Exception {
        Path repository = tempDir.resolve("repository");
        Path agent = repository.resolve("com/julien-dubois/bootui/bootui-agent/1.19.0/bootui-agent-1.19.0.jar");
        Files.createDirectories(agent.getParent());
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("BootUI-Agent-Protocol", "1");
        try (OutputStream out = Files.newOutputStream(agent);
                JarOutputStream jarOut = new JarOutputStream(out, manifest)) {
            jarOut.putNextEntry(new ZipEntry("io/github/jdubois/bootui/agent/AgentLauncher.class"));
            jarOut.closeEntry();
        }
        Path library = plainJar("repository/org/acme/widget/1.0.0/widget-1.0.0.jar");
        Set<Path> agents = AgentJars.fromJvmArguments(List.of("-javaagent:" + agent));

        DependencyInventory inventory = withClassPathInventory(
                new DependencyCatalog(emptyResolver(), List::of, () -> agents), agent.toString(), library.toString());
        DependencyInventory unaware = withClassPathInventory(
                new DependencyCatalog(emptyResolver(), List::of, Set::of), agent.toString(), library.toString());

        assertThat(agents).containsExactly(agent.toAbsolutePath().normalize());
        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName)
                .containsExactly("org.acme:widget");
        assertThat(inventory.coverage()).isEqualTo(DependencyCoverageDto.of(1, 0, List.of()));
        assertThat(unaware.dependencies())
                .as("without recognizing it, the agent jar reads as a library")
                .extracting(DependencyDto::packageName)
                .contains("com.julien-dubois.bootui:bootui-agent");
    }

    @Test
    void skipsOversizedSbomStreamsWithoutReadingUnboundedInputOrDiscardingValidSources() {
        java.util.concurrent.atomic.AtomicLong bytesRead = new java.util.concurrent.atomic.AtomicLong();
        long virtualSize = DependencyCatalog.MAX_SBOM_BYTES * 4L;
        Resource oversizedSbom = new ByteArrayResource(new byte[0], "oversized.cdx.json") {
            @Override
            public InputStream getInputStream() {
                byte[] prefix = "{\"components\":[".getBytes(StandardCharsets.UTF_8);
                return new InputStream() {
                    private long position;

                    @Override
                    public int read() {
                        if (position >= virtualSize) {
                            return -1;
                        }
                        byte next = position < prefix.length ? prefix[(int) position] : (byte) ' ';
                        position++;
                        bytesRead.incrementAndGet();
                        return next & 0xFF;
                    }

                    @Override
                    public int read(byte[] buffer, int offset, int length) {
                        if (length == 0) {
                            return 0;
                        }
                        if (position >= virtualSize) {
                            return -1;
                        }
                        int count = (int) Math.min(length, virtualSize - position);
                        for (int i = 0; i < count; i++) {
                            long idx = position + i;
                            buffer[offset + i] = idx < prefix.length ? prefix[(int) idx] : (byte) ' ';
                        }
                        position += count;
                        bytesRead.addAndGet(count);
                        return count;
                    }
                };
            }
        };
        Resource fallbackBom = sbomResource("""
                {"components": [{"purl": "pkg:maven/com.example/valid-after-oversized@1.2.3"}]}
                """);
        ResourcePatternResolver resolver = patternResolver(Map.of(
                "classpath*:META-INF/sbom/application.cdx.json",
                List.of(oversizedSbom),
                "classpath*:META-INF/sbom/bom.json",
                List.of(fallbackBom)));

        DependencyInventory inventory = withClassPathInventory(resolver, "");

        assertThat(bytesRead.get())
                .isGreaterThan((long) DependencyCatalog.MAX_SBOM_BYTES)
                .isLessThanOrEqualTo(DependencyCatalog.MAX_SBOM_BYTES + 16_384L);
        assertThat(inventory.dependencies())
                .extracting(DependencyDto::packageName)
                .containsExactly("com.example:valid-after-oversized");
    }

    @Test
    void boundsNestedSbomComponentDepthIterativelyAndPreservesUnambiguousRepositoryUrls() {
        StringBuilder deepJson = new StringBuilder("{\"components\":[");
        int totalDepth = DependencyCatalog.MAX_SBOM_COMPONENT_DEPTH + 6;
        for (int depth = 1; depth <= totalDepth; depth++) {
            deepJson.append("{\"purl\":\"pkg:maven/com.example/depth-")
                    .append(depth)
                    .append("@1.0.0?repository_url=https%3A%2F%2Fmaven.google.com\"");
            if (depth < totalDepth) {
                deepJson.append(",\"components\":[");
            }
        }
        for (int depth = 1; depth <= totalDepth; depth++) {
            deepJson.append("}");
            if (depth < totalDepth) {
                deepJson.append("]");
            }
        }
        deepJson.append(
                ",{\"purl\":\"pkg:maven/com.example/conflicting@1.0.0?repository_url=https://maven.google.com\"}");
        deepJson.append(",{\"purl\":\"pkg:maven/com.example/conflicting@1.0.0\"}");
        deepJson.append("]}");

        DependencyInventory inventory = withClassPathInventory(sbomResolver(deepJson.toString()), "");

        assertThat(inventory.dependencies())
                .extracting(DependencyDto::artifactId)
                .contains("depth-1", "depth-" + DependencyCatalog.MAX_SBOM_COMPONENT_DEPTH, "conflicting")
                .doesNotContain("depth-" + (DependencyCatalog.MAX_SBOM_COMPONENT_DEPTH + 1));
        DependencyDto depthOne = inventory.dependencies().stream()
                .filter(d -> d.artifactId().equals("depth-1"))
                .findFirst()
                .orElseThrow();
        DependencyDto conflicting = inventory.dependencies().stream()
                .filter(d -> d.artifactId().equals("conflicting"))
                .findFirst()
                .orElseThrow();
        assertThat(inventory.repositoryUrl(depthOne)).isEqualTo("https://maven.google.com");
        assertThat(inventory.repositoryUrl(conflicting)).isNull();
    }

    private Path plainJar(String name) throws IOException {
        Path jar = tempDir.resolve(name);
        Files.createDirectories(jar.getParent());
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream jarOut = new JarOutputStream(out)) {
            jarOut.putNextEntry(new ZipEntry("com/example/Library.class"));
            jarOut.closeEntry();
        }
        return jar;
    }

    private List<DependencyDto> withClassPath(ResourcePatternResolver resolver, String... entries) {
        return withClassPathInventory(resolver, entries).dependencies();
    }

    private DependencyInventory withClassPathInventory(ResourcePatternResolver resolver, String... entries) {
        return withClassPathInventory(new DependencyCatalog(resolver), entries);
    }

    private DependencyInventory withClassPathInventory(DependencyProvider catalog, String... entries) {
        String previousClassPath = System.getProperty("java.class.path");
        try {
            System.setProperty("java.class.path", String.join(File.pathSeparator, entries));
            return catalog.inventory();
        } finally {
            if (previousClassPath == null) {
                System.clearProperty("java.class.path");
            } else {
                System.setProperty("java.class.path", previousClassPath);
            }
        }
    }

    private static final byte[] WIDGET_DESCRIPTOR =
            "groupId=com.acme\nartifactId=widget\nversion=1.2.3\n".getBytes(StandardCharsets.UTF_8);

    private static Resource descriptorAtUrl(String url) {
        return new ByteArrayResource(WIDGET_DESCRIPTOR) {
            @Override
            public URL getURL() throws IOException {
                return URI.create(url).toURL();
            }
        };
    }

    private static Resource descriptorAtUrl(String url, String groupId, String artifactId, String version) {
        byte[] bytes = ("groupId=" + groupId + "\nartifactId=" + artifactId + "\nversion=" + version + "\n")
                .getBytes(StandardCharsets.UTF_8);
        return new ByteArrayResource(bytes) {
            @Override
            public URL getURL() throws IOException {
                return URI.create(url).toURL();
            }
        };
    }

    private static Resource descriptorAtUri(String uri, String groupId, String artifactId, String version) {
        byte[] bytes = ("groupId=" + groupId + "\nartifactId=" + artifactId + "\nversion=" + version + "\n")
                .getBytes(StandardCharsets.UTF_8);
        return new ByteArrayResource(bytes) {
            @Override
            public URI getURI() {
                return URI.create(uri);
            }
        };
    }

    private static Resource sbomResourceAtUrl(String url, String json) {
        return new ByteArrayResource(json.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public URL getURL() throws IOException {
                return URI.create(url).toURL();
            }
        };
    }

    private static Resource descriptorAtUri(String uri) {
        return new ByteArrayResource(WIDGET_DESCRIPTOR) {
            @Override
            public URI getURI() {
                return URI.create(uri);
            }
        };
    }

    private static Resource sbomResource(String json) {
        return new ByteArrayResource(json.getBytes(StandardCharsets.UTF_8), "application.cdx.json");
    }

    private static Resource failingResource(String description) {
        return new ByteArrayResource(new byte[0]) {
            @Override
            public InputStream getInputStream() throws IOException {
                throw new IOException("unreadable");
            }

            @Override
            public String getDescription() {
                return description;
            }
        };
    }

    private static ResourcePatternResolver sbomResolver(String json) {
        return patternResolver(Map.of("classpath*:META-INF/sbom/application.cdx.json", List.of(sbomResource(json))));
    }

    private static ResourcePatternResolver emptyResolver() {
        return patternResolver(Map.of());
    }

    /**
     * A resolver that answers per pattern. The catalogue now queries several patterns, so a resolver that
     * returned the same resources for every pattern would feed SBOM bytes to the Maven-descriptor reader and
     * vice versa, testing something the runtime never does.
     */
    private static ResourcePatternResolver patternResolver(Map<String, List<Resource>> resourcesByPattern) {
        return patternResolver(resourcesByPattern, null);
    }

    private static ResourcePatternResolver patternResolver(
            Map<String, List<Resource>> resourcesByPattern, ClassLoader classLoader) {
        return new ResourcePatternResolver() {
            @Override
            public Resource[] getResources(String locationPattern) {
                return resourcesByPattern
                        .getOrDefault(locationPattern, List.of())
                        .toArray(new Resource[0]);
            }

            @Override
            public Resource getResource(String location) {
                return new ByteArrayResource(new byte[0]);
            }

            @Override
            public ClassLoader getClassLoader() {
                return classLoader;
            }
        };
    }
}
