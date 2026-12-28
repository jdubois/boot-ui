package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.HeapClassHistogramEntryDto;
import io.github.jdubois.bootui.engine.memory.MemoryContext.MemoryData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.MemoryPoolSnapshot;
import io.github.jdubois.bootui.engine.memory.MemoryContext.ThreadData;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

final class MemoryRules {

    static final Set<String> RETIRED_RULE_IDS = MemoryRuleRegistry.RETIRED_RULE_IDS;

    private MemoryRules() {}
}

/**
 * Static Memory Advisor rules. Each rule reads only from {@link MemoryContext} and returns a
 * health finding with a severity; rules never collect data or mutate runtime state.
 */
abstract class AbstractMemoryRule implements MemoryRule {

    private final MemoryRuleDefinition definition;

    AbstractMemoryRule(MemoryRuleDefinition definition) {
        this.definition = definition;
    }

    @Override
    public final MemoryRuleDefinition definition() {
        return definition;
    }

    abstract MemoryEvaluation evaluateRule(MemoryContext context);

    @Override
    public final io.github.jdubois.bootui.core.dto.MemoryRuleResultDto evaluate(MemoryContext context) {
        return evaluateWithEvidence(context).result();
    }

    @Override
    public final MemoryEvaluation evaluateWithEvidence(MemoryContext context) {
        try {
            if (definition.category() == MemoryCategory.THREADS
                    && context.threads().collectionError() != null) {
                return MemoryEvaluation.unknown(
                        MemoryRuleSupport.error(definition, context.threads().collectionError()));
            }
            if (definition.category() == MemoryCategory.HEAP_CONTENT
                    && context.heapContent().collectionError() != null) {
                return MemoryEvaluation.unknown(MemoryRuleSupport.error(
                        definition, context.heapContent().collectionError()));
            }
            return evaluateRule(context);
        } catch (RuntimeException | LinkageError ex) {
            return MemoryEvaluation.unknown(
                    MemoryRuleSupport.error(definition, "Rule could not be evaluated: " + ex.getMessage()));
        }
    }

    MemoryEvaluation pass() {
        return MemoryEvaluation.complete(MemoryRuleSupport.pass(definition));
    }

    MemoryEvaluation skipped(String reason) {
        return MemoryEvaluation.unknown(MemoryRuleSupport.skipped(definition, reason));
    }

    MemoryEvaluation inapplicable(String reason) {
        return MemoryEvaluation.inapplicable(MemoryRuleSupport.skipped(definition, reason));
    }

    MemoryEvaluation noTargets() {
        return MemoryEvaluation.inapplicable(MemoryRuleSupport.pass(definition));
    }

    MemoryEvaluation missingPass() {
        return MemoryEvaluation.unknown(MemoryRuleSupport.pass(definition));
    }

    MemoryEvaluation violation(MemoryContext context, List<String> details) {
        return details.isEmpty()
                ? pass()
                : MemoryEvaluation.complete(MemoryRuleSupport.violation(context, definition, details));
    }

    MemoryEvaluation violation(MemoryContext context, String detail) {
        return violation(context, List.of(detail));
    }

    MemoryEvaluation violation(MemoryContext context, String severityOverride, List<String> details) {
        return details.isEmpty()
                ? pass()
                : MemoryEvaluation.complete(
                        MemoryRuleSupport.violation(context, definition, severityOverride, details));
    }

    MemoryEvaluation violation(MemoryContext context, String severityOverride, String detail) {
        return violation(context, severityOverride, List.of(detail));
    }
}

/**
 * Shared formatting and threshold helpers for Memory Advisor rules.
 */
final class MemoryFormat {

    static final long KILOBYTE = 1024L;
    static final long MEGABYTE = 1024L * 1024;
    static final long GIGABYTE = 1024L * 1024 * 1024;

    private MemoryFormat() {}

    static String bytes(long value) {
        if (value < 0) {
            return "unavailable";
        }
        if (value >= GIGABYTE) {
            return String.format(Locale.ROOT, "%.2f GiB", value / (double) GIGABYTE);
        }
        if (value >= MEGABYTE) {
            return String.format(Locale.ROOT, "%.1f MiB", value / (double) MEGABYTE);
        }
        if (value >= KILOBYTE) {
            return String.format(Locale.ROOT, "%.1f KiB", value / (double) KILOBYTE);
        }
        return value + " B";
    }

    static int percentOf(long part, long whole) {
        if (whole <= 0 || part <= 0) {
            return 0;
        }
        if (part >= whole) {
            return 100;
        }
        return percentOfLimit(part, whole).intValueExact();
    }

    /** A reservation can exceed the entire budget, unlike a share of a population. */
    static BigInteger percentOfLimit(long bytes, long limit) {
        return BigInteger.valueOf(bytes).multiply(BigInteger.valueOf(100)).divide(BigInteger.valueOf(limit));
    }

    /** Unknown or overflowing estimates stay unknown, rather than wrapping into healthy values. */
    static long sum(long... values) {
        long total = 0;
        for (long value : values) {
            if (value < 0 || value > Long.MAX_VALUE - total) {
                return -1;
            }
            total += value;
        }
        return total;
    }

    static long product(long left, long right) {
        if (left < 0 || right < 0 || (right > 0 && left > Long.MAX_VALUE / right)) {
            return -1;
        }
        return left * right;
    }

    static String uptime(long millis) {
        if (millis <= 0) {
            return "unavailable";
        }
        if (millis < 1_000L) {
            return millis + " ms";
        }
        long totalSeconds = millis / 1_000L;
        long days = totalSeconds / 86_400L;
        long hours = (totalSeconds % 86_400L) / 3_600L;
        long minutes = (totalSeconds % 3_600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (days > 0) {
            StringBuilder sb = new StringBuilder().append(days).append('d');
            if (hours > 0) sb.append(' ').append(hours).append('h');
            if (minutes > 0) sb.append(' ').append(minutes).append('m');
            return sb.toString();
        }
        if (hours > 0) {
            StringBuilder sb = new StringBuilder().append(hours).append('h');
            if (minutes > 0) sb.append(' ').append(minutes).append('m');
            if (seconds > 0) sb.append(' ').append(seconds).append('s');
            return sb.toString();
        }
        if (minutes > 0) {
            StringBuilder sb = new StringBuilder().append(minutes).append('m');
            if (seconds > 0) sb.append(' ').append(seconds).append('s');
            return sb.toString();
        }
        return seconds + "s";
    }
}

// ---------------------------------------------------------------------------
// Heap pressure
// ---------------------------------------------------------------------------

final class HighHeapUtilizationRule extends AbstractMemoryRule {

    private static final int THRESHOLD_PERCENT = 95;

    HighHeapUtilizationRule() {
        super(
                new MemoryRuleDefinition(
                        "MEM-HEAP-001",
                        "Heap occupancy is near its reported maximum",
                        MemoryCategory.HEAP_PRESSURE,
                        "MEDIUM",
                        "Flags a heap-occupancy snapshot at least 95% of the reported maximum. A post-histogram"
                                + " reading is preferred, but histogram success does not verify a completed full GC and"
                                + " allocations can resume before the reading. Occupancy can include reclaimable garbage"
                                + " and is not a retained live set.",
                        "Confirm pressure under representative load with GC logs or a profiler before reducing"
                                + " retention or raising -Xmx; check total process and container headroom first.",
                        "https://docs.oracle.com/en/java/javase/21/gctuning/factors-affecting-garbage-collection-performance.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        if (memory.heapMax() <= 0) {
            return skipped("Maximum heap size is not reported by this JVM.");
        }
        MemoryContext.PostGcHeapData postGc = context.postGcHeap();
        if (postGc.heapAvailable() && postGc.heapUsed() >= 0) {
            int postPercent = MemoryFormat.percentOf(postGc.heapUsed(), memory.heapMax());
            if (postPercent >= THRESHOLD_PERCENT) {
                return violation(
                        context,
                        MemoryRuleSupport.MEDIUM,
                        "Heap is " + postPercent + "% full (" + MemoryFormat.bytes(postGc.heapUsed()) + " of "
                                + MemoryFormat.bytes(memory.heapMax())
                                + ") in the post-histogram snapshot; confirm sustained pressure with GC evidence.");
            }
            return pass();
        }
        long collectionUsed = memory.heapCollectionUsed();
        if (collectionUsed >= 0) {
            int collectionPercent = MemoryFormat.percentOf(collectionUsed, memory.heapMax());
            if (collectionPercent >= THRESHOLD_PERCENT) {
                return violation(
                        context,
                        MemoryRuleSupport.MEDIUM,
                        "Heap was " + collectionPercent + "% full (" + MemoryFormat.bytes(collectionUsed) + " of "
                                + MemoryFormat.bytes(memory.heapMax())
                                + ") in pool collectionUsage after the most recent garbage collection; confirm"
                                + " sustained pressure with GC evidence.");
            }
            return pass();
        }
        if (memory.heapUsed() < 0) {
            return skipped("Heap usage is unavailable.");
        }
        int percent = MemoryFormat.percentOf(memory.heapUsed(), memory.heapMax());
        if (percent >= THRESHOLD_PERCENT) {
            return violation(
                    context,
                    MemoryRuleSupport.MEDIUM,
                    "Heap is " + percent + "% full (" + MemoryFormat.bytes(memory.heapUsed()) + " of "
                            + MemoryFormat.bytes(memory.heapMax())
                            + ") in a single snapshot that may include not-yet-collected garbage; confirm it persists"
                            + " after a GC.");
        }
        return pass();
    }
}

final class OldGenerationNearMaxRule extends AbstractMemoryRule {

    private static final int THRESHOLD_PERCENT = 85;

    OldGenerationNearMaxRule() {
        super(new MemoryRuleDefinition(
                "MEM-HEAP-002",
                "Old generation is near its maximum",
                MemoryCategory.HEAP_PRESSURE,
                "MEDIUM",
                "Flags old-generation occupancy at 85% of a reported pool maximum. The post-histogram snapshot is"
                        + " preferred, but does not prove a completed full GC or long-lived retention. Pool boundaries and"
                        + " reclamation differ between collectors.",
                "Confirm pressure with collector-specific GC logs and representative workload observations before"
                        + " changing heap or generation sizing.",
                "https://docs.oracle.com/en/java/javase/21/gctuning/garbage-first-g1-garbage-collector1.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        Optional<MemoryPoolSnapshot> oldGen = context.memory().oldGenerationPool();
        if (oldGen.isEmpty()) {
            return inapplicable("No old-generation memory pool is exposed by the active garbage collector.");
        }
        MemoryPoolSnapshot pool = oldGen.get();
        if (pool.max() <= 0) {
            return skipped("Old-generation pool '" + pool.name() + "' does not report a maximum size.");
        }
        MemoryContext.PostGcHeapData postGc = context.postGcHeap();
        if (postGc.oldGenAvailable() && postGc.oldGenUsed() >= 0) {
            int postPercent = MemoryFormat.percentOf(postGc.oldGenUsed(), pool.max());
            if (postPercent >= THRESHOLD_PERCENT) {
                return violation(
                        context,
                        "Old-generation pool '" + pool.name() + "' is " + postPercent + "% full ("
                                + MemoryFormat.bytes(postGc.oldGenUsed()) + " of " + MemoryFormat.bytes(pool.max())
                                + ") in the post-histogram snapshot; this is occupancy, not a retained-size measurement.");
            }
            return pass();
        }
        if (pool.collectionUsed() > 0) {
            int collectionPercent = pool.collectionUsedPercent();
            if (collectionPercent >= THRESHOLD_PERCENT) {
                return violation(
                        context,
                        "Old-generation pool '" + pool.name() + "' was " + collectionPercent + "% full ("
                                + MemoryFormat.bytes(pool.collectionUsed()) + " of " + MemoryFormat.bytes(pool.max())
                                + ") after its most recent garbage collection (collectionUsage); this is occupancy, not"
                                + " a retained-size measurement.");
            }
            return pass();
        }
        if (pool.used() < 0) {
            return skipped("Old-generation usage is unavailable.");
        }
        if (pool.usedPercent() >= THRESHOLD_PERCENT) {
            return violation(
                    context,
                    "Old-generation pool '" + pool.name() + "' is " + pool.usedPercent() + "% full ("
                            + MemoryFormat.bytes(pool.used()) + " of " + MemoryFormat.bytes(pool.max()) + ").");
        }
        return pass();
    }
}

final class SmallMaxHeapUnderPressureRule extends AbstractMemoryRule {

    private static final long MIN_CONTAINER_LIMIT = MemoryFormat.GIGABYTE;
    private static final int SMALL_HEAP_PERCENT = 15;
    private static final int PRESSURE_PERCENT = 80;

    SmallMaxHeapUnderPressureRule() {
        super(new MemoryRuleDefinition(
                "MEM-HEAP-003",
                "Maximum heap is capped well below the container limit",
                MemoryCategory.HEAP_PRESSURE,
                "LOW",
                "Flags high heap occupancy with a maximum below 15% of a container limit of at least 1 GiB. A"
                        + " container limit is not available free memory: other processes and native allocations can"
                        + " consume the remaining capacity.",
                "Confirm sustained heap pressure and actual container/native headroom before raising -Xmx or"
                        + " -XX:MaxRAMPercentage.",
                "https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        if (memory.heapMax() <= 0) {
            // HotSpot effectively always reports a bounded max heap; skip rather than fire a
            // spurious violation when getMax() returns -1 on unusual JVMs or startup edge-cases.
            return skipped("Maximum heap size is not reported by this JVM.");
        }
        Long containerLimit = memory.containerMemoryLimitBytes();
        if (containerLimit == null || containerLimit < MIN_CONTAINER_LIMIT) {
            return pass();
        }
        boolean smallHeap = MemoryFormat.percentOf(memory.heapMax(), containerLimit) < SMALL_HEAP_PERCENT;
        // Prefer the more recent snapshot without claiming it proves collection or retention.
        int usedPercent;
        MemoryContext.PostGcHeapData postGc = context.postGcHeap();
        if (postGc.heapAvailable() && postGc.heapUsed() >= 0) {
            usedPercent = MemoryFormat.percentOf(postGc.heapUsed(), memory.heapMax());
        } else if (memory.heapUsed() >= 0) {
            usedPercent = context.heapUsedPercent();
        } else {
            return skipped("Heap occupancy is unavailable.");
        }
        if (smallHeap && usedPercent >= PRESSURE_PERCENT) {
            int percent = MemoryFormat.percentOf(memory.heapMax(), containerLimit);
            return violation(
                    context,
                    "Max heap " + MemoryFormat.bytes(memory.heapMax()) + " is only " + percent
                            + "% of the container memory limit " + MemoryFormat.bytes(containerLimit)
                            + " and is already "
                            + usedPercent
                            + "% full; check total container and native usage before considering a larger heap.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Memory pools
// ---------------------------------------------------------------------------

final class MetaspaceSaturationRule extends AbstractMemoryRule {

    private static final int THRESHOLD_PERCENT = 85;

    MetaspaceSaturationRule() {
        super(new MemoryRuleDefinition(
                "MEM-POOL-001",
                "Metaspace is close to its maximum",
                MemoryCategory.MEMORY_POOLS,
                "MEDIUM",
                "Flags when the Metaspace pool is nearly full, which can cause OutOfMemoryError: Metaspace, often from"
                        + " classloader leaks or excessive dynamic class generation.",
                "Raise -XX:MaxMetaspaceSize, or investigate classloader leaks and runtime class generation (proxies,"
                        + " scripting).",
                "https://docs.oracle.com/en/java/javase/21/vm/class-metadata.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        Optional<MemoryPoolSnapshot> metaspace = context.memory().metaspacePool();
        if (metaspace.isEmpty()) {
            return inapplicable("No Metaspace pool is exposed by this JVM.");
        }
        if (metaspace.get().max() <= 0) {
            return inapplicable("Metaspace has no reported maximum; saturation against a cap is not applicable.");
        }
        MemoryPoolSnapshot pool = metaspace.get();
        if (pool.used() < 0) {
            return skipped("Metaspace usage is unavailable.");
        }
        if (pool.usedPercent() >= THRESHOLD_PERCENT) {
            long uptimeMillis = context.runtime().uptimeMillis();
            String uptimeNote = uptimeMillis > 0 ? " (JVM uptime " + MemoryFormat.uptime(uptimeMillis) + ")" : "";
            return violation(
                    context,
                    "Metaspace is " + pool.usedPercent() + "% full (" + MemoryFormat.bytes(pool.used()) + " of "
                            + MemoryFormat.bytes(pool.max()) + ")" + uptimeNote + ".");
        }
        return pass();
    }
}

final class CodeCacheSaturationRule extends AbstractMemoryRule {

    private static final int THRESHOLD_PERCENT = 90;
    private static final int MAX_REPORTED = 5;

    CodeCacheSaturationRule() {
        super(new MemoryRuleDefinition(
                "MEM-POOL-002",
                "Code cache is close to its maximum",
                MemoryCategory.MEMORY_POOLS,
                "MEDIUM",
                "Flags JIT code-cache capacity at 90% of its reported maximum: the whole code cache, or the combined"
                        + " profiled and non-profiled nmethod segments of a segmented cache. One full segment alone is not"
                        + " reported because HotSpot falls back to another segment when a segment cannot expand, while"
                        + " compiled methods never fall back into the non-nmethods segment. Saturation constrains new"
                        + " compilation; existing compiled methods do not all revert to interpretation. Fragmentation is"
                        + " not measured.",
                "Check the code cache with GC/compiler logs or jcmd Compiler.codecache under representative load, then"
                        + " increase -XX:ReservedCodeCacheSize or reduce the amount of compiled code if it stays near"
                        + " full.",
                "https://docs.oracle.com/en/java/javase/21/vm/codecache.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        List<MemoryPoolSnapshot> segments = context.memory().codeCachePools();
        if (segments.isEmpty()) {
            return inapplicable("No code-cache pool is exposed by this JVM.");
        }
        if (segments.stream().anyMatch(pool -> pool.max() <= 0 || pool.used() < 0)) {
            return skipped("Code-cache usage or maxima are unavailable for at least one segment.");
        }
        long used = 0;
        long max = 0;
        long nmethodUsed = 0;
        long nmethodMax = 0;
        boolean hasNmethodSegments = false;
        for (MemoryPoolSnapshot pool : segments) {
            used = MemoryFormat.sum(used, pool.used());
            max = MemoryFormat.sum(max, pool.max());
            if (isNmethodSegment(pool.name())) {
                hasNmethodSegments = true;
                nmethodUsed = MemoryFormat.sum(nmethodUsed, pool.used());
                nmethodMax = MemoryFormat.sum(nmethodMax, pool.max());
            }
        }
        if (used < 0 || max <= 0 || nmethodUsed < 0 || nmethodMax < 0) {
            return skipped("Code-cache totals exceed the numeric range.");
        }
        List<String> details = new ArrayList<>();
        int totalPercent = MemoryFormat.percentOf(used, max);
        long uptimeMillis = context.runtime().uptimeMillis();
        String uptimeNote = uptimeMillis > 0 ? " (JVM uptime " + MemoryFormat.uptime(uptimeMillis) + ")" : "";
        if (totalPercent >= THRESHOLD_PERCENT) {
            details.add("The code cache is " + totalPercent + "% full (" + MemoryFormat.bytes(used) + " of "
                    + MemoryFormat.bytes(max) + " across " + segments.size() + " segment(s))" + uptimeNote + ".");
        }
        if (hasNmethodSegments && nmethodMax > 0) {
            int nmethodPercent = MemoryFormat.percentOf(nmethodUsed, nmethodMax);
            if (nmethodPercent >= THRESHOLD_PERCENT) {
                details.add("The compiled-method (profiled + non-profiled nmethods) segments are " + nmethodPercent
                        + "% full (" + MemoryFormat.bytes(nmethodUsed) + " of " + MemoryFormat.bytes(nmethodMax)
                        + ")" + uptimeNote + "; compiled methods cannot fall back into the non-nmethods segment.");
            }
        }
        if (details.isEmpty()) {
            return pass();
        }
        for (MemoryPoolSnapshot pool : segments) {
            if (segments.size() > 1 && pool.usedPercent() >= THRESHOLD_PERCENT && details.size() < MAX_REPORTED) {
                details.add("Segment '" + pool.name() + "' is " + pool.usedPercent() + "% full ("
                        + MemoryFormat.bytes(pool.used()) + " of " + MemoryFormat.bytes(pool.max()) + ").");
            }
        }
        return violation(context, details);
    }

    /** Segmented HotSpot code heaps: {@code CodeHeap 'profiled nmethods'} and {@code 'non-profiled nmethods'}. */
    static boolean isNmethodSegment(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.contains("nmethods") && !lower.contains("non-nmethods");
    }
}

final class DirectBufferGrowthRule extends AbstractMemoryRule {

    private static final int LIMIT_PERCENT = 80;

    DirectBufferGrowthRule() {
        super(new MemoryRuleDefinition(
                "MEM-POOL-003",
                "Direct buffer usage is high",
                MemoryCategory.MEMORY_POOLS,
                "LOW",
                "Flags NIO direct-buffer capacity at 80% of a known effective cap. OpenJDK limits capacity, not the"
                        + " buffer pool's estimated used bytes or all native memory. A live HotSpot MaxDirectMemorySize"
                        + " value of zero resolves to max heap; an unavailable option is not evidence of an unlimited"
                        + " cap. Severity is MEDIUM when the effective input argument is -XX:+DisableExplicitGC: before"
                        + " throwing OutOfMemoryError for direct memory, java.nio calls System.gc() so the cleaners of"
                        + " unreachable buffers can run, and that flag turns the call into a no-op.",
                "Review direct-buffer allocation and pooling under representative load; check native/container"
                        + " headroom before changing -XX:MaxDirectMemorySize. Use supported library lifecycle APIs, not"
                        + " manual Cleaner invocation. With -XX:+DisableExplicitGC, remove that flag; if explicit full"
                        + " collections were the concern, add -XX:+ExplicitGCInvokesConcurrent instead.",
                "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/ByteBuffer.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        long capacity = memory.directBufferCapacity();
        long max = memory.maxDirectMemoryBytes();
        if (capacity < 0 || max <= 0) {
            return skipped(
                    "Direct-buffer capacity or its effective maximum is unavailable; a missing cap is not an unlimited"
                            + " cap.");
        }
        int percent = MemoryFormat.percentOf(capacity, max);
        if (percent >= LIMIT_PERCENT) {
            String detail = "Direct-buffer capacity is " + MemoryFormat.bytes(capacity) + " (" + percent
                    + "% of the effective NIO direct-memory cap " + MemoryFormat.bytes(max)
                    + "); this does not measure the process's complete native footprint.";
            if (Boolean.TRUE.equals(memory.booleanJvmArgument("DisableExplicitGC"))) {
                return violation(
                        context,
                        MemoryRuleSupport.MEDIUM,
                        detail + " -XX:+DisableExplicitGC is set, so the System.gc() that java.nio requests before"
                                + " failing a direct allocation cannot trigger cleanup of unreachable buffers.");
            }
            return violation(context, detail);
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// GC configuration
// ---------------------------------------------------------------------------

final class MissingHeapSizingInContainerRule extends AbstractMemoryRule {

    MissingHeapSizingInContainerRule() {
        super(new MemoryRuleDefinition(
                "MEM-GC-001",
                "Heap sizing is left to default container ergonomics",
                MemoryCategory.GC_CONFIGURATION,
                "INFO",
                "Notes a detected container memory limit with neither -Xmx/-XX:MaxHeapSize nor -XX:MaxRAMPercentage"
                        + " (or -XX:MaxRAMFraction on JDK < 24) set. -XX:MaxRAM alone only sets JVM-visible RAM"
                        + " (deprecated in JDK 26 and removed in JDK 27) without choosing a heap proportion, and"
                        + " -XX:MinRAMPercentage alone applies only to small limits. The JVM normally defaults the"
                        + " max heap to about 25% of the limit (50% for small limits).",
                "Set -XX:MaxRAMPercentage (paired with -XX:MinRAMPercentage when consistent sizing across small limits"
                        + " is needed) or an explicit -Xmx/-XX:MaxHeapSize if you want the heap sized deliberately"
                        + " rather than by default ergonomics.",
                "https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        if (memory.containerMemoryLimitBytes() == null) {
            return inapplicable("No container memory limit was detected.");
        }
        List<String> args = memory.inputArguments();
        int javaFeature = memory.javaFeatureVersion();
        boolean explicitMaxHeap = hasExplicitMaxHeapArgument(args);
        boolean maxRamPercentage = hasPositivePercentageOption(args, "-XX:MaxRAMPercentage=");
        boolean legacyMaxRamFraction =
                javaFeature > 0 && javaFeature < 24 && hasPositiveIntegerOption(args, "-XX:MaxRAMFraction=");
        boolean ramSizing = maxRamPercentage || legacyMaxRamFraction;
        if (!explicitMaxHeap && !ramSizing) {
            String note = ignoredSizingHint(args, javaFeature);
            return violation(
                    context,
                    "Container memory limit " + MemoryFormat.bytes(memory.containerMemoryLimitBytes())
                            + " detected but neither -Xmx/-XX:MaxHeapSize nor -XX:MaxRAMPercentage is set" + note
                            + "; the heap defaults to about 25% of the limit (50% for small limits).");
        }
        return pass();
    }

    private static boolean hasExplicitMaxHeapArgument(List<String> inputArguments) {
        for (String arg : inputArguments) {
            if (arg == null) {
                continue;
            }
            if (arg.startsWith("-Xmx") && MemoryCollector.parseMemorySize(arg.substring("-Xmx".length())) > 0) {
                return true;
            }
            if (arg.startsWith("-XX:MaxHeapSize=")
                    && MemoryCollector.parseMemorySize(arg.substring("-XX:MaxHeapSize=".length())) > 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPositivePercentageOption(List<String> inputArguments, String prefix) {
        for (String arg : inputArguments) {
            if (arg != null && arg.startsWith(prefix)) {
                String raw = arg.substring(prefix.length()).trim();
                if (!raw.isEmpty()) {
                    try {
                        double pct = Double.parseDouble(raw);
                        if (Double.isFinite(pct) && pct > 0.0 && pct <= 100.0) {
                            return true;
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore malformed option
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasPositiveIntegerOption(List<String> inputArguments, String prefix) {
        for (String arg : inputArguments) {
            if (arg != null && arg.startsWith(prefix)) {
                String raw = arg.substring(prefix.length()).trim();
                if (!raw.isEmpty()) {
                    try {
                        if (Long.parseLong(raw) > 0) {
                            return true;
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore malformed option
                    }
                }
            }
        }
        return false;
    }

    private static String ignoredSizingHint(List<String> inputArguments, int javaFeature) {
        if (javaFeature >= 24
                && IgnoredOrObsoleteJvmFlagsRule.hasExactOptionPrefix(inputArguments, "-XX:MaxRAMFraction=")) {
            return " (-XX:MaxRAMFraction expired in JDK 24 and is ignored)";
        }
        if (IgnoredOrObsoleteJvmFlagsRule.hasExactOptionPrefix(inputArguments, "-XX:MaxRAM=")) {
            return javaFeature >= 27
                    ? " (-XX:MaxRAM was removed in JDK 27 and is ignored)"
                    : " (-XX:MaxRAM only sets JVM-visible RAM, not the heap proportion)";
        }
        if (hasPositivePercentageOption(inputArguments, "-XX:MinRAMPercentage=")) {
            return " (-XX:MinRAMPercentage alone only affects small-memory ergonomics)";
        }
        return "";
    }
}

final class ContainerSupportDisabledRule extends AbstractMemoryRule {

    ContainerSupportDisabledRule() {
        super(new MemoryRuleDefinition(
                "MEM-GC-007",
                "JVM container awareness is explicitly disabled",
                MemoryCategory.GC_CONFIGURATION,
                "HIGH",
                "Detects -XX:-UseContainerSupport while a cgroup memory limit is visible. Container support is enabled"
                        + " by default on supported JDKs; disabling it makes JVM ergonomics use host-level memory and CPU"
                        + " information instead of container constraints, which can oversize the heap and JVM worker"
                        + " pools.",
                "Remove -XX:-UseContainerSupport so heap, GC, JIT, and common-pool ergonomics respect the container"
                        + " limits; use explicit -Xmx/-XX:MaxRAMPercentage and -XX:ActiveProcessorCount only when"
                        + " deliberate overrides are required.",
                "https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        if (memory.containerMemoryLimitBytes() == null) {
            return inapplicable("No container memory limit was detected.");
        }
        if (Boolean.FALSE.equals(memory.booleanJvmArgument("UseContainerSupport"))) {
            return violation(
                    context,
                    "-XX:-UseContainerSupport is set despite a detected cgroup memory limit of "
                            + MemoryFormat.bytes(memory.containerMemoryLimitBytes())
                            + "; JVM ergonomics may size against the host and exceed the container.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Threads
// ---------------------------------------------------------------------------

final class DeadlockDetectedRule extends AbstractMemoryRule {

    DeadlockDetectedRule() {
        super(
                new MemoryRuleDefinition(
                        "MEM-THREAD-001",
                        "Thread deadlock detected",
                        MemoryCategory.THREADS,
                        "CRITICAL",
                        "Detects platform threads blocked in a cycle of lock acquisition; deadlocked threads make no"
                                + " progress and can hang request processing.",
                        "Inspect the deadlocked threads in the Threads panel, then establish a consistent global"
                                + " lock-ordering or use tryLock with timeouts.",
                        "https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/ThreadMXBean.html#findDeadlockedThreads()"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        ThreadData threads = context.threads();
        if (threads.total() <= 0) {
            return skipped("No thread snapshot is available to assess platform-thread deadlocks.");
        }
        if (!threads.deadlockDetected()) {
            return pass();
        }
        return violation(context, "Deadlock detected involving thread id(s): " + threads.deadlockedThreadIds() + ".");
    }
}

final class HighBlockedThreadRatioRule extends AbstractMemoryRule {

    private static final int MIN_BLOCKED = 5;
    private static final double RATIO_THRESHOLD = 0.25;
    private static final int ABSOLUTE_BLOCKED = 20;
    /**
     * Minimum ratio required when the absolute threshold triggers. Without this floor an app with
     * hundreds of threads could fire on 20 blocked threads that represent only a tiny fraction of
     * total threads — a false positive in large thread pools.
     */
    private static final double MIN_RATIO_FOR_ABSOLUTE = 0.10;

    HighBlockedThreadRatioRule() {
        super(new MemoryRuleDefinition(
                "MEM-THREAD-002",
                "High proportion of BLOCKED threads",
                MemoryCategory.THREADS,
                "MEDIUM",
                "Flags when a large share of live threads are BLOCKED waiting for monitors, indicating lock contention"
                        + " that limits throughput. Two trigger paths: (1) ratio path — at least 5 BLOCKED threads and"
                        + " >=25% of all live threads; (2) absolute path — at least 20 BLOCKED threads and >=10% of all"
                        + " live threads (prevents false positives in large pools). Both paths apply to a single snapshot,"
                        + " so a transient burst can trigger the rule; confirm the finding persists before acting.",
                "Identify the contended lock in the Threads panel and reduce the critical section, shard the lock, or"
                        + " use lock-free structures.",
                "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.State.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        ThreadData threads = context.threads();
        if (!threads.populationComplete()) {
            return skipped("Thread state counts are incomplete; a JVM-wide blocked ratio cannot be assessed.");
        }
        if (threads.total() <= 0) {
            return skipped("No thread snapshot is available.");
        }
        int blocked = context.blockedThreadCount();
        double ratio = (double) blocked / threads.total();
        boolean highRatio = blocked >= MIN_BLOCKED && ratio >= RATIO_THRESHOLD;
        boolean absoluteWithRatio = blocked >= ABSOLUTE_BLOCKED && ratio >= MIN_RATIO_FOR_ABSOLUTE;
        if (highRatio || absoluteWithRatio) {
            int percent = MemoryFormat.percentOf(blocked, threads.total());
            return violation(
                    context,
                    blocked + " of " + threads.total() + " threads (" + percent
                            + "%) are BLOCKED waiting for a monitor, indicating lock contention.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Heap content
// ---------------------------------------------------------------------------

final class BigObjectsRule extends AbstractMemoryRule {

    private static final long BYTES_PER_INSTANCE_THRESHOLD = 512L * MemoryFormat.KILOBYTE;
    private static final long MIN_TOTAL_BYTES = 10L * MemoryFormat.MEGABYTE;
    private static final int MAX_REPORTED = 5;

    BigObjectsRule() {
        super(new MemoryRuleDefinition(
                "MEM-CONTENT-001",
                "Classes with very large average instance size",
                MemoryCategory.HEAP_CONTENT,
                "INFO",
                "Surfaces classes whose average shallow size per instance is large; these big objects dominate"
                        + " allocation, can become G1 humongous allocations, and may fragment the heap.",
                "Review whether these objects can be streamed, paged, or pooled instead of held whole in memory.",
                "https://docs.oracle.com/en/java/javase/21/troubleshoot/troubleshooting-memory-leaks.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        if (!context.heapContent().available()) {
            return skipped("No class histogram is available; run Heap Dump analysis or re-scan to collect one.");
        }
        List<HeapClassHistogramEntryDto> candidates = new ArrayList<>();
        int observed = 0;
        for (HeapClassHistogramEntryDto entry : context.heapContent().histogram()) {
            if (entry.instances() > 0 && entry.bytes() >= 0) observed++;
            if (entry.instances() <= 0 || entry.bytes() < MIN_TOTAL_BYTES) {
                continue;
            }
            if (entry.bytes() / entry.instances() >= BYTES_PER_INSTANCE_THRESHOLD) {
                candidates.add(entry);
            }
        }
        if (candidates.isEmpty()) {
            return observed == 0 ? noTargets() : pass();
        }
        candidates.sort((left, right) -> Long.compare(
                right.bytes() / Math.max(1, right.instances()), left.bytes() / Math.max(1, left.instances())));
        List<String> details = new ArrayList<>();
        for (HeapClassHistogramEntryDto entry : candidates.subList(0, Math.min(MAX_REPORTED, candidates.size()))) {
            long perInstance = entry.bytes() / entry.instances();
            details.add(entry.className() + " averages " + MemoryFormat.bytes(perInstance) + "/instance across "
                    + entry.instances() + " instances (" + MemoryFormat.bytes(entry.bytes()) + " total).");
        }
        return violation(context, details);
    }
}

final class CollectionBloatRule extends AbstractMemoryRule {

    private static final long MIN_SHARE_BYTES = 16L * MemoryFormat.MEGABYTE;
    private static final long ABSOLUTE_THRESHOLD = 50L * MemoryFormat.MEGABYTE;
    private static final int SHARE_PERCENT_THRESHOLD = 10;
    private static final long MIN_MEDIUM_SHARE_BYTES = 64L * MemoryFormat.MEGABYTE;
    private static final long MEDIUM_ABSOLUTE_THRESHOLD = 100L * MemoryFormat.MEGABYTE;
    private static final int MEDIUM_SHARE_PERCENT = 25;
    private static final int MAX_REPORTED = 5;

    private static final List<String> COLLECTION_CLASS_PREFIXES = List.of(
            "java.util.ArrayList",
            "java.util.LinkedList",
            "java.util.HashMap",
            "java.util.LinkedHashMap",
            "java.util.TreeMap",
            "java.util.IdentityHashMap",
            "java.util.WeakHashMap",
            "java.util.HashSet",
            "java.util.LinkedHashSet",
            "java.util.TreeSet",
            "java.util.ArrayDeque",
            "java.util.PriorityQueue",
            "java.util.concurrent.ConcurrentHashMap",
            "java.util.concurrent.CopyOnWriteArrayList",
            "java.util.concurrent.CopyOnWriteArraySet",
            "java.util.concurrent.LinkedBlockingQueue",
            "java.util.concurrent.ArrayBlockingQueue");

    CollectionBloatRule() {
        super(new MemoryRuleDefinition(
                "MEM-CONTENT-002",
                "Collections occupy a large share of the heap",
                MemoryCategory.HEAP_CONTENT,
                "MEDIUM",
                "Flags JDK collection or map classes (including their node/entry backing structures) that occupy a"
                        + " large amount of heap by shallow histogram bytes: at least 50 MiB, or 16 MiB and 10% of"
                        + " sampled bytes. The group is MEDIUM when its largest row reaches 100 MiB, or its selected"
                        + " rows combine to at least 64 MiB and 25% of sampled bytes; otherwise it is LOW. These are"
                        + " review thresholds, not evidence of an unbounded leak. Array"
                        + " backing storage (for example ArrayList's Object[]) is not attributed to collections because"
                        + " a shallow histogram cannot tell which owner retains each array.",
                "Confirm whether the offending collection is bounded; if it is meant to be a cache, give it an"
                        + " eviction policy or size limit and verify entries are removed.",
                "https://docs.oracle.com/en/java/javase/21/troubleshoot/troubleshooting-memory-leaks.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        if (!context.heapContent().available()) {
            return skipped("No class histogram is available; run Heap Dump analysis or re-scan to collect one.");
        }
        long totalBytes = context.heapContent().totalBytes();
        Selection selection = select(context.heapContent());
        if (selection.entries().isEmpty()) {
            if (totalBytes <= 0) {
                return skipped("The sampled heap histogram has no usable total byte count.");
            }
            return selection.observed() ? pass() : noTargets();
        }
        if (selection.bytes() < 0) {
            return skipped("Collection histogram bytes exceed the numeric range.");
        }
        long largest = selection.entries().get(0).bytes();
        int combinedSharePercent = MemoryFormat.percentOf(selection.bytes(), totalBytes);
        boolean corroborated = largest >= MEDIUM_ABSOLUTE_THRESHOLD
                || (selection.bytes() >= MIN_MEDIUM_SHARE_BYTES && combinedSharePercent >= MEDIUM_SHARE_PERCENT);
        String severity = corroborated ? MemoryRuleSupport.MEDIUM : MemoryRuleSupport.LOW;
        List<String> details = new ArrayList<>();
        for (HeapClassHistogramEntryDto entry : selection.entries()) {
            String share = totalBytes > 0
                    ? MemoryFormat.percentOf(entry.bytes(), totalBytes) + "% of histogram bytes"
                    : "histogram share unavailable";
            details.add(entry.className() + " occupies " + MemoryFormat.bytes(entry.bytes()) + " (" + share
                    + ", shallow) across " + entry.instances()
                    + " instances; confirm this collection is bounded.");
        }
        MemoryEvaluation evaluation = violation(context, severity, details);
        return totalBytes > 0 ? evaluation : evaluation.withMissingEvidence();
    }

    static Selection select(MemoryContext.HeapContentData heapContent) {
        List<HeapClassHistogramEntryDto> candidates = new ArrayList<>();
        long candidateBytes = 0;
        boolean observed = false;
        for (HeapClassHistogramEntryDto entry : heapContent.histogram()) {
            if (!isCollectionClass(entry.className())) {
                continue;
            }
            if (entry.instances() > 0 && entry.bytes() >= 0) observed = true;
            int sharePercent = MemoryFormat.percentOf(entry.bytes(), heapContent.totalBytes());
            if (entry.bytes() >= ABSOLUTE_THRESHOLD
                    || (entry.bytes() >= MIN_SHARE_BYTES && sharePercent >= SHARE_PERCENT_THRESHOLD)) {
                candidates.add(entry);
                candidateBytes = MemoryFormat.sum(candidateBytes, entry.bytes());
            }
        }
        candidates.sort((left, right) -> Long.compare(right.bytes(), left.bytes()));
        return new Selection(
                List.copyOf(candidates.subList(0, Math.min(MAX_REPORTED, candidates.size()))),
                candidateBytes,
                observed);
    }

    record Selection(List<HeapClassHistogramEntryDto> entries, long bytes, boolean observed) {}

    private static boolean isCollectionClass(String className) {
        for (String prefix : COLLECTION_CLASS_PREFIXES) {
            if (className.equals(prefix)) {
                return true;
            }
            if (className.length() > prefix.length()
                    && className.charAt(prefix.length()) == '$'
                    && className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}

final class DominantClassRule extends AbstractMemoryRule {

    private static final long MIN_BYTES = 16L * MemoryFormat.MEGABYTE;
    private static final int SHARE_PERCENT_THRESHOLD = 25;

    DominantClassRule() {
        super(new MemoryRuleDefinition(
                "MEM-CONTENT-003",
                "A single class dominates the sampled heap",
                MemoryCategory.HEAP_CONTENT,
                "LOW",
                "Flags when one class (excluding all array classes — primitive arrays such as byte[]/char[] and"
                        + " Object[] or other reference arrays — which routinely dominate a healthy heap) occupies a"
                        + " large fraction of the sampled heap by shallow bytes; HotSpot's synthetic GC filler objects"
                        + " are excluded from the histogram. Requires at least 16 MiB and 25% of sampled bytes."
                        + " Rows reported by MEM-CONTENT-002 or MEM-CONTENT-006 are excluded to avoid duplicate advice."
                        + " A strongly dominant top class is worth understanding even if expected.",
                "Confirm the dominant class is expected. If not, open a heap dump in a local analyzer and inspect"
                        + " paths to GC roots to see what keeps instances alive.",
                "https://docs.oracle.com/en/java/javase/21/troubleshoot/troubleshooting-memory-leaks.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        if (!context.heapContent().available()) {
            return skipped("No class histogram is available; run Heap Dump analysis or re-scan to collect one.");
        }
        long totalBytes = context.heapContent().totalBytes();
        if (totalBytes <= 0) {
            return skipped("The sampled heap histogram is empty.");
        }
        CollectionBloatRule.Selection collections = CollectionBloatRule.select(context.heapContent());
        if (collections.bytes() < 0) {
            return skipped("Collection histogram bytes exceed the numeric range; dominant-class ownership is unknown.");
        }
        boolean boxedFinding = BoxedNumbersRule.qualifies(context.heapContent());
        List<HeapClassHistogramEntryDto> candidates = context.heapContent().histogram().stream()
                .filter(entry -> !isArrayClass(entry.className())
                        && !(boxedFinding && BoxedNumbersRule.isBoxedNumber(entry.className()))
                        && !collections.entries().contains(entry))
                .toList();
        if (candidates.isEmpty()) {
            return noTargets();
        }
        return candidates.stream()
                .findFirst()
                .filter(entry -> entry.bytes() >= MIN_BYTES
                        && MemoryFormat.percentOf(entry.bytes(), totalBytes) >= SHARE_PERCENT_THRESHOLD)
                .map(entry -> violation(
                        context,
                        entry.className() + " occupies "
                                + MemoryFormat.percentOf(entry.bytes(), totalBytes) + "% of the sampled heap, shallow ("
                                + MemoryFormat.bytes(entry.bytes()) + ")."))
                .orElseGet(this::pass);
    }

    /**
     * Returns {@code true} for any array class. After histogram normalisation every array type has
     * a name ending in {@code []} (e.g. {@code byte[]}, {@code Object[]}, {@code com.example.Foo[]}).
     * Internal JVM descriptor forms starting with {@code [} are also matched as a safety net.
     */
    static boolean isArrayClass(String className) {
        return className != null && (className.endsWith("[]") || className.startsWith("["));
    }
}

final class BoxedNumbersRule extends AbstractMemoryRule {
    private static final Set<String> TYPES = Set.of(
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Short",
            "java.lang.Character",
            "java.lang.Float",
            "java.lang.Double");

    BoxedNumbersRule() {
        super(new MemoryRuleDefinition(
                "MEM-CONTENT-006",
                "Boxed numbers occupy a large share of the heap",
                MemoryCategory.HEAP_CONTENT,
                "LOW",
                "Boxed numbers account for at least 16 MiB and 10% of shallow histogram bytes combined."
                        + " Severity rises to MEDIUM at 64 MiB and 25%.",
                "Check which collections hold boxed values. Confirm ownership in a heap dump before considering"
                        + " primitive arrays, primitive-specialized collections or smaller structures.",
                "https://docs.oracle.com/javase/tutorial/java/data/autoboxing.html"));
    }

    static boolean isBoxedNumber(String name) {
        return name != null && TYPES.contains(name);
    }

    static boolean qualifies(MemoryContext.HeapContentData heap) {
        var boxed = heap.boxedNumbers();
        return boxed.instances() > 0
                && boxed.bytes() >= 16 * MemoryFormat.MEGABYTE
                && boxed.bytes() <= heap.totalBytes()
                && MemoryFormat.percentOf(boxed.bytes(), heap.totalBytes()) >= 10;
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        var heap = context.heapContent();
        if (!heap.available()) {
            return skipped("No class histogram is available; re-scan with the heap histogram enabled.");
        }
        var boxed = heap.boxedNumbers();
        if (heap.totalBytes() <= 0 || boxed.bytes() < 0 || boxed.instances() < 0 || boxed.bytes() > heap.totalBytes()) {
            return skipped("The boxed share of histogram bytes is unknown.");
        }
        if (boxed.instances() == 0) {
            return noTargets();
        }
        if (!qualifies(heap)) {
            return pass();
        }
        int share = MemoryFormat.percentOf(boxed.bytes(), heap.totalBytes());
        String severity = boxed.bytes() >= 64 * MemoryFormat.MEGABYTE && share >= 25 ? "MEDIUM" : "LOW";
        var largest = boxed.largest();
        return violation(
                context,
                severity,
                "Combined: " + boxed.instances() + " instances, "
                        + MemoryFormat.bytes(boxed.bytes()) + " shallow (" + share + "% of histogram bytes). Largest: "
                        + largest.className() + ": " + largest.instances() + " instances, "
                        + MemoryFormat.bytes(largest.bytes()) + " ("
                        + MemoryFormat.percentOf(largest.bytes(), heap.totalBytes())
                        + "%). Shallow bytes do not identify the owning collection.");
    }
}

final class ClassLoaderAndProxyBloatRule extends AbstractMemoryRule {

    private static final long LOW_CLASSLOADER_THRESHOLD = 50;
    private static final long MEDIUM_CLASSLOADER_THRESHOLD = 250;
    private static final int LOW_PROXY_CLASS_THRESHOLD = 5_000;
    private static final int MEDIUM_PROXY_CLASS_THRESHOLD = 10_000;
    private static final int MAX_REPORTED_LOADERS = 5;

    ClassLoaderAndProxyBloatRule() {
        super(new MemoryRuleDefinition(
                "MEM-CONTENT-005",
                "High count of live dynamic ClassLoaders or generated proxy classes",
                MemoryCategory.HEAP_CONTENT,
                "LOW",
                "Aggregates the full GC.class_histogram before top-200 display truncation to detect live dynamic"
                        + " ClassLoader accumulation (at least 50 instances at LOW, 250 at MEDIUM) or excessive"
                        + " generated proxy classes ($$SpringCGLIB$$, $$EnhancerBy, $ByteBuddy$, $Proxy at least 5,000"
                        + " classes at LOW, 10,000 at MEDIUM). Leaked classloaders and uncached runtime proxy"
                        + " generation retain class metadata and can exhaust Metaspace or Compressed Class Space long"
                        + " before individual loader instances appear in the top 200 classes by shallow bytes.",
                "Reuse ClassLoader instances, close URLClassLoaders when unloading plugins or scripts, and cache"
                        + " dynamically generated proxy classes instead of creating new enhancer/proxy classes per"
                        + " request or operation.",
                "https://docs.oracle.com/en/java/javase/21/troubleshoot/troubleshooting-memory-leaks.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryContext.HeapContentData heap = context.heapContent();
        if (!heap.available()) {
            return skipped("No class histogram is available; run Heap Dump analysis or re-scan to collect one.");
        }
        if (heap.histogram().isEmpty() && heap.totalInstances() <= 0) {
            return noTargets();
        }
        List<String> details = new ArrayList<>();
        boolean mediumSeverity = false;

        long loaderInstances = heap.dynamicClassLoaderInstances();
        if (loaderInstances >= LOW_CLASSLOADER_THRESHOLD) {
            if (loaderInstances >= MEDIUM_CLASSLOADER_THRESHOLD) {
                mediumSeverity = true;
            }
            List<HeapClassHistogramEntryDto> loaders = heap.classLoaderEntries();
            List<HeapClassHistogramEntryDto> singleBreaches = loaders.stream()
                    .filter(entry -> entry.instances() >= LOW_CLASSLOADER_THRESHOLD)
                    .limit(MAX_REPORTED_LOADERS)
                    .toList();
            if (!singleBreaches.isEmpty()) {
                for (HeapClassHistogramEntryDto entry : singleBreaches) {
                    details.add(entry.className() + " has " + entry.instances() + " live instances ("
                            + MemoryFormat.bytes(entry.bytes())
                            + " shallow) in the class histogram; accumulation of dynamic ClassLoaders can retain class"
                            + " metadata and exhaust Metaspace.");
                }
            } else {
                String topNote = loaders.isEmpty()
                        ? ""
                        : " (largest: " + loaders.get(0).className() + " with "
                                + loaders.get(0).instances() + " instances)";
                int loaderClassCount = Math.max(heap.dynamicClassLoaderClassCount(), loaders.size());
                details.add(loaderInstances + " live dynamic ClassLoader instances across " + loaderClassCount
                        + " loader classes in the class histogram" + topNote
                        + "; accumulation of dynamic ClassLoaders can retain class metadata and exhaust Metaspace.");
            }
        }

        int proxyClasses = heap.generatedProxyClassCount();
        if (proxyClasses >= LOW_PROXY_CLASS_THRESHOLD) {
            if (proxyClasses >= MEDIUM_PROXY_CLASS_THRESHOLD) {
                mediumSeverity = true;
            }
            details.add(
                    proxyClasses + " generated proxy classes ($$SpringCGLIB$$, $ByteBuddy$, $Proxy) are live across "
                            + heap.generatedProxyInstances() + " instances ("
                            + MemoryFormat.bytes(heap.generatedProxyBytes())
                            + " shallow) in the full class histogram; excessive runtime proxy generation can exhaust Metaspace"
                            + " and Compressed Class Space.");
        }

        if (details.isEmpty()) {
            return pass();
        }
        return violation(context, mediumSeverity ? MemoryRuleSupport.MEDIUM : MemoryRuleSupport.LOW, details);
    }
}

// ---------------------------------------------------------------------------
// Class loading
// ---------------------------------------------------------------------------

final class ExcessiveLoadedClassesRule extends AbstractMemoryRule {

    private static final int LOADED_THRESHOLD = 50_000;

    ExcessiveLoadedClassesRule() {
        super(new MemoryRuleDefinition(
                "MEM-CLASS-001",
                "Very large number of currently loaded classes",
                MemoryCategory.CLASS_LOADING,
                "INFO",
                "Reports at least 50,000 currently loaded classes as informational context. Frameworks differ in"
                        + " runtime class generation. Lifetime unloads neither prove this population is healthy nor"
                        + " establish a leak; class unloading is optional when defining loaders become reclaimable.",
                "Compare class counts and Metaspace over representative workloads; investigate classloader retention"
                        + " only if growth is unexpected.",
                "https://docs.oracle.com/en/java/javase/21/troubleshoot/troubleshoot-class-loading.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryContext.ClassLoadingData classLoading = context.classLoading();
        if (classLoading.loadedClasses() <= 0) return missingPass();
        boolean manyLoaded = classLoading.loadedClasses() >= LOADED_THRESHOLD;
        if (manyLoaded) {
            return violation(
                    context,
                    classLoading.loadedClasses() + " classes are currently loaded ("
                            + classLoading.totalLoadedClasses() + " loaded and " + classLoading.unloadedClasses()
                            + " unloaded since start); compare representative workload trends before inferring"
                            + " classloader retention.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Native memory
// ---------------------------------------------------------------------------

final class CommittedFootprintNearContainerLimitRule extends AbstractMemoryRule {

    private static final int THRESHOLD_PERCENT = 90;
    private static final int LOW_WORKING_SET_PERCENT = 75;

    CommittedFootprintNearContainerLimitRule() {
        super(new MemoryRuleDefinition(
                "MEM-FOOTPRINT-001",
                "Configured JVM memory leaves little container headroom",
                MemoryCategory.NATIVE_MEMORY,
                "MEDIUM",
                "Estimates the JVM's configured memory envelope (maximum heap, currently committed non-heap such as"
                        + " Metaspace and code cache, direct-buffer capacity, and approximate thread-stack reservations)"
                        + " against the detected container limit. Using maximum rather than currently committed heap"
                        + " exposes configurations that leave too little native headroom before the heap grows. The"
                        + " estimate is conservative but incomplete: it excludes GC structures, JIT working memory, native"
                        + " libraries, and non-NIO native allocations.",
                "Review configured capacity against measured container usage and native headroom before changing"
                        + " limits. This mixed reservation estimate is neither RSS nor total committed memory.",
                "https://docs.oracle.com/en/java/javase/21/troubleshoot/diagnostic-tools.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        Long limit = memory.containerMemoryLimitBytes();
        if (limit == null || limit <= 0) {
            return inapplicable("No container memory limit was detected.");
        }
        if (memory.heapMax() <= 0) {
            return skipped("Maximum heap is unavailable; the configured envelope cannot be assessed.");
        }
        if (memory.heapMax() >= limit) {
            return violation(
                    context,
                    MemoryRuleSupport.HIGH,
                    "Maximum heap " + MemoryFormat.bytes(memory.heapMax())
                            + " meets or exceeds the container limit " + MemoryFormat.bytes(limit)
                            + "; the heap configuration alone leaves no native headroom if fully realized. This is not"
                            + " measured residency.");
        }
        if (context.threads().collectionError() != null) {
            return MemoryEvaluation.unknown(
                    MemoryRuleSupport.error(definition(), context.threads().collectionError()));
        }
        if (!context.threads().populationComplete()) {
            return skipped("Thread population is incomplete; the platform-thread footprint cannot be assessed.");
        }
        if (context.threads().total() <= 0 || context.runtime().threadStackBytes() <= 0) {
            return skipped("Platform-thread stack estimate is unavailable.");
        }
        long coreFootprint =
                MemoryFormat.sum(memory.heapMax(), memory.nonHeapCommitted(), memory.directBufferCapacity());
        long stacks = MemoryFormat.product(
                context.threads().total(), context.runtime().threadStackBytes());
        long configuredFootprint = MemoryFormat.sum(coreFootprint, stacks);
        if (configuredFootprint < 0) {
            return skipped("Configured memory components are unavailable or exceed the numeric range.");
        }
        if (MemoryFormat.percentOf(configuredFootprint, limit) >= THRESHOLD_PERCENT) {
            BigInteger percent = MemoryFormat.percentOfLimit(configuredFootprint, limit);
            boolean crossedOnlyByStacks = MemoryFormat.percentOf(coreFootprint, limit) < THRESHOLD_PERCENT;
            Long workingSet = memory.containerMemoryWorkingSetBytes();
            Long current = memory.containerMemoryCurrentBytes();
            Long measuredCgroupUsage =
                    workingSet != null && workingSet >= 0 && (current == null || workingSet <= current)
                            ? workingSet
                            : current;
            boolean lowCgroupWorkingSet = !memory.containerMemoryUsageFromLeafFallback()
                    && measuredCgroupUsage != null
                    && measuredCgroupUsage >= 0
                    && MemoryFormat.percentOf(measuredCgroupUsage, limit) < LOW_WORKING_SET_PERCENT;
            String severity =
                    crossedOnlyByStacks && lowCgroupWorkingSet ? MemoryRuleSupport.LOW : MemoryRuleSupport.MEDIUM;
            return violation(
                    context,
                    severity,
                    "Configured JVM memory envelope " + MemoryFormat.bytes(configuredFootprint) + " is "
                            + percent + "% of the container memory limit " + MemoryFormat.bytes(limit)
                            + " (maximum heap "
                            + MemoryFormat.bytes(memory.heapMax()) + " + committed non-heap "
                            + MemoryFormat.bytes(memory.nonHeapCommitted()) + " + direct buffers "
                            + MemoryFormat.bytes(memory.directBufferCapacity()) + " + ~"
                            + context.threads().total()
                            + " thread stacks " + MemoryFormat.bytes(stacks)
                            + "); review native headroom. This incomplete mixed reservation estimate is not committed"
                            + " or resident memory.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// GC configuration (lifetime overhead and sizing)
// ---------------------------------------------------------------------------

final class HighGcOverheadRule extends AbstractMemoryRule {

    private static final long MIN_UPTIME_MILLIS = 600_000L;
    private static final int THRESHOLD_PERCENT = 10;

    HighGcOverheadRule() {
        super(
                new MemoryRuleDefinition(
                        "MEM-GC-002",
                        "Cumulative GC time is a large share of uptime",
                        MemoryCategory.GC_CONFIGURATION,
                        "MEDIUM",
                        "Compares total time spent in garbage collection since JVM start against the JVM uptime. A"
                                + " high lifetime ratio is a classic sign of an undersized heap or an excessive allocation"
                                + " rate. This is a cumulative average and can be skewed by a one-off startup spike, so"
                                + " corroborate with live GC metrics.",
                        "Increase the heap (-Xmx/-XX:MaxRAMPercentage), reduce the allocation rate, or review the"
                                + " collector choice if GC consistently consumes this much time.",
                        "https://docs.oracle.com/en/java/javase/21/gctuning/factors-affecting-garbage-collection-performance.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryContext.RuntimeData runtime = context.runtime();
        if (runtime.uptimeMillis() < MIN_UPTIME_MILLIS) {
            return skipped("JVM uptime is too short to assess lifetime GC overhead.");
        }
        if (runtime.gcCollectionTimeMillis() < 0) {
            return skipped(
                    "Cumulative GC time is unavailable from this JVM or unknown after counter-epoch normalization.");
        }
        int percent = MemoryFormat.percentOf(runtime.gcCollectionTimeMillis(), runtime.uptimeMillis());
        if (percent >= THRESHOLD_PERCENT) {
            String count =
                    runtime.gcCollectionCount() >= 0 ? " across " + runtime.gcCollectionCount() + " collections" : "";
            return violation(
                    context,
                    "Approximate accumulated GC time is " + (runtime.gcCollectionTimeMillis() / 1000) + "s"
                            + count + ", " + percent + "% of the "
                            + (runtime.uptimeMillis() / 1000)
                            + "s uptime. This lifetime ratio includes diagnostic collections and startup; it is not"
                            + " CPU utilization or an exact application-pause percentage.");
        }
        return pass();
    }
}

final class UnequalInitialAndMaxHeapRule extends AbstractMemoryRule {

    UnequalInitialAndMaxHeapRule() {
        super(new MemoryRuleDefinition(
                "MEM-HEAP-005",
                "Initial and maximum heap differ for a low-latency collector",
                MemoryCategory.GC_CONFIGURATION,
                "INFO",
                "For low-latency collectors (ZGC, Shenandoah), a smaller -Xms than -Xmx makes the JVM grow and"
                        + " re-commit the heap on demand, which can add latency and commit/uncommit churn. Equal -Xms and"
                        + " -Xmx keep the heap fully committed for steady-state, latency-sensitive services. When -Xms is"
                        + " unset, the JVM's reported initial heap size (ergonomic default, typically ~1/64 of RAM) is"
                        + " used as the effective -Xms.",
                "For latency-sensitive services using ZGC or Shenandoah, set -Xms equal to -Xmx so the heap is fully"
                        + " committed up front; also consider -XX:+AlwaysPreTouch to touch every heap page at startup and"
                        + " avoid OS demand-paging latency during warmup.",
                "https://docs.oracle.com/en/java/javase/21/gctuning/z-garbage-collector.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        boolean lowLatency = memory.usesGarbageCollector("zgc")
                || memory.usesGarbageCollector("z generational")
                || memory.usesGarbageCollector("shenandoah");
        if (!lowLatency) {
            return inapplicable("The active collector is not a low-latency collector (ZGC/Shenandoah).");
        }
        long initial = context.runtime().initialHeapBytes();
        if (initial <= 0 || memory.heapMax() <= 0) {
            return skipped("Initial or maximum heap size is not available.");
        }
        if (initial < memory.heapMax()) {
            String initialLabel = memory.hasJvmArgumentPrefix("-Xms") ? "-Xms" : "Initial heap";
            return violation(
                    context,
                    initialLabel + " " + MemoryFormat.bytes(initial) + " is smaller than -Xmx "
                            + MemoryFormat.bytes(memory.heapMax())
                            + "; for a low-latency collector, setting them equal avoids heap-resize latency.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Heap pressure (sizing thresholds)
// ---------------------------------------------------------------------------

final class CompressedOopsCliffRule extends AbstractMemoryRule {

    private static final long DEFAULT_ALIGNMENT_BYTES = 8L;
    private static final long COMPRESSED_OOPS_HEAP_PER_ALIGNMENT_BYTE = 4L * MemoryFormat.GIGABYTE;

    CompressedOopsCliffRule() {
        super(new MemoryRuleDefinition(
                "MEM-HEAP-004",
                "Max heap is at or just above the compressed-oops limit",
                MemoryCategory.HEAP_PRESSURE,
                "INFO",
                "Notes a max heap that turned off compressed ordinary object pointers by being at or just above their"
                        + " limit. HotSpot enables them only when the heap fits below the encoding range (about 32 GiB at"
                        + " the default 8-byte ObjectAlignmentInBytes) minus alignment padding, so the common -Xmx32g"
                        + " already disables them. 64-bit references then take more space, and a heap just over the limit"
                        + " can hold fewer objects than one capped just below it. The rule prefers the live MaxHeapSize,"
                        + " ObjectAlignmentInBytes and UseCompressedOops options, and is skipped for ZGC and an explicit"
                        + " -XX:-UseCompressedOops.",
                "Cap the heap below the effective limit (for example -Xmx31g at 8-byte alignment), or grow it well"
                        + " past this range when a larger heap is genuinely required.",
                "https://wiki.openjdk.org/display/HotSpot/CompressedOops"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        MemoryContext.RuntimeData runtime = context.runtime();
        // MemoryMXBean's maximum can exclude a survivor space on Serial/Parallel; prefer the option.
        long heapMax = runtime.maxHeapSizeOptionBytes() > 0 ? runtime.maxHeapSizeOptionBytes() : memory.heapMax();
        if (heapMax <= 0) {
            return missingPass();
        }
        if (memory.usesGarbageCollector("zgc") || memory.usesGarbageCollector("z generational")) {
            return inapplicable("ZGC does not use compressed object pointers, so the heap-size cliff does not apply.");
        }
        if (Boolean.FALSE.equals(memory.booleanJvmArgument("UseCompressedOops"))) {
            return inapplicable("Compressed object pointers are explicitly disabled (-XX:-UseCompressedOops).");
        }
        long alignment = runtime.objectAlignmentBytes() > 0
                ? runtime.objectAlignmentBytes()
                : parseObjectAlignmentBytes(memory.inputArguments());
        long encodingLimit = MemoryFormat.product(alignment, COMPRESSED_OOPS_HEAP_PER_ALIGNMENT_BYTE);
        long upperBound = MemoryFormat.sum(encodingLimit, encodingLimit / 4);
        if (encodingLimit <= 0 || upperBound < 0) {
            return skipped("The compressed-oops alignment boundary exceeds the numeric range.");
        }
        long lowerBound = encodingLimit - encodingLimit / 16;
        Boolean useCompressedOops = runtime.useCompressedOops();
        if (Boolean.TRUE.equals(useCompressedOops)) {
            return pass();
        }
        boolean inWindow;
        if (Boolean.FALSE.equals(useCompressedOops)) {
            // UseCompressedOops defaults to false and is only set ergonomically when the heap fits, so a
            // false live value without an explicit disable means this heap is past the effective limit.
            if (heapMax <= lowerBound) {
                return inapplicable("Compressed object pointers are off at a heap well below their limit;"
                        + " the cause is not a heap-size cliff.");
            }
            inWindow = heapMax <= upperBound;
        } else {
            // The effective limit is below the encoding range, so a heap at the range is already past it.
            inWindow = heapMax >= encodingLimit && heapMax <= upperBound;
        }
        if (!inWindow) {
            return pass();
        }
        String alignmentNote =
                alignment == DEFAULT_ALIGNMENT_BYTES ? "" : " (object alignment " + alignment + " bytes)";
        String state = Boolean.FALSE.equals(useCompressedOops)
                ? "; compressed object pointers are off"
                : "; compressed object pointers cannot be used at this size";
        return violation(
                context,
                "Max heap " + MemoryFormat.bytes(heapMax) + " is at or just above the ~"
                        + MemoryFormat.bytes(encodingLimit) + " compressed-oops limit" + alignmentNote + state
                        + ". A heap capped just below the limit may hold more objects for the same memory.");
    }

    /** Uses the last {@code -XX:ObjectAlignmentInBytes} argument, as HotSpot does. */
    private static long parseObjectAlignmentBytes(List<String> inputArguments) {
        String prefix = "-XX:ObjectAlignmentInBytes=";
        long alignment = DEFAULT_ALIGNMENT_BYTES;
        for (String arg : inputArguments) {
            if (arg != null && arg.startsWith(prefix)) {
                try {
                    long parsed = Long.parseLong(arg.substring(prefix.length()).trim());
                    if (parsed > 0) {
                        alignment = parsed;
                    }
                } catch (NumberFormatException ignored) {
                    // keep the previous alignment
                }
            }
        }
        return alignment;
    }
}

final class PendingFinalizationBacklogRule extends AbstractMemoryRule {

    private static final int THRESHOLD = 1_000;

    PendingFinalizationBacklogRule() {
        super(new MemoryRuleDefinition(
                "MEM-HEAP-006",
                "Objects are backing up awaiting finalization",
                MemoryCategory.HEAP_PRESSURE,
                "LOW",
                "Flags a large backlog of objects pending finalization. The finalizer thread cannot keep up, so these"
                        + " objects (and any native resources they hold) are retained longer than expected. Finalization"
                        + " is deprecated for removal (JEP 421); a backlog usually points to legacy finalizers.",
                "Replace finalizers with try-with-resources, java.lang.ref.Cleaner, or explicit close() methods, and"
                        + " ensure resources are released promptly.",
                "https://openjdk.org/jeps/421"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        int pending = context.runtime().objectPendingFinalizationCount();
        if (pending < 0) return missingPass();
        if (pending == 0 && context.runtime().uptimeMillis() <= 0) return missingPass();
        if (pending >= THRESHOLD) {
            return violation(
                    context,
                    pending + " objects are pending finalization; the finalizer thread is not keeping up"
                            + " and is retaining memory and native resources.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Memory pools (Metaspace ceiling)
// ---------------------------------------------------------------------------

final class UnboundedMetaspaceInContainerRule extends AbstractMemoryRule {

    private static final long MIN_USED = 128L * MemoryFormat.MEGABYTE;

    UnboundedMetaspaceInContainerRule() {
        super(new MemoryRuleDefinition(
                "MEM-POOL-004",
                "Metaspace has no reported maximum inside a memory-limited container",
                MemoryCategory.MEMORY_POOLS,
                "LOW",
                "Notes sizable Metaspace with an undefined MXBean maximum inside a detected memory-limited container."
                        + " An undefined maximum is not proof of unlimited capacity, a missing effective VM option, or an"
                        + " impending OOM kill.",
                "Review class-metadata growth and total native/container usage. Consider a deliberate MaxMetaspaceSize"
                        + " only with workload evidence; a cap can cause Metaspace OOM and does not guarantee a graceful"
                        + " failure.",
                "https://docs.oracle.com/en/java/javase/21/vm/class-metadata.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        if (memory.containerMemoryLimitBytes() == null) {
            return inapplicable("No container memory limit was detected.");
        }
        Optional<MemoryPoolSnapshot> metaspace = memory.metaspacePool();
        if (metaspace.isEmpty()) {
            return inapplicable("No Metaspace pool is exposed by this JVM.");
        }
        MemoryPoolSnapshot pool = metaspace.get();
        if (pool.max() <= 0 && pool.used() >= MIN_USED) {
            return violation(
                    context,
                    "Metaspace has no reported pool maximum and uses " + MemoryFormat.bytes(pool.used())
                            + " inside a container limited to " + MemoryFormat.bytes(memory.containerMemoryLimitBytes())
                            + "; review native headroom without assuming this undefined maximum means unlimited memory.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Native memory (thread stacks)
// ---------------------------------------------------------------------------

final class PlatformThreadStackReservationRule extends AbstractMemoryRule {

    private static final long ABSOLUTE_THRESHOLD = MemoryFormat.GIGABYTE;
    private static final int CONTAINER_PERCENT_THRESHOLD = 20;

    PlatformThreadStackReservationRule() {
        super(new MemoryRuleDefinition(
                "MEM-FOOTPRINT-002",
                "Platform thread stacks reserve a large amount of native memory",
                MemoryCategory.NATIVE_MEMORY,
                "LOW",
                "Estimates platform-thread stack reservations, not committed or resident pages. A large reservation"
                        + " can be mostly untouched. Virtual threads are excluded because their stacks live on the heap."
                        + " Do not add the full reservation to cgroup usage: touched stack pages are already counted"
                        + " there.",
                "Review platform-thread pool bounds (or virtual threads/async I/O for blocking work) when the thread"
                        + " count is unexpected. Change -Xss only with evidence of actual stack needs; this reservation"
                        + " estimate alone does not show charged memory.",
                "https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        int platformThreads = context.threads().total();
        if (context.threads().collectionError() != null) {
            return MemoryEvaluation.unknown(
                    MemoryRuleSupport.error(definition(), context.threads().collectionError()));
        }
        if (!context.threads().populationComplete()) {
            return skipped("Thread population is incomplete; stack reservation cannot be assessed.");
        }
        if (platformThreads <= 0) {
            return skipped("No thread snapshot is available.");
        }
        long stackBytes = context.runtime().threadStackBytes();
        long reserved = MemoryFormat.product(platformThreads, stackBytes);
        if (stackBytes <= 0 || reserved < 0) {
            return skipped("Platform-thread stack reservation is unavailable or exceeds the numeric range.");
        }
        Long limit = context.memory().containerMemoryLimitBytes();
        boolean relativeBreach =
                limit != null && limit > 0 && MemoryFormat.percentOf(reserved, limit) >= CONTAINER_PERCENT_THRESHOLD;
        boolean absoluteBreach = reserved >= ABSOLUTE_THRESHOLD;
        if (relativeBreach || absoluteBreach) {
            String relativeNote = limit != null && limit > 0
                    ? " (" + MemoryFormat.percentOfLimit(reserved, limit) + "% of the container memory limit "
                            + MemoryFormat.bytes(limit) + ")"
                    : "";
            String residencyNote = " This is an approximate virtual-memory reservation, not confirmed resident usage;"
                    + " touched stack pages are already included in cgroup usage.";
            return violation(
                    context,
                    MemoryRuleSupport.LOW,
                    platformThreads + " platform threads reserve about " + MemoryFormat.bytes(reserved)
                            + " of stack memory at " + MemoryFormat.bytes(stackBytes) + " each" + relativeNote
                            + "." + residencyNote);
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// GC configuration (recent overhead)
// ---------------------------------------------------------------------------

final class RecentGcOverheadRule extends AbstractMemoryRule {

    private static final long MIN_WINDOW_MILLIS = 10_000L;
    private static final int HIGH_THRESHOLD_PERCENT = 25;
    private static final int THRESHOLD_PERCENT = 10;

    RecentGcOverheadRule() {
        super(
                new MemoryRuleDefinition(
                        "MEM-GC-003",
                        "Recent GC overhead is high",
                        MemoryCategory.GC_CONFIGURATION,
                        "MEDIUM",
                        "Compares approximate collection elapsed-time deltas with the interval between valid scans."
                                + " Known concurrent-cycle timers are excluded to avoid cycle/pause double-counting."
                                + " Invalid/reset counters or changed collector identities require a new baseline. A"
                                + " collection crossing a sample boundary can distort a short window; this is not CPU"
                                + " utilization or an exact pause percentage. Histogram request intervals are excluded.",
                        "Re-run the scan after a representative workload; if recent GC overhead stays high, increase"
                                + " the heap (-Xmx/-XX:MaxRAMPercentage), reduce the allocation rate, or review the"
                                + " collector choice.",
                        "https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/GarbageCollectorMXBean.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryContext.GcTrend trend = context.gcTrend();
        if (!trend.available() || trend.deltaGcTimeMillis() < 0) {
            return skipped("No comparable GC baseline is available; re-run after a representative workload.");
        }
        if (trend.deltaUptimeMillis() < MIN_WINDOW_MILLIS) {
            return skipped("Too little time has passed since the last scan to measure recent GC overhead.");
        }
        int percent = MemoryFormat.percentOf(trend.deltaGcTimeMillis(), trend.deltaUptimeMillis());
        if (percent < THRESHOLD_PERCENT) {
            return pass();
        }
        String detail = "Approximate GC elapsed-time delta is " + trend.deltaGcTimeMillis() + " ms (" + percent
                + "%) over the last "
                + (trend.deltaUptimeMillis() / 1000) + "s"
                + (trend.deltaGcCount() >= 0 ? " across " + trend.deltaGcCount() + " collections" : "")
                + " since the previous scan; corroborate with GC logs because completed events can cross sampling"
                + " boundaries.";
        String severity = percent >= HIGH_THRESHOLD_PERCENT ? MemoryRuleSupport.HIGH : MemoryRuleSupport.MEDIUM;
        return violation(context, severity, detail);
    }
}

// ---------------------------------------------------------------------------
// Memory pools (Compressed Class Space)
// ---------------------------------------------------------------------------

final class CompressedClassSpaceRule extends AbstractMemoryRule {

    private static final int THRESHOLD_PERCENT = 85;

    CompressedClassSpaceRule() {
        super(new MemoryRuleDefinition(
                "MEM-POOL-005",
                "Compressed Class Space is close to its maximum",
                MemoryCategory.MEMORY_POOLS,
                "MEDIUM",
                "Flags Compressed Class Space at 85% of its reported maximum. Compressed class pointers are distinct"
                        + " from compressed ordinary object pointers; availability and capacity depend on JVM version and"
                        + " compact object headers (UseCompactObjectHeaders: experimental in JDK 24 via JEP 450,"
                        + " product opt-in in JDK 25-26 via JEP 519, and enabled by default in JDK 27+ via JEP 534)."
                        + " Exhaustion can cause OutOfMemoryError: Compressed class space.",
                "Review class generation and the effective class-space and Metaspace limits before changing"
                        + " -XX:CompressedClassSpaceSize; account for the JVM's object-header mode"
                        + " (UseCompactObjectHeaders is experimental in JDK 24, opt-in in JDK 25-26, and enabled by"
                        + " default in JDK 27+ via JEP 534, capping the 22-bit narrow-klass encoding range) and native"
                        + " headroom.",
                "https://docs.oracle.com/en/java/javase/21/vm/class-metadata.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        Optional<MemoryContext.MemoryPoolSnapshot> pool = context.memory().compressedClassSpacePool();
        if (pool.isEmpty()) {
            return inapplicable(
                    "No Compressed Class Space pool is exposed by this JVM (ZGC and non-HotSpot JVMs may not use it).");
        }
        MemoryContext.MemoryPoolSnapshot ccs = pool.get();
        if (ccs.max() <= 0 || ccs.used() < 0) {
            return skipped("Compressed Class Space does not report a maximum size on this JVM.");
        }
        if (ccs.usedPercent() >= THRESHOLD_PERCENT) {
            Boolean liveCompactHeaders = context.runtime().useCompactObjectHeaders();
            Boolean configuredCompactHeaders = context.memory().booleanJvmArgument("UseCompactObjectHeaders");
            boolean compactHeaders = liveCompactHeaders != null
                    ? liveCompactHeaders
                    : (configuredCompactHeaders != null
                            ? configuredCompactHeaders
                            : context.memory().javaFeatureVersion() >= 27);
            String compactHeaderNote = compactHeaders
                    ? " Compact object headers (UseCompactObjectHeaders; JEP 450, JEP 519, JEP 534) use 22-bit"
                            + " narrow class pointers that bound the addressable Compressed Class Space ceiling;"
                            + " investigate dynamic class/proxy generation before raising"
                            + " -XX:CompressedClassSpaceSize."
                    : "";
            return violation(
                    context,
                    "Compressed Class Space is " + ccs.usedPercent() + "% full ("
                            + MemoryFormat.bytes(ccs.used()) + " of " + MemoryFormat.bytes(ccs.max())
                            + "); exhaustion causes OutOfMemoryError: Compressed class space." + compactHeaderNote);
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Native memory (container current usage)
// ---------------------------------------------------------------------------

final class ContainerMemoryPressureRule extends AbstractMemoryRule {

    private static final int THRESHOLD_PERCENT = 90;

    ContainerMemoryPressureRule() {
        super(new MemoryRuleDefinition(
                "MEM-FOOTPRINT-003",
                "Container memory usage is near the cgroup limit",
                MemoryCategory.NATIVE_MEMORY,
                "HIGH",
                "Reads the current cgroup memory usage (memory.current for cgroup v2, memory.usage_in_bytes for v1)"
                        + " and compares its working set against the detected container memory limit. When memory.stat"
                        + " exposes inactive file cache, the rule subtracts that reclaimable portion before evaluating"
                        + " pressure. A working set near the limit leaves little room for the next allocation; if the"
                        + " kernel cannot reclaim enough charged memory, it may OOM-kill a process without invoking JVM"
                        + " OutOfMemoryError handling.",
                "Lower -Xmx/-XX:MaxRAMPercentage, reduce non-heap memory (thread stacks, Metaspace, direct buffers),"
                        + " or raise the container memory limit to restore headroom.",
                "https://docs.oracle.com/en/java/javase/21/troubleshoot/diagnostic-tools.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        Long limit = memory.containerMemoryLimitBytes();
        if (limit == null || limit <= 0) {
            return inapplicable("No container memory limit was detected.");
        }
        Long current = memory.containerMemoryCurrentBytes();
        if (current == null || current < 0) {
            return skipped("Current container memory usage is not available (no cgroup files readable).");
        }
        Long workingSet = memory.containerMemoryWorkingSetBytes();
        if (workingSet != null && (workingSet < 0 || workingSet > current)) {
            return skipped("Container working-set usage is inconsistent with current usage.");
        }
        long measuredUsage = workingSet != null ? workingSet : current;
        int percent = MemoryFormat.percentOf(measuredUsage, limit);
        boolean leafFallback = memory.containerMemoryUsageFromLeafFallback();
        if (percent >= THRESHOLD_PERCENT) {
            String usageLabel = workingSet != null ? "Container working set" : "Container memory usage";
            String scopeNote = leafFallback
                    ? " (leaf cgroup usage against a shared ancestor memory.max limit; ancestor memory.current was"
                            + " unavailable, so sibling cgroup usage is excluded)"
                    : "";
            MemoryEvaluation finding = violation(
                    context,
                    usageLabel + " is " + percent + "% of the cgroup limit ("
                            + MemoryFormat.bytes(measuredUsage) + " of " + MemoryFormat.bytes(limit)
                            + ")" + scopeNote
                            + "; if the kernel cannot reclaim enough charged memory for the next allocation, it may"
                            + " OOM-kill a process.");
            return leafFallback ? finding.withMissingEvidence() : finding;
        }
        if (leafFallback) {
            return skipped("Effective cgroup memory limit (" + MemoryFormat.bytes(limit)
                    + ") comes from an ancestor directory whose usage file was unavailable; leaf cgroup usage ("
                    + MemoryFormat.bytes(measuredUsage) + ") excludes sibling cgroups sharing that limit.");
        }
        return pass();
    }
}

final class ContainerCgroupThrottlingAndOomRule extends AbstractMemoryRule {

    private static final int HIGH_THROTTLE_THRESHOLD_PERCENT = 90;

    ContainerCgroupThrottlingAndOomRule() {
        super(new MemoryRuleDefinition(
                "MEM-FOOTPRINT-005",
                "Container cgroup v2 memory throttling or kernel OOM events",
                MemoryCategory.NATIVE_MEMORY,
                "MEDIUM",
                "Checks Linux cgroup v2 memory.high and memory.events for container memory throttling and kernel"
                        + " out-of-memory activity. Crossing memory.high throttles allocating threads and forces direct"
                        + " reclaim well before memory.max is reached, causing latency spikes that do not appear in JVM"
                        + " GC counters. Positive high, max, oom, or oom_kill counters in memory.events indicate kernel"
                        + " memory pressure or prior OOM kills in the cgroup hierarchy; missing keys remain unknown"
                        + " rather than zero.",
                "Lower -Xmx/-XX:MaxRAMPercentage or native memory usage (Metaspace, direct buffers, thread stacks) so"
                        + " the container working set stays comfortably below memory.high and memory.max, or raise the"
                        + " container memory request/limit.",
                "https://docs.kernel.org/admin-guide/cgroup-v2.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        Long highLimit = memory.containerMemoryHighBytes();
        MemoryContext.CgroupMemoryEvents events = memory.containerMemoryEvents();
        boolean hasHighLimit = highLimit != null && highLimit > 0;
        if (!hasHighLimit && events == null) {
            return inapplicable("No cgroup v2 memory.high limit or memory.events file was detected.");
        }
        List<String> details = new ArrayList<>();
        boolean highSeverity = false;
        boolean skippedUsage = false;
        String skippedReason = null;
        boolean highLeafFallback = memory.containerMemoryHighUsageFromLeafFallback();
        boolean missingEvidence = false;

        if (hasHighLimit) {
            Long current = memory.containerMemoryHighCurrentBytes() != null
                    ? memory.containerMemoryHighCurrentBytes()
                    : memory.containerMemoryCurrentBytes();
            Long workingSet = memory.containerMemoryHighWorkingSetBytes() != null
                    ? memory.containerMemoryHighWorkingSetBytes()
                    : memory.containerMemoryWorkingSetBytes();
            if (current == null || current < 0) {
                skippedUsage = true;
                skippedReason =
                        "Current container memory usage is not available to compare against cgroup v2 memory.high.";
            } else if (workingSet != null && (workingSet < 0 || workingSet > current)) {
                skippedUsage = true;
                skippedReason = "Container working-set usage is inconsistent with current usage.";
            } else {
                long measuredUsage = workingSet != null ? workingSet : current;
                String usageLabel = workingSet != null ? "Container working set" : "Container memory usage";
                int percent = MemoryFormat.percentOf(measuredUsage, highLimit);
                int currentPercent = MemoryFormat.percentOf(current, highLimit);
                String scopeNote = highLeafFallback
                        ? " (leaf cgroup usage against a shared ancestor memory.high limit; ancestor memory.current"
                                + " was unavailable, so sibling cgroup usage is excluded)"
                        : "";
                if (measuredUsage >= highLimit) {
                    highSeverity = true;
                    missingEvidence |= highLeafFallback;
                    details.add(usageLabel + " " + MemoryFormat.bytes(measuredUsage) + " (" + percent
                            + "%) meets or exceeds the cgroup v2 memory.high throttle limit "
                            + MemoryFormat.bytes(highLimit) + scopeNote
                            + "; the kernel throttles allocating threads in this cgroup before memory.max is reached.");
                } else if (percent >= HIGH_THROTTLE_THRESHOLD_PERCENT) {
                    missingEvidence |= highLeafFallback;
                    details.add(usageLabel + " is " + percent + "% of the cgroup v2 memory.high throttle limit ("
                            + MemoryFormat.bytes(measuredUsage) + " of " + MemoryFormat.bytes(highLimit) + ")"
                            + scopeNote
                            + "; crossing memory.high triggers kernel memory throttling and direct reclaim pauses.");
                } else if (currentPercent >= HIGH_THROTTLE_THRESHOLD_PERCENT) {
                    missingEvidence |= highLeafFallback;
                    details.add("Container memory usage is " + currentPercent
                            + "% of the cgroup v2 memory.high throttle limit ("
                            + MemoryFormat.bytes(current) + " of " + MemoryFormat.bytes(highLimit)
                            + "; working set " + MemoryFormat.bytes(measuredUsage)
                            + " excluding inactive file cache)" + scopeNote
                            + "; crossing memory.high triggers kernel direct reclaim.");
                } else if (highLeafFallback) {
                    skippedUsage = true;
                    skippedReason = "Effective cgroup v2 memory.high limit (" + MemoryFormat.bytes(highLimit)
                            + ") comes from an ancestor directory whose usage file was unavailable; leaf cgroup usage ("
                            + MemoryFormat.bytes(measuredUsage) + ") excludes sibling cgroups sharing that limit.";
                }
            }
        }

        if (events != null) {
            if (!events.isComplete()) {
                missingEvidence = true;
            }
            Long oomKill = events.oomKill();
            Long oom = events.oom();
            Long high = events.high();
            Long max = events.max();
            if (oomKill != null && oomKill > 0) {
                highSeverity = true;
                String oomSuffix = oom == null ? ", oom=unknown" : (oom > 0 ? ", oom=" + oom : "");
                details.add("cgroup v2 memory.events recorded " + oomKill
                        + " kernel OOM kill(s) (oom_kill=" + oomKill + oomSuffix
                        + ") in this container hierarchy.");
            } else if (oom != null && oom > 0) {
                String oomKillSuffix = oomKill == null ? ", oom_kill=unknown" : "";
                details.add("cgroup v2 memory.events recorded " + oom + " kernel out-of-memory event(s) (oom=" + oom
                        + oomKillSuffix + ").");
            }
            if ((high != null && high > 0) || (max != null && max > 0)) {
                String highPart = high != null ? "high=" + high : "high=unknown";
                String maxPart = max != null ? "max=" + max : "max=unknown";
                details.add("cgroup v2 memory.events recorded kernel memory throttling or max-limit reclaim events"
                        + " (" + highPart + ", " + maxPart
                        + "), which can cause non-GC latency spikes.");
            }
        }

        if (!details.isEmpty()) {
            MemoryEvaluation finding =
                    violation(context, highSeverity ? MemoryRuleSupport.HIGH : MemoryRuleSupport.MEDIUM, details);
            return (missingEvidence || skippedUsage) ? finding.withMissingEvidence() : finding;
        }
        if (skippedUsage) {
            return skipped(skippedReason);
        }
        if (events != null && !events.isComplete()) {
            return skipped(
                    "cgroup v2 memory.events is missing counter(s): " + String.join(", ", events.missingKeys()) + ".");
        }
        if (!hasHighLimit && memory.containerMemoryLimitBytes() == null) {
            return inapplicable("No container memory limit or cgroup v2 memory.high throttle limit was detected.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// GC configuration (Serial GC on multi-core)
// ---------------------------------------------------------------------------

final class SerialGcOnMultiCoreRule extends AbstractMemoryRule {

    /**
     * JDK 17, 21, and 25 select G1 ergonomically on a server-class machine (2+ CPUs and roughly 2 GiB
     * of memory); below that threshold Serial GC remains an expected default.
     */
    private static final long SERVER_CLASS_MEMORY_THRESHOLD_BYTES = 2 * MemoryFormat.GIGABYTE;

    SerialGcOnMultiCoreRule() {
        super(new MemoryRuleDefinition(
                "MEM-GC-004",
                "Serial GC selected on a multi-core system",
                MemoryCategory.GC_CONFIGURATION,
                "LOW",
                "Notes Serial GC on a JVM with at least two available processors and roughly 2 GiB of known memory."
                        + " This historical HotSpot server-class threshold is context, not proof that Serial is wrong:"
                        + " small heaps and particular workloads may benefit from it.",
                "Compare measured pause, throughput and footprint requirements before choosing a different collector;"
                        + " keep Serial when it suits the workload.",
                "https://openjdk.org/jeps/248"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        boolean serialGc = memory.usesGarbageCollector("copy") || memory.usesGarbageCollector("marksweepcompact");
        if (!serialGc) {
            return memory.gcCollectorNames().isEmpty() ? missingPass() : noTargets();
        }
        int cpus = context.runtime().availableProcessors();
        if (cpus < 2) {
            return inapplicable("Serial GC is expected on a single-CPU system.");
        }
        long effectiveMemoryBytes = effectiveMemoryBytes(memory, context.runtime());
        if (effectiveMemoryBytes < 0) {
            return skipped("Available physical or container memory is unknown.");
        }
        if (effectiveMemoryBytes >= 0 && effectiveMemoryBytes < SERVER_CLASS_MEMORY_THRESHOLD_BYTES) {
            return inapplicable("Serial GC is expected below Oracle's historical 'server-class machine' ergonomics"
                    + " threshold of 2 CPUs and ~2 GiB of memory (available: "
                    + MemoryFormat.bytes(effectiveMemoryBytes) + ").");
        }
        return violation(
                context,
                "Serial GC is active ('Copy'/'MarkSweepCompact') on a " + cpus
                        + "-CPU system; review collector tradeoffs against measured workload goals, not CPU count alone.");
    }

    /**
     * Prefers the container memory limit (what actually bounds this JVM); falls back to total
     * physical memory when no container limit is detected. Returns -1 when neither is known.
     */
    private static long effectiveMemoryBytes(MemoryData memory, MemoryContext.RuntimeData runtime) {
        Long containerLimit = memory.containerMemoryLimitBytes();
        if (containerLimit != null && containerLimit > 0) {
            return containerLimit;
        }
        long totalPhysical = runtime.totalPhysicalMemoryBytes();
        return totalPhysical > 0 ? totalPhysical : -1;
    }
}

// ---------------------------------------------------------------------------
// GC configuration (G1 Full GC frequency)
// ---------------------------------------------------------------------------

final class G1FullGcFrequencyRule extends AbstractMemoryRule {

    G1FullGcFrequencyRule() {
        super(new MemoryRuleDefinition(
                "MEM-GC-005",
                "G1 Full GC occurred between scans",
                MemoryCategory.GC_CONFIGURATION,
                "INFO",
                "Reports a G1 Old Generation collection-count increase between comparable scans, excluding their"
                        + " histogram request intervals. A Full GC can result from allocation pressure, explicit GC or"
                        + " another diagnostic request. The counter alone does not identify the cause or prove G1 failed"
                        + " to keep up.",
                "Inspect unified GC logs for the collection cause and pause duration before changing heap size or G1"
                        + " tuning. Do not infer allocation failure from the count alone.",
                "https://docs.oracle.com/en/java/javase/21/gctuning/garbage-first-g1-garbage-collector1.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        List<String> collectors = context.memory().gcCollectorNames();
        if (!collectors.isEmpty() && collectors.stream().noneMatch(name -> name.startsWith("G1 "))) {
            return inapplicable("G1 is not an observed active collector.");
        }
        MemoryContext.GcTrend trend = context.gcTrend();
        if (!trend.available()) {
            return skipped("No previous scan to compare; re-run the scan to measure G1 Full GC frequency.");
        }
        if (!trend.perCollectorDeltas().containsKey("G1 Old Generation")) {
            return skipped("No comparable G1 Old Generation collection count is available.");
        }
        long fullGcDelta = trend.perCollectorDeltas().getOrDefault("G1 Old Generation", 0L);
        if (fullGcDelta <= 0) {
            return pass();
        }
        return violation(
                context,
                "G1 Full GC occurred " + fullGcDelta + " time(s) since the last scan (G1 Old Generation collection"
                        + " count increased); the cause is unknown and may include"
                        + " explicit GC or other diagnostics. Check GC logs before"
                        + " tuning.");
    }
}

// ---------------------------------------------------------------------------
// GC configuration (latest-event duration)
// ---------------------------------------------------------------------------

final class GcEventDurationOutlierRule extends AbstractMemoryRule {

    private static final long PAUSE_THRESHOLD_MILLIS = 1_000L;

    GcEventDurationOutlierRule() {
        super(new MemoryRuleDefinition(
                "MEM-GC-006",
                "Most recently completed GC event was long",
                MemoryCategory.GC_CONFIGURATION,
                "MEDIUM",
                "Compares GcInfo.endTime across collector beans to identify the garbage-collection event that actually"
                        + " completed most recently before this scan's histogram, then flags when its duration exceeds "
                        + PAUSE_THRESHOLD_MILLIS + " ms. Concurrent-cycle beans (ZGC and Shenandoah 'Cycles', legacy"
                        + " ConcurrentMarkSweep) are excluded because their duration spans a whole concurrent cycle that"
                        + " overlaps application execution; G1 Concurrent GC is kept because it times the remark and"
                        + " cleanup pauses. Remaining durations are elapsed collection time, not necessarily a single"
                        + " stop-the-world pause. This complements the"
                        + " lifetime and recent GC-overhead-ratio checks (MEM-GC-002/MEM-GC-003): a JVM can stay"
                        + " under those ratio thresholds while still reporting a long collection event. This is"
                        + " a single-event reading; an unchanged event from the prior scan's histogram is skipped.",
                "Capture unified GC logs (-Xlog:gc*:file=gc.log:time,level,tags) and inspect the event's phases"
                        + " and cause before tuning heap size, allocation rate, or collector pause goals.",
                "https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/GcInfo.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryContext.GcEvent latestGcEvent = context.latestGcEvent();
        long durationMillis = latestGcEvent.durationMillis();
        if (durationMillis < 0 || MemoryCollector.isConcurrentCycleBean(latestGcEvent.collectorName())) {
            return skipped("No new application GC event is available (requires a HotSpot JVM and a collection since"
                    + " the previous scan; concurrent-cycle events are not pause evidence).");
        }
        if (durationMillis < PAUSE_THRESHOLD_MILLIS) {
            return pass();
        }
        String collectorName = latestGcEvent.collectorName();
        String collectorNote = collectorName != null && !collectorName.isBlank() ? " (" + collectorName + ")" : "";
        return violation(
                context,
                "The most recently completed GC event took " + durationMillis + " ms" + collectorNote
                        + ", at or above the " + PAUSE_THRESHOLD_MILLIS + " ms threshold.");
    }
}

// ---------------------------------------------------------------------------
// GC configuration (non-generational ZGC)
// ---------------------------------------------------------------------------

final class NonGenerationalZgcRule extends AbstractMemoryRule {

    NonGenerationalZgcRule() {
        super(new MemoryRuleDefinition(
                "MEM-GC-008",
                "Non-generational ZGC is active where generational ZGC is available",
                MemoryCategory.GC_CONFIGURATION,
                "INFO",
                "Notes ZGC running in its legacy non-generational mode (single 'ZGC Cycles'/'ZGC Pauses' collector"
                        + " beans) while the live ZGenerational option is readable and false. That combination exists"
                        + " only on JDK 21-22, where it is the default, and on JDK 23 with an explicit, deprecated"
                        + " -XX:-ZGenerational. Generational ZGC (JEP 439) collects young objects more often and usually"
                        + " needs less heap headroom; it became the default in JDK 23 (JEP 474), non-generational ZGC"
                        + " was removed in JDK 24 (JEP 490, leaving ZGenerational obsolete in JDK 24-25), and"
                        + " ZGenerational expired and was removed in JDK 26 (JDK-8369983), where passing"
                        + " -XX:+ZGenerational fails JVM startup. Some workloads on JDK 21-23 deliberately prefer the"
                        + " old mode.",
                "On JDK 21-22 only, evaluate -XX:+ZGenerational under representative load (it is the default in JDK 23,"
                        + " obsolete in JDK 24-25, and expired/removed in JDK 26 via JDK-8369983, where passing"
                        + " -XX:+ZGenerational fails JVM startup); on JDK 23, re-validate without -XX:-ZGenerational"
                        + " before upgrading to JDK 24+.",
                "https://openjdk.org/jeps/474"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        List<String> collectors = memory.gcCollectorNames();
        if (collectors.isEmpty()) {
            return missingPass();
        }
        boolean nonGenerationalZgc =
                collectors.stream().anyMatch(name -> "ZGC Cycles".equals(name) || "ZGC Pauses".equals(name));
        if (!nonGenerationalZgc) {
            return noTargets();
        }
        Boolean zGenerational = context.runtime().zGenerational();
        if (zGenerational == null) {
            return inapplicable("The ZGenerational option is not readable on this JVM; generational ZGC is not"
                    + " selectable here (JDK 17-20) or is the only ZGC mode.");
        }
        if (zGenerational) {
            return pass();
        }
        String action = Boolean.FALSE.equals(memory.booleanJvmArgument("ZGenerational"))
                ? "-XX:-ZGenerational keeps the legacy mode; it is deprecated in JDK 23, the mode is removed in"
                        + " JDK 24 (obsolete in JDK 24-25), and the flag is removed in JDK 26 (JDK-8369983, failing"
                        + " JVM startup), so re-validate without it."
                : "this is the JDK 21-22 default; evaluate -XX:+ZGenerational on JDK 21-22 under representative load"
                        + " (default in JDK 23, obsolete in JDK 24-25, and removed in JDK 26 via JDK-8369983 where"
                        + " passing -XX:+ZGenerational fails JVM startup).";
        return violation(context, "ZGC is running in non-generational mode; " + action);
    }
}

// ---------------------------------------------------------------------------
// GC configuration (external System.gc)
// ---------------------------------------------------------------------------

final class ExternalExplicitGcRule extends AbstractMemoryRule {

    private static final long MEDIUM_COUNT_THRESHOLD = 3L;
    private static final long MEDIUM_DURATION_THRESHOLD_MILLIS = 500L;

    ExternalExplicitGcRule() {
        super(
                new MemoryRuleDefinition(
                        "MEM-GC-009",
                        "External application or library triggered stop-the-world System.gc()",
                        MemoryCategory.GC_CONFIGURATION,
                        "LOW",
                        "Flags stop-the-world full garbage collections whose GarbageCollectionNotificationInfo cause is"
                                + " 'System.gc()' (excluding 'Heap Inspection Initiated GC', 'Heap Dump Initiated GC', and"
                                + " BootUI's own memory offload and low-footprint actions). Unlike allocation-driven"
                                + " collections, explicit System.gc() calls in application or library code force full-heap"
                                + " pauses across all threads unless handled concurrently. Counts and durations cover"
                                + " only the current scan observation window, not lifetime activity.",
                        "Remove explicit System.gc() calls from application code, increase RMI DGC intervals if RMI triggers"
                                + " periodic collections, or add -XX:+ExplicitGCInvokesConcurrent so explicit GC requests run"
                                + " concurrently without disabling NIO direct-buffer reserve cleanup.",
                        "https://docs.oracle.com/en/java/javase/21/gctuning/factors-affecting-garbage-collection-performance.html"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        MemoryContext.ExplicitGcData explicitGc = context.explicitGc();
        if (explicitGc.count() <= 0) {
            if (Boolean.TRUE.equals(memory.booleanJvmArgument("DisableExplicitGC"))) {
                return inapplicable("Explicit System.gc() calls are disabled via -XX:+DisableExplicitGC.");
            }
            if (Boolean.TRUE.equals(memory.booleanJvmArgument("ExplicitGCInvokesConcurrent"))) {
                return inapplicable(
                        "Explicit System.gc() calls are handled concurrently via -XX:+ExplicitGCInvokesConcurrent.");
            }
            if (memory.usesGarbageCollector("zgc")
                    || memory.usesGarbageCollector("z generational")
                    || memory.usesGarbageCollector("shenandoah")) {
                return inapplicable("The active collector handles explicit GC cycles concurrently.");
            }
            if (explicitGc.limitation() != null) {
                return skipped(explicitGc.limitation());
            }
            if (memory.gcCollectorNames().isEmpty()) {
                return missingPass();
            }
            if (!explicitGc.notificationsObserved()) {
                return skipped(
                        "GC cause notifications are not active on this runtime; external System.gc() pauses could not"
                                + " be observed.");
            }
            return pass();
        }
        boolean mediumSeverity = explicitGc.count() >= MEDIUM_COUNT_THRESHOLD
                || explicitGc.maxDurationMillis() >= MEDIUM_DURATION_THRESHOLD_MILLIS;
        String collector = explicitGc.lastCollectorName();
        String collectorNote = collector != null && !collector.isBlank() ? " on " + collector : "";
        String durationNote = explicitGc.maxDurationMillis() >= 0
                ? " (longest pause " + explicitGc.maxDurationMillis() + " ms"
                        + (explicitGc.totalDurationMillis() > explicitGc.maxDurationMillis()
                                ? ", total " + explicitGc.totalDurationMillis() + " ms"
                                : "")
                        + ")"
                : "";
        MemoryEvaluation finding = violation(
                context,
                mediumSeverity ? MemoryRuleSupport.MEDIUM : MemoryRuleSupport.LOW,
                "Observed " + explicitGc.count() + " external stop-the-world System.gc() pause(s)"
                        + " in this scan observation window" + collectorNote + durationNote
                        + (explicitGc.limitation() == null ? "" : "; " + explicitGc.limitation())
                        + " (GC cause 'System.gc()', excluding Heap Inspection and BootUI memory actions); explicit"
                        + " Full GCs pause application threads across the entire heap.");
        return explicitGc.limitation() == null ? finding : finding.withMissingEvidence();
    }
}

// ---------------------------------------------------------------------------
// GC configuration (ignored or obsolete JVM flags)
// ---------------------------------------------------------------------------

final class IgnoredOrObsoleteJvmFlagsRule extends AbstractMemoryRule {

    IgnoredOrObsoleteJvmFlagsRule() {
        super(new MemoryRuleDefinition(
                "MEM-GC-010",
                "Ignored or obsolete JVM memory and concurrency flags on the running JDK",
                MemoryCategory.GC_CONFIGURATION,
                "LOW",
                "Flags JVM startup arguments that are deprecated, obsolete, expired, or silently ignored on the"
                        + " running JDK: -XX:-ZGenerational on JDK 24-25 (obsolete; Generational ZGC runs anyway"
                        + " despite the explicit opt-out), -XX:+ZGenerational on JDK 23-25 (deprecated/obsolete no-op"
                        + " that fails JVM startup on JDK 26+ via JDK-8369983), -XX:MaxRAM on JDK 26 (deprecated) and"
                        + " JDK 27+ (removed and ignored), -XX:MaxRAMFraction/-XX:MinRAMFraction/-XX:InitialRAMFraction"
                        + " on JDK 24+ (expired and ignored), and -Djdk.tracePinnedThreads on JDK 24+ (removed by"
                        + " JEP 491; silently does nothing). Only recognized flag names are reported; raw argument"
                        + " values are never exposed.",
                "Remove obsolete or expired flags so startup scripts match effective JVM behavior: drop"
                        + " -XX:+/-ZGenerational before upgrading to JDK 26+, replace -XX:*RAMFraction and -XX:MaxRAM"
                        + " with -XX:MaxRAMPercentage/-XX:InitialRAMPercentage or explicit -Xmx/-Xms, and monitor JFR"
                        + " jdk.VirtualThreadPinned events instead of -Djdk.tracePinnedThreads on JDK 24+.",
                "https://openjdk.org/jeps/490"));
    }

    @Override
    MemoryEvaluation evaluateRule(MemoryContext context) {
        MemoryData memory = context.memory();
        int feature = memory.javaFeatureVersion();
        if (feature <= 0) {
            return skipped("Running Java feature version is unavailable.");
        }
        List<String> args = memory.inputArguments();
        if (args.isEmpty()) {
            return pass();
        }
        List<String> details = new ArrayList<>();

        Boolean zGenerational = memory.booleanJvmArgument("ZGenerational");
        if (Boolean.FALSE.equals(zGenerational)) {
            if (feature == 24 || feature == 25) {
                details.add("-XX:-ZGenerational is obsolete on JDK " + feature
                        + " (JEP 490): HotSpot logs an obsolete-option warning and silently runs Generational ZGC"
                        + " anyway despite the explicit opt-out (and fails JVM startup on JDK 26+ via JDK-8369983).");
            } else if (feature >= 26) {
                details.add("-XX:-ZGenerational was removed in JDK 26 (JDK-8369983) and is ignored on JDK " + feature
                        + " (fails JVM startup unless unrecognized VM options are ignored).");
            }
        } else if (Boolean.TRUE.equals(zGenerational)) {
            if (feature == 23) {
                details.add("-XX:+ZGenerational is a deprecated/redundant no-op on JDK 23 (Generational ZGC is"
                        + " already the default via JEP 474), becomes obsolete in JDK 24-25, and will fail JVM"
                        + " startup on JDK 26+ (JDK-8369983).");
            } else if (feature == 24 || feature == 25) {
                details.add("-XX:+ZGenerational is an obsolete no-op on JDK " + feature
                        + " (JEP 490) and will fail JVM startup on JDK 26+ (JDK-8369983).");
            } else if (feature >= 26) {
                details.add("-XX:+ZGenerational was removed in JDK 26 (JDK-8369983) and is ignored on JDK " + feature
                        + " (fails JVM startup unless unrecognized VM options are ignored).");
            }
        }

        if (hasExactOptionPrefix(args, "-XX:MaxRAM=")) {
            if (feature == 26) {
                details.add("-XX:MaxRAM is deprecated on JDK 26 and removed in JDK 27; replace it with"
                        + " -XX:MaxRAMPercentage/-XX:InitialRAMPercentage or explicit -Xmx/-Xms.");
            } else if (feature >= 27) {
                details.add("-XX:MaxRAM was removed in JDK 27 and is ignored by HotSpot on JDK " + feature
                        + "; use -XX:MaxRAMPercentage/-XX:InitialRAMPercentage or explicit -Xmx/-Xms instead.");
            }
        }

        if (feature >= 24) {
            if (hasExactOptionPrefix(args, "-XX:MaxRAMFraction=")) {
                details.add("-XX:MaxRAMFraction expired in JDK 24 and is ignored by HotSpot on JDK " + feature
                        + "; use -XX:MaxRAMPercentage instead.");
            }
            if (hasExactOptionPrefix(args, "-XX:MinRAMFraction=")) {
                details.add("-XX:MinRAMFraction expired in JDK 24 and is ignored by HotSpot on JDK " + feature
                        + "; use -XX:MinRAMPercentage (paired with -XX:MaxRAMPercentage) instead.");
            }
            if (hasExactOptionPrefix(args, "-XX:InitialRAMFraction=")) {
                details.add("-XX:InitialRAMFraction expired in JDK 24 and is ignored by HotSpot on JDK " + feature
                        + "; use -XX:InitialRAMPercentage or -Xms instead.");
            }
            if (hasTracePinnedThreadsProperty(args)) {
                details.add("-Djdk.tracePinnedThreads was removed in JDK 24 (JEP 491) and silently has no effect on"
                        + " JDK " + feature + "; record JFR jdk.VirtualThreadPinned events instead.");
            }
        }

        return violation(context, details);
    }

    static boolean hasExactOptionPrefix(List<String> inputArguments, String prefix) {
        for (String arg : inputArguments) {
            if (arg != null && arg.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasTracePinnedThreadsProperty(List<String> inputArguments) {
        for (String arg : inputArguments) {
            if ("-Djdk.tracePinnedThreads".equals(arg)
                    || (arg != null && arg.startsWith("-Djdk.tracePinnedThreads="))) {
                return true;
            }
        }
        return false;
    }
}
