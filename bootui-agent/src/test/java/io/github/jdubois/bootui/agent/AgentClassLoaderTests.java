package io.github.jdubois.bootui.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import net.bytebuddy.ByteBuddy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentClassLoaderTests {
    private static final String SHADED_ASM = "io.github.jdubois.bootui.agent.shaded.asm.";

    @TempDir
    Path directory;

    @Test
    void definesEveryClassUnderAPrefixAndNoOther() throws Exception {
        Path path = directory.resolve("agent.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            add(jar, "warm.demo.Alpha");
            add(jar, "warm.demo.sub.Beta");
            add(jar, "warm.other.Gamma");
        }
        try (JarFile file = new JarFile(path.toFile())) {
            AgentClassLoader loader = new AgentClassLoader(file, path.toString(), null);
            assertThat(loader.define("warm.demo.")).isEqualTo(2);
            assertThat(loader.define("warm.missing.")).isZero();
            assertThat(loader.loadClass("warm.demo.Alpha").getClassLoader()).isSameAs(loader);
        }
    }

    @Test
    void classdataAndResourceApisPreserveOriginalBytes() throws Exception {
        byte[] bytes = type("Alpha");
        Path path = directory.resolve("resources.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            jar.putNextEntry(new JarEntry("inst/" + (SHADED_ASM + "Alpha").replace('.', '/') + ".classdata"));
            jar.write(bytes);
            jar.closeEntry();
            jar.putNextEntry(new JarEntry("inst/META-INF/note.txt"));
            jar.write("hello".getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        try (JarFile file = new JarFile(path.toFile());
                JarFile cached = cachedJar(path)) {
            AgentClassLoader loader = new AgentClassLoader(file, path.toString(), null);
            String name = (SHADED_ASM + "Alpha").replace('.', '/') + ".class";
            var url = loader.getResource(name);
            assertThat(url).isNotNull();
            try (var in = url.openStream()) {
                assertThat(in.readAllBytes()).containsExactly(bytes);
            }
            try (var in = loader.getResourceAsStream(name)) {
                assertThat(in.readAllBytes()).containsExactly(bytes);
            }
            assertThat(Collections.list(loader.getResources(name))).hasSize(1);
            try (var in = loader.getResourceAsStream("META-INF/note.txt")) {
                assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                        .isEqualTo("hello");
            }
            assertThat(loader.loadClass(SHADED_ASM + "Alpha").getClassLoader()).isSameAs(loader);
            assertThat(loader.getResource(name.replace("Alpha", "Absent"))).isNull();
            assertThatThrownBy(() -> loader.loadClass(SHADED_ASM + "Absent"))
                    .isInstanceOf(ClassNotFoundException.class);
        }
    }

    @Test
    void corruptShadedAsmClassdataFailsWarmupImmediately() throws Exception {
        Path path = directory.resolve("corrupt.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            jar.putNextEntry(new JarEntry("inst/" + (SHADED_ASM + "Broken").replace('.', '/') + ".classdata"));
            jar.write(new byte[] {0, 1, 2, 3});
            jar.closeEntry();
        }
        try (JarFile file = new JarFile(path.toFile())) {
            AgentClassLoader loader = new AgentClassLoader(file, path.toString(), null);
            assertThatThrownBy(() -> loader.define(SHADED_ASM))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Cannot warm the shaded ASM classes");
        }
    }

    @Test
    void concurrentClassAndResourceReadsDefineEachClassOnce() throws Exception {
        List<String> names = new ArrayList<>();
        List<byte[]> bytes = new ArrayList<>();
        Path path = directory.resolve("concurrent.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            for (int i = 0; i < 12; i++) {
                String suffix = "Type" + (char) ('A' + i);
                names.add(suffix);
                byte[] classBytes = type(suffix);
                bytes.add(classBytes);
                jar.putNextEntry(new JarEntry("inst/" + (SHADED_ASM + suffix).replace('.', '/') + ".classdata"));
                jar.write(classBytes);
                jar.closeEntry();
            }
        }
        try (JarFile file = new JarFile(path.toFile());
                JarFile cached = cachedJar(path)) {
            AgentClassLoader loader = new AgentClassLoader(file, path.toString(), null);
            var pool = Executors.newFixedThreadPool(8);
            try {
                List<Callable<Void>> work = new ArrayList<>();
                for (int thread = 0; thread < 16; thread++) {
                    work.add(() -> {
                        for (int i = 0; i < names.size(); i++) {
                            assertThat(loader.loadClass(SHADED_ASM + names.get(i))
                                            .getClassLoader())
                                    .isSameAs(loader);
                            try (var in = loader.getResourceAsStream(
                                    (SHADED_ASM + names.get(i)).replace('.', '/') + ".class")) {
                                assertThat(in.readAllBytes()).containsExactly(bytes.get(i));
                            }
                        }
                        return null;
                    });
                }
                for (var result : pool.invokeAll(work, 30, TimeUnit.SECONDS)) {
                    result.get();
                }
            } finally {
                pool.shutdownNow();
                assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    // Resource URLs open the JAR through the JDK URL cache; own that handle so Windows can delete it. The URL
    // matches AgentClassLoader's so both resolve to the same cache entry.
    private static JarFile cachedJar(Path path) throws IOException {
        return ((JarURLConnection) URI.create("jar:" + path.toFile().toURI().toURL() + "!/")
                        .toURL()
                        .openConnection())
                .getJarFile();
    }

    private static byte[] type(String suffix) {
        return new ByteBuddy()
                .subclass(Object.class)
                .name(SHADED_ASM + suffix)
                .make()
                .getBytes();
    }

    private static void add(JarOutputStream jar, String name) throws IOException {
        byte[] bytes = new ByteBuddy().subclass(Object.class).name(name).make().getBytes();
        jar.putNextEntry(new JarEntry("inst/" + name.replace('.', '/') + ".classdata"));
        OutputStream out = jar;
        out.write(bytes);
        jar.closeEntry();
    }
}
