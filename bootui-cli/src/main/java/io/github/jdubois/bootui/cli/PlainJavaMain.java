package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

/** Copied alone into the private launch directory. No dependency on the rest of the CLI or application. */
public final class PlainJavaMain {
    private PlainJavaMain() {}

    public static void main(String[] args) throws Throwable {
        var source = PlainJavaMain.class.getProtectionDomain().getCodeSource().getLocation();
        Path marker = Path.of(source.toURI()).toRealPath();
        if (!marker.toString().equals(System.getenv("BOOTUI_RUN_DIRECTORY")))
            throw new IOException("Invalid BootUI plain Java launch directory.");
        var entries = Files.readAllLines(marker.resolveSibling("plain-launch.txt"));
        Class<?> application = Class.forName(entries.get(0), false, PlainJavaMain.class.getClassLoader());
        var main = application.getMethod("main", String[].class);
        if (!Modifier.isStatic(main.getModifiers()) || main.getReturnType() != void.class || !main.trySetAccessible())
            throw new IOException("Expected a public static void main(String[]) entry point.");
        var urls = new URL[entries.size() - 1];
        for (int i = 0; i < urls.length; i++)
            urls[i] = Path.of(entries.get(i + 1)).toUri().toURL();
        try {
            startConsole(marker, urls);
            // Invoking an inherited main initializes its declaring class, not the selected subclass.
            Class.forName(application.getName(), true, application.getClassLoader());
            main.invoke(null, (Object) args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static void startConsole(Path marker, URL[] urls) throws Exception {
        var loader = new URLClassLoader("bootui-standalone", urls, ClassLoader.getPlatformClassLoader());
        Thread thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        AutoCloseable handle = null;
        boolean registered = false;
        try {
            thread.setContextClassLoader(loader);
            var entry = Class.forName("io.github.jdubois.bootui.standalone.BootUi", true, loader);
            handle = (AutoCloseable)
                    entry.getMethod("startForLaunch", Path.class).invoke(null, marker);
            var console = handle;
            // Main can return while application workers are still alive.
            Runtime.getRuntime().addShutdownHook(new Thread(() -> close(console, loader), "bootui-run-console"));
            registered = true;
        } finally {
            thread.setContextClassLoader(previous);
            if (!registered) close(handle, loader);
        }
    }

    private static void close(AutoCloseable console, URLClassLoader loader) {
        try (loader;
                console) {
            // Close the listener before its jars.
        } catch (Exception failure) {
            System.err.println("Could not close the plain Java console: "
                    + failure.getClass().getSimpleName());
        }
    }
}
