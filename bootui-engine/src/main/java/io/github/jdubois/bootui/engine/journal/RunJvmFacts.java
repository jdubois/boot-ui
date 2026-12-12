package io.github.jdubois.bootui.engine.journal;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Derived, secret-free JVM launch and run-end facts carried in a {@link RunSummary} (codec version 16+) so across-restart
 * tuning comparisons know which collector, heap ceiling, container limits, and runtime version produced each run, and
 * can compare organic stop-the-world GC pauses separately from concurrent GC cycles.
 *
 * <p>Negative numeric fields ({@code -1}) represent unknown or unbounded quantities rather than {@code 0}.</p>
 */
public record RunJvmFacts(
        String collector,
        boolean generational,
        long maxHeapBytes,
        long initialHeapBytes,
        int availableProcessors,
        long containerMemoryLimitBytes,
        long containerCpuQuotaMillicores,
        int javaFeatureVersion,
        String jvmVendor,
        String vmName,
        long stwGcPauseCount,
        long stwGcPauseTotalNanos,
        long stwGcPauseMaxNanos,
        long concurrentGcCycleCount,
        long concurrentGcCycleTotalNanos,
        long diagnosticGcCount,
        long unknownOriginGcCount,
        long peakPostGcHeapBytes,
        long peakHeapUsedBytes,
        long processCpuNanos,
        long httpFirstEpochMillis,
        long httpLastEpochMillis,
        List<String> tuningFlags) {

    public static final int MAX_TUNING_FLAGS = 32;
    private static final int MAX_TEXT_LENGTH = 128;
    private static final java.util.regex.Pattern SAFE_TUNING_XX_FLAG = java.util.regex.Pattern.compile(
            "^-XX:(?:[+-][A-Za-z0-9]{2,64}|(?:MaxRAMPercentage|MinRAMPercentage|InitialRAMPercentage"
                    + "|InitialHeapSize|MinHeapSize|MaxHeapSize|MaxMetaspaceSize|MetaspaceSize"
                    + "|ReservedCodeCacheSize|MaxDirectMemorySize|SoftMaxHeapSize|ZUncommitDelay"
                    + "|ConcGCThreads|ParallelGCThreads|ActiveProcessorCount|MaxGCPauseMillis"
                    + "|G1HeapRegionSize|InitiatingHeapOccupancyPercent|ShenandoahGCMode"
                    + "|NativeMemoryTracking|TieredStopAtLevel|AOTMode)=[A-Za-z0-9_.+%-]{1,32})$");
    private static final java.util.regex.Pattern SAFE_SHARE_FLAG =
            java.util.regex.Pattern.compile("^-Xshare:(?:auto|on|off)$");
    private static final java.util.regex.Pattern ARCHIVE_PATH_FLAG = java.util.regex.Pattern.compile(
            "^(-XX:(?:SharedArchiveFile|AOTCache|AOTCacheOutput|ArchiveClassesAtExit))=.+$");
    private static final String REDACTED_PATH = "=<path>";
    private static final java.util.regex.Pattern SAFE_STD_SIZE_FLAG =
            java.util.regex.Pattern.compile("^-(?:Xms|Xmx|Xss|Xmn)[0-9]{1,16}[kKmMgGtT]?$");

    public RunJvmFacts(
            String collector,
            boolean generational,
            long maxHeapBytes,
            long initialHeapBytes,
            int availableProcessors,
            long containerMemoryLimitBytes,
            long containerCpuQuotaMillicores,
            int javaFeatureVersion,
            String jvmVendor,
            String vmName,
            long stwGcPauseCount,
            long stwGcPauseTotalNanos,
            long stwGcPauseMaxNanos,
            long concurrentGcCycleCount,
            long concurrentGcCycleTotalNanos,
            long diagnosticGcCount,
            long unknownOriginGcCount,
            long peakPostGcHeapBytes,
            long peakHeapUsedBytes,
            long processCpuNanos) {
        this(
                collector,
                generational,
                maxHeapBytes,
                initialHeapBytes,
                availableProcessors,
                containerMemoryLimitBytes,
                containerCpuQuotaMillicores,
                javaFeatureVersion,
                jvmVendor,
                vmName,
                stwGcPauseCount,
                stwGcPauseTotalNanos,
                stwGcPauseMaxNanos,
                concurrentGcCycleCount,
                concurrentGcCycleTotalNanos,
                diagnosticGcCount,
                unknownOriginGcCount,
                peakPostGcHeapBytes,
                peakHeapUsedBytes,
                processCpuNanos,
                -1L,
                -1L,
                List.of());
    }

    public RunJvmFacts(
            String collector,
            boolean generational,
            long maxHeapBytes,
            long initialHeapBytes,
            int availableProcessors,
            long containerMemoryLimitBytes,
            long containerCpuQuotaMillicores,
            int javaFeatureVersion,
            String jvmVendor,
            String vmName,
            long stwGcPauseCount,
            long stwGcPauseTotalNanos,
            long stwGcPauseMaxNanos,
            long concurrentGcCycleCount,
            long concurrentGcCycleTotalNanos,
            long diagnosticGcCount,
            long unknownOriginGcCount,
            long peakPostGcHeapBytes,
            long peakHeapUsedBytes,
            long processCpuNanos,
            List<String> tuningFlags) {
        this(
                collector,
                generational,
                maxHeapBytes,
                initialHeapBytes,
                availableProcessors,
                containerMemoryLimitBytes,
                containerCpuQuotaMillicores,
                javaFeatureVersion,
                jvmVendor,
                vmName,
                stwGcPauseCount,
                stwGcPauseTotalNanos,
                stwGcPauseMaxNanos,
                concurrentGcCycleCount,
                concurrentGcCycleTotalNanos,
                diagnosticGcCount,
                unknownOriginGcCount,
                peakPostGcHeapBytes,
                peakHeapUsedBytes,
                processCpuNanos,
                -1L,
                -1L,
                tuningFlags);
    }

    public RunJvmFacts {
        collector = sanitizeText(collector, "UNKNOWN");
        jvmVendor = sanitizeText(jvmVendor, "unknown");
        vmName = sanitizeText(vmName, "unknown");
        maxHeapBytes = maxHeapBytes < 0 ? -1L : maxHeapBytes;
        initialHeapBytes = initialHeapBytes < 0 ? -1L : initialHeapBytes;
        availableProcessors = Math.max(0, availableProcessors);
        containerMemoryLimitBytes = containerMemoryLimitBytes <= 0 ? -1L : containerMemoryLimitBytes;
        containerCpuQuotaMillicores = containerCpuQuotaMillicores <= 0 ? -1L : containerCpuQuotaMillicores;
        javaFeatureVersion = Math.min(10_000, Math.max(0, javaFeatureVersion));
        stwGcPauseCount = Math.max(0L, stwGcPauseCount);
        stwGcPauseTotalNanos = Math.max(0L, stwGcPauseTotalNanos);
        stwGcPauseMaxNanos = stwGcPauseCount == 0 || stwGcPauseMaxNanos < 0 ? -1L : stwGcPauseMaxNanos;
        concurrentGcCycleCount = Math.max(0L, concurrentGcCycleCount);
        concurrentGcCycleTotalNanos = Math.max(0L, concurrentGcCycleTotalNanos);
        diagnosticGcCount = Math.max(0L, diagnosticGcCount);
        unknownOriginGcCount = Math.max(0L, unknownOriginGcCount);
        peakPostGcHeapBytes = peakPostGcHeapBytes < 0 ? -1L : peakPostGcHeapBytes;
        peakHeapUsedBytes = peakHeapUsedBytes < 0 ? -1L : peakHeapUsedBytes;
        processCpuNanos = processCpuNanos < 0 ? -1L : processCpuNanos;
        httpFirstEpochMillis = httpFirstEpochMillis < 0 ? -1L : httpFirstEpochMillis;
        httpLastEpochMillis = httpLastEpochMillis < 0 ? -1L : httpLastEpochMillis;
        tuningFlags = extractSafeTuningFlags(tuningFlags);
    }

    /** Immutable launch-time JVM and container constraints captured once per JVM or injected in tests. */
    public record Launch(
            String collector,
            boolean generational,
            long maxHeapBytes,
            long initialHeapBytes,
            int availableProcessors,
            long containerMemoryLimitBytes,
            long containerCpuQuotaMillicores,
            int javaFeatureVersion,
            String jvmVendor,
            String vmName,
            List<String> tuningFlags) {

        public Launch(
                String collector,
                boolean generational,
                long maxHeapBytes,
                long initialHeapBytes,
                int availableProcessors,
                long containerMemoryLimitBytes,
                long containerCpuQuotaMillicores,
                int javaFeatureVersion,
                String jvmVendor,
                String vmName) {
            this(
                    collector,
                    generational,
                    maxHeapBytes,
                    initialHeapBytes,
                    availableProcessors,
                    containerMemoryLimitBytes,
                    containerCpuQuotaMillicores,
                    javaFeatureVersion,
                    jvmVendor,
                    vmName,
                    List.of());
        }

        public Launch {
            tuningFlags = extractSafeTuningFlags(tuningFlags);
        }

        private static final class Holder {
            static final Launch CURRENT = captureLive();
        }

        public static Launch current() {
            return Holder.CURRENT;
        }

        static Launch captureLive() {
            String nativeImageCode = System.getProperty("org.graalvm.nativeimage.imagecode");
            String vmName = firstNonBlank(System.getProperty("java.vm.name"), "unknown");
            String vendor =
                    firstNonBlank(System.getProperty("java.vm.vendor"), System.getProperty("java.vendor"), "unknown");
            int feature = Runtime.version().feature();
            int processors = Runtime.getRuntime().availableProcessors();
            long maxHeap = -1L;
            long initHeap = -1L;
            try {
                MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
                if (heap != null) {
                    maxHeap = heap.getMax();
                    initHeap = heap.getInit();
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep unknown (-1).
            }
            List<String> gcNames = new ArrayList<>();
            try {
                for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
                    if (bean != null && bean.getName() != null) {
                        gcNames.add(bean.getName());
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep empty list.
            }
            List<String> inputArgs = List.of();
            try {
                List<String> rawArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();
                if (rawArgs != null) {
                    inputArgs = rawArgs;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep empty list.
            }
            CollectorShape shape = classifyCollector(gcNames, vmName, nativeImageCode, inputArgs);
            CgroupLimits cgroup = CgroupLimits.detect();
            return new Launch(
                    shape.family(),
                    shape.generational(),
                    maxHeap,
                    initHeap,
                    processors,
                    cgroup.memoryLimitBytes(),
                    cgroup.cpuQuotaMillicores(),
                    feature,
                    vendor,
                    vmName,
                    extractSafeTuningFlags(inputArgs));
        }
    }

    /**
     * Extracts only whitelisted, secret-free sizing, GC, JIT, and class-sharing flags (never {@code -D} or shell
     * commands). Archive path flags keep their option name with the path replaced by {@code <path>}.
     */
    public static List<String> extractSafeTuningFlags(List<String> rawArgs) {
        if (rawArgs == null || rawArgs.isEmpty()) {
            return List.of();
        }
        List<String> safe = new ArrayList<>();
        for (String arg : rawArgs) {
            if (arg == null) {
                continue;
            }
            String trimmed = arg.strip();
            java.util.regex.Matcher archive = ARCHIVE_PATH_FLAG.matcher(trimmed);
            String kept = archive.matches()
                    ? archive.group(1) + REDACTED_PATH
                    : SAFE_STD_SIZE_FLAG.matcher(trimmed).matches()
                                    || SAFE_TUNING_XX_FLAG.matcher(trimmed).matches()
                                    || SAFE_SHARE_FLAG.matcher(trimmed).matches()
                            ? trimmed
                            : null;
            if (kept != null) {
                safe.add(kept);
                if (safe.size() >= MAX_TUNING_FLAGS) {
                    break;
                }
            }
        }
        return List.copyOf(safe);
    }

    /** Builds a {@link RunJvmFacts} combining {@code launch} facts with accumulated run-end counters. */
    public static RunJvmFacts of(
            Launch launch,
            long stwGcPauseCount,
            long stwGcPauseTotalNanos,
            long stwGcPauseMaxNanos,
            long concurrentGcCycleCount,
            long concurrentGcCycleTotalNanos,
            long diagnosticGcCount,
            long unknownOriginGcCount,
            long peakPostGcHeapBytes,
            long peakHeapUsedBytes,
            long processCpuNanos,
            long httpFirstEpochMillis,
            long httpLastEpochMillis) {
        Launch effective = launch == null ? Launch.current() : launch;
        return new RunJvmFacts(
                effective.collector(),
                effective.generational(),
                effective.maxHeapBytes(),
                effective.initialHeapBytes(),
                effective.availableProcessors(),
                effective.containerMemoryLimitBytes(),
                effective.containerCpuQuotaMillicores(),
                effective.javaFeatureVersion(),
                effective.jvmVendor(),
                effective.vmName(),
                stwGcPauseCount,
                stwGcPauseTotalNanos,
                stwGcPauseMaxNanos,
                concurrentGcCycleCount,
                concurrentGcCycleTotalNanos,
                diagnosticGcCount,
                unknownOriginGcCount,
                peakPostGcHeapBytes,
                peakHeapUsedBytes,
                processCpuNanos,
                httpFirstEpochMillis,
                httpLastEpochMillis,
                effective.tuningFlags());
    }

    /** Human-readable collector label distinguishing generational and single-generation modes. */
    public String displayCollector() {
        return formatCollectorDisplay(collector, generational);
    }

    /** Formats a canonical collector family and generational flag for display. */
    public static String formatCollectorDisplay(String collectorFamily, boolean generational) {
        if (collectorFamily == null) {
            return "Unknown";
        }
        return switch (collectorFamily.toUpperCase(Locale.ROOT)) {
            case "G1" -> "G1 GC";
            case "ZGC" -> generational ? "Generational ZGC" : "ZGC (non-generational)";
            case "SHENANDOAH" -> generational ? "Generational Shenandoah GC" : "Shenandoah GC";
            case "PARALLEL" -> "Parallel GC";
            case "SERIAL" -> "Serial GC";
            case "OPENJ9" -> "Eclipse OpenJ9 GC";
            case "NATIVE_IMAGE" -> "GraalVM Native Image";
            default -> "Unknown";
        };
    }

    /** Collector family and generational flag derived from MXBean names, VM name, and startup flags. */
    public record CollectorShape(String family, boolean generational) {}

    public static CollectorShape classifyCollector(
            List<String> collectorBeanNames, String vmName, String nativeImageCode, List<String> rawInputArgs) {
        if (nativeImageCode != null && !nativeImageCode.isBlank()) {
            return new CollectorShape("NATIVE_IMAGE", false);
        }
        String lowerVm = vmName == null ? "" : vmName.toLowerCase(Locale.ROOT);
        boolean openJ9 = lowerVm.contains("openj9") || lowerVm.contains("ibm j9");
        boolean sawG1 = false;
        boolean sawZgc = false;
        boolean sawZgcGenerational = false;
        boolean sawShenandoah = false;
        boolean sawShenandoahGenerational = false;
        boolean sawParallel = false;
        boolean sawSerial = false;
        boolean sawOpenJ9Nursery = false;

        if (collectorBeanNames != null) {
            for (String bean : collectorBeanNames) {
                if (bean == null) {
                    continue;
                }
                String lower = bean.toLowerCase(Locale.ROOT);
                if (lower.startsWith("g1 ")) {
                    sawG1 = true;
                } else if (lower.startsWith("zgc")) {
                    sawZgc = true;
                    if (lower.contains("major") || lower.contains("minor")) {
                        sawZgcGenerational = true;
                    }
                } else if (lower.startsWith("shenandoah")) {
                    sawShenandoah = true;
                    if (lower.contains("young") || lower.contains("old") || lower.contains("generational")) {
                        sawShenandoahGenerational = true;
                    }
                } else if (lower.equals("ps scavenge") || lower.equals("ps marksweep")) {
                    sawParallel = true;
                } else if (lower.equals("copy") || lower.equals("marksweepcompact")) {
                    sawSerial = true;
                } else if (lower.contains("scavenge") || lower.contains("nursery")) {
                    sawOpenJ9Nursery = true;
                }
            }
        }
        if (rawInputArgs != null) {
            for (String arg : rawInputArgs) {
                if ("-XX:ShenandoahGCMode=generational".equals(arg)) {
                    sawShenandoahGenerational = true;
                } else if ("-XX:+ZGenerational".equals(arg)) {
                    sawZgcGenerational = true;
                }
            }
        }
        if (openJ9) {
            return new CollectorShape("OPENJ9", sawOpenJ9Nursery);
        }
        if (sawZgc) {
            return new CollectorShape("ZGC", sawZgcGenerational);
        }
        if (sawShenandoah) {
            return new CollectorShape("SHENANDOAH", sawShenandoahGenerational);
        }
        if (sawG1) {
            return new CollectorShape("G1", true);
        }
        if (sawParallel) {
            return new CollectorShape("PARALLEL", true);
        }
        if (sawSerial) {
            return new CollectorShape("SERIAL", true);
        }
        return new CollectorShape("UNKNOWN", false);
    }

    private static String sanitizeText(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String stripped = value.strip();
        return stripped.length() <= MAX_TEXT_LENGTH ? stripped : stripped.substring(0, MAX_TEXT_LENGTH);
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.strip();
            }
        }
        return "unknown";
    }

    /**
     * Minimal, exception-safe cgroup v2/v1 limit probe for launch metadata so {@code engine.journal} stays independent
     * of {@code engine.memory}.
     */
    private record CgroupLimits(long memoryLimitBytes, long cpuQuotaMillicores) {

        private static final long V1_UNLIMITED_FLOOR = Long.MAX_VALUE / 2;

        static CgroupLimits detect() {
            List<Path> v2Dirs = resolveV2Hierarchy(Path.of("/proc/self/cgroup"), Path.of("/proc/self/mountinfo"));
            long memLimit = -1L;
            long cpuMillicores = -1L;
            for (Path dir : v2Dirs) {
                long candidateMem = readPositiveLong(dir.resolve("memory.max"));
                if (candidateMem > 0 && (memLimit < 0 || candidateMem < memLimit)) {
                    memLimit = candidateMem;
                }
                long candidateCpu = readCpuMillicores(dir.resolve("cpu.max"));
                if (candidateCpu > 0 && (cpuMillicores < 0 || candidateCpu < cpuMillicores)) {
                    cpuMillicores = candidateCpu;
                }
            }
            if (memLimit < 0) {
                long rootV2 = readPositiveLong(Path.of("/sys/fs/cgroup/memory.max"));
                long rootV1 = readPositiveLong(Path.of("/sys/fs/cgroup/memory/memory.limit_in_bytes"));
                memLimit = rootV2 > 0 ? rootV2 : rootV1;
            }
            if (cpuMillicores < 0) {
                cpuMillicores = readCpuMillicores(Path.of("/sys/fs/cgroup/cpu.max"));
            }
            return new CgroupLimits(memLimit, cpuMillicores);
        }

        private static List<Path> resolveV2Hierarchy(Path cgroupFile, Path mountinfoFile) {
            if (!Files.isRegularFile(cgroupFile) || !Files.isRegularFile(mountinfoFile)) {
                return List.of();
            }
            try {
                String relPath = null;
                for (String line : Files.readAllLines(cgroupFile)) {
                    String[] parts = line.split(":", 3);
                    if (parts.length == 3 && parts[1].isEmpty()) {
                        relPath = unescape(parts[2]);
                        break;
                    }
                }
                if (relPath == null) {
                    return List.of();
                }
                List<Path> collected = new ArrayList<>();
                for (String line : Files.readAllLines(mountinfoFile)) {
                    int sep = line.indexOf(" - ");
                    if (sep < 0) {
                        continue;
                    }
                    String[] before = line.substring(0, sep).split("\\s+");
                    String[] after = line.substring(sep + 3).split("\\s+");
                    if (before.length >= 5 && after.length >= 1 && "cgroup2".equals(after[0])) {
                        Path root = Path.of(unescape(before[3])).normalize();
                        Path mountPoint = Path.of(unescape(before[4])).normalize();
                        Path proc = Path.of(relPath).normalize();
                        Path leaf = proc.startsWith(root)
                                ? mountPoint.resolve(root.relativize(proc)).normalize()
                                : mountPoint;
                        if (!leaf.startsWith(mountPoint) || !Files.isDirectory(leaf)) {
                            continue;
                        }
                        Path cur = leaf;
                        while (cur != null && cur.startsWith(mountPoint)) {
                            if (!collected.contains(cur)) {
                                collected.add(cur);
                            }
                            if (cur.equals(mountPoint)) {
                                break;
                            }
                            cur = cur.getParent();
                        }
                    }
                }
                return List.copyOf(collected);
            } catch (IOException | RuntimeException ignored) {
                // Non-Linux or unreadable procfs.
            }
            return List.of();
        }

        private static long readPositiveLong(Path file) {
            if (!Files.isRegularFile(file)) {
                return -1L;
            }
            try {
                String raw = Files.readString(file).trim();
                if (raw.isEmpty() || "max".equals(raw)) {
                    return -1L;
                }
                long parsed = Long.parseLong(raw);
                return parsed > 0 && parsed < V1_UNLIMITED_FLOOR ? parsed : -1L;
            } catch (IOException | RuntimeException ignored) {
                return -1L;
            }
        }

        private static long readCpuMillicores(Path file) {
            if (!Files.isRegularFile(file)) {
                return -1L;
            }
            try {
                String raw = Files.readString(file).trim();
                if (raw.isEmpty() || raw.startsWith("max")) {
                    return -1L;
                }
                String[] parts = raw.split("\\s+");
                long quota = Long.parseLong(parts[0]);
                long period = parts.length > 1 ? Long.parseLong(parts[1]) : 100_000L;
                if (quota <= 0 || period <= 0) {
                    return -1L;
                }
                return Math.max(1L, Math.round((quota * 1000.0) / period));
            } catch (IOException | RuntimeException ignored) {
                return -1L;
            }
        }

        private static String unescape(String path) {
            return path.replace("\\040", " ")
                    .replace("\\011", "\t")
                    .replace("\\012", "\n")
                    .replace("\\134", "\\");
        }
    }
}
