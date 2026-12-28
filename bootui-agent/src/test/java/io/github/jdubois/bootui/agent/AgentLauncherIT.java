package io.github.jdubois.bootui.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The launcher, the layout, and dormancy, in forked JVMs against the packaged jar (PLAN-v2 D33, M5-1). */
class AgentLauncherIT {

    @Test
    void theJarHasD33sLayout() throws Exception {
        try (JarFile jar = new JarFile(ChildJvm.AGENT.toFile())) {
            List<String> rootClasses = jar.stream()
                    .map(JarEntry::getName)
                    .filter(name -> name.endsWith(".class"))
                    .toList();
            List<String> launcher = List.of(
                    "io/github/jdubois/bootui/agent/AgentLauncher.class",
                    "io/github/jdubois/bootui/agent/AgentBootstrap.class",
                    "io/github/jdubois/bootui/agent/AgentClassLoader.class");
            assertThat(rootClasses)
                    .as("only the launcher, its class loader, and the bridge sit at the root")
                    .allMatch(name -> name.startsWith("io/github/jdubois/bootui/agent/bridge/")
                            || name.startsWith("io/github/jdubois/bootui/agent/AgentClassLoader$")
                            || launcher.contains(name))
                    .containsAll(launcher)
                    .contains(
                            "io/github/jdubois/bootui/agent/bridge/AgentBridge.class",
                            "io/github/jdubois/bootui/agent/bridge/TaskPropagation.class");
            assertThat(jar.getEntry("inst/io/github/jdubois/bootui/agent/BootUiAgent.classdata"))
                    .isNotNull();
            assertThat(jar.stream().map(JarEntry::getName))
                    .anyMatch(name -> name.startsWith("inst/io/github/jdubois/bootui/agent/shaded/asm/")
                            && name.endsWith(".classdata"))
                    .noneMatch(
                            name -> name.startsWith("org/objectweb/asm/") || name.startsWith("inst/org/objectweb/asm/"))
                    .noneMatch(name -> name.startsWith("net/bytebuddy/")
                            || name.startsWith("inst/net/bytebuddy/")
                            || name.startsWith("inst/byte-buddy/"))
                    .noneMatch(name -> name.contains("ithook"))
                    .noneMatch(name -> name.contains("META-INF/services/"));
            Attributes main = jar.getManifest().getMainAttributes();
            assertThat(main.getValue("Premain-Class")).isEqualTo("io.github.jdubois.bootui.agent.AgentLauncher");
            assertThat(main.getValue("Agent-Class")).isEqualTo("io.github.jdubois.bootui.agent.AgentLauncher");
            assertThat(main.getValue("Can-Retransform-Classes")).isEqualTo("true");
            assertThat(main.getValue("BootUI-Agent-Protocol")).isEqualTo("1");
            assertThat(main.getValue("Implementation-Version")).isNotBlank();
        }
    }

    @Test
    void thePackagedExclusionsSkipTheApplicationsByteBuddyNotOnlyTheShadedOne() throws Exception {
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {ChildJvm.AGENT.toUri().toURL()}, null)) {
            Class<?> exclusions = loader.loadClass("io.github.jdubois.bootui.agent.bridge.Exclusions");
            Method excluded = exclusions.getMethod("excluded", String.class);
            assertThat((Boolean) excluded.invoke(null, "net.bytebuddy.ByteBuddy"))
                    .as("the shade plugin must not relocate the excluded Byte Buddy prefix")
                    .isTrue();
            assertThat((String[]) exclusions.getMethod("prefixes").invoke(null))
                    .contains(new StringBuilder("net").append(".bytebuddy.").toString());
        }
        try (JarFile jar = new JarFile(ChildJvm.AGENT.toFile())) {
            byte[] sensor = jar.getInputStream(jar.getEntry(
                            "inst/io/github/jdubois/bootui/agent/ApplicationMethodsSensor$ClassLoadRecorder.classdata"))
                    .readAllBytes();
            assertThat(new String(sensor, StandardCharsets.ISO_8859_1))
                    .as("the class-load recorder's skipped prefixes name the application's Byte Buddy")
                    .doesNotContain(utf8Constant("io/github/jdubois/bootui/agent/shaded/bytebuddy/"));
        }
    }

    @Test
    void thePackagedImplementationWarmsThroughItsParentDefinedClassLoader() throws Exception {
        try (URLClassLoader parent = new URLClassLoader(
                        new URL[] {ChildJvm.AGENT.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
                JarFile jar = new JarFile(ChildJvm.AGENT.toFile())) {
            Class<?> loaderType = parent.loadClass("io.github.jdubois.bootui.agent.AgentClassLoader");
            ClassLoader isolated = (ClassLoader) loaderType
                    .getConstructor(JarFile.class, String.class, ClassLoader.class)
                    .newInstance(jar, ChildJvm.AGENT.toString(), parent);
            Class<?> stats = isolated.loadClass("io.github.jdubois.bootui.agent.TransformStats");
            assertThat(stats.getClassLoader()).isSameAs(isolated);
            assertThat(loaderType.getClassLoader()).isSameAs(parent);
            Method warm = stats.getDeclaredMethod("warmTransformation");
            warm.setAccessible(true);
            warm.invoke(null);

            Method warmed = stats.getDeclaredMethod("transformationWarmedUp");
            warmed.setAccessible(true);
            assertThat(warmed.invoke(null))
                    .as("the isolated implementation can call the parent-defined loader and complete its dry run")
                    .isEqualTo(true);
        }
    }

    /** A class file's CONSTANT_Utf8 entry for an ASCII string: its two-byte length, then its bytes. */
    private static String utf8Constant(String ascii) {
        return "" + (char) (ascii.length() >> 8) + (char) (ascii.length() & 0xFF) + ascii;
    }

    @Test
    void aDormantAgentLoadsNoByteBuddyAndInstallsNothing() throws Exception {
        ChildJvm.Output output =
                ChildJvm.run(List.of(ChildJvm.javaAgent(ChildJvm.AGENT), "-Xlog:class+load=info"), "status");

        assertThat(output.exitCode()).as(output.toString()).isZero();
        assertThat(output.value("BRIDGE")).isEqualTo("bootstrap");
        assertThat(output.text()).contains("[BootUI agent] BootUI agent").contains("dormant until BootUI claims it");
        assertThat(output.text()).doesNotContain("shaded.bytebuddy", "shaded.asm");
        assertThat(output.value("STATUS"))
                .contains("attached=true")
                .contains("claim=null")
                .contains("installer=null");
        assertThat(output.value("LOADERS")).isEqualTo("bootstrap,bootstrap");
    }

    @Test
    void standaloneNeedsBothAnExplicitRequestAndAnEnabledConsoleAndNeverStopsTheHost() throws Exception {
        String agent = ChildJvm.javaAgent(ChildJvm.AGENT);
        String request = agent + "=standalone="
                + ChildJvm.WORK.resolve("missing-companions").toAbsolutePath();
        var ordinary = ChildJvm.run(List.of(agent, "-Dbootui.enabled=true"), "status");
        assertThat(ordinary.text()).doesNotContain("Standalone console", "BootUI is available at");
        for (var flags : List.of(
                List.of(request, "-Dbootui.enabled=AUTO"),
                List.of(request, "-Dbootui.enabled=true", "-Dbootui.agent.enabled=false"))) {
            var off = ChildJvm.run(flags, "status");
            assertThat(off.exitCode()).isZero();
            assertThat(off.text()).contains("Standalone console disabled").doesNotContain("missing-companions");
        }
        var missing = ChildJvm.run(List.of(request, "-Dbootui.enabled=true", "-Dbootui.agent.enabled=true"), "status");
        assertThat(missing.exitCode()).isZero();
        assertThat(missing.text()).contains("Standalone console unavailable").doesNotContain("missing-companions");
        assertThat(missing.value("STATUS")).contains("attached=true", "claim=null", "installer=null");
    }

    @Test
    void standaloneChecksEmbeddedVersionsAndRejectsManifestClasspathExpansion(@TempDir Path directory)
            throws Exception {
        var companion = directory.resolve("bootui-standalone-1.jar");
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        try (var jar = new JarOutputStream(Files.newOutputStream(companion), manifest)) {
            jar.putNextEntry(new JarEntry("META-INF/maven/com.julien-dubois.bootui/bootui-standalone/pom.properties"));
            jar.write("groupId=com.julien-dubois.bootui\nartifactId=bootui-standalone\nversion=2\n"
                    .getBytes(StandardCharsets.UTF_8));
        }
        assertThatThrownBy(() -> StandaloneBootstrap.companions(directory.toString(), "1"))
                .hasMessageContaining("Mismatched");
        manifest.getMainAttributes().putValue("Class-Path", "other.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(companion), manifest)) {
            jar.finish();
        }
        assertThatThrownBy(() -> StandaloneBootstrap.companions(directory.toString(), "1"))
                .hasMessageContaining("extend the classpath");
    }

    @Test
    void theLauncherWorksWithoutBytecodeVerification() throws Exception {
        ChildJvm.Output output = ChildJvm.run(
                List.of(
                        "-XX:+UnlockDiagnosticVMOptions",
                        "-XX:-BytecodeVerificationRemote",
                        ChildJvm.javaAgent(ChildJvm.AGENT)),
                "status");

        assertThat(output.exitCode()).as(output.toString()).isZero();
        assertThat(output.value("STATUS")).as(output.toString()).contains("attached=true");
        assertThat(output.value("LOADERS")).isEqualTo("bootstrap,bootstrap");
    }

    @Test
    void aSecondCopyStaysDormant() throws Exception {
        Path copy = ChildJvm.WORK.resolve("bootui-agent-copy.jar");
        Files.createDirectories(ChildJvm.WORK);
        Files.copy(ChildJvm.AGENT, copy, StandardCopyOption.REPLACE_EXISTING);

        ChildJvm.Output twice =
                ChildJvm.run(List.of(ChildJvm.javaAgent(ChildJvm.AGENT), ChildJvm.javaAgent(ChildJvm.AGENT)), "status");
        ChildJvm.Output copies =
                ChildJvm.run(List.of(ChildJvm.javaAgent(ChildJvm.AGENT), ChildJvm.javaAgent(copy)), "status");

        for (ChildJvm.Output output : List.of(twice, copies)) {
            assertThat(output.exitCode()).as(output.toString()).isZero();
            assertThat(output.text()).contains("is already attached; this -javaagent stays dormant");
            assertThat(output.value("STATUS")).contains("attached=true");
        }
    }

    @Test
    void aMismatchedSecondVersionIsNamed() throws Exception {
        Path other = ChildJvm.WORK.resolve("bootui-agent-0.0.1.jar");
        Files.createDirectories(ChildJvm.WORK);
        withVersion(ChildJvm.AGENT, other, "0.0.1");

        ChildJvm.Output output =
                ChildJvm.run(List.of(ChildJvm.javaAgent(ChildJvm.AGENT), ChildJvm.javaAgent(other)), "status");

        assertThat(output.exitCode()).as(output.toString()).isZero();
        assertThat(output.text())
                .contains("several BootUI agent versions on the command line")
                .contains("0.0.1");
    }

    @Test
    void theJarOnTheClassPathWithoutJavaagentIsNotAttached() throws Exception {
        ChildJvm.Output output = ChildJvm.run(List.of(), ChildJvm.AGENT, "status");

        assertThat(output.exitCode()).as(output.toString()).isZero();
        assertThat(output.value("BRIDGE")).isEqualTo("none");
        assertThat(output.text()).doesNotContain("[BootUI agent]");
    }

    /** Copies the agent jar with another Implementation-Version, as an older BootUI's agent would carry. */
    static void withVersion(Path source, Path target, String version) throws Exception {
        try (JarFile jar = new JarFile(source.toFile())) {
            Manifest manifest = new Manifest(jar.getManifest());
            manifest.getMainAttributes().putValue("Implementation-Version", version);
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(target), manifest)) {
                for (JarEntry entry : jar.stream().toList()) {
                    if (entry.getName().equals("META-INF/MANIFEST.MF")) {
                        continue;
                    }
                    out.putNextEntry(new JarEntry(entry.getName()));
                    try (var in = jar.getInputStream(entry)) {
                        in.transferTo(out);
                    }
                    out.closeEntry();
                }
            }
        }
    }
}
