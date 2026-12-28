package io.github.jdubois.bootui.agent;

import io.github.jdubois.bootui.agent.bridge.AgentBridge;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Optional premain companion. Neither the application's loader nor the bootstrap path receives these jars. */
final class StandaloneBootstrap {
    private static final List<String> MODULES =
            List.of("bootui-standalone", "bootui-engine", "bootui-ui", "bootui-cli");
    private static final Pattern LIBRARY = Pattern.compile(
            "(archunit|slf4j-api|micrometer-core|micrometer-commons|micrometer-observation|jspecify|HdrHistogram|LatencyUtils)-[0-9][a-zA-Z0-9.\\-]*\\.jar");

    private StandaloneBootstrap() {}

    static void start(String directory, String version) {
        try {
            if (!enabled("bootui.enabled", "BOOTUI_ENABLED", false)
                    || !enabled("bootui.agent.enabled", "BOOTUI_AGENT_ENABLED", true)) {
                report("disabled; set bootui.enabled=true and do not disable the agent");
                return;
            }
            if (AgentBridge.status().get("claim") != null) {
                report("not started; another application owns the agent");
                return;
            }
            if (ModuleLayer.boot().findModule("jdk.httpserver").isEmpty()) {
                report("unavailable; add --add-modules jdk.httpserver to the development JVM");
                return;
            }
            URL[] urls = companions(directory, version);
            launch(new URLClassLoader("bootui-standalone", urls, ClassLoader.getPlatformClassLoader()));
        } catch (Exception | LinkageError failure) {
            // Agent arguments, host properties and exception messages can contain sensitive paths or values.
            Throwable cause = failure instanceof InvocationTargetException wrapped && wrapped.getCause() != null
                    ? wrapped.getCause()
                    : failure;
            report("unavailable (" + cause.getClass().getSimpleName()
                    + "); check the local companion directory, matching versions and standalone settings");
        }
    }

    private static boolean enabled(String property, String environment, boolean fallback) {
        String value = System.getProperty(property);
        if (value == null) value = System.getenv(environment);
        return value == null
                ? fallback
                : "true".equalsIgnoreCase(value.strip()) || "ON".equalsIgnoreCase(value.strip());
    }

    static URL[] companions(String directory, String version) throws IOException {
        if (directory.startsWith("//") || directory.startsWith("\\\\") || !version.matches("[0-9][a-zA-Z0-9.\\-]*"))
            throw new IOException("Invalid local companion path or version");
        Path root = Path.of(directory);
        if (!root.isAbsolute() || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a local companion directory");
        List<URL> urls = new ArrayList<>();
        for (String module : MODULES) {
            Path path = root.resolve(module + "-" + version + ".jar");
            try (JarFile jar = open(path)) {
                var entry = jar.getJarEntry("META-INF/maven/com.julien-dubois.bootui/" + module + "/pom.properties");
                if (entry == null || entry.getSize() > 4096) throw new IOException("Missing BootUI metadata");
                var metadata = new Properties();
                try (var input = jar.getInputStream(entry)) {
                    metadata.load(input);
                }
                if (!version.equals(metadata.getProperty("version"))
                        || !module.equals(metadata.getProperty("artifactId"))
                        || !"com.julien-dubois.bootui".equals(metadata.getProperty("groupId")))
                    throw new IOException("Mismatched BootUI companion");
            }
            urls.add(path.toUri().toURL());
        }
        var libraries = new HashSet<String>();
        try (var files = Files.newDirectoryStream(root)) {
            int count = 0;
            for (var file : files) {
                if (++count > 64) throw new IOException("Too many files in companion directory");
                var match = LIBRARY.matcher(file.getFileName().toString());
                if (!match.matches()) continue;
                if (!libraries.add(match.group(1))) throw new IOException("Duplicate companion library");
                try (var ignored = open(file)) {
                    urls.add(file.toUri().toURL());
                }
            }
        }
        return urls.toArray(URL[]::new);
    }

    private static JarFile open(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing local companion");
        var jar = new JarFile(file.toFile());
        try {
            var manifest = jar.getManifest();
            if (jar.getJarEntry("META-INF/INDEX.LIST") != null
                    || (manifest != null && manifest.getMainAttributes().containsKey(Attributes.Name.CLASS_PATH)))
                throw new IOException("Companion jars may not extend the classpath");
            return jar;
        } catch (IOException | RuntimeException failure) {
            jar.close();
            throw failure;
        }
    }

    private static void launch(URLClassLoader loader) throws Exception {
        Thread current = Thread.currentThread();
        ClassLoader previous = current.getContextClassLoader();
        AutoCloseable handle = null;
        boolean registered = false;
        try {
            current.setContextClassLoader(loader);
            Class<?> entry = Class.forName("io.github.jdubois.bootui.standalone.BootUi", true, loader);
            if (entry.getClassLoader() != loader) throw new IllegalStateException("Unexpected console loader");
            handle = (AutoCloseable) entry.getMethod("start").invoke(null);
            AutoCloseable console = handle;
            Thread shutdown = new Thread(() -> close(console, loader), "bootui-standalone-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
            registered = true;
        } finally {
            current.setContextClassLoader(previous);
            if (!registered) close(handle, loader);
        }
    }

    private static void close(AutoCloseable console, URLClassLoader loader) {
        try (loader;
                console) {
            // Close the listener before releasing its jars.
        } catch (Exception | LinkageError failure) {
            report("cleanup failed (" + failure.getClass().getSimpleName() + ")");
        }
    }

    private static void report(String message) {
        AgentBridge.message("Standalone console " + message);
        System.err.println("[BootUI agent] Standalone console " + message);
    }
}
