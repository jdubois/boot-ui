package io.github.jdubois.bootui.standalone;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.dto.DependenciesReport;
import io.github.jdubois.bootui.core.dto.DependencyAssessmentDto;
import io.github.jdubois.bootui.core.dto.DependencyCoverageDto;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.engine.inventory.VulnerabilityReach;
import io.github.jdubois.bootui.engine.javaagent.AgentJars;
import io.github.jdubois.bootui.engine.vulnerabilities.ArchiveNames;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyReports;
import io.github.jdubois.bootui.engine.vulnerabilities.PackageUrls;
import io.github.jdubois.bootui.engine.vulnerabilities.ZipDirectory;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Supplier;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;

/** One lazy snapshot of the plain JVM classpath. Never enumerate loaders or follow manifest class paths. */
final class StandaloneDependencies {
    private static final int MAX_PATHS = 512;
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final int MAX_POM_BYTES = 16 * 1024;
    private static final int MAX_SBOM_BYTES = 1024 * 1024;
    private static final List<String> SBOMS = List.of("META-INF/sbom/application.cdx.json", "META-INF/sbom/bom.json");
    private static final Pattern POM = Pattern.compile("META-INF/maven/[^/]+/[^/]+/pom\\.properties");
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._+-]{0,199}");
    private static final SecretMasker MASKER = new SecretMasker();
    // Match the standalone runtime by Maven identity, never by archive name or inferred ownership.
    private static final Set<String> RUNTIME_LIBRARIES = Set.of(
            "com.tngtech.archunit:archunit",
            "io.micrometer:micrometer-commons",
            "io.micrometer:micrometer-core",
            "io.micrometer:micrometer-observation",
            "org.hdrhistogram:HdrHistogram",
            "org.jspecify:jspecify",
            "org.slf4j:slf4j-api");

    private final Supplier<String> classPath;
    private final boolean isolated;
    private DependenciesReport snapshot;

    StandaloneDependencies() {
        this(() -> System.getProperty("java.class.path", ""));
    }

    StandaloneDependencies(Supplier<String> classPath) {
        this(classPath, StandaloneSettings.isolated());
    }

    StandaloneDependencies(Supplier<String> classPath, boolean isolated) {
        this.classPath = classPath;
        this.isolated = isolated;
    }

    synchronized DependenciesReport report() {
        if (snapshot == null) snapshot = new Inventory().read(classPath.get());
        return snapshot;
    }

    private final class Inventory {
        private final Map<String, DependencyDto> dependencies = new LinkedHashMap<>();
        private final List<String> unidentified = new ArrayList<>();
        private int archives;
        private boolean skipped;
        private int archiveEntriesLeft = 500_000;
        private int directoryEntriesLeft = 4096;
        private int descriptorsLeft = 2048;
        private int sbomsLeft = 4;
        private int componentsLeft = 2048;

        DependenciesReport read(String classPath) {
            Set<Path> seen = new HashSet<>();
            String[] entries = classPath.split(File.pathSeparator, MAX_PATHS + 1);
            skipped = entries.length > MAX_PATHS;
            for (int i = 0; i < Math.min(entries.length, MAX_PATHS); i++) {
                String entry = entries[i];
                if (entry.isBlank() || entry.startsWith("//") || entry.startsWith("\\\\")) {
                    skipped = true;
                    continue;
                }
                try {
                    Path path = Path.of(entry).toAbsolutePath().normalize();
                    if (!seen.add(path)) continue;
                    String name = ArchiveNames.jarFileName(entry);
                    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                        directory(path);
                    } else if (name != null) {
                        archive(path, name);
                    } else {
                        skipped = true;
                    }
                } catch (IOException | UncheckedIOException | IllegalArgumentException | SecurityException ex) {
                    skipped = true;
                }
            }

            // SBOM rows and exploded descriptors are not proof of the identity of a particular JAR.
            var coverage = (archives == 0 && !dependencies.isEmpty()) || (skipped && unidentified.isEmpty())
                    ? DependencyCoverageDto.unavailable()
                    : DependencyCoverageDto.of(
                            archives,
                            unidentified.size(),
                            unidentified.stream().limit(200).toList());
            String message = isolated
                    ? "BootUI runs separately and does not add its libraries to the application classpath."
                    : "BootUI runtime libraries may also be used by your application. Libraries loaded outside "
                            + "the JVM launch classpath may be missing.";
            if (!isolated && !unidentified.isEmpty()) {
                message += " Unidentified JARs may also belong to BootUI.";
            }
            message += " Vulnerability scanning is unavailable.";
            if (skipped) {
                message += " Some classpath entries or metadata were unreadable, unrecognized or over the limit.";
            }
            var report = DependencyReports.report(
                    "Unavailable",
                    false,
                    "DISABLED",
                    message,
                    null,
                    0,
                    0,
                    List.copyOf(dependencies.values()),
                    coverage,
                    null);
            return VulnerabilityReach.unavailable(report, "Plain Java does not collect class-load evidence.");
        }

        private void archive(Path path, String name) {
            archives++;
            boolean identified = false;
            try {
                if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || archiveEntriesLeft <= 0) {
                    throw new IOException("Archive unavailable");
                }
                ZipDirectory.Source source = offset -> {
                    var input = Files.newInputStream(path, NOFOLLOW_LINKS);
                    try {
                        input.skipNBytes(offset);
                        return input;
                    } catch (IOException ex) {
                        input.close();
                        throw ex;
                    }
                };
                var entries = ZipDirectory.read(source, Files.size(path));
                archiveEntriesLeft -= entries.size();
                if (archiveEntriesLeft < 0) throw new IOException("Archive entry limit reached");
                for (var entry : entries) {
                    if (!JarFile.MANIFEST_NAME.equalsIgnoreCase(entry.name())) continue;
                    byte[] bytes = ZipDirectory.readEntry(source, entry, MAX_MANIFEST_BYTES);
                    var attributes = new Manifest(new ByteArrayInputStream(bytes)).getMainAttributes();
                    if (attributes.getValue(AgentJars.PROTOCOL_ATTRIBUTE) != null) {
                        archives--;
                        return;
                    }
                    if (attributes.containsKey(Attributes.Name.CLASS_PATH)) skipped = true;
                    break;
                }
                for (var entry : entries) {
                    String resource = entry.name();
                    if (ArchiveNames.jarFileName(resource) != null) skipped = true;
                    if (POM.matcher(resource).matches() || SBOMS.contains(resource)) {
                        identified |= metadata(resource, limit -> ZipDirectory.readEntry(source, entry, limit));
                    }
                }
            } catch (IOException | IllegalArgumentException | SecurityException ex) {
                skipped = true;
            }
            if (!identified) unidentified.add(safe(name) ? name : "Unidentified JAR");
        }

        private void directory(Path root) throws IOException {
            Path meta = root.resolve("META-INF");
            if (!Files.isDirectory(meta, NOFOLLOW_LINKS)) return;
            if (Files.isDirectory(meta.resolve("sbom"), NOFOLLOW_LINKS)) {
                for (String name : SBOMS) {
                    Path file = root.resolve(name);
                    if (Files.isRegularFile(file, NOFOLLOW_LINKS)) metadata(name, limit -> bytes(file, limit));
                }
            }
            Path maven = meta.resolve("maven");
            if (!Files.isDirectory(maven, NOFOLLOW_LINKS)) return;
            try (var files = Files.walk(maven, 3)) {
                var iterator = files.iterator();
                while (iterator.hasNext()) {
                    if (--directoryEntriesLeft < 0) {
                        skipped = true;
                        return;
                    }
                    Path file = iterator.next();
                    String name = root.relativize(file).toString().replace(File.separatorChar, '/');
                    if (POM.matcher(name).matches() && Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                        metadata(name, limit -> bytes(file, limit));
                    }
                }
            }
        }

        private static byte[] bytes(Path file, int limit) throws IOException {
            try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(limit + 1);
                if (bytes.length > limit) throw new IOException("Oversized metadata");
                return bytes;
            }
        }

        @FunctionalInterface
        private interface Resource {
            byte[] read(int limit) throws IOException;
        }

        /** Only a valid descriptor identifies its containing archive, even if its GAV was already seen. */
        private boolean metadata(String name, Resource resource) {
            try {
                if (SBOMS.contains(name)) {
                    if (--sbomsLeft < 0) {
                        skipped = true;
                        return false;
                    }
                    var bom = JsonValue.parseStrict(new String(resource.read(MAX_SBOM_BYTES), StandardCharsets.UTF_8));
                    var format = bom.get("bomFormat");
                    if (format.isMissing() || "CycloneDX".equals(format.asString(null))) {
                        components(bom.get("components"), 0);
                    } else {
                        skipped = true;
                    }
                    return false;
                }
                if (--descriptorsLeft >= 0) {
                    var pom = new Properties();
                    pom.load(new ByteArrayInputStream(resource.read(MAX_POM_BYTES)));
                    return add(
                            pom.getProperty("groupId", "").trim(),
                            pom.getProperty("artifactId", "").trim(),
                            pom.getProperty("version", "").trim(),
                            "Maven metadata");
                }
            } catch (IOException | IllegalArgumentException | JsonParseException | SecurityException ex) {
                // Report the gap without disclosing parser input or a local path.
            }
            skipped = true;
            return false;
        }

        private void components(JsonValue nodes, int depth) {
            if (!nodes.isArray() || depth > 32) {
                skipped = true;
                return;
            }
            for (var component : nodes.values()) {
                if (--componentsLeft < 0) {
                    skipped = true;
                    return;
                }
                if (excluded(component)) continue;
                String purl = component.get("purl").asString("");
                var gav = purl.length() <= 4096 ? PackageUrls.mavenCoordinates(purl) : null;
                if (gav == null) skipped = true;
                else add(gav.groupId(), gav.artifactId(), gav.version(), "CycloneDX SBOM");
                if (!component.get("components").isMissing()) components(component.get("components"), depth + 1);
            }
        }

        private static boolean excluded(JsonValue component) {
            if ("excluded".equalsIgnoreCase(component.get("scope").asString("").trim())) return true;
            for (var property : component.get("properties").values()) {
                if ("cdx:maven:package:test"
                                .equalsIgnoreCase(
                                        property.get("name").asString("").trim())
                        && "true"
                                .equalsIgnoreCase(
                                        property.get("value").asString("").trim())) return true;
            }
            return false;
        }

        private boolean add(String group, String artifact, String version, String source) {
            if (!safe(group) || !safe(artifact) || !safe(version)) {
                skipped = true;
                return false;
            }
            String name = group + ":" + artifact;
            if ("com.julien-dubois.bootui".equals(group)) {
                source = "BootUI module (" + source + ")";
            } else if (!isolated && RUNTIME_LIBRARIES.contains(name)) {
                source = "BootUI runtime library (" + source + ")";
            }
            var dependency = new DependencyDto(
                    group, artifact, version, name, source, 0, "NONE", List.of(), DependencyAssessmentDto.unknown());
            dependencies.putIfAbsent(name + ":" + version, dependency);
            return true;
        }

        private static boolean safe(String value) {
            return SEGMENT.matcher(value).matches() && !value.contains("..") && !MASKER.shouldMask("coordinate", value);
        }
    }
}
