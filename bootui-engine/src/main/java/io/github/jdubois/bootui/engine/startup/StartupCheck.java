package io.github.jdubois.bootui.engine.startup;

import io.github.jdubois.bootui.core.dto.StartupCheckReport;
import io.github.jdubois.bootui.core.dto.StartupFindingDto;
import io.github.jdubois.bootui.core.dto.StartupSignalsDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reports, from inside the JVM, launch-level signals that make start-up slow and the rule-based findings they lead to.
 * It reads MXBeans and system properties only: no file, network, or scan.
 */
public final class StartupCheck {

    static final String JAR = "JAR";
    static final String MAIN_CLASS = "MAIN_CLASS";
    static final String UNKNOWN = "UNKNOWN";

    static final String NOT_APPLICABLE_NATIVE =
            "The start-up check applies to a JVM; this application runs as a GraalVM native image.";

    private static final String NESTED_JAR_LOADER_PREFIX = "org.springframework.boot.loader.";
    private static final int AOT_CACHE_FEATURE_VERSION = 24;
    private static final long MB = 1024 * 1024;

    private StartupCheck() {}

    /** Checks the running JVM with the adapter's framework facts. */
    public static StartupCheckReport report(StartupCheckContext context) {
        return evaluate(JvmLaunchFacts.current(), context);
    }

    static StartupCheckReport evaluate(JvmLaunchFacts jvm, StartupCheckContext context) {
        if (jvm.nativeImage()) {
            return new StartupCheckReport(false, NOT_APPLICABLE_NATIVE, null, List.of());
        }
        StartupCheckContext facts = context == null ? StartupCheckContext.unknown() : context;
        String launchKind = launchKind(jvm.javaCommand(), jvm.classPath());
        List<String> arguments = jvm.inputArguments();
        StartupSignalsDto signals = new StartupSignalsDto(
                jvm.jdkFeatureVersion(),
                jvm.javaVendor(),
                launchKind,
                // An extracted layout started through JarLauncher uses the same loader from a directory, not an
                // archive.
                jvm.launcherLocation() != null
                        && isArchive(jvm.launcherLocation())
                        && jvm.classLoaderClassNames().stream()
                                .anyMatch(name -> name.startsWith(NESTED_JAR_LOADER_PREFIX)),
                arguments.stream()
                        .anyMatch(arg -> arg.startsWith("-XX:AOTCache=") || arg.startsWith("-XX:SharedArchiveFile=")),
                jvm.vmInfo() != null && jvm.vmInfo().contains("sharing"),
                arguments.stream().anyMatch(arg -> arg.startsWith("-javaagent:") && arg.contains("bootui-agent")),
                jvm.garbageCollectors(),
                jvm.availableProcessors(),
                jvm.maxHeapBytes() == Long.MAX_VALUE ? -1 : jvm.maxHeapBytes() / MB,
                jvm.startTime(),
                jvm.uptimeMs(),
                facts.lazyInitialization(),
                facts.jspEngine(),
                facts.tldSkipPatternsConfigured(),
                facts.startupDurationMs());
        // A training run writes the archive instead of mapping it, and OpenJ9 shares classes its own way.
        boolean writesArchive = arguments.stream().anyMatch(StartupCheck::writesArchive);
        boolean hotSpot = jvm.vmName() == null || !jvm.vmName().contains("OpenJ9");
        boolean sharingOff = arguments.contains("-Xshare:off") || arguments.contains("-XX:AOTMode=off");
        return new StartupCheckReport(true, null, signals, findings(signals, hotSpot && !writesArchive, sharingOff));
    }

    private static boolean writesArchive(String argument) {
        return argument.equals("-XX:+AutoCreateSharedArchive")
                || argument.startsWith("-XX:AOTCacheOutput=")
                || argument.equals("-XX:AOTMode=record")
                || argument.equals("-XX:AOTMode=create")
                || argument.startsWith("-XX:ArchiveClassesAtExit=");
    }

    static String launchKind(String javaCommand, String classPath) {
        if (javaCommand == null || javaCommand.isBlank()) {
            return UNKNOWN;
        }
        String command = javaCommand.strip();
        // With -jar the class path is the archive itself, and its path may contain spaces.
        if (classPath != null && isArchive(classPath) && command.startsWith(classPath.strip())) {
            return JAR;
        }
        return isArchive(command.split("\\s+", 2)[0]) ? JAR : MAIN_CLASS;
    }

    private static boolean isArchive(String path) {
        String name = path.strip().toLowerCase(Locale.ROOT);
        return name.endsWith(".jar") || name.endsWith(".war");
    }

    private static List<StartupFindingDto> findings(
            StartupSignalsDto signals, boolean archiveAdvice, boolean sharingOff) {
        List<StartupFindingDto> findings = new ArrayList<>();
        if (signals.nestedJarClassLoader()) {
            findings.add(new StartupFindingDto(
                    "STARTUP-NESTED-JAR",
                    "MEDIUM",
                    "Classes load from nested JARs",
                    "Application classes load through the Spring Boot nested-JAR class loader (launch form: "
                            + signals.launchKind() + ").",
                    "Run from an unpacked layout: extract the archive with java -Djarmode=tools -jar app.jar "
                            + "extract and start the application on a classpath of plain JAR files.",
                    "BootUI no longer reports the nested-JAR class loader; confirm that behaviour is unchanged and "
                            + "that the Beans panel reports the same bean count."));
        }
        boolean aotFeature = signals.jdkFeatureVersion() >= AOT_CACHE_FEATURE_VERSION;
        String plainJars = signals.nestedJarClassLoader()
                ? " It needs a classpath of plain JAR files, so apply STARTUP-NESTED-JAR first."
                : " It needs a classpath of plain JAR files.";
        if (!archiveAdvice) {
            // No archive advice: a training run is writing one, or the JVM is not HotSpot.
        } else if (signals.aotCacheRequested() && !signals.sharedArchiveMapped() && !sharingOff) {
            findings.add(new StartupFindingDto(
                    "STARTUP-AOT-REJECTED",
                    "MEDIUM",
                    "The requested AOT or CDS archive is not in use",
                    "An -XX:AOTCache or -XX:SharedArchiveFile option is set, but the JVM does not report class "
                            + "data sharing.",
                    "The JVM rejected the archive. Rebuild it in the same image build with the same JDK and "
                            + "the same class path as the run, spelled the same way (an absolute and a relative path "
                            + "differ); before JDK 26, also the same garbage collector. Read "
                            + "the -Xlog:aot or -Xlog:cds output for the reason.",
                    "BootUI reports the shared archive as mapped and no longer reports this finding."));
        } else if (signals.aotCacheRequested()) {
            // Requested and mapped, or sharing switched off on purpose.
        } else if (aotFeature) {
            findings.add(new StartupFindingDto(
                    "STARTUP-AOT-AVAILABLE",
                    "INFO",
                    "A JDK AOT cache can shorten start-up",
                    "JDK " + signals.jdkFeatureVersion() + " supports an AOT cache (JEP 483) and none is requested.",
                    "Record a training run, create the cache, and start with -XX:AOTCache to load and link "
                            + "classes ahead of time."
                            + plainJars,
                    "BootUI reports the cache as requested and the shared archive as mapped; compare the start-up "
                            + "duration with and without it."));
        } else {
            findings.add(new StartupFindingDto(
                    "STARTUP-CDS-AVAILABLE",
                    "INFO",
                    "Application class data sharing can shorten start-up",
                    "JDK " + signals.jdkFeatureVersion() + " supports application class data sharing and no archive "
                            + "is requested.",
                    "Create an archive with -XX:ArchiveClassesAtExit on a training run and start with "
                            + "-XX:SharedArchiveFile."
                            + plainJars,
                    "Start with -Xlog:cds and check that it does not report 'Unable to use shared archive': the "
                            + "JDK's default archive keeps sharing on when the application archive is rejected, so "
                            + "BootUI cannot confirm it. Compare the start-up duration with and without it."));
        }
        if (Boolean.TRUE.equals(signals.lazyInitialization())) {
            findings.add(new StartupFindingDto(
                    "STARTUP-LAZY-GLOBAL",
                    "LOW",
                    "Every bean is initialized lazily",
                    "Lazy initialization is enabled for every bean.",
                    "Start-up is shorter, but the first requests pay for bean creation and wiring errors surface "
                            + "later. Prefer targeted @Lazy on slow, rarely used beans.",
                    "Measure first-request latency in the HTTP Exchanges panel with and without the setting."));
        }
        if (Boolean.TRUE.equals(signals.jspEngine()) && !Boolean.TRUE.equals(signals.tldSkipPatternsConfigured())) {
            findings.add(new StartupFindingDto(
                    "STARTUP-TLD-SCAN",
                    "INFO",
                    "Tomcat scans JARs for tag libraries",
                    "The Jasper JSP engine runs on embedded Tomcat and no additional TLD skip patterns are set.",
                    "Set server.tomcat.servlet.additional-tld-skip-patterns (server.tomcat.additional-tld-skip-patterns "
                            + "before Spring Boot 4.2) for JARs without tag libraries, keeping the JARs that ship tag "
                            + "libraries scanned.",
                    "Render every JSP page family after the change; BootUI no longer reports this finding."));
        }
        if (signals.availableProcessors() == 1) {
            findings.add(new StartupFindingDto(
                    "STARTUP-SINGLE-CPU",
                    "INFO",
                    "One processor is available",
                    "The JVM sees 1 available processor.",
                    "Start-up is mostly single-threaded, but JIT compilation and garbage collection compete for the "
                            + "same core. Measure start-up with 2 processors.",
                    "Compare the start-up duration BootUI reports for both runs."));
        }
        if (signals.bootUiAgentAttached()) {
            findings.add(new StartupFindingDto(
                    "STARTUP-MEASURE-WITH-AGENT",
                    "INFO",
                    "The BootUI Java agent is attached",
                    "A -javaagent option loads the BootUI agent.",
                    "Start-up timings in this JVM include the agent's instrumentation and do not represent "
                            + "production. Measure without the agent, and do not attach it to a JVM that uses an "
                            + "AOT cache.",
                    "Compare start-up durations from runs without the agent."));
        }
        return findings;
    }
}
