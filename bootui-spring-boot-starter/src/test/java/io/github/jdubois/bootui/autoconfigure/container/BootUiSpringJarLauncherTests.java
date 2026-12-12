package io.github.jdubois.bootui.autoconfigure.container;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.github.jdubois.bootui.autoconfigure.BootUiAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.container.BootUiSpringJarLauncher.BootUiContainerLaunchException;
import io.github.jdubois.bootui.autoconfigure.container.BootUiSpringJarLauncher.LaunchEnvironment;
import io.github.jdubois.bootui.autoconfigure.container.BootUiSpringJarLauncher.LaunchPlan;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.loader.launch.Launcher;

class BootUiSpringJarLauncherTests {

    @TempDir
    Path tempDir;

    @Test
    void dependsOnlyOnJavaClassesAndIsExcludedFromPublishedMainClasses() throws Exception {
        Path launcherClassesRoot = Path.of(BootUiSpringJarLauncher.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        JavaClasses imported = new ClassFileImporter()
                .withImportOption(location -> !location.contains("BootUiSpringJarLauncherTests"))
                .importPath(launcherClassesRoot.resolve("io/github/jdubois/bootui/autoconfigure/container"));
        assertThat(imported).isNotEmpty();
        classes()
                .should()
                .onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "io.github.jdubois.bootui.autoconfigure.container..")
                .check(imported);

        Path mainClassesRoot = Path.of(BootUiAutoConfiguration.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        if (Files.isDirectory(mainClassesRoot)) {
            assertThat(mainClassesRoot.resolve("io/github/jdubois/bootui/autoconfigure/container"))
                    .doesNotExist();
        }
    }

    @Test
    void autoDiscoversExecutableJarBesideGradlePlainJarPrependsAppPrefixesAndDeduplicatesCompanions() throws Exception {
        Path appDir = Files.createDirectories(tempDir.resolve("app"));
        writePlainJar(appDir.resolve("petclinic-4.0.0-plain.jar"));
        Path appJar = writeSpringBootArchive(
                appDir.resolve("petclinic-4.0.0.jar"),
                "4.2.0",
                false,
                List.of(
                        "BOOT-INF/lib/spring-boot-4.2.0.jar",
                        "BOOT-INF/lib/spring-boot-autoconfigure-4.2.0.jar",
                        "BOOT-INF/lib/spring-boot-actuator-4.2.0.jar",
                        "BOOT-INF/lib/micrometer-core-1.18.0.jar",
                        "BOOT-INF/lib/log4j-slf4j2-impl-2.25.0.jar"),
                Map.of("BOOT-INF/classes/loader.properties", "loader.path=/opt/app-plugins\n"));

        Path repo = createSampleRepository("4.2.0");
        LaunchPlan plan = BootUiSpringJarLauncher.prepare(
                new String[] {"--server.port=8085"},
                env(
                        Map.of("bootui.app.dir", appDir.toString(), "bootui.container.repository", repo.toString()),
                        Map.of()),
                silentLog());

        assertThat(plan.appArchive()).isEqualTo(appJar.toAbsolutePath().normalize());
        assertThat(plan.args()).containsExactly("--server.port=8085");
        List<String> entries = List.of(plan.loaderPath().split(","));
        assertThat(entries.subList(0, 2)).containsExactly("BOOT-INF/classes/", "BOOT-INF/lib/");
        assertThat(entries.get(entries.size() - 1)).isEqualTo("/opt/app-plugins");

        List<String> selectedNames = entries.subList(2, entries.size() - 1).stream()
                .map(entry -> Path.of(entry).getFileName().toString())
                .toList();
        assertThat(selectedNames)
                .contains(
                        "bootui-spring-boot-starter-2.7.0.jar",
                        "bootui-engine-2.7.0.jar",
                        "bootui-ui-2.7.0.jar",
                        "archunit-1.5.1.jar",
                        "spring-boot-actuator-autoconfigure-4.2.0.jar",
                        "spring-boot-micrometer-tracing-opentelemetry-4.2.0.jar",
                        "opentelemetry-sdk-trace-1.48.0.jar")
                .doesNotContain(
                        "spring-boot-4.2.0.jar",
                        "spring-boot-autoconfigure-4.2.0.jar",
                        "spring-boot-actuator-4.2.0.jar",
                        "micrometer-core-1.18.0.jar",
                        "logback-classic-1.5.18.jar",
                        "log4j-to-slf4j-2.25.0.jar");
    }

    @Test
    void executableWarPrependsWebInfPrefixesAndDeduplicatesProvidedLibraries() throws Exception {
        Path war = writeSpringBootArchive(
                tempDir.resolve("orders.war"),
                "4.2.0",
                true,
                List.of(
                        "WEB-INF/lib/spring-boot-4.2.0.jar",
                        "WEB-INF/lib/spring-boot-autoconfigure-4.2.0.jar",
                        "WEB-INF/lib-provided/spring-boot-actuator-4.2.0.jar"),
                Map.of());
        Path repo = createSampleRepository("4.2.0");

        LaunchPlan plan = BootUiSpringJarLauncher.prepare(
                new String[0],
                env(Map.of("bootui.app.jar", war.toString(), "bootui.container.repository", repo.toString()), Map.of()),
                silentLog());

        List<String> entries = List.of(plan.loaderPath().split(","));
        assertThat(entries.subList(0, 3)).containsExactly("WEB-INF/classes/", "WEB-INF/lib/", "WEB-INF/lib-provided/");
        assertThat(entries.stream()
                        .map(e -> e.contains("/") && e.endsWith(".jar")
                                ? Path.of(e).getFileName().toString()
                                : e))
                .doesNotContain("spring-boot-actuator-4.2.0.jar");
    }

    @Test
    void skipsExternalBootUiJarsWhenTheApplicationAlreadyBundlesBootUi() throws Exception {
        Path appJar = writeSpringBootArchive(
                tempDir.resolve("bundled.jar"),
                "4.2.0",
                false,
                List.of("BOOT-INF/lib/spring-boot-4.2.0.jar", "BOOT-INF/lib/bootui-spring-boot-starter-2.6.0.jar"),
                Map.of());
        Path repo = createSampleRepository("4.2.0");
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        LaunchPlan plan = BootUiSpringJarLauncher.prepare(
                new String[0],
                env(
                        Map.of("bootui.app.jar", appJar.toString(), "bootui.container.repository", repo.toString()),
                        Map.of("LOADER_PATH", "/custom/ext")),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(plan.loaderPath()).isEqualTo("/custom/ext");
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("already bundles BootUI");

        // An archive carrying only bootui-engine (for example core DTOs) without the Spring starter still gets the
        // starter injected while deduplicating bootui-engine itself.
        Path engineOnlyJar = writeSpringBootArchive(
                tempDir.resolve("engine-only.jar"),
                "4.2.0",
                false,
                List.of("BOOT-INF/lib/spring-boot-4.2.0.jar", "BOOT-INF/lib/bootui-engine-2.7.0.jar"),
                Map.of());
        LaunchPlan engineOnlyPlan = BootUiSpringJarLauncher.prepare(
                new String[0],
                env(
                        Map.of(
                                "bootui.app.jar",
                                engineOnlyJar.toString(),
                                "bootui.container.repository",
                                repo.toString()),
                        Map.of()),
                silentLog());
        assertThat(engineOnlyPlan.loaderPath())
                .contains("bootui-spring-boot-starter-2.7.0.jar")
                .doesNotContain("bootui-engine-2.7.0.jar");
    }

    @Test
    void crossMinorSpringBoot4InjectsOnlyBootUiAndArchUnitWhenActuatorPresentAndRejectsWhenActuatorMissing()
            throws Exception {
        Path repo = createSampleRepository("4.2.0");
        touchRepoJar(repo, "org.springframework", "spring-tx", "7.1.0");
        touchRepoJar(repo, "tools.jackson.core", "jackson-databind", "3.1.0");

        Path withActuator = writeSpringBootArchive(
                tempDir.resolve("boot41-with-actuator.jar"),
                "4.1.2",
                false,
                List.of(
                        "BOOT-INF/lib/spring-boot-4.1.2.jar",
                        "BOOT-INF/lib/spring-boot-autoconfigure-4.1.2.jar",
                        "BOOT-INF/lib/spring-boot-actuator-4.1.2.jar"),
                Map.of());

        LaunchPlan plan = BootUiSpringJarLauncher.prepare(
                new String[0],
                env(
                        Map.of(
                                "bootui.app.jar",
                                withActuator.toString(),
                                "bootui.container.repository",
                                repo.toString()),
                        Map.of()),
                silentLog());

        List<String> entries = List.of(plan.loaderPath().split(","));
        List<String> selectedNames = entries.subList(2, entries.size()).stream()
                .map(entry -> Path.of(entry).getFileName().toString())
                .toList();
        assertThat(selectedNames)
                .containsExactlyInAnyOrder(
                        "archunit-1.5.1.jar",
                        "bootui-engine-2.7.0.jar",
                        "bootui-spring-boot-starter-2.7.0.jar",
                        "bootui-ui-2.7.0.jar");

        Path withoutActuator = writeSpringBootArchive(
                tempDir.resolve("boot40-no-actuator.jar"),
                "4.0.8",
                false,
                List.of("BOOT-INF/lib/spring-boot-4.0.8.jar", "BOOT-INF/lib/spring-boot-autoconfigure-4.0.8.jar"),
                Map.of());
        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.jar",
                                        withoutActuator.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("BOOTUI-COMPAT")
                .hasMessageContaining("4.0.8")
                .hasMessageContaining("spring-boot-starter-actuator");
    }

    @Test
    void rejectsMissingAmbiguousQuarkusThinSpringBoot3PackagedAotAndCommaPathsWithActionableMessages()
            throws Exception {
        Path emptyDir = Files.createDirectories(tempDir.resolve("empty"));
        Path repo = createSampleRepository("4.2.0");

        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.dir",
                                        emptyDir.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("No Spring Boot executable archive");

        Path twoAppsDir = Files.createDirectories(tempDir.resolve("two"));
        writeSpringBootArchive(
                twoAppsDir.resolve("alpha.jar"),
                "4.2.0",
                false,
                List.of("BOOT-INF/lib/spring-boot-4.2.0.jar"),
                Map.of());
        writeSpringBootArchive(
                twoAppsDir.resolve("beta.jar"),
                "4.2.0",
                false,
                List.of("BOOT-INF/lib/spring-boot-4.2.0.jar"),
                Map.of());
        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.dir",
                                        twoAppsDir.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("Multiple archives found")
                .hasMessageContaining("alpha.jar, beta.jar");

        Path thinJar = writePlainJar(tempDir.resolve("thin.jar"));
        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.jar",
                                        thinJar.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("PropertiesLauncher was not found");

        Path quarkusJar = writeQuarkusJar(tempDir.resolve("quarkus-run.jar"));
        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.jar",
                                        quarkusJar.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("packaged Quarkus application");

        // Spring Boot 3.1 used org.springframework.boot.loader.JarLauncher (without loader.launch.PropertiesLauncher);
        // it must still receive BOOTUI-COMPAT rather than "PropertiesLauncher was not found".
        Path boot31Jar = writeLegacyBoot31Jar(tempDir.resolve("boot31.jar"), "3.1.5");
        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.jar",
                                        boot31Jar.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("BOOTUI-COMPAT")
                .hasMessageContaining("3.1.5");

        Path aotPackagedJar = writeSpringBootArchive(
                tempDir.resolve("aot-packaged.jar"),
                "4.2.0",
                false,
                List.of("BOOT-INF/lib/spring-boot-4.2.0.jar"),
                Map.of("BOOT-INF/classes/spring.properties", "spring.aot.enabled=true\n"));
        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.jar",
                                        aotPackagedJar.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("spring.aot.enabled=true");

        Path commaDir = Files.createDirectories(tempDir.resolve("dir,with,comma"));
        Path commaJar = writeSpringBootArchive(
                commaDir.resolve("app.jar"), "4.2.0", false, List.of("BOOT-INF/lib/spring-boot-4.2.0.jar"), Map.of());
        assertThatThrownBy(() -> BootUiSpringJarLauncher.prepare(
                        new String[0],
                        env(
                                Map.of(
                                        "bootui.app.jar",
                                        commaJar.toString(),
                                        "bootui.container.repository",
                                        repo.toString()),
                                Map.of()),
                        silentLog()))
                .isInstanceOf(BootUiContainerLaunchException.class)
                .hasMessageContaining("comma");
    }

    @Test
    void forwardedChildJvmArgsUsesPublicRuntimeMxBeanAndSkipsInheritedToolOptionsDuplicates() {
        List<String> inputArgs =
                List.of("-javaagent:/opt/bootui/bootui-agent.jar", "-XX:HeapDumpPath=/tmp", "-Xmx512m");

        assertThat(BootUiSpringJarLauncher.forwardedChildJvmArgs(inputArgs, env(Map.of(), Map.of())))
                .containsExactly("-javaagent:/opt/bootui/bootui-agent.jar", "-XX:HeapDumpPath=/tmp");
        assertThat(BootUiSpringJarLauncher.forwardedChildJvmArgs(
                        inputArgs,
                        env(Map.of(), Map.of("JAVA_TOOL_OPTIONS", "-javaagent:/opt/bootui/bootui-agent.jar -Xmx1g"))))
                .containsExactly("-XX:HeapDumpPath=/tmp");
    }

    @Test
    void launchesRealSpringBootExecutableJarAndWarThroughRealPropertiesLauncherWithoutShadowingAppResources()
            throws Exception {
        Path launcherJar = buildStandaloneLauncherJar(tempDir.resolve("bootui-launcher.jar"));
        Path repo = createSampleRepository("4.2.0");
        Path extEngineJar = repo.resolve("com/julien-dubois/bootui/bootui-engine/2.7.0/bootui-engine-2.7.0.jar");
        writeJarWithEntries(
                extEngineJar,
                Map.of(
                        "META-INF/bootui-injected.txt", "injected-ok".getBytes(StandardCharsets.UTF_8),
                        "precedence.txt", "from-injected-companion".getBytes(StandardCharsets.UTF_8)));

        // 1. Real repackaged Spring Boot .jar on the single-JVM in-process fast path (-cp bootui-launcher.jar:/app/*)
        Path jarAppDir = Files.createDirectories(tempDir.resolve("real-jar-app"));
        Path realAppJar = buildRealSpringBootExecutableArchive(jarAppDir.resolve("demo.jar"), false);
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();

        Process jarProcess = new ProcessBuilder(
                        javaBin,
                        "-Dbootui.app.dir=" + jarAppDir,
                        "-Dbootui.container.repository=" + repo,
                        "-cp",
                        launcherJar + File.pathSeparator + jarAppDir + File.separator + "*",
                        BootUiSpringJarLauncher.class.getName(),
                        "--mode=jar")
                .redirectErrorStream(true)
                .start();
        String jarOutput = readOutputWithTimeout(jarProcess);
        assertThat(jarProcess.exitValue()).as("real JAR output:\n%s", jarOutput).isZero();
        assertThat(jarOutput)
                .contains("CLASS_PATH=" + realAppJar.toAbsolutePath().normalize())
                .contains("INJECTED_MARKER=injected-ok")
                .contains("NESTED_LIB_MARKER=nested-lib-ok")
                .contains("PRECEDENCE=from-app-classes")
                .contains("ARGS=--mode=jar");

        // 2. Real repackaged Spring Boot .war on the child-JVM fallback path (WEB-INF/{classes,lib,lib-provided}/)
        Path warAppDir = Files.createDirectories(tempDir.resolve("real-war-app"));
        Path realAppWar = buildRealSpringBootExecutableArchive(warAppDir.resolve("demo.war"), true);

        Process warProcess = new ProcessBuilder(
                        javaBin,
                        "-Dbootui.app.dir=" + warAppDir,
                        "-Dbootui.container.repository=" + repo,
                        "-cp",
                        launcherJar + File.pathSeparator + warAppDir + File.separator + "*",
                        BootUiSpringJarLauncher.class.getName(),
                        "--mode=war")
                .redirectErrorStream(true)
                .start();
        String warOutput = readOutputWithTimeout(warProcess);
        assertThat(warProcess.exitValue()).as("real WAR output:\n%s", warOutput).isZero();
        assertThat(warOutput)
                .contains("CLASS_PATH=" + realAppWar.toAbsolutePath().normalize())
                .contains("INJECTED_MARKER=injected-ok")
                .contains("NESTED_LIB_MARKER=nested-lib-ok")
                .contains("PROVIDED_LIB_MARKER=provided-lib-ok")
                .contains("PRECEDENCE=from-app-classes")
                .contains("ARGS=--mode=war");
    }

    private static String readOutputWithTimeout(Process process) throws Exception {
        byte[] bytes;
        try (InputStream in = process.getInputStream()) {
            bytes = in.readAllBytes();
        }
        boolean finished = process.waitFor(30, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new AssertionError("Forked launcher process timed out after 30s");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static Path buildStandaloneLauncherJar(Path targetJar) throws Exception {
        Path classesRoot = Path.of(BootUiSpringJarLauncher.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        Path pkgDir = classesRoot.resolve("io/github/jdubois/bootui/autoconfigure/container");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, BootUiSpringJarLauncher.class.getName());
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(targetJar), manifest);
                var files = Files.list(pkgDir)) {
            for (Path classFile : files.filter(p -> {
                        String name = p.getFileName().toString();
                        return name.endsWith(".class") && !name.startsWith("BootUiSpringJarLauncherTests");
                    })
                    .toList()) {
                String entryName = "io/github/jdubois/bootui/autoconfigure/container/"
                        + classFile.getFileName().toString();
                jar.putNextEntry(new JarEntry(entryName));
                jar.write(Files.readAllBytes(classFile));
                jar.closeEntry();
            }
        }
        return targetJar;
    }

    private Path buildRealSpringBootExecutableArchive(Path targetArchive, boolean war) throws Exception {
        Path srcDir = Files.createDirectories(tempDir.resolve((war ? "war" : "jar") + "-app-src/com/example"));
        Path classesDir = Files.createDirectories(tempDir.resolve((war ? "war" : "jar") + "-app-classes"));
        Path appSource = srcDir.resolve("SampleMain.java");
        Files.writeString(appSource, """
                package com.example;

                import java.io.InputStream;
                import java.nio.charset.StandardCharsets;

                public class SampleMain {
                    public static void main(String[] args) throws Exception {
                        ClassLoader cl = Thread.currentThread().getContextClassLoader();
                        System.out.println("CLASS_PATH=" + System.getProperty("java.class.path", ""));
                        System.out.println("INJECTED_MARKER=" + readResource(cl, "META-INF/bootui-injected.txt"));
                        System.out.println("NESTED_LIB_MARKER=" + readResource(cl, "META-INF/nested-lib.txt"));
                        System.out.println("PROVIDED_LIB_MARKER=" + readResource(cl, "META-INF/provided-lib.txt"));
                        System.out.println("PRECEDENCE=" + readResource(cl, "precedence.txt"));
                        System.out.println("ARGS=" + String.join(" ", args));
                    }

                    private static String readResource(ClassLoader cl, String name) throws Exception {
                        try (InputStream in = cl.getResourceAsStream(name)) {
                            return in == null ? "missing" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        }
                    }
                }
                """);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int rc = compiler.run(null, null, null, "--release", "17", "-d", classesDir.toString(), appSource.toString());
        assertThat(rc).isZero();

        Path loaderJar = Path.of(Launcher.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());

        String classesPrefix = war ? "WEB-INF/classes/" : "BOOT-INF/classes/";
        String libPrefix = war ? "WEB-INF/lib/" : "BOOT-INF/lib/";
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes()
                .putValue(
                        "Main-Class",
                        war
                                ? "org.springframework.boot.loader.launch.WarLauncher"
                                : "org.springframework.boot.loader.launch.JarLauncher");
        manifest.getMainAttributes().putValue("Start-Class", "com.example.SampleMain");
        manifest.getMainAttributes().putValue("Spring-Boot-Version", "4.2.0");

        try (JarOutputStream archive = new JarOutputStream(Files.newOutputStream(targetArchive), manifest);
                JarFile springBootLoader = new JarFile(loaderJar.toFile(), false)) {
            var entries = springBootLoader.entries();
            while (entries.hasMoreElements()) {
                JarEntry loaderEntry = entries.nextElement();
                String name = loaderEntry.getName();
                if (JarFile.MANIFEST_NAME.equalsIgnoreCase(name)) {
                    continue;
                }
                if (name.startsWith("org/springframework/boot/loader/") || name.startsWith("META-INF/services/")) {
                    archive.putNextEntry(new JarEntry(name));
                    if (!loaderEntry.isDirectory()) {
                        try (InputStream in = springBootLoader.getInputStream(loaderEntry)) {
                            in.transferTo(archive);
                        }
                    }
                    archive.closeEntry();
                }
            }
            addDirectoryEntry(archive, war ? "WEB-INF/" : "BOOT-INF/");
            addDirectoryEntry(archive, classesPrefix);
            addDirectoryEntry(archive, classesPrefix + "com/");
            addDirectoryEntry(archive, classesPrefix + "com/example/");
            archive.putNextEntry(new JarEntry(classesPrefix + "com/example/SampleMain.class"));
            archive.write(Files.readAllBytes(classesDir.resolve("com/example/SampleMain.class")));
            archive.closeEntry();
            archive.putNextEntry(new JarEntry(classesPrefix + "precedence.txt"));
            archive.write("from-app-classes".getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();

            addDirectoryEntry(archive, libPrefix);
            putStoredNestedJarWithResource(
                    archive, libPrefix + "spring-boot-4.2.0.jar", "META-INF/nested-lib.txt", "nested-lib-ok");
            if (war) {
                addDirectoryEntry(archive, "WEB-INF/lib-provided/");
                putStoredNestedJarWithResource(
                        archive,
                        "WEB-INF/lib-provided/tomcat-embed-core-11.0.0.jar",
                        "META-INF/provided-lib.txt",
                        "provided-lib-ok");
            }
        }
        return targetArchive;
    }

    private static void addDirectoryEntry(JarOutputStream archive, String dirName) throws IOException {
        JarEntry dir = new JarEntry(dirName);
        dir.setMethod(ZipEntry.STORED);
        dir.setSize(0);
        dir.setCompressedSize(0);
        dir.setCrc(0);
        archive.putNextEntry(dir);
        archive.closeEntry();
    }

    private Path createSampleRepository(String bootVersion) throws IOException {
        Path repo = Files.createDirectories(tempDir.resolve("repository"));
        touchRepoJar(repo, "com.julien-dubois.bootui", "bootui-spring-boot-starter", "2.7.0");
        touchRepoJar(repo, "com.julien-dubois.bootui", "bootui-engine", "2.7.0");
        touchRepoJar(repo, "com.julien-dubois.bootui", "bootui-ui", "2.7.0");
        touchRepoJar(repo, "com.tngtech.archunit", "archunit", "1.5.1");
        touchRepoJar(repo, "org.springframework.boot", "spring-boot", bootVersion);
        touchRepoJar(repo, "org.springframework.boot", "spring-boot-autoconfigure", bootVersion);
        touchRepoJar(repo, "org.springframework.boot", "spring-boot-actuator", bootVersion);
        touchRepoJar(repo, "org.springframework.boot", "spring-boot-actuator-autoconfigure", bootVersion);
        touchRepoJar(repo, "org.springframework.boot", "spring-boot-micrometer-tracing-opentelemetry", bootVersion);
        touchRepoJar(repo, "io.micrometer", "micrometer-core", "1.18.0");
        touchRepoJar(repo, "io.opentelemetry", "opentelemetry-sdk-trace", "1.48.0");
        touchRepoJar(repo, "ch.qos.logback", "logback-classic", "1.5.18");
        touchRepoJar(repo, "org.apache.logging.log4j", "log4j-to-slf4j", "2.25.0");
        return repo;
    }

    private static void touchRepoJar(Path repo, String groupId, String artifactId, String version) throws IOException {
        Path dir = repo.resolve(groupId.replace('.', '/')).resolve(artifactId).resolve(version);
        Files.createDirectories(dir);
        writePlainJar(dir.resolve(artifactId + "-" + version + ".jar"));
    }

    private static void writeJarWithEntries(Path jarPath, Map<String, byte[]> entries) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(jarPath))) {
            for (var entry : entries.entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                jar.write(entry.getValue());
                jar.closeEntry();
            }
        }
    }

    private static Path writeSpringBootArchive(
            Path path, String bootVersion, boolean war, List<String> nestedJarEntries, Map<String, String> textEntries)
            throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes()
                .putValue(
                        "Main-Class",
                        war
                                ? "org.springframework.boot.loader.launch.WarLauncher"
                                : "org.springframework.boot.loader.launch.JarLauncher");
        manifest.getMainAttributes().putValue("Start-Class", "com.example.DemoApplication");
        if (bootVersion != null) {
            manifest.getMainAttributes().putValue("Spring-Boot-Version", bootVersion);
        }
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path), manifest)) {
            jar.putNextEntry(new JarEntry("org/springframework/boot/loader/launch/PropertiesLauncher.class"));
            jar.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
            jar.closeEntry();
            for (String nested : nestedJarEntries) {
                putStoredNestedJarWithResource(jar, nested, "META-INF/marker", "x");
            }
            for (var textEntry : textEntries.entrySet()) {
                jar.putNextEntry(new JarEntry(textEntry.getKey()));
                jar.write(textEntry.getValue().getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        return path;
    }

    private static Path writeLegacyBoot31Jar(Path path, String bootVersion) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Main-Class", "org.springframework.boot.loader.JarLauncher");
        manifest.getMainAttributes().putValue("Start-Class", "com.example.LegacyApp");
        manifest.getMainAttributes().putValue("Spring-Boot-Version", bootVersion);
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path), manifest)) {
            putStoredNestedJarWithResource(
                    jar, "BOOT-INF/lib/spring-boot-" + bootVersion + ".jar", "META-INF/marker", "x");
        }
        return path;
    }

    private static void putStoredNestedJarWithResource(
            JarOutputStream outer, String entryName, String resourcePath, String content) throws IOException {
        ByteArrayOutputStream innerBytes = new ByteArrayOutputStream();
        try (JarOutputStream inner = new JarOutputStream(innerBytes)) {
            inner.putNextEntry(new JarEntry(resourcePath));
            inner.write(content.getBytes(StandardCharsets.UTF_8));
            inner.closeEntry();
        }
        byte[] data = innerBytes.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(data);
        JarEntry entry = new JarEntry(entryName);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(data.length);
        entry.setCompressedSize(data.length);
        entry.setCrc(crc.getValue());
        outer.putNextEntry(entry);
        outer.write(data);
        outer.closeEntry();
    }

    private static Path writePlainJar(Path path) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path), manifest)) {
            jar.putNextEntry(new JarEntry("com/example/Plain.txt"));
            jar.write("plain".getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        return path;
    }

    private static Path writeQuarkusJar(Path path) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Main-Class", "io.quarkus.bootstrap.runner.QuarkusEntryPoint");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path), manifest)) {
            jar.putNextEntry(new JarEntry("quarkus-application.dat"));
            jar.write("quarkus".getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        return path;
    }

    private static LaunchEnvironment env(Map<String, String> props, Map<String, String> envVars) {
        return new LaunchEnvironment() {
            @Override
            public String property(String key) {
                return props.get(key);
            }

            @Override
            public String env(String name) {
                return envVars.get(name);
            }
        };
    }

    private static PrintStream silentLog() {
        return new PrintStream(java.io.OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8);
    }
}
