package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.HeapClassHistogramEntryDto;
import io.github.jdubois.bootui.core.dto.ThreadDumpReport;
import io.github.jdubois.bootui.engine.memory.MemoryContext.BufferPoolSnapshot;
import io.github.jdubois.bootui.engine.memory.MemoryContext.ClassLoadingData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.GcEvent;
import io.github.jdubois.bootui.engine.memory.MemoryContext.GcSample;
import io.github.jdubois.bootui.engine.memory.MemoryContext.GcTrend;
import io.github.jdubois.bootui.engine.memory.MemoryContext.HeapContentData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.MemoryData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.MemoryPoolSnapshot;
import io.github.jdubois.bootui.engine.memory.MemoryContext.PostGcHeapData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.RuntimeData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.ThreadData;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/**
 * Builds a {@link MemoryContext} from the live JVM, reusing the same management beans that
 * back the Memory and Heap Dump panels and the {@code ThreadDumpReport} produced by the Threads
 * panel. The heap-content histogram is read lazily through a {@link HistogramSource}; the default
 * implementation invokes HotSpot {@code GC.class_histogram}, which requests a collection but does
 * not guarantee that the collection ran or that returned rows constitute a complete live set.
 */
final class MemoryCollector {

    /** Matches a histogram data row: {@code   1:   12345   9876544   classname [(module)]}. */
    private static final Pattern HISTOGRAM_ROW =
            Pattern.compile("^\\s*+\\d++:\\s++(\\d++)\\s++(\\d++)\\s++(\\S++).*+$");

    private static final int MAX_HISTOGRAM_CLASSES = 200;

    @FunctionalInterface
    interface HistogramSource {
        /** Returns the raw {@code GC.class_histogram} output, or {@code null} when unavailable. */
        String classHistogram() throws Exception;
    }

    private final ThreadDumpReportSupplier threadReportSupplier;
    private final HistogramSource histogramSource;
    private final ContainerMemoryLimitDetector containerMemoryDetector;
    private final IntSupplier javaFeatureVersionSupplier;

    @FunctionalInterface
    interface ThreadDumpReportSupplier {
        ThreadDumpReport report();
    }

    MemoryCollector(ThreadDumpReportSupplier threadReportSupplier, HistogramSource histogramSource) {
        this(threadReportSupplier, histogramSource, ContainerMemoryLimitDetector.standard());
    }

    MemoryCollector(
            ThreadDumpReportSupplier threadReportSupplier,
            HistogramSource histogramSource,
            ContainerMemoryLimitDetector containerMemoryDetector) {
        this(
                threadReportSupplier,
                histogramSource,
                containerMemoryDetector,
                () -> Runtime.version().feature());
    }

    MemoryCollector(
            ThreadDumpReportSupplier threadReportSupplier,
            HistogramSource histogramSource,
            ContainerMemoryLimitDetector containerMemoryDetector,
            IntSupplier javaFeatureVersionSupplier) {
        this.threadReportSupplier = threadReportSupplier;
        this.histogramSource = histogramSource;
        this.containerMemoryDetector = containerMemoryDetector;
        this.javaFeatureVersionSupplier = javaFeatureVersionSupplier;
    }

    MemoryContext collect() {
        return collect(true);
    }

    MemoryContext collect(boolean includeHistogram) {
        MemoryData memory = collectMemory();
        ThreadData threads = collectThreads();
        // Sample GC counters BEFORE the histogram so the diagnostic request interval is excluded
        // from the recent-overhead window; the post-histogram runtime reading becomes the baseline
        // for the next scan.
        GcSample preHistogramGc = currentGcSample();
        GcEvent preHistogramGcEvent = readLastGcEvent().asGcEvent();
        HeapContentData heapContent = includeHistogram ? collectHeapContent() : HeapContentData.unavailable();
        // With no diagnostic request there is no own-GC interval to exclude. Reuse the boundary
        // so an unrelated concurrent application collection belongs to the next observation window.
        GcSample postHistogramGc = includeHistogram ? currentGcSample() : preHistogramGc;
        GcEvent postHistogramGcEvent = includeHistogram ? readLastGcEvent().asGcEvent() : GcEvent.unavailable();
        PostGcHeapData postGcHeap = collectPostGcHeap(heapContent.available());
        ClassLoadingData classLoading = collectClassLoading();
        RuntimeData runtime = collectRuntime(preHistogramGc, preHistogramGcEvent);
        return new MemoryContext(
                memory,
                threads,
                heapContent,
                postGcHeap,
                classLoading,
                runtime,
                preHistogramGc,
                postHistogramGc,
                preHistogramGcEvent,
                postHistogramGcEvent,
                GcTrend.unavailable());
    }

    /**
     * Re-reads occupancy after the histogram request, without claiming that the requested GC ran
     * or that subsequent allocations are absent.
     */
    private PostGcHeapData collectPostGcHeap(boolean histogramRan) {
        if (!histogramRan) {
            return PostGcHeapData.unavailable();
        }
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        boolean oldGenAvailable = false;
        long oldGenUsed = -1;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (MemoryData.isOldGenerationPoolName(pool.getName())) {
                MemoryUsage usage = pool.getUsage();
                if (usage != null) {
                    oldGenUsed = usage.getUsed();
                    oldGenAvailable = true;
                    break;
                }
            }
        }
        return new PostGcHeapData(true, heap.getUsed(), oldGenAvailable, oldGenUsed, heap.getCommitted());
    }

    static GcSample currentGcSample() {
        return gcSample(
                ManagementFactory.getRuntimeMXBean().getUptime(), ManagementFactory.getGarbageCollectorMXBeans());
    }

    static GcSample gcSample(long uptimeMillis, List<GarbageCollectorMXBean> collectors) {
        long gcTimeMillis = 0;
        long gcCount = 0;
        boolean gcTimeKnown = true;
        boolean gcCountKnown = true;
        boolean included = false;
        Map<String, Long> perCollectorCounts = new HashMap<>();
        for (GarbageCollectorMXBean gc : collectors) {
            long count = gc.getCollectionCount();
            perCollectorCounts.put(gc.getName(), count);
            // Exclude concurrent-cycle beans (ZGC/Shenandoah Cycles and legacy ConcurrentMarkSweep)
            // from approximate time/count totals. G1 Concurrent GC is retained because it records
            // remark/cleanup VM operations rather than concurrent phase elapsed time.
            if (!isConcurrentCycleBean(gc.getName())) {
                included = true;
                long time = gc.getCollectionTime();
                gcTimeKnown &= time >= 0 && time <= Long.MAX_VALUE - gcTimeMillis;
                gcCountKnown &= count >= 0 && count <= Long.MAX_VALUE - gcCount;
                if (gcTimeKnown) gcTimeMillis += time;
                if (gcCountKnown) gcCount += count;
            }
        }
        return new GcSample(
                uptimeMillis,
                included && gcTimeKnown ? gcTimeMillis : -1,
                included && gcCountKnown ? gcCount : -1,
                perCollectorCounts);
    }

    /** See {@link GcCollectorKinds#isConcurrentCycleBean}. */
    static boolean isConcurrentCycleBean(String name) {
        return GcCollectorKinds.isConcurrentCycleBean(name);
    }

    private MemoryData collectMemory() {
        MemoryMXBean memBean = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = memBean.getHeapMemoryUsage();
        MemoryUsage nonHeap = memBean.getNonHeapMemoryUsage();

        List<MemoryPoolSnapshot> pools = new ArrayList<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage usage = pool.getUsage();
            if (usage != null) {
                MemoryUsage collectionUsage = safeCollectionUsage(pool);
                long collectionUsed = collectionUsage != null ? collectionUsage.getUsed() : -1;
                pools.add(new MemoryPoolSnapshot(
                        pool.getName(), usage.getUsed(), usage.getCommitted(), usage.getMax(), collectionUsed));
            }
        }

        List<BufferPoolSnapshot> bufferPools = new ArrayList<>();
        for (BufferPoolMXBean bufferPool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            bufferPools.add(bufferPoolSnapshot(bufferPool));
        }
        BufferPoolSnapshot direct = directBufferPoolSnapshot(bufferPools);

        List<String> inputArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();
        List<String> gcNames = new ArrayList<>();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcNames.add(gc.getName());
        }

        ContainerMemoryLimitDetector.CgroupMemorySample containerMemory = containerMemoryDetector.detect();
        OptionalLong containerLimitValue = containerMemory.limit();
        Long containerLimit = containerLimitValue.isPresent() ? containerLimitValue.getAsLong() : null;
        OptionalLong containerCurrentValue = containerMemory.current();
        Long containerCurrent = containerCurrentValue.isPresent() ? containerCurrentValue.getAsLong() : null;
        OptionalLong containerWorkingSetValue = containerMemory.workingSet();
        Long containerWorkingSet = containerWorkingSetValue.isPresent() ? containerWorkingSetValue.getAsLong() : null;
        OptionalLong containerHighValue = containerMemory.high();
        Long containerHigh = containerHighValue.isPresent() ? containerHighValue.getAsLong() : null;
        OptionalLong containerHighCurrentValue = containerMemory.highCurrent();
        Long containerHighCurrent =
                containerHighCurrentValue.isPresent() ? containerHighCurrentValue.getAsLong() : null;
        OptionalLong containerHighWorkingSetValue = containerMemory.highWorkingSet();
        Long containerHighWorkingSet =
                containerHighWorkingSetValue.isPresent() ? containerHighWorkingSetValue.getAsLong() : null;

        return new MemoryData(
                heap.getUsed(),
                heap.getCommitted(),
                heap.getMax(),
                nonHeap.getUsed(),
                nonHeap.getCommitted(),
                nonHeap.getMax(),
                pools,
                direct.used(),
                direct.capacity(),
                direct.count(),
                effectiveMaxDirectMemory(inputArgs, heap.getMax()),
                inputArgs,
                gcNames,
                containerLimit,
                containerCurrent,
                containerWorkingSet,
                bufferPools,
                containerHigh,
                containerMemory.events(),
                containerHighCurrent,
                containerHighWorkingSet,
                containerMemory.leafUsageFallback(),
                containerMemory.highLeafUsageFallback(),
                javaFeatureVersionSupplier.getAsInt());
    }

    private ThreadData collectThreads() {
        ThreadDumpReport report;
        try {
            report = threadReportSupplier.report();
        } catch (RuntimeException | LinkageError ex) {
            return ThreadData.failed("Thread snapshot collection failed.");
        }
        if (report == null || !report.available()) {
            return ThreadData.failed("Thread snapshot is unavailable; see the Threads panel for availability details.");
        }
        boolean populationComplete =
                report.quality() == null || report.quality().populationComplete();
        return new ThreadData(
                report.quality() == null
                        ? report.totalThreads()
                        : report.quality().enumeratedThreads(),
                report.peakThreads(),
                report.daemonThreads(),
                report.cpuTimeSupported(),
                report.deadlockDetected(),
                report.deadlockedThreadIds(),
                report.stateCounts(),
                report.threads(),
                !populationComplete || (report.page() != null && report.page().hasMore()),
                populationComplete,
                null);
    }

    private HeapContentData collectHeapContent() {
        String raw;
        try {
            raw = histogramSource.classHistogram();
        } catch (javax.management.InstanceNotFoundException ex) {
            return HeapContentData.unavailable();
        } catch (javax.management.ReflectionException ex) {
            return ex.getTargetException() instanceof NoSuchMethodException
                    ? HeapContentData.unavailable()
                    : HeapContentData.failed();
        } catch (Exception | LinkageError ex) {
            return HeapContentData.failed();
        }
        if (raw == null || raw.isBlank()) {
            return HeapContentData.unavailable();
        }
        List<HeapClassHistogramEntryDto> entries;
        try {
            entries = parseHistogram(raw);
        } catch (NumberFormatException ex) {
            return HeapContentData.failed();
        }
        if (entries.isEmpty()) {
            return HeapContentData.failed();
        }
        // Totals and ClassLoader/proxy summaries cover every histogram row so rules are not skewed
        // by the top-N truncation applied to the entries surfaced for display.
        long totalInstances = 0;
        long totalBytes = 0;
        for (HeapClassHistogramEntryDto entry : entries) {
            totalInstances = MemoryFormat.sum(totalInstances, entry.instances());
            totalBytes = MemoryFormat.sum(totalBytes, entry.bytes());
            if (totalInstances < 0 || totalBytes < 0) {
                return HeapContentData.failed();
            }
        }
        MemoryContext.HistogramClassSummary summary = MemoryContext.HistogramClassSummary.from(entries);
        return new HeapContentData(
                true,
                topEntries(entries),
                totalInstances,
                totalBytes,
                null,
                summary.classLoaderEntries(),
                summary.dynamicClassLoaderClassCount(),
                summary.dynamicClassLoaderInstances(),
                summary.generatedProxyClassCount(),
                summary.generatedProxyInstances(),
                summary.generatedProxyBytes());
    }

    private ClassLoadingData collectClassLoading() {
        ClassLoadingMXBean bean = ManagementFactory.getClassLoadingMXBean();
        return new ClassLoadingData(
                bean.getLoadedClassCount(), bean.getTotalLoadedClassCount(), bean.getUnloadedClassCount());
    }

    static MemoryUsage safeCollectionUsage(MemoryPoolMXBean pool) {
        try {
            return pool.getCollectionUsage();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private RuntimeData collectRuntime(GcSample preHistogramGc, GcEvent latestGcEvent) {
        int pendingFinalization = ManagementFactory.getMemoryMXBean().getObjectPendingFinalizationCount();
        List<String> inputArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();

        int availableProcessors = ManagementFactory.getOperatingSystemMXBean().getAvailableProcessors();
        long freeSwap = readOsBeanLong("FreeSwapSpaceSize");
        long totalSwap = readOsBeanLong("TotalSwapSpaceSize");
        long freePhysicalMemory = readOsBeanLong("FreePhysicalMemorySize");
        long totalPhysicalMemory = readOsBeanLong("TotalPhysicalMemorySize");
        Boolean useCompressedOops = readVmOptionBoolean("UseCompressedOops");
        long maxHeapSizeOption = readVmOptionLong("MaxHeapSize");
        long objectAlignment = readVmOptionLong("ObjectAlignmentInBytes");
        // Readable only on JDK 21-23; absent before JDK 21 and obsolete (unreadable) from JDK 24.
        Boolean zGenerational = readVmOptionBoolean("ZGenerational");
        Boolean useCompactObjectHeaders = readVmOptionBoolean("UseCompactObjectHeaders");

        return new RuntimeData(
                preHistogramGc.uptimeMillis(),
                preHistogramGc.gcTimeMillis(),
                preHistogramGc.gcCount(),
                pendingFinalization,
                initialHeap(),
                parseThreadStackBytes(inputArgs),
                availableProcessors,
                freeSwap,
                totalSwap,
                useCompressedOops,
                totalPhysicalMemory,
                latestGcEvent.durationMillis(),
                latestGcEvent.collectorName(),
                freePhysicalMemory,
                maxHeapSizeOption,
                objectAlignment,
                zGenerational,
                useCompactObjectHeaders);
    }

    /**
     * A collector's latest event on the shared JVM-uptime time base exposed by {@code GcInfo}.
     */
    record LastGcEventCandidate(long id, long endTimeMillis, long durationMillis, String collectorName) {

        LastGcEventCandidate(long endTimeMillis, long durationMillis, String collectorName) {
            this(-1, endTimeMillis, durationMillis, collectorName);
        }
    }

    /**
     * The duration and originating collector of the single most recently completed garbage collection.
     */
    record LastGcEvent(long id, long endTimeMillis, long durationMillis, String collectorName) {
        static LastGcEvent unavailable() {
            return new LastGcEvent(-1, -1, -1, null);
        }

        GcEvent asGcEvent() {
            return durationMillis < 0
                    ? GcEvent.unavailable()
                    : new GcEvent(id, endTimeMillis, durationMillis, collectorName);
        }
    }

    /**
     * Reads each collector bean's latest event and compares {@code GcInfo.endTime}, whose JVM-uptime
     * time base is shared across beans. Comparing durations would select the longest historical event,
     * not the event that actually completed most recently.
     */
    static LastGcEvent readLastGcEvent() {
        try {
            List<LastGcEventCandidate> candidates = new ArrayList<>();
            for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
                if (bean instanceof com.sun.management.GarbageCollectorMXBean sunBean) {
                    com.sun.management.GcInfo info = sunBean.getLastGcInfo();
                    if (info != null) {
                        candidates.add(new LastGcEventCandidate(
                                info.getId(), info.getEndTime(), info.getDuration(), bean.getName()));
                    }
                }
            }
            return latestGcEvent(candidates);
        } catch (RuntimeException | LinkageError ex) {
            // com.sun.management is a HotSpot extension; degrade gracefully on other JVMs.
            return LastGcEvent.unavailable();
        }
    }

    /**
     * Selects the latest completed event by {@code GcInfo.endTime}. Concurrent-cycle beans (ZGC and
     * Shenandoah "Cycles", legacy ConcurrentMarkSweep) are excluded: their duration is a whole
     * concurrent cycle that overlaps application execution, not a collection pause.
     */
    static LastGcEvent latestGcEvent(List<LastGcEventCandidate> candidates) {
        return candidates.stream()
                .filter(candidate -> !isConcurrentCycleBean(candidate.collectorName()))
                .max(Comparator.comparingLong(LastGcEventCandidate::endTimeMillis))
                .map(candidate -> new LastGcEvent(
                        candidate.id(),
                        candidate.endTimeMillis(),
                        candidate.durationMillis(),
                        candidate.collectorName()))
                .orElseGet(LastGcEvent::unavailable);
    }

    static List<HeapClassHistogramEntryDto> parseHistogram(String raw) {
        List<HeapClassHistogramEntryDto> entries = new ArrayList<>();
        for (String line : raw.split("\\R")) {
            Matcher matcher = HISTOGRAM_ROW.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            long instances = Long.parseLong(matcher.group(1));
            long bytes = Long.parseLong(matcher.group(2));
            String className = normalizeClassName(matcher.group(3));
            if (isGcFillerClass(className)) {
                continue;
            }
            entries.add(new HeapClassHistogramEntryDto(0, className, instances, bytes));
        }
        entries.sort(Comparator.comparingLong(HeapClassHistogramEntryDto::bytes).reversed());
        List<HeapClassHistogramEntryDto> ranked = new ArrayList<>(entries.size());
        int rank = 1;
        for (HeapClassHistogramEntryDto entry : entries) {
            ranked.add(new HeapClassHistogramEntryDto(rank++, entry.className(), entry.instances(), entry.bytes()));
        }
        return ranked;
    }

    /**
     * HotSpot (JDK 19+) fills dead heap space with synthetic filler objects that a live histogram
     * still reports. They are not application data: {@code jdk.internal.vm.FillerObject}, and the
     * filler array named {@code Ljava/internal/vm/FillerArray;} (JDK 19),
     * {@code Ljdk/internal/vm/FillerArray;} (JDK 20-22) or {@code [Ljdk/internal/vm/FillerElement;}
     * (JDK 23+, normalized to {@code jdk.internal.vm.FillerElement[]}).
     */
    static boolean isGcFillerClass(String className) {
        if (className == null) {
            return false;
        }
        String name = className.replace('/', '.');
        return name.equals("jdk.internal.vm.FillerObject")
                || name.equals("jdk.internal.vm.FillerElement[]")
                || name.equals("Ljdk.internal.vm.FillerArray;")
                || name.equals("Ljava.internal.vm.FillerArray;");
    }

    /** Keeps only the largest classes for display while totals are computed over every row. */
    private static List<HeapClassHistogramEntryDto> topEntries(List<HeapClassHistogramEntryDto> ranked) {
        return ranked.size() <= MAX_HISTOGRAM_CLASSES ? ranked : List.copyOf(ranked.subList(0, MAX_HISTOGRAM_CLASSES));
    }

    private static String normalizeClassName(String rawClassName) {
        if (rawClassName == null || !rawClassName.startsWith("[")) {
            return rawClassName;
        }
        int dimensions = 0;
        while (dimensions < rawClassName.length() && rawClassName.charAt(dimensions) == '[') {
            dimensions++;
        }
        if (dimensions == rawClassName.length()) {
            return rawClassName;
        }
        char descriptor = rawClassName.charAt(dimensions);
        String componentName;
        switch (descriptor) {
            case 'B' -> componentName = "byte";
            case 'C' -> componentName = "char";
            case 'D' -> componentName = "double";
            case 'F' -> componentName = "float";
            case 'I' -> componentName = "int";
            case 'J' -> componentName = "long";
            case 'S' -> componentName = "short";
            case 'Z' -> componentName = "boolean";
            case 'L' -> {
                if (!rawClassName.endsWith(";") || rawClassName.length() <= dimensions + 2) {
                    return rawClassName;
                }
                componentName = rawClassName
                        .substring(dimensions + 1, rawClassName.length() - 1)
                        .replace('/', '.');
            }
            default -> {
                return rawClassName;
            }
        }
        if (descriptor != 'L' && rawClassName.length() != dimensions + 1) {
            return rawClassName;
        }
        return componentName + "[]".repeat(dimensions);
    }

    static BufferPoolSnapshot bufferPoolSnapshot(BufferPoolMXBean pool) {
        return new BufferPoolSnapshot(pool.getName(), pool.getMemoryUsed(), pool.getTotalCapacity(), pool.getCount());
    }

    static BufferPoolSnapshot directBufferPoolSnapshot(List<BufferPoolSnapshot> pools) {
        long used = 0;
        long capacity = 0;
        long count = 0;
        boolean present = false;
        for (BufferPoolSnapshot pool : pools) {
            if ("direct".equalsIgnoreCase(pool.name())) {
                present = true;
                used = MemoryFormat.sum(used, pool.used());
                capacity = MemoryFormat.sum(capacity, pool.capacity());
                count = MemoryFormat.sum(count, pool.count());
            }
        }
        return present
                ? new BufferPoolSnapshot("direct", used, capacity, count)
                : new BufferPoolSnapshot("direct", -1, -1, -1);
    }

    private static long effectiveMaxDirectMemory(List<String> inputArgs, long heapMax) {
        return effectiveMaxDirectMemory(inputArgs, heapMax, readVmOption("MaxDirectMemorySize"));
    }

    static long effectiveMaxDirectMemory(List<String> inputArgs, long heapMax, String liveOption) {
        if (liveOption != null) {
            long value = parseMemorySize(liveOption);
            if (value >= 0) {
                return value == 0 ? heapMax : value;
            }
        }
        long explicit = -1;
        for (String arg : inputArgs) {
            if (arg != null && arg.startsWith("-XX:MaxDirectMemorySize=")) {
                long parsed = parseMemorySize(arg.substring("-XX:MaxDirectMemorySize=".length()));
                explicit = parsed > 0 ? parsed : -1;
            }
        }
        return explicit;
    }

    private static long initialHeap() {
        long init = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getInit();
        return init > 0 ? init : -1;
    }

    private static long parseThreadStackBytes(List<String> inputArgs) {
        return parseThreadStackBytes(inputArgs, readVmOption("ThreadStackSize"));
    }

    static long parseThreadStackBytes(List<String> inputArgs, String liveOption) {
        if (liveOption != null) {
            try {
                long kb = Long.parseLong(liveOption.trim());
                if (kb > 0) {
                    long bytes = MemoryFormat.product(kb, 1024L);
                    if (bytes > 0) {
                        return bytes;
                    }
                }
            } catch (NumberFormatException ignored) {
                // fall through to input arguments
            }
        }
        long explicit = -1;
        if (inputArgs != null) {
            for (String arg : inputArgs) {
                if (arg == null) {
                    continue;
                }
                if (arg.startsWith("-Xss")) {
                    long parsed = parseMemorySize(arg.substring("-Xss".length()));
                    if (parsed > 0) {
                        explicit = parsed;
                    }
                } else if (arg.startsWith("-XX:ThreadStackSize=")) {
                    // -XX:ThreadStackSize is expressed in kilobytes, unlike the suffix-aware -Xss form.
                    try {
                        long kb = Long.parseLong(
                                arg.substring("-XX:ThreadStackSize=".length()).trim());
                        long parsed = MemoryFormat.product(kb, 1024L);
                        if (parsed > 0) {
                            explicit = parsed;
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore malformed argument
                    }
                }
            }
        }
        if (explicit > 0) {
            return explicit;
        }
        return RuntimeData.DEFAULT_THREAD_STACK_BYTES;
    }

    static long parseMemorySize(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        String trimmed = value.trim();
        long multiplier = 1;
        char unit = Character.toLowerCase(trimmed.charAt(trimmed.length() - 1));
        String number = trimmed;
        switch (unit) {
            case 'k' -> multiplier = 1024L;
            case 'm' -> multiplier = 1024L * 1024;
            case 'g' -> multiplier = 1024L * 1024 * 1024;
            case 't' -> multiplier = 1024L * 1024 * 1024 * 1024;
            default -> multiplier = 1;
        }
        if (multiplier != 1) {
            number = trimmed.substring(0, trimmed.length() - 1);
        }
        try {
            return Math.multiplyExact(Long.parseLong(number.trim()), multiplier);
        } catch (ArithmeticException | NumberFormatException ex) {
            return -1;
        }
    }

    /**
     * Reads a single HotSpot VM diagnostic option value via JMX. Returns {@code null} when the JVM
     * is not HotSpot, the option is not recognised, or the lookup fails for any reason.
     */
    static String readVmOption(String optionName) {
        try {
            MBeanServer server = ManagementFactory.getPlatformMBeanServer();
            ObjectName name = new ObjectName("com.sun.management:type=HotSpotDiagnostic");
            Object vmOption = server.invoke(
                    name, "getVMOption", new Object[] {optionName}, new String[] {String.class.getName()});
            if (vmOption instanceof javax.management.openmbean.CompositeData cd) {
                Object val = cd.get("value");
                return val instanceof String s ? s : null;
            }
        } catch (Exception | Error ignored) {
            // non-HotSpot JVM or option not available
        }
        return null;
    }

    private static Boolean readVmOptionBoolean(String optionName) {
        String value = readVmOption(optionName);
        return value != null ? Boolean.parseBoolean(value) : null;
    }

    private static long readVmOptionLong(String optionName) {
        String value = readVmOption(optionName);
        if (value == null) {
            return -1;
        }
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed > 0 ? parsed : -1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /** Reads a numeric attribute from the platform OperatingSystem MXBean; returns -1 on failure. */
    private static long readOsBeanLong(String attributeName) {
        try {
            MBeanServer server = ManagementFactory.getPlatformMBeanServer();
            ObjectName name = new ObjectName("java.lang:type=OperatingSystem");
            Object value = server.getAttribute(name, attributeName);
            if (value instanceof Number n) {
                return n.longValue();
            }
        } catch (Exception | Error ignored) {
            // attribute may not exist on non-HotSpot JVMs
        }
        return -1;
    }

    /** Reads the live class histogram through the HotSpot diagnostic command, like the Heap Dump panel. */
    static String diagnosticCommandHistogram() throws Exception {
        MBeanServer server = ManagementFactory.getPlatformMBeanServer();
        ObjectName name = new ObjectName("com.sun.management:type=DiagnosticCommand");
        Object result = server.invoke(
                name, "gcClassHistogram", new Object[] {new String[] {}}, new String[] {String[].class.getName()});
        return result == null ? "" : result.toString();
    }
}
