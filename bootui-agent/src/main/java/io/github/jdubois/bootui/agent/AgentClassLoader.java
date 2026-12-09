package io.github.jdubois.bootui.agent;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * The agent's isolated class loader (PLAN-v2 D33): defines the implementation and the relocated ASM classes from
 * {@code inst/**.classdata}, so class-path scanners and coverage tools never see them. A lookup of {@code name.class}
 * resolves to {@code inst/name.classdata}, and any other resource to {@code inst/name}. Its parent is the platform
 * class loader; the bridge is reached through the bootstrap class loader. Classes get the loader's default protection
 * domain, whose code source has no location.
 */
public final class AgentClassLoader extends ClassLoader {

    static {
        registerAsParallelCapable();
    }

    private static final String SHADED_ASM = "io.github.jdubois.bootui.agent.shaded.asm.";

    private final JarFile jar;
    private final String base;

    public AgentClassLoader(JarFile jar, String jarPath, ClassLoader parent) throws MalformedURLException {
        super("bootui-agent", parent);
        this.jar = jar;
        this.base = "jar:" + new File(jarPath).toURI().toURL() + "!/";
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String path = name.replace('.', '/');
        try {
            JarEntry entry = jar.getJarEntry("inst/" + path + ".classdata");
            if (entry == null) {
                throw new ClassNotFoundException(name);
            }
            byte[] bytes;
            try (InputStream in = jar.getInputStream(entry)) {
                bytes = in.readAllBytes();
            }
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                String packageName = name.substring(0, dot);
                if (getDefinedPackage(packageName) == null) {
                    try {
                        definePackage(packageName, null, null, null, null, null, null, null);
                    } catch (IllegalArgumentException definedConcurrently) {
                        // another thread defined it first
                    }
                }
            }
            return defineClass(name, bytes, 0, bytes.length);
        } catch (IOException ex) {
            throw new ClassNotFoundException(name, ex);
        }
    }

    /**
     * Defines, without initializing, every class of the agent jar whose name starts with {@code prefix}, and returns
     * how many. Defining ASM and agent classes before any transformer is registered prevents classloader lock inversion
     * beside other agents such as OpenTelemetry.
     */
    public int define(String prefix) {
        String entryPrefix = "inst/" + prefix.replace('.', '/');
        int defined = 0;
        for (Enumeration<JarEntry> entries = jar.entries(); entries.hasMoreElements(); ) {
            String entry = entries.nextElement().getName();
            if (entry.startsWith(entryPrefix) && entry.endsWith(".classdata")) {
                String name = entry.substring("inst/".length(), entry.length() - ".classdata".length())
                        .replace('/', '.');
                try {
                    loadClass(name);
                    defined++;
                } catch (Throwable ex) {
                    if (name.startsWith(SHADED_ASM)) {
                        throw new IllegalStateException("Cannot warm the shaded ASM classes", ex);
                    }
                    // Left for its first use.
                }
            }
        }
        return defined;
    }

    @Override
    protected URL findResource(String name) {
        String entry = name.endsWith(".class")
                ? "inst/" + name.substring(0, name.length() - ".class".length()) + ".classdata"
                : "inst/" + name;
        if (jar.getJarEntry(entry) == null) {
            return null;
        }
        try {
            return URI.create(base + entry).toURL();
        } catch (MalformedURLException | IllegalArgumentException ex) {
            return null;
        }
    }

    @Override
    protected Enumeration<URL> findResources(String name) {
        URL url = findResource(name);
        return url == null
                ? Collections.<URL>emptyEnumeration()
                : Collections.enumeration(Collections.singletonList(url));
    }
}
