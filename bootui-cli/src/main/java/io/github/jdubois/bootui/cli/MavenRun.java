package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

final class MavenRun {
    private static final String LIST = "org.apache.maven.plugins:maven-dependency-plugin:3.11.0:list";
    private static final String MODEL = "org.apache.maven.plugins:maven-help-plugin:3.6.0:effective-pom";
    private static final String EXTRA = "spring-boot.run.additional-classpath-elements";
    private static final String AGENTS = "spring-boot.run.agents";
    private static final Set<String> FILTERS = Set.of(
            "spring-boot.includes",
            "spring-boot.excludes",
            "spring-boot.excludeGroupIds",
            "spring-boot.run.useTestClasspath",
            "spring-boot.run.testClasspath");
    private static final Pattern JVM_AGENT = Pattern.compile("-javaagent:(?:\"([^\"]+)\"|'([^']+)'|([^\\s]+))");

    private MavenRun() {}

    static Path baseDirectory(Path project) {
        for (Path path = project; path != null; path = path.getParent()) {
            if (Files.isDirectory(path.resolve(".mvn"))
                    || Files.exists(path.resolve("mvnw"))
                    || Files.exists(path.resolve("mvnw.cmd"))) {
                return path;
            }
            if (Files.exists(path.resolve(".git"))
                    || path.getParent() == null
                    || !Files.isRegularFile(path.getParent().resolve("pom.xml"))) {
                break;
            }
        }
        return project;
    }

    static List<String> prepare(RunCommand.Launch launch) throws IOException, InterruptedException {
        Path model = launch.work.resolve("effective.xml");
        Path listing = launch.work.resolve("app.txt");
        stageConfig(launch.mavenBase, launch.project, launch.work);
        // Even read-only Maven 4 goals generate a consumer POM in target/. Run Quarkus discovery
        // against the unmodified model in the same private build directory as quarkus:dev.
        boolean staged = QuarkusMavenRun.stageIfApplicable(launch);
        List<String> discovery = listing(listing, MODEL, "-Doutput=" + model);
        if (staged) {
            discovery.addAll(List.of("-f", launch.work.resolve("pom.xml").toString()));
        }
        launch.resolve(discovery);
        Model app = readModel(model);
        if (staged && !app.quarkus()) {
            // Only the Spring profile is active. Resolve the application from its actual build directory.
            Files.delete(model);
            Files.delete(listing);
            launch.resolve(listing(listing, MODEL, "-Doutput=" + model));
            app = readModel(model);
            staged = false;
        }
        Files.delete(model);
        RunClasspath host = RunClasspath.read(listing);
        if (app.quarkus() && !staged) {
            throw new IOException(
                    "Quarkus Maven launches require the quarkus-maven-plugin in the standalone application POM.");
        }
        if (app.quarkus()) {
            return QuarkusMavenRun.prepare(launch, host);
        }
        for (String path : app.agents().split(",")) {
            if (!path.isBlank()) {
                checkAgent(launch.project.resolve(path.trim()));
            }
        }
        String boot = host.springVersion();
        String version = host.bootUiVersion(BootUiCli.version());
        Path pom = launch.work.resolve("pom.xml");
        RunClasspath.Selection selected = new RunClasspath.Selection(List.of(), null);
        if (host.starter() == null || launch.agent) {
            Files.writeString(pom, resolverPom(boot, version, app, host.starter() == null, launch.agent));
            Path dependencies = launch.work.resolve("bootui.txt");
            launch.resolve(listing(dependencies, "-f", pom.toString(), "-DincludeScope=runtime"));
            RunClasspath resolved = RunClasspath.read(dependencies);
            resolved.requireNotExcluded(app.excluded(), true);
            selected = host.select(resolved, version, launch.agent);
        }
        host.requireNotExcluded(app.excluded(), false);
        List<String> args = new ArrayList<>(List.of("-N", "spring-boot:run"));
        List<Path> entries = new ArrayList<>();
        entries.add(launch.marker);
        entries.addAll(selected.jars());
        args.add(property(EXTRA, app.extra(), entries));
        if (selected.agent() != null) {
            args.add(property(AGENTS, app.agents(), List.of(selected.agent())));
        }
        return args;
    }

    static void stageConfig(Path base, Path project, Path work) throws IOException {
        // Maven 4 locates .mvn from -f, independently of MAVEN_BASEDIR. Give the temporary POM a
        // private root, not a writable link to the project's wrapper, build caches or other files.
        Path source = base.resolve(".mvn");
        Path target = Files.createDirectory(work.resolve(".mvn"));
        for (String name : List.of(
                "maven.config", "jvm.config", "maven-user.properties", "maven-system.properties", "maven.properties")) {
            Path file = source.resolve(name);
            if (!Files.isRegularFile(file)) {
                continue;
            }
            String options = Files.readString(file);
            if (options.contains(EXTRA)
                    || options.contains(AGENTS)
                    || FILTERS.stream().anyMatch(options::contains)
                    || options.contains("bootui-agent")
                    || options.contains("-javaagent:")) {
                throw new IOException("Cannot safely merge launch options in .mvn/" + name
                        + ". Use the development-only starter or extension instead.");
            }
            // These paths must keep referring to the original checkout, not the alternate POM's directory.
            boolean properties = name.endsWith(".properties");
            String staged = name.equals("jvm.config")
                    ? options.replace("${MAVEN_PROJECTBASEDIR}", base.toString())
                            .replace("$MAVEN_PROJECTBASEDIR", base.toString())
                    : options.replace("${session.rootDirectory}", configPath(base, properties))
                            .replace("${session.topDirectory}", configPath(project, properties));
            Files.writeString(target.resolve(name), staged);
        }
        for (String name : List.of("extensions.xml", "settings.xml", "toolchains.xml")) {
            Path file = source.resolve(name);
            if (Files.isRegularFile(file)) {
                Files.copy(file, target.resolve(name));
            }
        }
    }

    private static String configPath(Path path, boolean properties) {
        String value = path.toString();
        return properties ? value.replace("\\", "\\\\") : value;
    }

    private static void checkAgent(Path path) throws IOException {
        try (JarFile agent = new JarFile(path.toFile())) {
            var manifest = agent.getManifest();
            if (manifest == null || manifest.getMainAttributes().getValue("Premain-Class") == null) {
                throw new IOException("Cannot identify a preconfigured Java agent. Check your JVM options.");
            }
            if (manifest.getMainAttributes().getValue("BootUI-Agent-Protocol") != null
                    || manifest.getMainAttributes().getValue("Premain-Class").startsWith("io.github.jdubois.bootui.")) {
                throw new IOException(
                        "Remove the existing BootUI Java agent from the application's JVM options before launching.");
            }
        }
    }

    static void checkJvmArgs(String value) throws IOException {
        var matcher = JVM_AGENT.matcher(value);
        while (matcher.find()) {
            String file = matcher.group(1) != null
                    ? matcher.group(1)
                    : matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
            checkAgent(Path.of(file.split("=", 2)[0]));
        }
    }

    static List<String> listing(Path output, String... arguments) {
        List<String> args = new ArrayList<>(List.of("-B", "-ntp", "-N"));
        args.addAll(List.of(arguments));
        args.addAll(List.of(
                LIST, "-DoutputFile=" + output, "-DoutputAbsoluteArtifactFilename=true", "-DoutputEncoding=UTF-8"));
        return args;
    }

    static String property(String name, String existing, List<Path> paths) throws IOException {
        List<String> values = new ArrayList<>();
        if (!existing.isBlank()) {
            values.add(existing);
        }
        for (Path path : paths) {
            if (path.toString().contains(",")) {
                throw new IOException(
                        "The Spring Boot Maven plugin cannot represent a comma in a launch path: " + path);
            }
            values.add(path.toString());
        }
        return "-D" + name + "=" + String.join(",", values);
    }

    record Model(
            String extra,
            String agents,
            String management,
            String repositories,
            String profiles,
            Set<String> excluded,
            boolean quarkus) {}

    // Only copy resolved managed versions. Never use the application's build, profiles or plugins in the resolver.
    static XMLInputFactory xmlInputFactory() {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }

    static Model readModel(Path model) throws IOException {
        try (InputStream input = Files.newInputStream(model)) {
            XMLStreamReader xml = xmlInputFactory().createXMLStreamReader(input);
            try {
                return parse(xml);
            } finally {
                xml.close();
            }
        } catch (XMLStreamException invalid) {
            throw new IOException("Could not read Maven's effective project model.", invalid);
        }
    }

    private static Model parse(XMLStreamReader xml) throws XMLStreamException, IOException {
        String plugin = "/project/build/plugins/plugin";
        String managed = "/project/dependencyManagement/dependencies/dependency";
        String path = "";
        StringBuilder text = new StringBuilder();
        StringBuilder management = new StringBuilder();
        StringBuilder repositories = new StringBuilder();
        StringBuilder profiles = new StringBuilder();
        Set<String> excluded = new HashSet<>();
        String exclusionGroup = null;
        String execution = plugin + "/executions/execution";
        boolean cliExecution = false;
        Map<String, String> fields = new HashMap<>();
        String extra = "";
        String agents = "";
        boolean found = false;
        boolean quarkus = false;
        boolean bootPlugin = false;
        while (xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                path += "/" + xml.getLocalName();
                text.setLength(0);
                if (path.equals(managed)) {
                    fields.clear();
                }
                if (isRepository(path)) {
                    repositories.append('<').append(xml.getLocalName()).append('>');
                }
                if (path.equals("/project/modules/module") || path.equals("/project/subprojects/subproject")) {
                    throw new IOException(
                            "This POM lists child modules. BootUI needs one application module.\n"
                                    + "Change to the directory containing the web application's pom.xml and run 'bootui run' there.");
                }
                if (bootPlugin
                        && (path.startsWith(plugin + "/configuration/")
                                || cliExecution && path.startsWith(execution + "/configuration/"))
                        && Set.of(
                                        "additionalClasspathElements",
                                        "agents",
                                        "includes",
                                        "excludeGroupIds",
                                        "useTestClasspath",
                                        "testClasspath")
                                .contains(xml.getLocalName())) {
                    throw new IOException("Cannot safely merge Spring Boot plugin " + xml.getLocalName()
                            + ". Use the development-only starter or the spring-boot.run properties instead.");
                }
            } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA) {
                text.append(xml.getText());
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                String value = text.toString().strip();
                if (isRepository(path)) {
                    repositories
                            .append(value.replace("&", "&amp;")
                                    .replace("<", "&lt;")
                                    .replace(">", "&gt;"))
                            .append("</")
                            .append(xml.getLocalName())
                            .append('>');
                }
                if (path.equals("/project/profiles/profile/id")) {
                    // Maven 4 requires explicit -P selections to exist even on the private resolver POM.
                    profiles.append("<profile><id>")
                            .append(value.replace("&", "&amp;")
                                    .replace("<", "&lt;")
                                    .replace(">", "&gt;"))
                            .append("</id></profile>");
                }
                if (path.equals(execution + "/id")) {
                    cliExecution = value.equals("default-cli");
                } else if (path.equals(execution)) {
                    cliExecution = false;
                }
                if (bootPlugin && (path.startsWith(plugin + "/configuration/") || cliExecution)) {
                    if (path.endsWith("/excludes/exclude/groupId")) {
                        exclusionGroup = value;
                    } else if (path.endsWith("/excludes/exclude/artifactId") && exclusionGroup != null) {
                        excluded.add(exclusionGroup + ":" + value);
                        exclusionGroup = null;
                    } else if (path.endsWith("/excludes/exclude") && exclusionGroup != null) {
                        throw new IOException("Cannot determine the Spring Boot plugin's dependency exclusions.");
                    }
                }
                if (path.startsWith("/project/properties/")
                        && FILTERS.contains(xml.getLocalName())
                        && !value.isBlank()) {
                    throw new IOException("Cannot safely match the launch classpath with " + xml.getLocalName()
                            + ". Use the development-only starter instead.");
                }
                boolean launchOption = bootPlugin && (path.startsWith(plugin + "/configuration/") || cliExecution)
                        || path.startsWith("/project/properties/spring-boot.run.");
                if (launchOption) {
                    checkJvmArgs(value);
                    if (value.contains("bootui-agent") || value.contains("bootui-spring-boot-starter")) {
                        throw new IOException(
                                "A BootUI agent or starter is already configured outside the dependency graph. Remove that launch option first.");
                    }
                }
                if (path.equals(plugin + "/artifactId") && value.equals("spring-boot-maven-plugin")) {
                    bootPlugin = true;
                    found = true;
                } else if (path.equals(plugin + "/artifactId") && value.equals("quarkus-maven-plugin")) {
                    quarkus = true;
                } else if (path.equals(plugin)) {
                    bootPlugin = false;
                } else if (path.equals("/project/properties/" + EXTRA)) {
                    extra = value;
                } else if (path.equals("/project/properties/" + AGENTS)) {
                    agents = value;
                } else if (path.equals(managed)) {
                    String group = fields.get("groupId");
                    if (group != null
                            && !group.equals(RunClasspath.GROUP)
                            && "jar".equals(fields.getOrDefault("type", "jar"))
                            && !fields.containsKey("classifier")) {
                        management.append(dependency(group, fields.get("artifactId"), fields.get("version")));
                    }
                } else if (path.startsWith(managed + "/")) {
                    fields.put(path.substring(managed.length() + 1), value);
                }
                path = path.substring(0, path.lastIndexOf('/'));
                text.setLength(0);
            }
        }
        if (!found && !quarkus) {
            throw new IOException(
                    "No active Spring Boot or Quarkus Maven plugin. Select the application module or activate its Maven profile in .mvn/maven.config.");
        }
        if (found && quarkus) {
            throw new IOException("Choose one application configured for either spring-boot:run or quarkus:dev.");
        }
        return new Model(
                extra,
                agents,
                management.toString(),
                repositories.toString(),
                profiles.toString(),
                Set.copyOf(excluded),
                quarkus);
    }

    private static boolean isRepository(String path) {
        return path.startsWith("/project/repositories") || path.startsWith("/project/pluginRepositories");
    }

    private static String dependency(String group, String name, String version) throws IOException {
        if (group == null
                || name == null
                || version == null
                || !group.matches("[\\w.-]+")
                || !name.matches("[\\w.+-]+")
                || !version.matches("[\\w.()+,\\[\\]-]+")) {
            throw new IOException(
                    "Unsupported managed Maven coordinate. Check the application's dependency management.");
        }
        return "<dependency><groupId>" + group + "</groupId><artifactId>" + name + "</artifactId><version>" + version
                + "</version></dependency>\n";
    }

    private static String resolverPom(String boot, String version, Model app, boolean starter, boolean agent)
            throws IOException {
        return """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>bootui.local</groupId><artifactId>run</artifactId><version>1</version>
                  %s
                  <dependencyManagement><dependencies>
                    %s
                    <dependency>
                      <groupId>org.springframework.boot</groupId><artifactId>spring-boot-dependencies</artifactId>
                      <version>%s</version><type>pom</type><scope>import</scope>
                    </dependency>
                  </dependencies></dependencyManagement>
                  <dependencies>%s%s</dependencies>
                  <profiles>%s</profiles>
                </project>
                """.formatted(
                        app.repositories(),
                        app.management(),
                        boot,
                        starter ? dependency(RunClasspath.GROUP, RunClasspath.STARTER, version) : "",
                        agent ? dependency(RunClasspath.GROUP, RunClasspath.AGENT, version) : "",
                        app.profiles());
    }
}
