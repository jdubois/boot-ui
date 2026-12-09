package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.KubernetesMemoryRecommendationDto;
import io.github.jdubois.bootui.core.dto.LiveMemoryReport;
import io.github.jdubois.bootui.core.dto.MemoryCalculationDto;
import io.github.jdubois.bootui.core.dto.MemoryPoolDto;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import io.github.jdubois.bootui.spi.MemoryRuntimeConfig;
import java.lang.management.*;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Supplier;

/**
 * Builds the live JVM memory report shared by the Live Memory and JVM Tuning panels.
 *
 * <p>JVM input arguments are read raw for sizing decisions but serialized only after the live
 * {@link ExposurePolicy} has been applied, so a secret passed as {@code -Dkey=value} never leaves the engine.</p>
 */
public class MemoryReportProvider {

    private static final long MEBIBYTE = 1024L * 1024L;

    private final MemoryCalculator calculator;
    private final ContainerMemoryLimitDetector containerMemoryLimitDetector;
    private final MemoryRuntimeConfig runtimeConfig;
    private final ExposurePolicy exposure;
    private final Supplier<List<String>> inputArgumentsSupplier;
    private final Supplier<MemoryUsage> heapUsageSupplier;
    private final Supplier<List<MemoryPoolMXBean>> memoryPoolsSupplier;
    private final Supplier<MemoryUsage> nonHeapUsageSupplier;

    public MemoryReportProvider() {
        this(new MemoryCalculator(), ContainerMemoryLimitDetector.standard(), MemoryRuntimeConfig.DEFAULTS);
    }

    public MemoryReportProvider(MemoryRuntimeConfig runtimeConfig) {
        this(new MemoryCalculator(), ContainerMemoryLimitDetector.standard(), runtimeConfig);
    }

    /**
     * @param exposure live policy re-read on every report to mask secret-bearing JVM input arguments
     */
    public MemoryReportProvider(MemoryRuntimeConfig runtimeConfig, ExposurePolicy exposure) {
        this(
                new MemoryCalculator(),
                ContainerMemoryLimitDetector.standard(),
                runtimeConfig,
                exposure,
                MemoryReportProvider::runtimeInputArguments);
    }

    MemoryReportProvider(MemoryCalculator calculator) {
        this(calculator, ContainerMemoryLimitDetector.standard(), MemoryRuntimeConfig.DEFAULTS);
    }

    MemoryReportProvider(MemoryCalculator calculator, ContainerMemoryLimitDetector containerMemoryLimitDetector) {
        this(calculator, containerMemoryLimitDetector, MemoryRuntimeConfig.DEFAULTS);
    }

    MemoryReportProvider(
            MemoryCalculator calculator,
            ContainerMemoryLimitDetector containerMemoryLimitDetector,
            MemoryRuntimeConfig runtimeConfig) {
        this(
                calculator,
                containerMemoryLimitDetector,
                runtimeConfig,
                JvmInputArgumentMasking.MASKED_BY_DEFAULT,
                MemoryReportProvider::runtimeInputArguments);
    }

    MemoryReportProvider(
            MemoryCalculator calculator,
            ContainerMemoryLimitDetector containerMemoryLimitDetector,
            MemoryRuntimeConfig runtimeConfig,
            ExposurePolicy exposure,
            Supplier<List<String>> inputArgumentsSupplier) {
        this(
                calculator,
                containerMemoryLimitDetector,
                runtimeConfig,
                exposure,
                inputArgumentsSupplier,
                () -> ManagementFactory.getMemoryMXBean().getHeapMemoryUsage());
    }

    MemoryReportProvider(
            MemoryCalculator calculator,
            ContainerMemoryLimitDetector containerMemoryLimitDetector,
            MemoryRuntimeConfig runtimeConfig,
            ExposurePolicy exposure,
            Supplier<List<String>> inputArgumentsSupplier,
            Supplier<MemoryUsage> heapUsageSupplier) {
        this(
                calculator,
                containerMemoryLimitDetector,
                runtimeConfig,
                exposure,
                inputArgumentsSupplier,
                heapUsageSupplier,
                ManagementFactory::getMemoryPoolMXBeans);
    }

    MemoryReportProvider(
            MemoryCalculator calculator,
            ContainerMemoryLimitDetector containerMemoryLimitDetector,
            MemoryRuntimeConfig runtimeConfig,
            ExposurePolicy exposure,
            Supplier<List<String>> inputArgumentsSupplier,
            Supplier<MemoryUsage> heapUsageSupplier,
            Supplier<List<MemoryPoolMXBean>> memoryPoolsSupplier) {
        this(
                calculator,
                containerMemoryLimitDetector,
                runtimeConfig,
                exposure,
                inputArgumentsSupplier,
                heapUsageSupplier,
                memoryPoolsSupplier,
                () -> ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage());
    }

    MemoryReportProvider(
            MemoryCalculator calculator,
            ContainerMemoryLimitDetector containerMemoryLimitDetector,
            MemoryRuntimeConfig runtimeConfig,
            ExposurePolicy exposure,
            Supplier<List<String>> inputArgumentsSupplier,
            Supplier<MemoryUsage> heapUsageSupplier,
            Supplier<List<MemoryPoolMXBean>> memoryPoolsSupplier,
            Supplier<MemoryUsage> nonHeapUsageSupplier) {
        this.calculator = calculator;
        this.containerMemoryLimitDetector = containerMemoryLimitDetector;
        this.runtimeConfig = runtimeConfig;
        this.exposure = exposure == null ? JvmInputArgumentMasking.MASKED_BY_DEFAULT : exposure;
        this.inputArgumentsSupplier = inputArgumentsSupplier;
        this.heapUsageSupplier = heapUsageSupplier;
        this.memoryPoolsSupplier = memoryPoolsSupplier;
        this.nonHeapUsageSupplier = nonHeapUsageSupplier;
    }

    private static List<String> runtimeInputArguments() {
        return ManagementFactory.getRuntimeMXBean().getInputArguments();
    }

    public LiveMemoryReport buildReport(
            Long totalMemoryMb,
            Integer threadCount,
            Integer headRoomPercent,
            Boolean kubernetesBurstableEnabled,
            Boolean kubernetesActuatorEnabled) {
        ClassLoadingMXBean classBean = ManagementFactory.getClassLoadingMXBean();
        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();

        MemoryUsage heapUsage = heapUsageSupplier.get();
        MemoryUsage nonHeapUsage = nonHeapUsageSupplier.get();

        MemoryPoolDto heap = toDto("Heap", heapUsage);
        MemoryPoolDto nonHeap = toDto("Non-Heap", nonHeapUsage);

        List<MemoryPoolDto> pools = new ArrayList<>();
        long observedMetaspaceCommittedBytes = -1;
        for (MemoryPoolMXBean pool : memoryPoolsSupplier.get()) {
            MemoryUsage usage = pool.getUsage();
            if (usage != null) {
                String name = pool.getName();
                pools.add(toDto(name, usage));
                if ("Metaspace".equals(name)) {
                    observedMetaspaceCommittedBytes = Math.max(observedMetaspaceCommittedBytes, usage.getCommitted());
                }
            }
        }

        List<String> inputArgs = inputArgumentsSupplier.get();
        if (inputArgs == null) {
            inputArgs = List.of();
        }

        int liveThreads = threadBean.getThreadCount();
        int liveClasses = classBean.getLoadedClassCount();
        ContainerMemoryLimitDetector.CgroupMemorySample containerMemory = containerMemoryLimitDetector.detect();
        OptionalLong detectedContainerMemoryLimit = containerMemory.limit();
        OptionalLong detectedContainerCurrentUsage = containerMemory.current();
        long directBufferMemoryUsedBytes = directBufferMemoryUsedBytes();
        boolean resolvedVirtualThreadsEnabled = resolveVirtualThreadsEnabled();
        boolean resolvedKubernetesBurstableEnabled = kubernetesBurstableEnabled != null && kubernetesBurstableEnabled;
        boolean resolvedKubernetesActuatorEnabled = resolveKubernetesActuatorEnabled(kubernetesActuatorEnabled);
        int defaultThreadCount = MemoryCalculator.defaultThreadCount(liveThreads);
        boolean defaultHostPlan = totalMemoryMb == null
                && detectedContainerMemoryLimit.isEmpty()
                && threadCount == null
                && headRoomPercent == null;
        long observedHeapUsedBytes = heapUsage.getUsed();
        long minimumRequestedHeapBytes =
                MemoryCalculator.minimumRequestedHeapBytes(observedHeapUsedBytes, defaultHostPlan);

        long resolvedTotalBytes = totalMemoryMb != null
                ? totalMemoryBytes(totalMemoryMb)
                : detectedContainerMemoryLimit.isPresent()
                        ? totalMemoryBytes(detectedContainerMemoryLimit.getAsLong() / MEBIBYTE)
                        : calculator.defaultTotalMemoryBytes(
                                heapUsage.getCommitted(),
                                nonHeapUsage.getCommitted(),
                                defaultThreadCount,
                                liveClasses,
                                directBufferMemoryUsedBytes,
                                MemoryCalculator.minimumRequestedHeapBytes(observedHeapUsedBytes, true),
                                observedMetaspaceCommittedBytes);
        int resolvedThreads = threadCount != null ? threadCount : defaultThreadCount;
        int resolvedHeadRoom =
                headRoomPercent != null ? headRoomPercent : MemoryKubernetesSizer.DEFAULT_HEADROOM_PERCENT;

        MemoryCalculationDto calculation = calculator.calculate(
                resolvedTotalBytes,
                resolvedThreads,
                liveClasses,
                resolvedHeadRoom,
                liveThreads,
                liveClasses,
                resolvedVirtualThreadsEnabled,
                runtimeConfig.virtualThreadsProperty(),
                directBufferMemoryUsedBytes,
                minimumRequestedHeapBytes,
                observedMetaspaceCommittedBytes);
        Long detectedContainerMemoryLimitBytes =
                detectedContainerMemoryLimit.isPresent() ? detectedContainerMemoryLimit.getAsLong() : null;
        Long detectedContainerCurrentUsageBytes =
                detectedContainerCurrentUsage.isPresent() ? detectedContainerCurrentUsage.getAsLong() : null;
        double maxRamPercentage = MemoryKubernetesSizer.heapPercentage(calculation);
        double initialRamPercentage = maxRamPercentage;
        String kubernetesJvmOptions =
                calculator.buildKubernetesJvmOptions(calculation, maxRamPercentage, initialRamPercentage);
        KubernetesMemoryRecommendationDto kubernetes = MemoryKubernetesSizer.recommend(
                calculation,
                heapUsage.getCommitted(),
                nonHeapUsage.getCommitted(),
                directBufferMemoryUsedBytes,
                nativeMemoryTrackingEnabled(inputArgs),
                detectedContainerMemoryLimitBytes,
                detectedContainerCurrentUsageBytes,
                maxRamPercentage,
                initialRamPercentage,
                kubernetesJvmOptions,
                resolvedKubernetesBurstableEnabled,
                resolvedKubernetesActuatorEnabled,
                runtimeConfig.healthProbeManifest(),
                observedMetaspaceCommittedBytes);

        return new LiveMemoryReport(
                heap,
                nonHeap,
                pools,
                JvmInputArgumentMasking.mask(inputArgs, exposure),
                calculation.jvmOptions(),
                calculation,
                kubernetes);
    }

    private long totalMemoryBytes(long requestedMebibytes) {
        long minimumMebibytes = MemoryCalculator.MIN_TOTAL_MEMORY_BYTES / MEBIBYTE;
        long maximumMebibytes = MemoryCalculator.MAX_TOTAL_MEMORY_BYTES / MEBIBYTE;
        long clampedMebibytes = Math.max(minimumMebibytes, Math.min(maximumMebibytes, requestedMebibytes));
        return clampedMebibytes * MEBIBYTE;
    }

    private boolean resolveVirtualThreadsEnabled() {
        return runtimeConfig.virtualThreadsEnabled();
    }

    private boolean resolveKubernetesActuatorEnabled(Boolean kubernetesActuatorEnabled) {
        if (kubernetesActuatorEnabled != null) {
            return kubernetesActuatorEnabled;
        }
        return runtimeConfig.kubernetesHealthProbesEnabled();
    }

    private MemoryPoolDto toDto(String name, MemoryUsage usage) {
        long used = usage.getUsed();
        long committed = usage.getCommitted();
        long max = usage.getMax();
        int pct = (max > 0) ? (int) (used * 100L / max) : (committed > 0 ? (int) (used * 100L / committed) : 0);
        return new MemoryPoolDto(name, used, committed, max, pct);
    }

    private long directBufferMemoryUsedBytes() {
        OptionalLong observed =
                observeDirectBufferMemoryUsedBytes(ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class));
        return observed.isPresent() ? observed.getAsLong() : 0L;
    }

    static OptionalLong observeDirectBufferMemoryUsedBytes(List<BufferPoolMXBean> bufferPools) {
        if (bufferPools == null || bufferPools.isEmpty()) {
            return OptionalLong.empty();
        }
        long usedBytes = 0L;
        boolean sawDirectPool = false;
        for (BufferPoolMXBean bufferPool : bufferPools) {
            if (bufferPool != null && "direct".equalsIgnoreCase(bufferPool.getName())) {
                long poolUsed = bufferPool.getMemoryUsed();
                if (poolUsed >= 0) {
                    sawDirectPool = true;
                    usedBytes = usedBytes > Long.MAX_VALUE - poolUsed ? Long.MAX_VALUE : usedBytes + poolUsed;
                }
            }
        }
        return sawDirectPool ? OptionalLong.of(usedBytes) : OptionalLong.empty();
    }

    private boolean nativeMemoryTrackingEnabled(List<String> inputArgs) {
        for (String inputArg : inputArgs) {
            if (inputArg != null && inputArg.startsWith("-XX:NativeMemoryTracking=") && !inputArg.endsWith("=off")) {
                return true;
            }
        }
        return false;
    }
}
