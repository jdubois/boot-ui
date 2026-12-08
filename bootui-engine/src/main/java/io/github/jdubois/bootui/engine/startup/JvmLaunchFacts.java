package io.github.jdubois.bootui.engine.startup;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;

/**
 * The raw JVM reads the start-up check derives its signals from. They stay inside the engine: the report carries only
 * values derived from them, never an argument, command line, or path.
 */
record JvmLaunchFacts(
        boolean nativeImage,
        int jdkFeatureVersion,
        String javaVendor,
        String vmName,
        String javaCommand,
        String classPath,
        String launcherLocation,
        List<String> inputArguments,
        String vmInfo,
        List<String> classLoaderClassNames,
        List<String> garbageCollectors,
        int availableProcessors,
        long maxHeapBytes,
        long startTime,
        long uptimeMs) {

    private static final String LAUNCHER = "org.springframework.boot.loader.launch.Launcher";

    JvmLaunchFacts {
        inputArguments = inputArguments == null ? List.of() : List.copyOf(inputArguments);
        classLoaderClassNames = classLoaderClassNames == null ? List.of() : List.copyOf(classLoaderClassNames);
        garbageCollectors = garbageCollectors == null ? List.of() : List.copyOf(garbageCollectors);
    }

    /** Reads the running JVM: MXBeans and system properties only. */
    static JvmLaunchFacts current() {
        Runtime jvm = Runtime.getRuntime();
        if (System.getProperty("org.graalvm.nativeimage.imagecode") != null) {
            return new JvmLaunchFacts(
                    true,
                    Runtime.version().feature(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    0,
                    0,
                    0,
                    0);
        }
        RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
        List<String> collectors = new ArrayList<>();
        for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            collectors.add(collector.getName());
        }
        return new JvmLaunchFacts(
                false,
                Runtime.version().feature(),
                System.getProperty("java.vendor"),
                System.getProperty("java.vm.name"),
                System.getProperty("sun.java.command"),
                System.getProperty("java.class.path"),
                readLauncherLocation(),
                runtime.getInputArguments(),
                System.getProperty("java.vm.info"),
                classLoaderChain(),
                collectors,
                jvm.availableProcessors(),
                jvm.maxMemory(),
                runtime.getStartTime(),
                runtime.getUptime());
    }

    /** Where Spring Boot's launcher was loaded from: a fat JAR, an extracted directory, or nowhere. */
    private static String readLauncherLocation() {
        try {
            Class<?> launcher = Class.forName(LAUNCHER, false, ClassLoader.getSystemClassLoader());
            CodeSource source = launcher.getProtectionDomain().getCodeSource();
            return source == null || source.getLocation() == null
                    ? null
                    : source.getLocation().getPath();
        } catch (ClassNotFoundException | LinkageError | SecurityException ex) {
            return null;
        }
    }

    private static List<String> classLoaderChain() {
        List<String> names = new ArrayList<>();
        addChain(names, Thread.currentThread().getContextClassLoader());
        addChain(names, JvmLaunchFacts.class.getClassLoader());
        return names;
    }

    private static void addChain(List<String> names, ClassLoader loader) {
        for (ClassLoader current = loader; current != null; current = current.getParent()) {
            names.add(current.getClass().getName());
        }
    }
}
