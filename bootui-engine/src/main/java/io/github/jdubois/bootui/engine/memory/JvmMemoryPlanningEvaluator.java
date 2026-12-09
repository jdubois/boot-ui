package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.JvmMemoryPlanningNotesDto;
import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import io.github.jdubois.bootui.core.dto.MemoryCalculationDto;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

/**
 * Produces {@link JvmMemoryPlanningNotesDto} by separating reserved, committed, used, and cgroup-charged memory
 * without double counting or substituting {@code 0} for unknown observations, and checking target memory budgets
 * against both fixed non-heap reservations and observed workload live-set headroom.
 */
public final class JvmMemoryPlanningEvaluator {

    private static final long MEBIBYTE = 1024L * 1024L;

    static final String INITIAL_MAX_HEAP_NOTE =
            "Setting -Xms equal to -Xmx commits the entire heap up front, eliminating heap-resize pauses at the cost"
                    + " of retaining resident memory when idle and preventing ZGC from uncommitting unused heap"
                    + " (-XX:+ZUncommit has no effect when -Xms equals -Xmx). In contrast, setting"
                    + " -XX:InitialRAMPercentage equal to -XX:MaxRAMPercentage sizes InitialHeapSize against"
                    + " JVM-visible RAM without setting MinHeapSize (-Xms), so collectors that support uncommit can"
                    + " shrink committed heap below the initial target unless -Xms or -XX:MinHeapSize constrains"
                    + " the minimum heap.";

    static final String METASPACE_CAP_NOTE =
            "A snapshot-derived -XX:MaxMetaspaceSize hard cap can trigger OutOfMemoryError: Metaspace later when lazy"
                    + " class loading, reflection/proxy generation, dynamic bytecode, or framework reloads allocate"
                    + " additional metadata. Prefer omitting a tight MaxMetaspaceSize cap unless bounding runaway"
                    + " classloader leaks, or size it only after full warmup and representative peak traffic.";

    static final String KUBERNETES_REQUESTS_VS_LIMITS_NOTE =
            "Kubernetes requests.memory governs scheduler placement and Pod QoS classification (Guaranteed QoS requires"
                    + " equal, non-zero CPU and memory requests and limits on every container in the Pod), while"
                    + " limits.memory is the kernel cgroup OOM-kill enforcement boundary. Never treat a local"
                    + " development memory snapshot as production peak demand.";

    private final MemoryCalculator calculator;

    public JvmMemoryPlanningEvaluator() {
        this(new MemoryCalculator());
    }

    JvmMemoryPlanningEvaluator(MemoryCalculator calculator) {
        this.calculator = calculator;
    }

    /** Lightweight memory observation inputs; negative values ({@code -1}) denote unavailable counters. */
    public record PlanningInputs(
            long heapInitBytes,
            long heapUsedBytes,
            long heapCommittedBytes,
            long heapMaxBytes,
            long metaspaceUsedBytes,
            long metaspaceCommittedBytes,
            long codeCacheCommittedBytes,
            OptionalLong directBufferUsedBytes,
            int loadedClasses,
            int livePlatformThreads,
            OptionalLong cgroupLimitBytes,
            OptionalLong cgroupCurrentBytes,
            MemoryContext.CgroupMemoryEvents cgroupEvents,
            List<String> rawInputArguments) {

        public PlanningInputs {
            directBufferUsedBytes = directBufferUsedBytes == null ? OptionalLong.empty() : directBufferUsedBytes;
            cgroupLimitBytes = cgroupLimitBytes == null ? OptionalLong.empty() : cgroupLimitBytes;
            cgroupCurrentBytes = cgroupCurrentBytes == null ? OptionalLong.empty() : cgroupCurrentBytes;
            rawInputArguments = rawInputArguments == null ? List.of() : List.copyOf(rawInputArguments);
        }

        public static PlanningInputs captureLive(ContainerMemoryLimitDetector cgroupDetector) {
            MemoryUsage heap = safeHeapUsage();
            long metaspaceUsed = -1L;
            long metaspaceCommitted = -1L;
            long codeCacheCommitted = -1L;
            try {
                for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
                    if (pool == null) {
                        continue;
                    }
                    MemoryUsage usage = pool.getUsage();
                    if (usage == null) {
                        continue;
                    }
                    String name = pool.getName();
                    if ("Metaspace".equals(name)) {
                        // HotSpot's named Metaspace pool already includes Compressed Class Space committed metadata.
                        metaspaceUsed = Math.max(metaspaceUsed, usage.getUsed());
                        metaspaceCommitted = Math.max(metaspaceCommitted, usage.getCommitted());
                    } else if (name != null) {
                        String lower = name.toLowerCase(Locale.ROOT);
                        if (lower.contains("codecache")
                                || lower.contains("code cache")
                                || lower.startsWith("codeheap")) {
                            if (usage.getCommitted() >= 0) {
                                codeCacheCommitted = codeCacheCommitted < 0
                                        ? usage.getCommitted()
                                        : saturatedAdd(codeCacheCommitted, usage.getCommitted());
                            }
                        }
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep unavailable (-1).
            }
            OptionalLong directUsed = OptionalLong.empty();
            try {
                directUsed = MemoryReportProvider.observeDirectBufferMemoryUsedBytes(
                        ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class));
            } catch (RuntimeException | LinkageError ignored) {
                // Keep empty.
            }
            int loadedClasses = -1;
            try {
                ClassLoadingMXBean classBean = ManagementFactory.getClassLoadingMXBean();
                loadedClasses = classBean.getLoadedClassCount();
            } catch (RuntimeException | LinkageError ignored) {
                // Keep unavailable.
            }
            int liveThreads = -1;
            try {
                ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
                liveThreads = threadBean.getThreadCount();
            } catch (RuntimeException | LinkageError ignored) {
                // Keep unavailable.
            }
            ContainerMemoryLimitDetector.CgroupMemorySample cgroup = cgroupDetector == null
                    ? ContainerMemoryLimitDetector.CgroupMemorySample.unavailable()
                    : cgroupDetector.detect();
            List<String> rawArgs = List.of();
            try {
                List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
                if (args != null) {
                    rawArgs = args;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep empty.
            }
            return new PlanningInputs(
                    heap != null ? heap.getInit() : -1L,
                    heap != null ? heap.getUsed() : -1L,
                    heap != null ? heap.getCommitted() : -1L,
                    heap != null ? heap.getMax() : -1L,
                    metaspaceUsed,
                    metaspaceCommitted,
                    codeCacheCommitted,
                    directUsed,
                    loadedClasses,
                    liveThreads,
                    cgroup.limit(),
                    cgroup.current(),
                    cgroup.events(),
                    rawArgs);
        }

        private static MemoryUsage safeHeapUsage() {
            try {
                return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
            } catch (RuntimeException | LinkageError ex) {
                return null;
            }
        }
    }

    public JvmMemoryPlanningNotesDto evaluate(
            PlanningInputs inputs, Long targetMemoryBudgetMb, JvmWorkloadEvidenceDto workload) {
        Long observedHeapUsed = nonNegativeOrNull(inputs.heapUsedBytes());
        Long observedHeapCommitted = nonNegativeOrNull(inputs.heapCommittedBytes());
        Long observedHeapMax = positiveOrNull(inputs.heapMaxBytes());
        Long observedMetaspaceUsed = nonNegativeOrNull(inputs.metaspaceUsedBytes());
        Long observedMetaspaceCommitted = nonNegativeOrNull(inputs.metaspaceCommittedBytes());
        Long observedCodeCacheCommitted = nonNegativeOrNull(inputs.codeCacheCommittedBytes());
        Long observedDirectUsed = inputs.directBufferUsedBytes().isPresent()
                ? inputs.directBufferUsedBytes().getAsLong()
                : null;
        Long cgroupLimit = inputs.cgroupLimitBytes().isPresent()
                ? inputs.cgroupLimitBytes().getAsLong()
                : null;
        Long cgroupCurrent = inputs.cgroupCurrentBytes().isPresent()
                ? inputs.cgroupCurrentBytes().getAsLong()
                : null;

        Long targetBudgetBytes = null;
        if (targetMemoryBudgetMb != null) {
            if (targetMemoryBudgetMb <= 0) {
                return infeasibleBeforePartition(
                        null,
                        "Target memory budget ("
                                + targetMemoryBudgetMb
                                + " MiB) must be positive; specify at least 128 MiB.",
                        observedHeapUsed,
                        observedHeapCommitted,
                        observedHeapMax,
                        observedMetaspaceUsed,
                        observedMetaspaceCommitted,
                        observedCodeCacheCommitted,
                        observedDirectUsed,
                        cgroupLimit,
                        cgroupCurrent,
                        inputs,
                        workload);
            }
            targetBudgetBytes = Math.min(Long.MAX_VALUE / MEBIBYTE, targetMemoryBudgetMb) * MEBIBYTE;
        } else if (cgroupLimit != null) {
            targetBudgetBytes = (cgroupLimit / MEBIBYTE) * MEBIBYTE;
        }

        int liveThreads = Math.max(0, inputs.livePlatformThreads());
        int modeledThreads = MemoryCalculator.defaultThreadCount(liveThreads);
        int modeledClasses = Math.max(0, inputs.loadedClasses());
        long directForModel = observedDirectUsed != null ? observedDirectUsed : 0L;

        // Compute fixed non-heap reservations using a synthetic max budget when no target budget was stated so
        // modeledReservedBytes is always transparent without inventing a target budget.
        MemoryCalculationDto reservationProbe = calculator.calculate(
                MemoryCalculator.MAX_TOTAL_MEMORY_BYTES,
                modeledThreads,
                modeledClasses,
                MemoryKubernetesSizer.DEFAULT_HEADROOM_PERCENT,
                liveThreads,
                modeledClasses,
                false,
                null,
                directForModel,
                MemoryCalculator.MIN_REQUESTED_HEAP_BYTES,
                inputs.metaspaceCommittedBytes());
        Long modeledReservedBytes = reservationProbe.fixedRegionsBytes();

        List<String> accountingNotes = buildAccountingNotes(
                observedMetaspaceCommitted, observedDirectUsed, cgroupCurrent, inputs.rawInputArguments());
        List<String> warnings = buildWarnings(inputs, workload, targetBudgetBytes, cgroupLimit);

        boolean collectorConcurrent = workload != null
                && ("ZGC".equals(workload.collectorFamily()) || "SHENANDOAH".equals(workload.collectorFamily()));
        Long liveSetBytes = workload != null ? workload.liveSetEstimateBytes() : null;
        boolean hasLiveSet = liveSetBytes != null && liveSetBytes > 0;
        long stalls = workload != null ? workload.allocationStallCount() : 0L;

        // Collector headroom factor over observed post-reclaiming-GC live set:
        // concurrent collectors need extra allocation runway while marking/relocating concurrently.
        double minHeadroomFactor = collectorConcurrent ? 2.0 : 1.5;
        if (stalls > 0) {
            minHeadroomFactor += 0.5;
        }

        Long evidenceMinHeapBytes = null;
        if (hasLiveSet) {
            // Never inflate post-GC live-set demand with instantaneous uncollected host heapUsed.
            long scaled = saturatedMultiply(liveSetBytes, minHeadroomFactor);
            evidenceMinHeapBytes = roundUpMiB(Math.max(MemoryCalculator.MIN_REQUESTED_HEAP_BYTES, scaled));
        } else if (observedHeapUsed != null && observedHeapUsed > 0) {
            long snapshotBound = saturatedMultiply(observedHeapUsed, 1.25);
            evidenceMinHeapBytes = roundUpMiB(Math.max(MemoryCalculator.MIN_REQUESTED_HEAP_BYTES, snapshotBound));
        }

        boolean budgetFeasible = true;
        String infeasibilityReason = null;
        Long recommendedMinHeapBytes = evidenceMinHeapBytes;
        Long recommendedMaxHeapBytes = null;
        String heapRangeBasis;

        if (liveThreads > MemoryCalculator.MAX_THREAD_COUNT) {
            warnings.add(String.format(
                    Locale.ROOT,
                    "Observed live platform thread count (%d) exceeds the calculator's %d-thread stack modeling cap;"
                            + " native stack memory above %d MiB is not included in modeledReservedBytes.",
                    liveThreads,
                    MemoryCalculator.MAX_THREAD_COUNT,
                    MemoryCalculator.MAX_THREAD_COUNT));
            if (targetBudgetBytes != null) {
                long uncappedStacks = (long) liveThreads * MemoryCalculator.STACK_BYTES_PER_THREAD;
                long headroomBytes = targetBudgetBytes * MemoryKubernetesSizer.DEFAULT_HEADROOM_PERCENT / 100;
                if (uncappedStacks + headroomBytes >= targetBudgetBytes) {
                    budgetFeasible = false;
                    infeasibilityReason = String.format(
                            Locale.ROOT,
                            "Infeasible memory budget: %d live platform threads alone reserve %d MiB of 1 MiB stacks,"
                                    + " leaving no heap budget inside %d MiB.",
                            liveThreads,
                            liveThreads,
                            bytesToMiBCeil(targetBudgetBytes));
                }
            }
        }

        if (budgetFeasible && targetBudgetBytes != null) {
            if (targetBudgetBytes > MemoryCalculator.MAX_TOTAL_MEMORY_BYTES) {
                warnings.add(String.format(
                        Locale.ROOT,
                        "Requested memory budget (%d MiB) exceeds the calculator's 65536 MiB modeling ceiling; upper"
                                + " heap partition bounds are capped at the 64 GiB model limit.",
                        bytesToMiBCeil(targetBudgetBytes)));
            }
            if (targetBudgetBytes < MemoryCalculator.MIN_TOTAL_MEMORY_BYTES) {
                budgetFeasible = false;
                infeasibilityReason = String.format(
                        Locale.ROOT,
                        "Target budget (%d MiB) is below BootUI's minimum modeled JVM process budget (128 MiB) once"
                                + " code cache, thread stacks, metaspace, and headroom are accounted for.",
                        bytesToMiBCeil(targetBudgetBytes));
                recommendedMinHeapBytes = evidenceMinHeapBytes;
            } else {
                MemoryCalculationDto calc = calculator.calculate(
                        targetBudgetBytes,
                        modeledThreads,
                        modeledClasses,
                        MemoryKubernetesSizer.DEFAULT_HEADROOM_PERCENT,
                        liveThreads,
                        modeledClasses,
                        false,
                        null,
                        directForModel,
                        MemoryCalculator.MIN_REQUESTED_HEAP_BYTES,
                        inputs.metaspaceCommittedBytes());
                if (!calc.valid()) {
                    long observedNonHeap = ((long) liveThreads * MemoryCalculator.STACK_BYTES_PER_THREAD)
                            + (observedMetaspaceCommitted != null ? observedMetaspaceCommitted : 48L * MEBIBYTE)
                            + (observedCodeCacheCommitted != null ? observedCodeCacheCommitted : 32L * MEBIBYTE)
                            + directForModel;
                    long observedFloorWithMinHeap = observedNonHeap + MemoryCalculator.MIN_REQUESTED_HEAP_BYTES;
                    boolean runningCgroupFitsObserved = targetMemoryBudgetMb == null
                            && cgroupLimit != null
                            && observedFloorWithMinHeap <= targetBudgetBytes
                            && (cgroupCurrent == null || cgroupCurrent <= targetBudgetBytes)
                            && (!hasLiveSet
                                    || evidenceMinHeapBytes == null
                                    || observedNonHeap + evidenceMinHeapBytes <= targetBudgetBytes);
                    if (runningCgroupFitsObserved) {
                        warnings.add(String.format(
                                Locale.ROOT,
                                "Detected container memory limit (%d MiB) is tighter than HotSpot's default 240 MiB"
                                        + " code-cache and 250-thread stack reservation model (%s); cap"
                                        + " -XX:ReservedCodeCacheSize, thread pool sizes, and -XX:MaxMetaspaceSize"
                                        + " explicitly in small containers.",
                                bytesToMiBCeil(targetBudgetBytes),
                                calc.error()));
                    } else {
                        budgetFeasible = false;
                        infeasibilityReason = calc.error();
                    }
                } else {
                    long maxHeapInBudget = floorMiB(calc.heapBytes());
                    if (hasLiveSet && evidenceMinHeapBytes != null && evidenceMinHeapBytes > maxHeapInBudget) {
                        budgetFeasible = false;
                        infeasibilityReason = String.format(
                                Locale.ROOT,
                                "Infeasible memory budget: observed post-GC live set (%d MiB) with %.1fx collector"
                                        + " headroom requires at least %d MiB of heap, but the %d MiB budget leaves at"
                                        + " most %d MiB after %d MiB of non-heap reservations and 10%% headroom.",
                                bytesToMiBCeil(liveSetBytes),
                                minHeadroomFactor,
                                bytesToMiBCeil(evidenceMinHeapBytes),
                                bytesToMiBCeil(Math.min(targetBudgetBytes, MemoryCalculator.MAX_TOTAL_MEMORY_BYTES)),
                                bytesToMiBCeil(maxHeapInBudget),
                                bytesToMiBCeil(modeledReservedBytes));
                    } else {
                        recommendedMaxHeapBytes = maxHeapInBudget;
                        if (hasLiveSet && observedHeapUsed != null && observedHeapUsed > recommendedMaxHeapBytes) {
                            warnings.add(String.format(
                                    Locale.ROOT,
                                    "Current uncollected heap usage (%d MiB) exceeds the target budget's %d MiB heap"
                                            + " ceiling, although the observed post-GC live set (%d MiB) fits; expect"
                                            + " more frequent young collections at the smaller ceiling.",
                                    bytesToMiBCeil(observedHeapUsed),
                                    bytesToMiBCeil(recommendedMaxHeapBytes),
                                    bytesToMiBCeil(liveSetBytes)));
                        } else if (!hasLiveSet
                                && recommendedMinHeapBytes != null
                                && recommendedMinHeapBytes > recommendedMaxHeapBytes) {
                            long observedFloor = roundUpMiB(Math.max(
                                    MemoryCalculator.MIN_REQUESTED_HEAP_BYTES,
                                    observedHeapUsed != null ? observedHeapUsed : 0L));
                            if (observedFloor <= recommendedMaxHeapBytes) {
                                recommendedMinHeapBytes = observedFloor;
                                warnings.add("Available heap ceiling within the target budget leaves less than a 25%"
                                        + " margin above current heap used; exercise peak load before deploying.");
                            } else {
                                // Current uncollected heap exceeds target ceiling, and no reclaiming GC has established
                                // whether live set would fit: report uncertainty rather than false infeasibility.
                                recommendedMinHeapBytes = null;
                                warnings.add(String.format(
                                        Locale.ROOT,
                                        "Current uncollected heap usage (%d MiB) exceeds the target budget's %d MiB"
                                                + " heap partition, and no reclaiming GC has measured the true live set"
                                                + " yet; lower heap bound is omitted until a major/old-gen GC occurs.",
                                        bytesToMiBCeil(observedFloor),
                                        bytesToMiBCeil(recommendedMaxHeapBytes)));
                            }
                        }
                    }
                }
            }
        }

        if (!budgetFeasible) {
            warnings.add(infeasibilityReason);
            heapRangeBasis = "No upper heap bound is emitted because the target memory budget cannot fit non-heap"
                    + " reservations, headroom, and required heap.";
        } else if (hasLiveSet && recommendedMinHeapBytes != null) {
            heapRangeBasis = String.format(
                    Locale.ROOT,
                    "Lower starting bound (%d MiB) applies %.1fx %s headroom to observed post-reclaiming-GC occupancy"
                            + " (%d MiB)%s.",
                    bytesToMiBCeil(recommendedMinHeapBytes),
                    minHeadroomFactor,
                    collectorConcurrent ? "concurrent-collector" : "generational-collector",
                    bytesToMiBCeil(liveSetBytes),
                    recommendedMaxHeapBytes != null
                            ? String.format(
                                    Locale.ROOT,
                                    "; upper bound (%d MiB) is the budget partition ceiling after %d MiB of non-heap"
                                            + " reservations and 10%% headroom",
                                    bytesToMiBCeil(recommendedMaxHeapBytes),
                                    bytesToMiBCeil(modeledReservedBytes))
                            : " (no target memory budget or cgroup limit was supplied for an upper bound)");
        } else if (recommendedMinHeapBytes != null) {
            heapRangeBasis = "No old-generation or major-cycle reclaiming GC was observed in steady state; young-GC"
                    + " occupancy and raw heap-used snapshots include transient objects and cannot establish a complete"
                    + " live set. Lower bound uses observed heap used + 25% as a conservative floor only"
                    + (recommendedMaxHeapBytes != null
                            ? String.format(
                                    Locale.ROOT,
                                    ", bounded above at %d MiB by the target budget partition.",
                                    bytesToMiBCeil(recommendedMaxHeapBytes))
                            : "; supply memoryBudgetMb or run inside a memory-limited cgroup to bound the upper end.");
        } else if (recommendedMaxHeapBytes != null) {
            heapRangeBasis = String.format(
                    Locale.ROOT,
                    "Upper bound (%d MiB) is the budget partition ceiling after %d MiB of non-heap reservations and"
                            + " 10%% headroom; lower bound is undetermined because no reclaiming GC has measured the"
                            + " live set.",
                    bytesToMiBCeil(recommendedMaxHeapBytes),
                    bytesToMiBCeil(modeledReservedBytes));
        } else {
            heapRangeBasis = "Heap usage and post-GC occupancy are unavailable on this runtime, so no heap bounds are"
                    + " inferred.";
        }

        return new JvmMemoryPlanningNotesDto(
                budgetFeasible,
                infeasibilityReason,
                targetBudgetBytes,
                modeledReservedBytes,
                observedHeapUsed,
                observedHeapCommitted,
                observedHeapMax,
                observedMetaspaceUsed,
                observedMetaspaceCommitted,
                observedCodeCacheCommitted,
                observedDirectUsed,
                cgroupLimit,
                cgroupCurrent,
                recommendedMinHeapBytes,
                recommendedMaxHeapBytes,
                heapRangeBasis,
                INITIAL_MAX_HEAP_NOTE,
                METASPACE_CAP_NOTE,
                KUBERNETES_REQUESTS_VS_LIMITS_NOTE,
                accountingNotes,
                warnings);
    }

    private JvmMemoryPlanningNotesDto infeasibleBeforePartition(
            Long requestedBudgetBytes,
            String reason,
            Long observedHeapUsed,
            Long observedHeapCommitted,
            Long observedHeapMax,
            Long observedMetaspaceUsed,
            Long observedMetaspaceCommitted,
            Long observedCodeCacheCommitted,
            Long observedDirectUsed,
            Long cgroupLimit,
            Long cgroupCurrent,
            PlanningInputs inputs,
            JvmWorkloadEvidenceDto workload) {
        List<String> accountingNotes = buildAccountingNotes(
                observedMetaspaceCommitted, observedDirectUsed, cgroupCurrent, inputs.rawInputArguments());
        List<String> warnings = new ArrayList<>(buildWarnings(inputs, workload, requestedBudgetBytes, cgroupLimit));
        warnings.add(0, reason);
        return new JvmMemoryPlanningNotesDto(
                false,
                reason,
                requestedBudgetBytes,
                null,
                observedHeapUsed,
                observedHeapCommitted,
                observedHeapMax,
                observedMetaspaceUsed,
                observedMetaspaceCommitted,
                observedCodeCacheCommitted,
                observedDirectUsed,
                cgroupLimit,
                cgroupCurrent,
                null,
                null,
                "Target memory budget is invalid, so no heap range was calculated.",
                INITIAL_MAX_HEAP_NOTE,
                METASPACE_CAP_NOTE,
                KUBERNETES_REQUESTS_VS_LIMITS_NOTE,
                accountingNotes,
                warnings);
    }

    private static List<String> buildAccountingNotes(
            Long observedMetaspaceCommitted,
            Long observedDirectUsed,
            Long cgroupCurrent,
            List<String> rawInputArguments) {
        List<String> notes = new ArrayList<>();
        notes.add("Reserved address space (for example ReservedCodeCacheSize and virtual thread-stack reservations),"
                + " JVM committed memory, JVM used memory, and cgroup memory.current are distinct quantities and are"
                + " never added together across overlapping categories.");
        notes.add(
                observedMetaspaceCommitted != null
                        ? "HotSpot's named Metaspace pool already includes Compressed Class Space committed metadata;"
                                + " Compressed Class Space is not counted a second time."
                        : "Named Metaspace pool commitment is unavailable on this runtime; unknown metadata usage is kept null"
                                + " rather than reported as zero.");
        if (observedDirectUsed == null) {
            notes.add("Direct NIO buffer pool metrics are unavailable on this runtime and remain null rather than"
                    + " defaulting to zero.");
        } else {
            notes.add("Observed java.nio direct-buffer memory excludes Netty unsafe/native arenas, JNI libraries,"
                    + " GC/JIT structures, and kernel buffers.");
        }
        if (cgroupCurrent != null) {
            notes.add("cgroup memory.current reflects kernel-charged container memory (including resident anonymous"
                    + " pages and eligible page cache), which is not interchangeable with JVM committed pools.");
        }
        boolean nmtEnabled = rawInputArguments.stream()
                .anyMatch(arg -> arg != null && arg.startsWith("-XX:NativeMemoryTracking=") && !arg.endsWith("=off"));
        notes.add(
                nmtEnabled
                        ? "Native Memory Tracking (-XX:NativeMemoryTracking) is enabled at startup, but BootUI does not"
                                + " invoke jcmd VM.native_memory on passive reads and NMT still excludes third-party JNI/libc"
                                + " allocations."
                        : "Native Memory Tracking is off by default, requires a startup flag (-XX:NativeMemoryTracking=summary),"
                                + " carries runtime overhead, and does not track non-JVM native libraries.");
        return notes;
    }

    private static List<String> buildWarnings(
            PlanningInputs inputs, JvmWorkloadEvidenceDto workload, Long targetBudgetBytes, Long cgroupLimit) {
        List<String> warnings = new ArrayList<>();
        String collectorFamily = workload != null ? workload.collectorFamily() : null;
        boolean explicitEqualXmsXmx = hasEqualFixedXmsXmx(inputs.rawInputArguments())
                || (inputs.heapInitBytes() > 0
                        && inputs.heapMaxBytes() > 0
                        && inputs.heapInitBytes() == inputs.heapMaxBytes()
                        && inputs.rawInputArguments().stream().anyMatch(arg -> arg != null && arg.startsWith("-Xms")));
        if ("ZGC".equals(collectorFamily) && explicitEqualXmsXmx) {
            warnings.add("ZGC is running with -Xms equal to -Xmx, which prevents ZGC from uncommitting unused heap"
                    + " memory back to the OS (-XX:+ZUncommit cannot shrink below -Xms). Lower or omit -Xms when"
                    + " elastic memory footprint matters.");
        }
        boolean explicitMaxMetaspace = inputs.rawInputArguments().stream()
                .anyMatch(arg -> arg != null && arg.startsWith("-XX:MaxMetaspaceSize="));
        if (explicitMaxMetaspace) {
            warnings.add("An explicit -XX:MaxMetaspaceSize cap is active on this JVM; verify headroom after full"
                    + " warmup and lazy class loading so metadata growth cannot trigger OutOfMemoryError: Metaspace.");
        }
        if (inputs.cgroupEvents() != null) {
            Long oomKill = inputs.cgroupEvents().oomKill();
            Long oom = inputs.cgroupEvents().oom();
            Long high = inputs.cgroupEvents().high();
            if ((oomKill != null && oomKill > 0) || (oom != null && oom > 0)) {
                warnings.add("Container cgroup memory.events recorded OOM events (oom="
                        + (oom != null ? oom : 0)
                        + ", oom_kill="
                        + (oomKill != null ? oomKill : 0)
                        + "); either non-heap/native demand or heap ceiling is exceeding the container limit.");
            } else if (high != null && high > 0) {
                warnings.add("Container cgroup memory.events recorded memory.high throttling ("
                        + high
                        + " events); process memory approached the cgroup high watermark.");
            }
        }
        if (targetBudgetBytes != null && cgroupLimit != null && targetBudgetBytes > cgroupLimit) {
            warnings.add(String.format(
                    Locale.ROOT,
                    "Requested memory budget (%d MiB) exceeds the detected container cgroup limit (%d MiB).",
                    bytesToMiBCeil(targetBudgetBytes),
                    bytesToMiBCeil(cgroupLimit)));
        }
        return warnings;
    }

    static boolean hasEqualFixedXmsXmx(List<String> rawArgs) {
        String minHeap = null;
        String maxHeap = null;
        for (String arg : rawArgs) {
            if (arg == null) {
                continue;
            }
            if (arg.startsWith("-Xms") && arg.length() > 4) {
                minHeap = arg.substring(4).trim().toLowerCase(Locale.ROOT);
            } else if (arg.startsWith("-Xmx") && arg.length() > 4) {
                maxHeap = arg.substring(4).trim().toLowerCase(Locale.ROOT);
            } else if (arg.startsWith("-XX:MinHeapSize=")) {
                minHeap = arg.substring("-XX:MinHeapSize=".length()).trim().toLowerCase(Locale.ROOT);
            } else if (arg.startsWith("-XX:MaxHeapSize=")) {
                maxHeap = arg.substring("-XX:MaxHeapSize=".length()).trim().toLowerCase(Locale.ROOT);
            }
        }
        return minHeap != null && minHeap.equals(maxHeap);
    }

    private static Long nonNegativeOrNull(long value) {
        return value >= 0 ? value : null;
    }

    private static Long positiveOrNull(long value) {
        return value > 0 ? value : null;
    }

    private static long saturatedAdd(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static long saturatedMultiply(long bytes, double factor) {
        double product = bytes * factor;
        if (product >= Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.max(0L, (long) Math.ceil(product));
    }

    private static long roundUpMiB(long bytes) {
        if (bytes <= 0) {
            return MEBIBYTE;
        }
        long rem = bytes % MEBIBYTE;
        return rem == 0 ? bytes : saturatedAdd(bytes, MEBIBYTE - rem);
    }

    private static long floorMiB(long bytes) {
        return Math.max(0L, (bytes / MEBIBYTE) * MEBIBYTE);
    }

    private static long bytesToMiBCeil(long bytes) {
        return bytes <= 0 ? 0L : (bytes - 1L) / MEBIBYTE + 1L;
    }
}
