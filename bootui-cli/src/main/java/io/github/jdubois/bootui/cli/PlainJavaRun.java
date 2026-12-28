package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Stage only a JDK entry point on the application's classpath; its console has a separate loader. */
final class PlainJavaRun {
    static final String MAIN_CLASS = PlainJavaMain.class.getName();
    private static final Set<String> MODULES = Set.of("bootui-standalone", "bootui-engine", "bootui-ui", "bootui-cli");
    private static final Pattern LAUNCH_OVERRIDE =
            Pattern.compile("(?:^|[\\s\"'])(?:@|-javaagent:|-Djava\\.(?:class\\.path|system\\.class\\.loader)=|"
                    + "(?:-jar|-m|--module|-p|--module-path|-cp|-classpath|--class-path)(?:[=\\s\"']|$))");

    private PlainJavaRun() {}

    static void checkEnvironment(Map<String, String> environment) throws IOException {
        for (var name : List.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")) {
            if (LAUNCH_OVERRIDE.matcher(environment.getOrDefault(name, "")).find())
                throw new IOException(
                        "Remove inherited launch overrides and agents from " + name + " before running plain Java.");
        }
    }

    static Path prepare(RunCommand.Launch launch, RunClasspath host, RunClasspath resolved, String mainClass)
            throws IOException {
        checkEnvironment(System.getenv());
        if (mainClass == null
                || !mainClass.matches("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*+")
                || MAIN_CLASS.equals(mainClass)) throw new IOException("Expected one plain Java main class.");
        for (var artifact : host.entries()) {
            String group = artifact.key().group();
            if (group.equals(RunClasspath.GROUP) || group.equals(RunClasspath.BOOT) || group.equals("io.quarkus"))
                throw new IOException(
                        "Plain Java launch requires an application without an existing BootUI, Spring Boot or Quarkus runtime.");
        }
        String version = resolved.bootUiVersion(BootUiCli.version());
        var missing = new HashSet<>(MODULES);
        var entries = new ArrayList<String>();
        entries.add(mainClass);
        Path agent = null;
        for (var artifact : resolved.entries()) {
            var key = artifact.key();
            Path path = artifact.path();
            String file = path.toString();
            if (file.contains("\n") || file.contains("\r") || !key.type().equals("jar") || key.classifier() != null)
                throw new IOException("Unsupported plain Java companion artifact.");
            if (key.group().equals(RunClasspath.GROUP)) {
                if (key.name().equals(RunClasspath.AGENT) && launch.agent) {
                    agent = path;
                    continue;
                }
                if (!missing.remove(key.name())) throw new IOException("Unexpected BootUI artifact: " + key.name());
            }
            try (var jar = new JarFile(path.toFile())) {
                if (jar.getJarEntry("META-INF/INDEX.LIST") != null
                        || jar.getManifest() != null
                                && jar.getManifest().getMainAttributes().containsKey(Attributes.Name.CLASS_PATH))
                    throw new IOException("Plain Java companions may not extend their classpath.");
            }
            entries.add(file);
        }
        if (!missing.isEmpty() || launch.agent && agent == null)
            throw new IOException(
                    "Incomplete BootUI " + version + " plain Java runtime. Check the project repositories.");
        String resource = MAIN_CLASS.replace('.', '/') + ".class";
        Path wrapper = launch.marker.resolve(resource);
        Files.createDirectories(wrapper.getParent());
        try (var in = PlainJavaMain.class.getResourceAsStream("/" + resource)) {
            if (in == null) throw new IOException("Missing the plain Java entry point in this CLI.");
            Files.copy(in, wrapper);
        }
        Files.write(launch.work.resolve("plain-launch.txt"), entries);
        return agent;
    }
}
