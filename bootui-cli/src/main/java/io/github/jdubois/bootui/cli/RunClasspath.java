package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compare resolved artifacts, not filenames: Spring Boot's Maven plugin prepends additional entries. */
final class RunClasspath {
    static final String GROUP = "com.julien-dubois.bootui";
    static final String STARTER = "bootui-spring-boot-starter";
    static final String AGENT = "bootui-agent";
    static final String BOOT = "org.springframework.boot";
    private static final Pattern ARTIFACT =
            Pattern.compile("([^:]+):([^:]+):([^:]+):(?:([^:]+):)?([^:]+):(compile|runtime|provided|system|test):(.+)");

    record Key(String group, String name, String type, String classifier) {
        static Key jar(String group, String name) {
            return new Key(group, name, "jar", null);
        }

        boolean logging() {
            return group.equals("ch.qos.logback")
                    || group.equals("org.apache.logging.log4j")
                    || (group.equals("org.slf4j") && !name.equals("slf4j-api"))
                    || (group.equals(BOOT) && name.equals("spring-boot-starter-logging"));
        }
    }

    record Artifact(Key key, String version, Path path) {}

    record Selection(List<Path> jars, Path agent) {}

    private final Map<Key, Artifact> artifacts = new LinkedHashMap<>();

    List<Artifact> entries() {
        return List.copyOf(artifacts.values());
    }

    static RunClasspath read(Path listing) throws IOException {
        RunClasspath result = new RunClasspath();
        for (String line : Files.readAllLines(listing)) {
            String entry = line.strip();
            if (entry.isEmpty() || entry.equals("The following files have been resolved:") || entry.equals("none")) {
                continue;
            }
            int module = entry.indexOf(" -- module ");
            if (module >= 0) {
                entry = entry.substring(0, module);
            }
            if (entry.endsWith(" (optional)")) {
                entry = entry.substring(0, entry.length() - " (optional)".length());
            }
            Matcher match = ARTIFACT.matcher(entry);
            if (!match.matches()) {
                throw new IOException(
                        "Cannot identify all resolved application dependencies. Check the build's dependency listing.");
            }
            if (match.group(6).equals("test")) {
                continue;
            }
            Key key = new Key(match.group(1), match.group(2), match.group(3), match.group(4));
            Path path = Path.of(match.group(7));
            if (!path.isAbsolute() || !Files.isRegularFile(path)) {
                throw new IOException("Missing resolved file for " + key.group + ":" + key.name);
            }
            Artifact artifact = new Artifact(key, match.group(5), path);
            Artifact previous = result.artifacts.putIfAbsent(key, artifact);
            if (previous != null && !previous.equals(artifact)) {
                throw new IOException("Ambiguous versions of " + key.group + ":" + key.name);
            }
        }
        return result;
    }

    String springVersion() throws IOException {
        Artifact boot = artifacts.get(Key.jar(BOOT, "spring-boot"));
        if (boot == null
                || !boot.version.matches("4\\.\\d+\\.[\\w.-]+")
                || !(artifacts.containsKey(Key.jar("org.springframework", "spring-webmvc"))
                        || artifacts.containsKey(Key.jar("org.springframework", "spring-webflux")))) {
            throw new IOException("Select a Spring Boot 4 MVC or WebFlux JVM application module.");
        }
        checkFramework(boot.version, this);
        return boot.version;
    }

    private void checkFramework(String boot, RunClasspath dependencies) throws IOException {
        Artifact spring = artifacts.get(Key.jar("org.springframework", "spring-core"));
        for (Artifact artifact : dependencies.artifacts.values()) {
            String group = artifact.key.group;
            if ((group.equals(BOOT) && !artifact.version.equals(boot))
                    || (group.equals("org.springframework")
                            && (spring == null || !artifact.version.equals(spring.version)))) {
                throw new IOException("Incompatible " + artifact.key.name + " " + artifact.version
                        + ". Align Spring and Actuator with the application's Spring Boot " + boot + " BOM.");
            }
        }
    }

    Artifact starter() {
        return artifacts.get(Key.jar(GROUP, STARTER));
    }

    Artifact jar(String group, String name) {
        return artifacts.get(Key.jar(group, name));
    }

    void requireUnchanged(RunClasspath overlay) throws IOException {
        for (Artifact artifact : artifacts.values()) {
            Artifact selected = overlay.artifacts.get(artifact.key);
            if (selected == null || !artifact.version.equals(selected.version)) {
                throw new IOException("Adding BootUI would change " + artifact.key.group + ":" + artifact.key.name
                        + ". Use the Quarkus extension in the project instead.");
            }
        }
    }

    void requireNotExcluded(Set<String> excluded, boolean injecting) throws IOException {
        for (Key key : artifacts.keySet()) {
            if ((injecting
                            || key.group.equals(GROUP)
                            || key.group.equals(BOOT)
                            || key.group.equals("org.springframework"))
                    && excluded.contains(key.group + ":" + key.name)) {
                throw new IOException(
                        "The Spring Boot plugin excludes " + key.name + ". Use the development-only starter instead.");
            }
        }
    }

    String bootUiVersion(String cliVersion) throws IOException {
        return bootUiVersion(cliVersion, starter());
    }

    String bootUiVersion(String cliVersion, Artifact installed) throws IOException {
        String version = installed == null ? cliVersion : installed.version;
        if (!version.matches("\\d+\\.\\d+\\.\\d+[\\w.-]*")) {
            throw new IOException("Cannot determine a compatible BootUI version. Use a published BootUI CLI.");
        }
        for (Artifact artifact : artifacts.values()) {
            if (artifact.key.group.equals(GROUP) && !artifact.version.equals(version)) {
                throw new IOException(
                        "Align all existing BootUI dependencies with BootUI " + version + " before launching.");
            }
        }
        if (installed != null) {
            requireLaunchSupport(installed);
        }
        return version;
    }

    private static void requireLaunchSupport(Artifact starter) throws IOException {
        try (JarFile jar = new JarFile(starter.path.toFile())) {
            var marker = jar.getJarEntry("META-INF/bootui-run-supported");
            if (marker == null
                    || marker.getSize() > 8
                    || !new String(jar.getInputStream(marker).readNBytes(9), java.nio.charset.StandardCharsets.US_ASCII)
                            .strip()
                            .equals("1")) {
                throw new IOException(
                        "This BootUI integration predates 'bootui run'. Upgrade the starter or extension, or use the application's ordinary launch command.");
            }
        }
    }

    Selection select(RunClasspath resolved, String version, boolean agent) throws IOException {
        checkFramework(springVersion(), resolved);
        if (starter() == null) {
            if (resolved.starter() == null) {
                throw new IOException("The resolver did not supply the BootUI starter.");
            }
            requireLaunchSupport(resolved.starter());
        }
        List<Path> jars = new ArrayList<>();
        Path agentPath = null;
        for (Artifact artifact : resolved.artifacts.values()) {
            Key key = artifact.key;
            if (key.group.equals(GROUP) && !artifact.version.equals(version)) {
                throw new IOException("Expected BootUI " + version + " but resolved " + artifact.version + ".");
            }
            if (key.equals(Key.jar(GROUP, AGENT))) {
                agentPath = artifact.path;
            } else if (!artifacts.containsKey(key) && !key.logging() && key.type.equals("jar")) {
                jars.add(artifact.path);
            }
        }
        if (agent && agentPath == null) {
            throw new IOException(
                    "Could not resolve the BootUI Java agent. Check repositories or retry with --no-agent.");
        }
        return new Selection(List.copyOf(jars), agent ? agentPath : null);
    }
}
