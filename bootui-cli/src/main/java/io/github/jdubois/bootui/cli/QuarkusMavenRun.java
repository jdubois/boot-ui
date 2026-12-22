package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.xml.namespace.QName;
import javax.xml.stream.XMLEventFactory;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLEventWriter;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.XMLEvent;

/** Quarkus needs the extension in the Maven model before augmentation, not on the fork's classpath. */
final class QuarkusMavenRun {
    private static final String PLUGIN = "/project/build/plugins/plugin";
    private static final String PROFILE = "/project/profiles/profile";
    private static final String PROFILE_PLUGIN = PROFILE + "/build/plugins/plugin";
    private static final String DEPENDENCY = "/project/dependencies/dependency";
    private static final Set<String> RELOCATED = Set.of(
            "sourceDirectory",
            "testSourceDirectory",
            "resources",
            "testResources",
            "directory",
            "outputDirectory",
            "testOutputDirectory",
            "filters");
    private static final Set<String> FORK_SETTINGS = Set.of(
            "buildDir",
            "outputDirectory",
            "sourceDir",
            "workingDir",
            "jvmArgs",
            "jvm.args",
            "bootui.launch.directory",
            "BOOTUI_RUN_DIRECTORY");

    private QuarkusMavenRun() {}

    static boolean stageIfApplicable(RunCommand.Launch launch) throws IOException {
        Path pom = launch.project.resolve("pom.xml");
        var model = inspect(pom);
        if (!model.quarkus()) {
            return false;
        }
        if (model.settings().contains("modules") || model.settings().contains("subprojects")) {
            throw new IOException(
                    "This Quarkus POM lists child modules. BootUI needs a standalone Quarkus application.\n"
                            + "Use the BootUI extension in the web application module and run quarkus:dev there.");
        }
        var reasons = new LinkedHashSet<String>();
        for (String setting : model.settings()) reasons.add(reason(setting));
        if (reasons.isEmpty() && !launch.project.equals(launch.mavenBase)) {
            reasons.add("Maven configuration shared with a parent directory");
        }
        // Quarkus Dev UI derives paths by stripping the module directory prefix. Absolute source
        // directories outside it break that calculation. Keep target/ private and only link src/.
        Path sources = launch.project.resolve("src");
        if (!Files.isDirectory(sources.resolve("main/java"))) reasons.add("no src/main/java directory");
        if (!reasons.isEmpty()) {
            String next = model.extension()
                    ? "This POM already declares the BootUI Quarkus extension."
                    : "If the app does not already use BootUI, add the matching Quarkus extension first.";
            throw new IOException("BootUI cannot launch this Quarkus app from a temporary Maven project.\n"
                    + "Detected: " + String.join(", ", reasons) + ".\n"
                    + "Moving the POM could change how Maven builds or starts the app.\n\n"
                    + next + "\n"
                    + "From this application module, run:\n  " + launch.mavenCommand() + " quarkus:dev");
        }
        try {
            Files.createSymbolicLink(launch.work.resolve("src"), sources.toRealPath());
        } catch (IOException | UnsupportedOperationException failure) {
            throw new IOException(
                    "BootUI could not link src into its temporary Quarkus project for live reload.\n"
                            + "Allow symbolic links or use the BootUI Quarkus extension with " + launch.mavenCommand()
                            + " quarkus:dev.",
                    failure);
        }
        Files.copy(pom, launch.work.resolve("pom.xml"));
        return true;
    }

    private record Model(boolean quarkus, boolean extension, Set<String> settings) {}

    private static String reason(String name) {
        return switch (name) {
            case "parent" -> "a parent POM";
            case "modules", "subprojects" -> "a multi-module build";
            case "resources", "testResources" -> "custom resource settings";
            case "file" -> "file-based profile activation";
            case "configuration" -> "a plugin configuration that replaces inherited settings";
            case "jvmArgs", "jvm.args" -> "custom JVM arguments";
            default -> "a custom Maven setting (" + name + ")";
        };
    }

    private static Model inspect(Path pom) throws IOException {
        try (var input = Files.newInputStream(pom)) {
            var reader = MavenRun.xmlInputFactory().createXMLStreamReader(input);
            String path = "";
            boolean quarkus = false;
            boolean spring = false;
            boolean extension = false;
            boolean bootUiGroup = false;
            boolean quarkusArtifact = false;
            var settings = new LinkedHashSet<String>();
            try {
                while (reader.hasNext()) {
                    reader.next();
                    if (reader.isStartElement()) {
                        String name = reader.getLocalName();
                        if (unsafeSetting(path, name, reader.getAttributeValue(null, "combine.self"))) {
                            settings.add(name);
                        }
                        path += "/" + name;
                        if (path.equals(DEPENDENCY + "/groupId") || path.equals(DEPENDENCY + "/artifactId")) {
                            String value = reader.getElementText().strip();
                            if (name.equals("groupId")) bootUiGroup = RunClasspath.GROUP.equals(value);
                            else quarkusArtifact = value.equals("bootui-quarkus") || value.equals("bootui-quarkus-4");
                            path = DEPENDENCY;
                        } else if (pluginId(path)) {
                            String id = reader.getElementText().strip();
                            quarkus |= id.equals("quarkus-maven-plugin");
                            spring |= path.equals(PLUGIN + "/artifactId") && id.equals("spring-boot-maven-plugin");
                            path = path.substring(0, path.lastIndexOf('/'));
                        }
                    } else if (reader.isEndElement()) {
                        if (path.equals(DEPENDENCY)) {
                            extension |= bootUiGroup && quarkusArtifact;
                            bootUiGroup = false;
                            quarkusArtifact = false;
                        }
                        path = path.substring(0, path.lastIndexOf('/'));
                    }
                }
                // An unconditional Spring plugin cannot be a Quarkus-only effective build.
                // Leave an inactive Quarkus profile alone; the effective model rejects two active plugins.
                return new Model(quarkus && !spring, extension, settings);
            } finally {
                reader.close();
            }
        } catch (XMLStreamException invalid) {
            throw new IOException(
                    "BootUI cannot read pom.xml. Check its XML syntax and run Maven validate in this module.", invalid);
        }
    }

    private static boolean pluginId(String path) {
        return path.equals(PLUGIN + "/artifactId") || path.equals(PROFILE_PLUGIN + "/artifactId");
    }

    private static boolean unsafeSetting(String path, String name, String merge) {
        return (path.equals("/project")
                        && (name.equals("parent") || name.equals("modules") || name.equals("subprojects")))
                || ((path.equals("/project/build") || path.equals(PROFILE + "/build")) && RELOCATED.contains(name))
                || (path.equals(PROFILE) && (name.equals("modules") || name.equals("subprojects")))
                || (path.endsWith("/activation") && name.equals("file"))
                || (name.equals("configuration") && "override".equals(merge))
                || FORK_SETTINGS.contains(name);
    }

    static List<String> prepare(RunCommand.Launch launch, RunClasspath host) throws IOException, InterruptedException {
        String extension = extension(host);
        RunClasspath.Artifact installed = host.jar(RunClasspath.GROUP, extension);
        String version = host.bootUiVersion(BootUiCli.version(), installed);
        Path pom = launch.work.resolve("pom.xml");
        Path marker = launch.work.toRealPath().resolve("launch");
        String args = jvmArgument("-Dbootui.launch.directory=", marker);
        if (launch.agent) {
            args += " " + jvmArgument("-javaagent:", resolveAgent(launch, host, version, args));
        }
        overlay(launch.project, pom, installed == null ? extension : null, version, args);
        Path dependencies = launch.work.resolve("quarkus.txt");
        launch.resolve(MavenRun.listing(dependencies, "-f", pom.toString()));
        RunClasspath resolved = RunClasspath.read(dependencies);
        host.requireUnchanged(resolved);
        RunClasspath.Artifact selected = resolved.jar(RunClasspath.GROUP, extension);
        if (selected == null || !version.equals(resolved.bootUiVersion(version, selected))) {
            throw new IOException("Cannot resolve a compatible " + extension + " for this application.");
        }
        return List.of("-N", "-f", pom.toString(), "quarkus:dev");
    }

    static String extension(RunClasspath host) throws IOException {
        var core = host.jar("io.quarkus", "quarkus-core");
        if (core == null || !core.version().matches("[34]\\.\\d+\\.[\\w.-]+")) {
            throw new IOException("Expected a Quarkus 3 or 4 application with quarkus-core on the runtime classpath.");
        }
        boolean four = core.version().startsWith("4.");
        if (host.jar(RunClasspath.GROUP, four ? "bootui-quarkus" : "bootui-quarkus-4") != null
                || host.starter() != null) {
            throw new IOException("Remove the incompatible BootUI integration or use the matching Quarkus extension.");
        }
        return four ? "bootui-quarkus-4" : "bootui-quarkus";
    }

    private static String jvmArgument(String prefix, Path path) throws IOException {
        if (path.toString().matches("(?s).*[\"\\r\\n].*") || path.toString().contains("${")) {
            throw new IOException("Cannot represent the launch path safely in Quarkus JVM arguments.");
        }
        return "\"" + prefix + path + "\"";
    }

    private static Path resolveAgent(RunCommand.Launch launch, RunClasspath host, String version, String args)
            throws IOException, InterruptedException {
        var existing = host.jar(RunClasspath.GROUP, RunClasspath.AGENT);
        if (existing != null) {
            return existing.path();
        }
        // Maven 4 rejects an explicit -P if this separate resolver model omits the requested profile.
        // Never pass this model (which includes the agent as a dependency) to quarkus:dev.
        Path resolver = launch.work.resolve("agent.xml");
        overlay(launch.project, resolver, RunClasspath.AGENT, version, args);
        Path listing = launch.work.resolve("agent.txt");
        launch.resolve(MavenRun.listing(listing, "-f", resolver.toString()));
        var agent = RunClasspath.read(listing).jar(RunClasspath.GROUP, RunClasspath.AGENT);
        if (agent == null || !version.equals(agent.version())) {
            throw new IOException("Cannot resolve the matching BootUI agent. Check repositories or use --no-agent.");
        }
        return agent.path();
    }

    static void overlay(Path project, Path target, String extension, String version, String args) throws IOException {
        // Copy the original model, not the effective POM: its expanded absolute output directories point at the host.
        try (var input = Files.newInputStream(project.resolve("pom.xml"));
                var output = Files.newOutputStream(target)) {
            XMLEventReader reader = MavenRun.xmlInputFactory().createXMLEventReader(input);
            XMLEventWriter writer = XMLOutputFactory.newDefaultFactory().createXMLEventWriter(output, "UTF-8");
            try {
                copy(
                        reader,
                        new Output(writer, XMLEventFactory.newDefaultFactory()),
                        project,
                        extension,
                        version,
                        args);
            } finally {
                writer.close();
                reader.close();
            }
        } catch (XMLStreamException invalid) {
            throw new IOException("Cannot prepare the temporary Quarkus Maven project.", invalid);
        }
    }

    private static void copy(
            XMLEventReader reader, Output out, Path project, String extension, String version, String args)
            throws XMLStreamException, IOException {
        String path = "";
        List<XMLEvent> plugin = null;
        StringBuilder artifactId = new StringBuilder();
        int configurationEnd = -1;
        boolean configured = false;
        boolean injected = false;
        while (reader.hasNext()) {
            XMLEvent event = reader.nextEvent();
            if (event.isStartDocument()) {
                out.writer.add(out.factory.createStartDocument("UTF-8", "1.0"));
                continue;
            }
            if (event.getEventType() == XMLEvent.DTD || event.isEntityReference()) {
                throw new IOException("A temporary Quarkus POM cannot contain a DTD or entity reference.");
            }
            if (event.isStartElement()) {
                var element = event.asStartElement();
                String name = element.getName().getLocalPart();
                var merge = element.getAttributeByName(new QName("combine.self"));
                if (unsafeSetting(path, name, merge == null ? null : merge.getValue())) {
                    throw new IOException("A temporary Maven project cannot preserve " + reason(name)
                            + ". Use a standalone Quarkus project or the BootUI extension with quarkus:dev.");
                }
                path += "/" + name;
                if (path.equals(PLUGIN) || path.equals(PROFILE_PLUGIN)) {
                    // Maven permits configuration before artifactId. Buffer just this plugin so the
                    // fork options always merge into its existing configuration, regardless of order.
                    plugin = new ArrayList<>();
                    artifactId.setLength(0);
                    configurationEnd = -1;
                }
            } else if (event.isCharacters() && pluginId(path)) {
                artifactId.append(event.asCharacters().getData());
            } else if (event.isEndElement()) {
                if (!injected
                        && extension != null
                        && (path.equals("/project/dependencies") || path.equals("/project"))) {
                    // A profile may own all application dependencies. Add one project-level dependency,
                    // never a copy per profile or a version-only entry under dependencyManagement.
                    boolean create = path.equals("/project");
                    if (create) {
                        out.open("dependencies");
                    }
                    out.dependency(extension, version);
                    if (create) {
                        out.close("dependencies");
                    }
                    injected = true;
                } else if (plugin != null
                        && (path.equals(PLUGIN + "/configuration") || path.equals(PROFILE_PLUGIN + "/configuration"))) {
                    configurationEnd = plugin.size();
                } else if (plugin != null && (path.equals(PLUGIN) || path.equals(PROFILE_PLUGIN))) {
                    if (artifactId.toString().strip().equals("quarkus-maven-plugin")) {
                        out.plugin(plugin, configurationEnd, project, args);
                        configured = true;
                    } else {
                        out.events(plugin);
                    }
                    plugin = null;
                }
                path = path.substring(0, path.lastIndexOf('/'));
            }
            if (plugin == null) {
                out.writer.add(event);
            } else {
                plugin.add(event);
            }
        }
        if (!configured || (extension != null && !injected)) {
            throw new IOException(
                    "BootUI could not configure the temporary Quarkus project. Check that the application POM declares quarkus-maven-plugin.");
        }
    }

    private record Output(XMLEventWriter writer, XMLEventFactory factory) {
        void open(String name) throws XMLStreamException {
            writer.add(factory.createStartElement("", "", name));
        }

        void close(String name) throws XMLStreamException {
            writer.add(factory.createEndElement("", "", name));
        }

        void element(String name, String value) throws XMLStreamException {
            open(name);
            writer.add(factory.createCharacters(value));
            close(name);
        }

        void dependency(String artifact, String version) throws XMLStreamException {
            open("dependency");
            element("groupId", RunClasspath.GROUP);
            element("artifactId", artifact);
            element("version", version);
            close("dependency");
        }

        void events(List<XMLEvent> events) throws XMLStreamException {
            for (XMLEvent event : events) {
                writer.add(event);
            }
        }

        void plugin(List<XMLEvent> plugin, int configurationEnd, Path project, String args) throws XMLStreamException {
            if (configurationEnd < 0) {
                events(plugin);
                open("configuration");
            } else {
                events(plugin.subList(0, configurationEnd));
            }
            element("workingDir", project.toString());
            element("jvmArgs", args);
            if (configurationEnd < 0) {
                close("configuration");
            } else {
                events(plugin.subList(configurationEnd, plugin.size()));
            }
        }
    }
}
