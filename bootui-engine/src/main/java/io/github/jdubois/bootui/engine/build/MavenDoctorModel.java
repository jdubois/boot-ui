package io.github.jdubois.bootui.engine.build;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

/** Bounded local declarations, deliberately not Maven's effective model. No user settings, interpolation or builds. */
final class MavenDoctorModel {
    private static final int MAX_FILE = 1024 * 1024;
    private static final int MAX_PROJECTS = 128;
    private static final int MAX_ELEMENTS = 60_000;
    private static final Pattern DISTRIBUTION =
            Pattern.compile("(?i)(?:^|/)apache-maven-([1-4])\\.(\\d{1,4})\\.(\\d{1,4})(?:[-.][^/]*)?$");
    private final Inputs inputs = new Inputs();
    private final Path root;
    final Set<String> limitations = new LinkedHashSet<>();
    final List<Project> projects = new ArrayList<>();
    final Properties wrapper = new Properties();
    final Map<String, String> options = new HashMap<>();
    final Set<String> flags = new LinkedHashSet<>();
    final Node extensions;
    final Node cache;
    final boolean wrapperScript;
    final boolean wrapperJar;
    final Path worktree;
    final boolean legacyWrapper;
    final boolean supportsRepositoryHead;
    final boolean maven3;
    final boolean modernOptions;
    final boolean modernSuperPom;
    int combinedArgumentsLine;
    boolean jvmComments;
    final int processors;

    static final class Node {
        static final Node EMPTY = new Node("");
        final String name;
        final int line;
        final List<Node> children = new ArrayList<>();
        final Map<String, String> attributes = new HashMap<>();
        private final StringBuilder value = new StringBuilder();

        Node(String name) {
            this(name, 0);
        }

        Node(String name, int line) {
            this.name = name;
            this.line = line;
        }

        String text() {
            return value.toString().strip();
        }

        Node at(String... names) {
            Node current = this;
            for (String part : names) {
                current = current.children.stream()
                        .filter(child -> child.name.equals(part))
                        .findFirst()
                        .orElse(EMPTY);
            }
            return current;
        }

        List<Node> all(String name) {
            return children.stream().filter(child -> child.name.equals(name)).toList();
        }

        String get(String... names) {
            return at(names).text();
        }

        boolean present() {
            return this != EMPTY;
        }
    }

    static final class Project {
        private final String file;
        private final Node pom;
        private Project parent;
        private final Map<List<String>, String> pinnedPlugins = new HashMap<>();

        Project(String file, Node pom) {
            this.file = file;
            this.pom = pom;
            for (Node section : List.of(pom.at("build", "plugins"), pom.at("build", "pluginManagement", "plugins"))) {
                for (Node plugin : section.all("plugin")) {
                    if (!plugin.get("version").isEmpty())
                        pinnedPlugins.putIfAbsent(coordinate(plugin), plugin.get("version"));
                }
            }
        }

        String file() {
            return file;
        }

        Node pom() {
            return pom;
        }

        List<Node> plugins() {
            return pom.at("build", "plugins").all("plugin");
        }

        Node plugin(String name) {
            return plugins().stream()
                    .filter(p -> p.get("artifactId").equals(name) && standardPlugin(p))
                    .findFirst()
                    .orElse(Node.EMPTY);
        }

        Project parent() {
            return parent;
        }

        void linkParent(Path directory, Map<Path, Project> reactor) {
            var declaration = pom.at("parent");
            if (!declaration.present()) return;
            String relative = declaration.at("relativePath").present() ? declaration.get("relativePath") : "../pom.xml";
            if (relative.length() > 240 || !relative.matches("[\\w./-]+")) return;
            // Resolve only within the already parsed reactor, never open a parent supplied by the POM.
            Path path = directory.resolve(relative).normalize();
            Project candidate = reactor.get(path.endsWith("pom.xml") ? path.getParent() : path);
            if (candidate == null || !declaration.get("artifactId").equals(candidate.pom.get("artifactId"))) return;
            for (String key : List.of("groupId", "version")) {
                String actual = candidate.pom.get(key);
                if (actual.isBlank()) actual = candidate.pom.get("parent", key);
                if (!actual.equals(declaration.get(key))) return;
            }
            for (var p = candidate; p != null; p = p.parent) if (p == this) return;
            parent = candidate;
        }

        String property(String key) {
            for (Project p = this; p != null; p = p.parent()) {
                Node value = p.pom.at("properties", key);
                if (value.present()) return value.text();
            }
            return "";
        }

        String resolve(String value) {
            for (int i = 0; i < 8 && value.matches("\\$\\{[\\w.-]+}"); i++) {
                String next = property(value.substring(2, value.length() - 1));
                if (next.isEmpty()) break;
                value = next;
            }
            return value;
        }

        boolean externalParent() {
            Project p = this;
            while (p.parent() != null) p = p.parent();
            return p.pom.at("parent").present();
        }

        String pluginVersion(Node plugin) {
            List<String> key = coordinate(plugin);
            for (Project p = this; p != null; p = p.parent()) {
                String version = p.pinnedPlugins.get(key);
                if (version != null) return resolve(version);
            }
            return "";
        }

        static boolean standardPlugin(Node plugin) {
            return Set.of("", "org.apache.maven.plugins").contains(plugin.get("groupId"));
        }

        static List<String> coordinate(Node plugin) {
            String group = plugin.get("groupId");
            return List.of(group.isBlank() ? "org.apache.maven.plugins" : group, plugin.get("artifactId"));
        }
    }

    MavenDoctorModel(Path root) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        processors = Runtime.getRuntime().availableProcessors();
        worktree = worktreeRoot(this.root);
        wrapperScript = file("mvnw") || file("mvnw.cmd");
        wrapperJar = file(".mvn/wrapper/maven-wrapper.jar");
        if (file(".mvn/wrapper/maven-wrapper.properties")) {
            try {
                wrapper.load(
                        new ByteArrayInputStream(read(this.root.resolve(".mvn/wrapper/maven-wrapper.properties"))));
            } catch (IllegalArgumentException malformed) {
                throw new IOException("Cannot parse Maven wrapper properties.", malformed);
            }
        }
        String distribution = wrapper.getProperty("distributionUrl", "");
        var version = DISTRIBUTION.matcher(distribution);
        int major = version.find() ? Integer.parseInt(version.group(1)) : 0;
        int minor = major == 0 ? 0 : Integer.parseInt(version.group(2));
        maven3 = major == 3;
        legacyWrapper = major != 0 && (major < 3 || (maven3 && minor < 9));
        modernOptions = major != 0 && !legacyWrapper;
        modernSuperPom = major == 4 || (maven3 && minor >= 10);
        supportsRepositoryHead =
                major == 0 || modernSuperPom || (maven3 && minor == 9 && Integer.parseInt(version.group(3)) >= 10);
        extensions = optionalXml(".mvn/extensions.xml", "extensions");
        cache = optionalXml(".mvn/maven-build-cache-config.xml", "cache");
        if (file(".mvn/jvm.config")) parseOptions(".mvn/jvm.config");
        if (file(".mvn/maven.config")) parseOptions(".mvn/maven.config");
        Map<Path, Project> reactor = new HashMap<>();
        visit(this.root, reactor, new LinkedHashSet<>());
        reactor.forEach((directory, project) -> project.linkParent(directory, reactor));
    }

    private static Path worktreeRoot(Path directory) {
        for (int depth = 0; directory != null && depth <= 12; depth++, directory = directory.getParent()) {
            if (Files.isSymbolicLink(directory)) return null;
            Path marker = directory.resolve(".git");
            if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS))
                return Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) ? directory : null;
        }
        return null;
    }

    private void parseOptions(String file) throws IOException {
        String text = new String(read(root.resolve(file)), StandardCharsets.UTF_8);
        boolean threads = false;
        boolean define = false;
        boolean jvm = file.equals(".mvn/jvm.config");
        int lineNumber = 0;
        for (String raw : text.lines().toList()) {
            lineNumber++;
            String line = raw.strip();
            if (jvm && line.startsWith("#")) jvmComments = true;
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (jvm) {
                for (String token : line.split("\\s+")) {
                    if (token.startsWith("-D")) property(token.substring(2));
                }
                continue;
            }
            // Maven 3.9+ reads one argument per line. A repository path may contain spaces.
            boolean propertyLine = define || line.startsWith("-D") || line.startsWith("--define=");
            if (modernOptions && !propertyLine && line.matches("-(?:U|X|B|fn|fae|ntp|T[0-9.]+C?|-[a-z-]+)\\s+-\\S.*")) {
                if (combinedArgumentsLine == 0) combinedArgumentsLine = lineNumber;
                continue;
            }
            String[] tokens = !legacyWrapper && propertyLine ? new String[] {line} : line.split("\\s+");
            for (String token : tokens) {
                if (define) {
                    property(token);
                    define = false;
                } else if (threads) {
                    options.put("threads", token);
                    threads = false;
                } else if (token.equals("-T") || token.equals("--threads")) {
                    threads = true;
                } else if (token.startsWith("-T") || token.startsWith("--threads=")) {
                    options.put("threads", token.substring(token.startsWith("-T") ? 2 : 10));
                } else if (token.equals("-D") || token.equals("--define")) {
                    define = true;
                } else if (token.startsWith("-D") || token.startsWith("--define=")) {
                    property(token.substring(token.startsWith("-D") ? 2 : "--define=".length()));
                } else if (token.startsWith("-")) {
                    flags.add(token);
                }
            }
        }
    }

    private void property(String token) {
        String[] parts = token.split("=", 2);
        options.put(parts[0], parts.length == 1 ? "true" : parts[1]);
    }

    private void visit(Path directory, Map<Path, Project> reactor, Set<Path> seen) throws IOException {
        if (seen.size() >= MAX_PROJECTS || inputs.remainingBytes <= 0 || inputs.remainingElements <= 0) {
            limitations.add("Project scan budget reached; remaining modules were not read.");
            return;
        }
        if (!seen.add(directory)) return;
        Node model;
        try {
            model = xml(directory.resolve("pom.xml"), "project");
        } catch (IOException failure) {
            if (directory.equals(root)) throw failure;
            limitations.add("A declared module could not be read safely. Its checks are unavailable.");
            return;
        }
        String relative =
                root.relativize(directory.resolve("pom.xml")).toString().replace('\\', '/');
        String label = relative.length() <= 120
                        && relative.matches("[a-zA-Z0-9_./-]+")
                        && !relative.matches("(?i).*(token|password|secret|credential|api[-_]?key).*")
                ? relative
                : "Module " + seen.size();
        Project project = new Project(label, model);
        reactor.put(directory, project);
        projects.add(project);
        for (Node section : List.of(model.at("modules"), model.at("subprojects"))) {
            for (Node module : section.children) {
                if (seen.size() >= MAX_PROJECTS) {
                    limitations.add("Only the first 128 Maven modules were checked.");
                    return;
                }
                String name = module.text();
                if (!localModule(name)) {
                    limitations.add("Dynamic or external module locations were not evaluated.");
                    continue;
                }
                visit(moduleDirectory(directory, name), reactor, seen);
            }
        }
    }

    private static boolean localModule(String name) {
        return name.length() <= 180 && name.matches("[\\w./-]+") && !name.startsWith("/") && !name.contains("..");
    }

    private static Path moduleDirectory(Path directory, String name) {
        Path module = directory.resolve(name).normalize();
        return module.endsWith("pom.xml") ? module.getParent() : module;
    }

    private boolean file(String name) throws IOException {
        Path path = root.resolve(name);
        checkPath(path);
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    private void checkPath(Path path) throws IOException {
        if (!path.startsWith(root)) throw new IOException("Build input is outside the project.");
        for (Path current = path; !current.equals(root); current = current.getParent()) {
            if (Files.isSymbolicLink(current)) throw new IOException("Refusing a symbolic link in Maven inputs.");
        }
    }

    private byte[] read(Path path) throws IOException {
        checkPath(path);
        return inputs.read(path);
    }

    private Node optionalXml(String file, String name) throws IOException {
        return file(file) ? xml(root.resolve(file), name) : Node.EMPTY;
    }

    private Node xml(Path path, String name) throws IOException {
        checkPath(path);
        return inputs.xml(path, name);
    }

    /** Ancestor discovery shares the scanner's XML limits but never follows other modules. */
    static final class Inputs {
        private int remainingBytes = 8 * MAX_FILE;
        private int remainingElements = MAX_ELEMENTS;

        boolean declares(Path parent, Path child) throws IOException {
            Node project = xml(parent.resolve("pom.xml"), "project");
            for (Node section : List.of(project.at("modules"), project.at("subprojects"))) {
                String tag = section.name.equals("modules") ? "module" : "subproject";
                for (Node module : section.all(tag)) {
                    String name = module.text();
                    if (localModule(name) && moduleDirectory(parent, name).equals(child)) return true;
                }
            }
            return false;
        }

        private byte[] read(Path path) throws IOException {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Missing local Maven file.");
            int budget = Math.min(remainingBytes, MAX_FILE);
            try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = stream.readNBytes(budget + 1);
                if (bytes.length > budget) throw new IOException("Maven input exceeds the local scan budget.");
                remainingBytes -= bytes.length;
                return bytes;
            }
        }

        private Node xml(Path path, String name) throws IOException {
            var factory = XMLInputFactory.newDefaultFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            var stack = new ArrayDeque<Node>();
            Node document = new Node("document");
            stack.push(document);
            try {
                var xml = factory.createXMLStreamReader(new ByteArrayInputStream(read(path)));
                try {
                    while (xml.hasNext()) {
                        switch (xml.next()) {
                            case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE ->
                                throw new IOException("Maven XML cannot contain DTDs or entity references.");
                            case XMLStreamConstants.START_ELEMENT -> {
                                if (--remainingElements < 0 || stack.size() > 64 || xml.getAttributeCount() > 64) {
                                    throw new IOException("Maven model exceeds the local scan budget.");
                                }
                                Node node = new Node(
                                        xml.getLocalName(), xml.getLocation().getLineNumber());
                                for (int i = 0; i < xml.getAttributeCount(); i++) {
                                    node.attributes.put(xml.getAttributeLocalName(i), xml.getAttributeValue(i));
                                }
                                stack.peek().children.add(node);
                                stack.push(node);
                            }
                            case XMLStreamConstants.END_ELEMENT -> stack.pop();
                            case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA ->
                                stack.peek().value.append(xml.getText());
                            default -> {}
                        }
                    }
                } finally {
                    xml.close();
                }
            } catch (XMLStreamException malformed) {
                throw new IOException("Cannot parse local Maven XML.", malformed);
            }
            Node rootNode = document.at(name);
            if (!rootNode.present()) throw new IOException("Unexpected Maven document type.");
            return rootNode;
        }
    }
}
