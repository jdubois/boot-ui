package io.github.jdubois.bootui.autoconfigure.container;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;

/**
 * Pure-JDK container entrypoint that launches an unmodified repackaged Spring Boot 4 {@code .jar} or {@code .war}
 * through its embedded {@code PropertiesLauncher} while supplying BootUI and any missing runtime companions from a
 * pre-populated Maven-layout repository directory.
 *
 * <p>Compiled on its own into {@code /opt/bootui/launcher/bootui-launcher.jar} by {@code Dockerfile-spring-runner}
 * (never packaged into the published {@code bootui-spring-boot-starter} jar), so this package must depend only on
 * {@code java.*}.</p>
 */
public final class BootUiSpringJarLauncher {

    static final String APP_JAR_PROPERTY = "bootui.app.jar";
    static final String APP_JAR_ENV = "BOOTUI_APP_JAR";
    static final String APP_DIR_PROPERTY = "bootui.app.dir";
    static final String APP_DIR_ENV = "BOOTUI_APP_DIR";
    static final String REPOSITORY_PROPERTY = "bootui.container.repository";
    static final String REPOSITORY_ENV = "BOOTUI_CONTAINER_REPOSITORY";
    static final String LOADER_PATH_PROPERTY = "loader.path";
    static final String LOADER_PATH_ENV = "LOADER_PATH";
    static final String SPRING_AOT_PROPERTY = "spring.aot.enabled";

    static final String DEFAULT_APP_DIR = "/app";
    static final String DEFAULT_REPOSITORY = "/opt/bootui/repository";

    static final String PROPERTIES_LAUNCHER = "org.springframework.boot.loader.launch.PropertiesLauncher";
    private static final String LAUNCHER_CLASS = "org.springframework.boot.loader.launch.Launcher";
    private static final String PROPERTIES_LAUNCHER_ENTRY =
            "org/springframework/boot/loader/launch/PropertiesLauncher.class";
    private static final String QUARKUS_APP_DAT = "quarkus-application.dat";
    private static final String QUARKUS_ENTRYPOINT = "io/quarkus/bootstrap/runner/QuarkusEntryPoint.class";

    private static final String BOOTUI_GROUP = "com.julien-dubois.bootui";
    private static final String ARCHUNIT_GROUP = "com.tngtech.archunit";
    private static final String SPRING_BOOT_GROUP = "org.springframework.boot";
    private static final String SPRING_BOOT_ARTIFACT = "spring-boot";
    private static final String SPRING_BOOT_ACTUATOR_ARTIFACT = "spring-boot-actuator";
    private static final String BOOTUI_STARTER_ARTIFACT = "bootui-spring-boot-starter";

    private static final List<String> DEFAULT_NESTED_LIB_PREFIXES =
            List.of("BOOT-INF/lib/", "WEB-INF/lib/", "WEB-INF/lib-provided/");

    private static final long CHILD_SHUTDOWN_GRACE_SECONDS = 30L;

    private BootUiSpringJarLauncher() {}

    public static void main(String[] args) throws Exception {
        LaunchPlan plan;
        try {
            plan = prepare(args == null ? new String[0] : args, LaunchEnvironment.system(), System.err);
        } catch (BootUiContainerLaunchException ex) {
            System.err.println("[BootUI container] ERROR: " + ex.getMessage());
            System.exit(1);
            return;
        }
        execute(plan);
    }

    static LaunchPlan prepare(String[] args, LaunchEnvironment env, PrintStream log) {
        if ("true".equalsIgnoreCase(firstNonBlank(env.property(SPRING_AOT_PROPERTY)))) {
            throw aotUnsupportedException();
        }
        Path appArchive = resolveAppArchive(env).toAbsolutePath().normalize();
        rejectCommaInPath(appArchive, "application archive");
        ArchiveMetadata metadata = inspectArchive(appArchive);
        Path repositoryDir = resolveRepositoryDir(env);
        List<Path> selectedJars = selectLoaderJars(metadata, repositoryDir, log);

        List<String> loaderEntries = new ArrayList<>();
        if (!selectedJars.isEmpty() || metadata.warLayout()) {
            // Keep the application's own classes and libraries ahead of BootUI's injected companions, and supply
            // WEB-INF/{classes,lib,lib-provided}/ for executable WARs launched via PropertiesLauncher.
            loaderEntries.addAll(metadata.rootLoaderPrefixes());
        }
        for (Path jar : selectedJars) {
            Path normalized = jar.toAbsolutePath().normalize();
            rejectCommaInPath(normalized, "BootUI companion archive");
            loaderEntries.add(normalized.toString());
        }
        String configuredLoaderPath = firstNonBlank(
                env.property(LOADER_PATH_PROPERTY), env.env(LOADER_PATH_ENV), metadata.archiveLoaderPath());
        if (configuredLoaderPath != null) {
            loaderEntries.add(configuredLoaderPath);
        }
        String loaderPath = loaderEntries.isEmpty() ? null : String.join(",", loaderEntries);
        return new LaunchPlan(appArchive, loaderPath, args.clone());
    }

    static void execute(LaunchPlan plan) throws Exception {
        if (canLaunchInProcessOnSystemClassLoader(plan.appArchive())) {
            if (plan.loaderPath() != null) {
                System.setProperty(LOADER_PATH_PROPERTY, plan.loaderPath());
            }
            System.setProperty("java.class.path", plan.appArchive().toString());
            try {
                ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
                Thread.currentThread().setContextClassLoader(systemLoader);
                Class<?> launcher = Class.forName(PROPERTIES_LAUNCHER, true, systemLoader);
                Method main = launcher.getMethod("main", String[].class);
                main.invoke(null, (Object) plan.args());
                return;
            } catch (InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof Exception exception) {
                    throw exception;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw ex;
            }
        }
        int exitCode = executeInChildJvm(plan);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    /**
     * Java 9+ resolves Spring Boot's {@code nested:} {@code URL} protocol handler exclusively from
     * {@link ClassLoader#getSystemClassLoader()}. When {@code -cp /opt/bootui/launcher/bootui-launcher.jar:/app/*}
     * already placed {@code appArchive} (and no competing extra application JARs) on the system class loader,
     * {@code PropertiesLauncher} runs directly in PID 1; otherwise (for example a {@code .war}, a custom
     * {@code BOOTUI_APP_JAR} outside {@code /app}, or an extra {@code -plain.jar} in {@code /app}) a clean child JVM
     * puts {@code appArchive} alone on {@code -cp}.
     */
    static boolean canLaunchInProcessOnSystemClassLoader(Path appArchive) {
        try {
            ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
            Class<?> launcher = Class.forName(LAUNCHER_CLASS, false, systemLoader);
            var source = launcher.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return false;
            }
            Path loadedFrom = Path.of(source.getLocation().toURI()).toAbsolutePath().normalize();
            if (!Files.isSameFile(loadedFrom, appArchive)) {
                return false;
            }
            String rawClassPath = System.getProperty("java.class.path", "");
            for (String entry : rawClassPath.split(File.pathSeparator)) {
                if (entry.isBlank()) {
                    continue;
                }
                Path path = Path.of(entry.trim()).toAbsolutePath().normalize();
                String name = path.getFileName() == null ? "" : path.getFileName().toString();
                if (!Files.isSameFile(path, appArchive)
                        && !"bootui-launcher.jar".equals(name)
                        && !(name.startsWith("bootui-agent") && name.endsWith(".jar"))) {
                    return false;
                }
            }
            return true;
        } catch (ReflectiveOperationException | LinkageError | IOException | URISyntaxException | RuntimeException ex) {
            return false;
        }
    }

    static int executeInChildJvm(LaunchPlan plan) throws IOException, InterruptedException {
        Path javaBin = Path.of(System.getProperty("java.home"), "bin", "java");
        List<String> command = new ArrayList<>();
        command.add(javaBin.toString());
        command.addAll(forwardedChildJvmArgs(
                ManagementFactory.getRuntimeMXBean().getInputArguments(), LaunchEnvironment.system()));
        if (plan.loaderPath() != null) {
            command.add("-D" + LOADER_PATH_PROPERTY + "=" + plan.loaderPath());
        }
        command.add("-cp");
        command.add(plan.appArchive().toString());
        command.add(PROPERTIES_LAUNCHER);
        for (String arg : plan.args()) {
            command.add(arg);
        }
        Process child = new ProcessBuilder(command).inheritIO().start();
        Thread forwardShutdown = new Thread(
                () -> {
                    child.destroy();
                    try {
                        if (!child.waitFor(CHILD_SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)) {
                            child.destroyForcibly();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        child.destroyForcibly();
                    }
                },
                "bootui-container-shutdown");
        Runtime.getRuntime().addShutdownHook(forwardShutdown);
        try {
            return child.waitFor();
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(forwardShutdown);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down.
            }
        }
    }

    static List<String> forwardedChildJvmArgs(List<String> inputArgs, LaunchEnvironment env) {
        if (inputArgs == null || inputArgs.isEmpty()) {
            return List.of();
        }
        String inheritedToolOpts =
                (orEmpty(env.env("JAVA_TOOL_OPTIONS")) + " " + orEmpty(env.env("JDK_JAVA_OPTIONS"))).trim();
        List<String> forwarded = new ArrayList<>();
        for (String arg : inputArgs) {
            if (arg == null) {
                continue;
            }
            if ((arg.startsWith("-javaagent:") && arg.contains("bootui-agent"))
                    || arg.startsWith("-XX:HeapDumpPath=")) {
                if (!inheritedToolOpts.contains(arg)) {
                    forwarded.add(arg);
                }
            }
        }
        return List.copyOf(forwarded);
    }

    static Path resolveAppArchive(LaunchEnvironment env) {
        String explicit = firstNonBlank(env.property(APP_JAR_PROPERTY), env.env(APP_JAR_ENV));
        if (explicit != null) {
            Path path = Path.of(explicit);
            if (!Files.isRegularFile(path)) {
                throw new BootUiContainerLaunchException(
                        "Configured application archive '" + path + "' does not exist or is not a regular file.");
            }
            return path;
        }

        String appDirValue = firstNonBlank(env.property(APP_DIR_PROPERTY), env.env(APP_DIR_ENV));
        Path appDir = Path.of(appDirValue != null ? appDirValue : DEFAULT_APP_DIR);
        if (!Files.isDirectory(appDir)) {
            throw new BootUiContainerLaunchException("Application directory '" + appDir
                    + "' does not exist. Mount your Spring Boot JAR with '-v ./target/my-app.jar:/app/app.jar:ro'"
                    + " or set BOOTUI_APP_JAR.");
        }

        List<Path> archives;
        try (Stream<Path> children = Files.list(appDir)) {
            archives = children.filter(Files::isRegularFile)
                    .filter(BootUiSpringJarLauncher::isJarOrWar)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException ex) {
            throw new BootUiContainerLaunchException(
                    "Could not scan application directory '" + appDir + "': " + ex.getMessage(), ex);
        }

        if (archives.isEmpty()) {
            throw new BootUiContainerLaunchException("No Spring Boot executable archive (.jar or .war) found in '"
                    + appDir
                    + "'. Mount your JAR with '-v ./target/my-app.jar:/app/app.jar:ro', COPY it into /app/ in a"
                    + " Dockerfile, or set BOOTUI_APP_JAR.");
        }
        if (archives.size() == 1) {
            return archives.get(0);
        }

        // Gradle builds commonly emit both <name>.jar (executable) and <name>-plain.jar (thin library) in build/libs/.
        List<Path> repackaged = archives.stream()
                .filter(BootUiSpringJarLauncher::containsPropertiesLauncher)
                .toList();
        if (repackaged.size() == 1) {
            return repackaged.get(0);
        }
        List<Path> candidates = repackaged.isEmpty() ? archives : repackaged;
        List<String> names =
                candidates.stream().map(path -> path.getFileName().toString()).toList();
        throw new BootUiContainerLaunchException("Multiple archives found in '" + appDir + "' ("
                + String.join(", ", names) + "). Set BOOTUI_APP_JAR=/app/<filename> to select one.");
    }

    private static Path resolveRepositoryDir(LaunchEnvironment env) {
        String configured = firstNonBlank(env.property(REPOSITORY_PROPERTY), env.env(REPOSITORY_ENV));
        return Path.of(configured != null ? configured : DEFAULT_REPOSITORY);
    }

    private static void rejectCommaInPath(Path path, String description) {
        if (path.toString().indexOf(',') >= 0) {
            throw new BootUiContainerLaunchException("Path for " + description + " ('" + path
                    + "') contains a comma, which Spring Boot's PropertiesLauncher splits loader.path on.");
        }
    }

    private static boolean isJarOrWar(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toString().toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar") || lower.endsWith(".war");
    }

    private static boolean containsPropertiesLauncher(Path archive) {
        try (JarFile jar = new JarFile(archive.toFile(), false)) {
            return jar.getJarEntry(PROPERTIES_LAUNCHER_ENTRY) != null;
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    static ArchiveMetadata inspectArchive(Path archive) {
        String archiveName =
                archive.getFileName() == null ? archive.toString() : archive.getFileName().toString();
        try (JarFile jar = new JarFile(archive.toFile(), false)) {
            Manifest manifest = jar.getManifest();
            Attributes mainAttributes = manifest == null ? null : manifest.getMainAttributes();
            String mainClass = attribute(mainAttributes, Attributes.Name.MAIN_CLASS);
            if (jar.getJarEntry(QUARKUS_APP_DAT) != null
                    || jar.getJarEntry(QUARKUS_ENTRYPOINT) != null
                    || (mainClass != null && mainClass.startsWith("io.quarkus."))) {
                throw new BootUiContainerLaunchException("Archive '" + archiveName
                        + "' is a packaged Quarkus application. Quarkus wires beans at build time and excludes BootUI"
                        + " in production launch mode; run Quarkus in dev mode from source instead (see"
                        + " https://www.julien-dubois.com/boot-ui/setup/quarkus).");
            }

            List<String> libPrefixes = nestedLibraryPrefixes(mainAttributes);
            Set<String> nestedJarNames = new LinkedHashSet<>();
            boolean hasWebInfEntries = false;
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith("WEB-INF/")) {
                    hasWebInfEntries = true;
                }
                if (entry.isDirectory()) {
                    continue;
                }
                for (String prefix : libPrefixes) {
                    if (name.startsWith(prefix) && name.indexOf('/', prefix.length()) < 0) {
                        String nestedName = name.substring(prefix.length());
                        if (nestedName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                            nestedJarNames.add(nestedName);
                        }
                        break;
                    }
                }
            }

            // Check Spring Boot generation BEFORE PropertiesLauncher.class so Spring Boot <= 3.1 archives (whose
            // launcher lived under org.springframework.boot.loader.*) receive BOOTUI-COMPAT rather than a thin-JAR error.
            String bootVersion = attribute(mainAttributes, "Spring-Boot-Version");
            if (bootVersion == null) {
                bootVersion = findArtifactVersion(nestedJarNames, SPRING_BOOT_ARTIFACT);
            }
            if (bootVersion != null) {
                Integer major = parseMajorVersion(bootVersion);
                if (major != null && major < 4) {
                    throw new BootUiContainerLaunchException("BOOTUI-COMPAT: Archive '" + archiveName
                            + "' uses Spring Boot " + bootVersion
                            + ", which is not supported. BootUI requires Spring Boot 4.0 or newer.");
                }
            }

            if (jar.getJarEntry(PROPERTIES_LAUNCHER_ENTRY) == null) {
                throw new BootUiContainerLaunchException("Archive '" + archiveName
                        + "' is not a repackaged Spring Boot executable JAR/WAR (PropertiesLauncher was not found)."
                        + " Build an executable archive with spring-boot-maven-plugin ('mvn package') or Gradle's"
                        + " 'bootJar' / 'bootWar' task.");
            }
            String startClass = attribute(mainAttributes, "Start-Class");
            String classesAttr = attribute(mainAttributes, "Spring-Boot-Classes");
            if (startClass == null && classesAttr == null) {
                throw new BootUiContainerLaunchException("Archive '" + archiveName
                        + "' is missing Spring Boot executable manifest attributes ('Start-Class').");
            }

            boolean warLayout = archiveName.toLowerCase(Locale.ROOT).endsWith(".war")
                    || (mainClass != null && mainClass.endsWith(".WarLauncher"))
                    || hasWebInfEntries;
            List<String> rootPrefixes = rootLoaderPrefixes(mainAttributes, warLayout);
            String classesPrefix = rootPrefixes.get(0);
            if (isPackagedSpringAotEnabled(jar, classesPrefix)
                    && !appHasArtifact(nestedJarNames, BOOTUI_STARTER_ARTIFACT)) {
                throw aotUnsupportedException();
            }
            String archiveLoaderPath = readArchiveLoaderPath(jar, mainAttributes, classesPrefix);
            return new ArchiveMetadata(
                    archiveName,
                    bootVersion,
                    warLayout,
                    rootPrefixes,
                    archiveLoaderPath,
                    Set.copyOf(nestedJarNames));
        } catch (BootUiContainerLaunchException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new BootUiContainerLaunchException(
                    "Could not read Spring Boot archive '" + archiveName + "': " + ex.getMessage(), ex);
        }
    }

    private static boolean isPackagedSpringAotEnabled(JarFile jar, String classesPrefix) throws IOException {
        JarEntry springProps = jar.getJarEntry(classesPrefix + "spring.properties");
        if (springProps == null) {
            return false;
        }
        Properties props = new Properties();
        try (InputStream in = jar.getInputStream(springProps)) {
            props.load(in);
        }
        return "true".equalsIgnoreCase(firstNonBlank(props.getProperty(SPRING_AOT_PROPERTY)));
    }

    private static String readArchiveLoaderPath(JarFile jar, Attributes mainAttributes, String classesPrefix)
            throws IOException {
        String manifestPath = attribute(mainAttributes, "Loader-Path");
        if (manifestPath != null) {
            return manifestPath;
        }
        for (String candidate : List.of(classesPrefix + "loader.properties", classesPrefix + "application.properties")) {
            JarEntry entry = jar.getJarEntry(candidate);
            if (entry == null) {
                continue;
            }
            Properties props = new Properties();
            try (InputStream in = jar.getInputStream(entry)) {
                props.load(in);
            }
            String propPath = firstNonBlank(props.getProperty(LOADER_PATH_PROPERTY));
            if (propPath != null) {
                return propPath;
            }
        }
        return null;
    }

    private static BootUiContainerLaunchException aotUnsupportedException() {
        return new BootUiContainerLaunchException(
                "Spring AOT (spring.aot.enabled=true) freezes bean definitions at build time, so BootUI cannot be"
                        + " injected into an archive built without BootUI. Run without spring.aot.enabled=true or"
                        + " add bootui-spring-boot-starter before building.");
    }

    static List<Path> selectLoaderJars(ArchiveMetadata app, Path repositoryDir, PrintStream log) {
        if (appHasArtifact(app.nestedJarNames(), BOOTUI_STARTER_ARTIFACT)) {
            if (log != null) {
                log.println("[BootUI container] '" + app.archiveName()
                        + "' already bundles BootUI; launching without external BootUI libraries.");
            }
            return List.of();
        }
        if (!Files.isDirectory(repositoryDir)) {
            throw new BootUiContainerLaunchException(
                    "BootUI container repository '" + repositoryDir + "' does not exist.");
        }

        List<RepositoryArtifact> artifacts = scanRepository(repositoryDir);
        if (artifacts.stream().noneMatch(a -> BOOTUI_STARTER_ARTIFACT.equals(a.artifactId()))) {
            throw new BootUiContainerLaunchException("BootUI container repository '" + repositoryDir
                    + "' does not contain " + BOOTUI_STARTER_ARTIFACT + ".");
        }

        String appMinor = parseMajorMinor(app.springBootVersion());
        String repoBootVersion = artifacts.stream()
                .filter(a -> SPRING_BOOT_GROUP.equals(a.groupId())
                        && (SPRING_BOOT_ARTIFACT.equals(a.artifactId())
                                || SPRING_BOOT_ACTUATOR_ARTIFACT.equals(a.artifactId())))
                .map(RepositoryArtifact::version)
                .findFirst()
                .orElse(null);
        String repoMinor = parseMajorMinor(repoBootVersion);
        boolean appHasActuator = appHasArtifact(app.nestedJarNames(), SPRING_BOOT_ACTUATOR_ARTIFACT);
        boolean crossMinor = appMinor != null && repoMinor != null && !appMinor.equals(repoMinor);
        if (crossMinor && !appHasActuator) {
            throw new BootUiContainerLaunchException("BOOTUI-COMPAT: Archive '" + app.archiveName()
                    + "' uses Spring Boot " + app.springBootVersion()
                    + " without spring-boot-starter-actuator, while this runner image carries Spring Boot "
                    + repoBootVersion
                    + " Actuator libraries. Add spring-boot-starter-actuator to the application or build"
                    + " Dockerfile-spring-runner against Spring Boot " + appMinor + ".");
        }

        List<Path> selected = new ArrayList<>();
        for (RepositoryArtifact candidate : artifacts) {
            if (isHostLoggingBinding(candidate.groupId(), candidate.artifactId())) {
                continue;
            }
            if (appHasArtifact(app.nestedJarNames(), candidate.artifactId())) {
                continue;
            }
            if (BOOTUI_GROUP.equals(candidate.groupId())) {
                selected.add(candidate.jar());
                continue;
            }
            // Across different 4.x minors, rely strictly on the application's own framework/Actuator/Micrometer jars
            // and inject only BootUI + ArchUnit so Spring Framework / Boot minor binaries are never mixed.
            if (crossMinor && !ARCHUNIT_GROUP.equals(candidate.groupId())) {
                continue;
            }
            selected.add(candidate.jar());
        }
        return List.copyOf(selected);
    }

    private static boolean isHostLoggingBinding(String groupId, String artifactId) {
        return "ch.qos.logback".equals(groupId)
                || "org.apache.logging.log4j".equals(groupId)
                || ("org.slf4j".equals(groupId) && !"slf4j-api".equals(artifactId))
                || ("org.springframework.boot".equals(groupId) && "spring-boot-starter-logging".equals(artifactId));
    }

    private static List<RepositoryArtifact> scanRepository(Path repositoryDir) {
        Path normalizedRoot = repositoryDir.toAbsolutePath().normalize();
        List<RepositoryArtifact> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(normalizedRoot)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .forEach(jar -> {
                        RepositoryArtifact artifact = parseRepositoryArtifact(normalizedRoot, jar);
                        if (artifact != null) {
                            found.add(artifact);
                        }
                    });
        } catch (IOException ex) {
            throw new BootUiContainerLaunchException(
                    "Could not scan BootUI container repository '" + repositoryDir + "': " + ex.getMessage(), ex);
        }
        found.sort(Comparator.comparing(RepositoryArtifact::groupId)
                .thenComparing(RepositoryArtifact::artifactId)
                .thenComparing(RepositoryArtifact::version));
        return List.copyOf(found);
    }

    private static RepositoryArtifact parseRepositoryArtifact(Path root, Path jar) {
        Path normalized = jar.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            return null;
        }
        Path relative = root.relativize(normalized);
        int count = relative.getNameCount();
        if (count < 4) {
            return null;
        }
        String fileName = relative.getName(count - 1).toString();
        String version = relative.getName(count - 2).toString();
        String artifactId = relative.getName(count - 3).toString();
        if (!fileName.equals(artifactId + "-" + version + ".jar")) {
            return null;
        }
        StringBuilder group = new StringBuilder();
        for (int i = 0; i < count - 3; i++) {
            if (!group.isEmpty()) {
                group.append('.');
            }
            group.append(relative.getName(i));
        }
        return new RepositoryArtifact(group.toString(), artifactId, version, normalized);
    }

    static boolean appHasArtifact(Set<String> nestedJarNames, String artifactId) {
        return findArtifactVersion(nestedJarNames, artifactId) != null;
    }

    static String findArtifactVersion(Set<String> nestedJarNames, String artifactId) {
        for (String nested : nestedJarNames) {
            if (!nested.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                continue;
            }
            String base = nested.substring(0, nested.length() - 4);
            if (base.equals(artifactId)) {
                return "";
            }
            String prefix = artifactId + "-";
            if (base.startsWith(prefix) && base.length() > prefix.length()) {
                String remainder = base.substring(prefix.length());
                char first = remainder.charAt(0);
                if (first >= '0' && first <= '9') {
                    return remainder;
                }
            }
        }
        return null;
    }

    private static Integer parseMajorVersion(String version) {
        if (version == null || version.isBlank()) {
            return null;
        }
        int end = 0;
        while (end < version.length() && version.charAt(end) >= '0' && version.charAt(end) <= '9') {
            end++;
        }
        if (end == 0) {
            return null;
        }
        try {
            return Integer.parseInt(version.substring(0, end));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String parseMajorMinor(String version) {
        if (version == null || version.isBlank()) {
            return null;
        }
        int firstDot = version.indexOf('.');
        if (firstDot <= 0 || firstDot + 1 >= version.length()) {
            return null;
        }
        int end = firstDot + 1;
        while (end < version.length() && version.charAt(end) >= '0' && version.charAt(end) <= '9') {
            end++;
        }
        if (end == firstDot + 1) {
            return null;
        }
        Integer major = parseMajorVersion(version.substring(0, firstDot));
        return major == null ? null : major + "." + version.substring(firstDot + 1, end);
    }

    private static List<String> nestedLibraryPrefixes(Attributes mainAttributes) {
        Set<String> prefixes = new LinkedHashSet<>(DEFAULT_NESTED_LIB_PREFIXES);
        String customLib = attribute(mainAttributes, "Spring-Boot-Lib");
        if (customLib != null) {
            prefixes.add(ensureTrailingSlash(customLib));
        }
        String customProvided = attribute(mainAttributes, "Spring-Boot-Lib-Provided");
        if (customProvided != null) {
            prefixes.add(ensureTrailingSlash(customProvided));
        }
        return List.copyOf(prefixes);
    }

    private static List<String> rootLoaderPrefixes(Attributes mainAttributes, boolean warLayout) {
        Set<String> prefixes = new LinkedHashSet<>();
        String classes = attribute(mainAttributes, "Spring-Boot-Classes");
        String lib = attribute(mainAttributes, "Spring-Boot-Lib");
        if (warLayout) {
            prefixes.add(ensureTrailingSlash(classes != null ? classes : "WEB-INF/classes/"));
            prefixes.add(ensureTrailingSlash(lib != null ? lib : "WEB-INF/lib/"));
            String provided = attribute(mainAttributes, "Spring-Boot-Lib-Provided");
            prefixes.add(ensureTrailingSlash(provided != null ? provided : "WEB-INF/lib-provided/"));
        } else {
            prefixes.add(ensureTrailingSlash(classes != null ? classes : "BOOT-INF/classes/"));
            prefixes.add(ensureTrailingSlash(lib != null ? lib : "BOOT-INF/lib/"));
        }
        return List.copyOf(prefixes);
    }

    private static String ensureTrailingSlash(String path) {
        return path.endsWith("/") ? path : path + "/";
    }

    private static String attribute(Attributes attributes, Attributes.Name name) {
        return attributes == null ? null : firstNonBlank(attributes.getValue(name));
    }

    private static String attribute(Attributes attributes, String name) {
        return attributes == null ? null : firstNonBlank(attributes.getValue(name));
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
    }

    record LaunchPlan(Path appArchive, String loaderPath, String[] args) {}

    record ArchiveMetadata(
            String archiveName,
            String springBootVersion,
            boolean warLayout,
            List<String> rootLoaderPrefixes,
            String archiveLoaderPath,
            Set<String> nestedJarNames) {}

    private record RepositoryArtifact(String groupId, String artifactId, String version, Path jar) {}

    interface LaunchEnvironment {
        String property(String key);

        String env(String name);

        static LaunchEnvironment system() {
            return new LaunchEnvironment() {
                @Override
                public String property(String key) {
                    return System.getProperty(key);
                }

                @Override
                public String env(String name) {
                    return System.getenv(name);
                }
            };
        }
    }

    static final class BootUiContainerLaunchException extends RuntimeException {

        BootUiContainerLaunchException(String message) {
            super(message);
        }

        BootUiContainerLaunchException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
