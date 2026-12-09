package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.KubernetesMemoryRecommendationDto;
import io.github.jdubois.bootui.core.dto.MemoryCalculationDto;
import io.github.jdubois.bootui.spi.HealthProbeManifest;
import java.util.ArrayList;
import java.util.List;

final class MemoryKubernetesSizer {

    static final int DEFAULT_HEADROOM_PERCENT = 10;

    private static final long MB = 1024L * 1024L;
    private static final long MIN_BURSTABLE_REQUEST_BYTES = 128L * MB;
    private static final long REQUEST_GRANULARITY_BYTES = 64L * MB;
    private static final long MIN_SNAPSHOT_MARGIN_BYTES = 64L * MB;
    private static final double SNAPSHOT_MARGIN_FACTOR = 0.15;

    private MemoryKubernetesSizer() {}

    static KubernetesMemoryRecommendationDto recommend(
            MemoryCalculationDto calculation,
            long heapCommittedBytes,
            long nonHeapCommittedBytes,
            long directBufferMemoryUsedBytes,
            boolean nativeMemoryTrackingEnabled,
            Long detectedContainerLimitBytes,
            Long detectedContainerCurrentUsageBytes,
            double maxRamPercentage,
            double initialRamPercentage,
            String javaToolOptions,
            boolean burstableEnabled,
            boolean healthProbesEnabled,
            HealthProbeManifest healthProbeManifest) {
        return recommend(
                calculation,
                heapCommittedBytes,
                nonHeapCommittedBytes,
                directBufferMemoryUsedBytes,
                nativeMemoryTrackingEnabled,
                detectedContainerLimitBytes,
                detectedContainerCurrentUsageBytes,
                maxRamPercentage,
                initialRamPercentage,
                javaToolOptions,
                burstableEnabled,
                healthProbesEnabled,
                healthProbeManifest,
                -1);
    }

    static KubernetesMemoryRecommendationDto recommend(
            MemoryCalculationDto calculation,
            long heapCommittedBytes,
            long nonHeapCommittedBytes,
            long directBufferMemoryUsedBytes,
            boolean nativeMemoryTrackingEnabled,
            Long detectedContainerLimitBytes,
            Long detectedContainerCurrentUsageBytes,
            double maxRamPercentage,
            double initialRamPercentage,
            String javaToolOptions,
            boolean burstableEnabled,
            boolean healthProbesEnabled,
            HealthProbeManifest healthProbeManifest,
            long observedMetaspaceCommittedBytes) {

        long currentSnapshotBytes = estimateCurrentSnapshotBytes(
                heapCommittedBytes,
                nonHeapCommittedBytes,
                directBufferMemoryUsedBytes,
                detectedContainerCurrentUsageBytes);
        String detectedContainerLimitMemory =
                detectedContainerLimitBytes == null ? null : formatMi(detectedContainerLimitBytes);
        long limitBytes = calculation.totalMemoryBytes();
        long modeledHeapAndNonHeapBytes =
                saturatedAdd(nonNegative(calculation.heapBytes()), nonNegative(nonHeapCommittedBytes));

        if (!calculation.valid() || (burstableEnabled && modeledHeapAndNonHeapBytes > limitBytes)) {
            List<String> warnings = new ArrayList<>();
            warnings.add(
                    calculation.valid()
                            ? "Insufficient Kubernetes memory budget: the modeled heap plus observed non-heap commitment exceeds the selected memory limit. Review modeled headroom and reservations, or disable Burstable to keep equal memory request and limit."
                            : calculation.error());
            return new KubernetesMemoryRecommendationDto(
                    0,
                    calculation.totalMemoryBytes(),
                    0,
                    currentSnapshotBytes,
                    detectedContainerLimitBytes,
                    "",
                    formatMi(calculation.totalMemoryBytes()),
                    "",
                    formatMi(currentSnapshotBytes),
                    detectedContainerLimitMemory,
                    "Unavailable",
                    "Low",
                    List.copyOf(warnings),
                    "",
                    0,
                    0,
                    "",
                    burstableEnabled,
                    healthProbesEnabled);
        }

        long burstableRequestBytes =
                estimateBurstableRequestBytes(limitBytes, currentSnapshotBytes, modeledHeapAndNonHeapBytes);
        long requestBytes = burstableEnabled ? burstableRequestBytes : limitBytes;
        List<String> warnings = buildWarnings(
                calculation,
                nativeMemoryTrackingEnabled,
                detectedContainerLimitBytes,
                detectedContainerCurrentUsageBytes,
                burstableRequestBytes,
                limitBytes,
                burstableEnabled,
                healthProbesEnabled,
                healthProbeManifest,
                observedMetaspaceCommittedBytes);
        String confidence = confidence(calculation, detectedContainerLimitBytes, detectedContainerCurrentUsageBytes);
        String qosClass = requestBytes < limitBytes ? "Burstable" : "Depends on CPU";
        String yaml = buildYaml(
                formatMi(requestBytes),
                formatMi(limitBytes),
                javaToolOptions,
                healthProbesEnabled,
                healthProbeManifest);

        return new KubernetesMemoryRecommendationDto(
                requestBytes,
                limitBytes,
                burstableRequestBytes,
                currentSnapshotBytes,
                detectedContainerLimitBytes,
                formatMi(requestBytes),
                formatMi(limitBytes),
                formatMi(burstableRequestBytes),
                formatMi(currentSnapshotBytes),
                detectedContainerLimitMemory,
                qosClass,
                confidence,
                List.copyOf(warnings),
                yaml,
                maxRamPercentage,
                initialRamPercentage,
                javaToolOptions,
                burstableEnabled,
                healthProbesEnabled);
    }

    static double heapPercentage(MemoryCalculationDto calculation) {
        if (!calculation.valid() || calculation.totalMemoryBytes() <= 0) {
            return 0;
        }
        return MemoryCalculator.heapPercentageThousandths(calculation.heapBytes(), calculation.totalMemoryBytes())
                / 1000.0;
    }

    private static long estimateCurrentSnapshotBytes(
            long heapCommittedBytes,
            long nonHeapCommittedBytes,
            long directBufferMemoryUsedBytes,
            Long detectedContainerCurrentUsageBytes) {

        if (detectedContainerCurrentUsageBytes != null) {
            return nonNegative(detectedContainerCurrentUsageBytes);
        }
        long committedPools = saturatedAdd(nonNegative(heapCommittedBytes), nonNegative(nonHeapCommittedBytes));
        return saturatedAdd(committedPools, nonNegative(directBufferMemoryUsedBytes));
    }

    private static long estimateBurstableRequestBytes(
            long limitBytes, long currentSnapshotBytes, long modeledHeapAndNonHeapBytes) {
        long marginBytes =
                Math.max(MIN_SNAPSHOT_MARGIN_BYTES, Math.round(currentSnapshotBytes * SNAPSHOT_MARGIN_FACTOR));
        long snapshotWithMargin = currentSnapshotBytes > Long.MAX_VALUE - marginBytes
                ? Long.MAX_VALUE
                : currentSnapshotBytes + marginBytes;
        long requestWithFloor =
                Math.max(Math.max(MIN_BURSTABLE_REQUEST_BYTES, snapshotWithMargin), modeledHeapAndNonHeapBytes);
        if (requestWithFloor >= limitBytes) {
            return limitBytes;
        }
        long rounded = roundUpTo(requestWithFloor);
        return Math.min(limitBytes, rounded);
    }

    private static List<String> buildWarnings(
            MemoryCalculationDto calculation,
            boolean nativeMemoryTrackingEnabled,
            Long detectedContainerLimitBytes,
            Long detectedContainerCurrentUsageBytes,
            long burstableRequestBytes,
            long limitBytes,
            boolean burstableEnabled,
            boolean healthProbesEnabled,
            HealthProbeManifest healthProbeManifest,
            long observedMetaspaceCommittedBytes) {

        List<String> warnings = new ArrayList<>();
        boolean memoryRequestBelowLimit = burstableEnabled && burstableRequestBytes < limitBytes;
        if (memoryRequestBelowLimit) {
            warnings.add(
                    "Because requests.memory is below limits.memory, this container prevents the Pod from receiving Guaranteed QoS.");
        } else {
            warnings.add(
                    "Memory request equals memory limit. Kubernetes Guaranteed QoS additionally requires equal, non-zero CPU request and limit for every container in the Pod.");
            if (burstableEnabled) {
                warnings.add(
                        "Burstable mode did not lower requests.memory because the snapshot margin or modeled-heap/non-heap floor reaches the selected limit.");
            }
        }
        if (burstableEnabled) {
            warnings.add(
                    "Burstable sizing keeps the current snapshot plus the larger of 15% and 64 MiB, floored at the modeled heap plus observed non-heap committed. The modeled heap also covers the downward-rounded InitialRAMPercentage target against the selected limit. These are starting bounds, not effective aligned heap or peak demand.");
        }
        if (!healthProbesEnabled) {
            warnings.add(healthProbeManifest.probesOmittedWarning());
        } else {
            warnings.add(
                    "Health probes use the framework's default paths and the named container port \"http\"; verify both against custom application or management-server settings.");
        }
        if (healthProbeManifest.deploymentWarning() != null) {
            warnings.add(healthProbeManifest.deploymentWarning());
        }
        warnings.add(
                "Kubernetes requests.memory drives scheduler placement and Pod QoS (Guaranteed QoS requires equal, non-zero CPU and memory requests and limits on every container), whereas limits.memory is the kernel cgroup OOM-kill enforcement boundary; a local runtime snapshot does not represent production peak demand.");
        warnings.add(
                "JAVA_TOOL_OPTIONS uses MaxRAMPercentage, MinRAMPercentage, and InitialRAMPercentage against JVM-visible RAM, not the memory request. The percentages assume the selected memory limit: recalculate and replace the snippet whenever that limit changes. Setting InitialRAMPercentage equal to MaxRAMPercentage sizes InitialHeapSize without setting MinHeapSize (-Xms), whereas fixed host -Xms equal to -Xmx commits the full heap and prevents ZGC heap uncommit; verify container support and existing -Xmx, -Xms, or RAM-sizing overrides.");
        warnings.add(
                "Image launchers such as Paketo Java buildpacks' memory calculator and Red Hat UBI OpenJDK run-java.sh can add heap flags. Review the final merged JVM command and environment; using Spring Boot or Quarkus alone does not imply either launcher.");
        warnings.add(
                "Generated heap values are requests: collector and platform alignment can raise the effective heap. Model validity checks generic flag constraints, not JVM startup or workload sufficiency; verify effective settings on the target JVM.");
        warnings.add(
                "Fixed metaspace, code-cache, and stack settings do not cap total process memory. Unmodeled native allocations and container charges can exceed selected headroom; validate after warmup and under representative peak load.");
        warnings.add(
                observedMetaspaceCommittedBytes >= 0
                        ? "Metaspace reserves the larger of the class-count model and current Metaspace committed plus 25%, rounded up to MiB. This starting allowance is not peak demand or a live-after-GC measurement."
                        : "Metaspace committed is unavailable; the reservation uses only the class-count model with its 25% allowance, not measured metadata demand.");
        warnings.add(
                "Exceeding the generated MaxMetaspaceSize hard cap can cause OutOfMemoryError: Metaspace. Validate class loading after warmup and under representative peak load.");
        warnings.add(
                "Direct memory is modeled at "
                        + formatMi(calculation.directMemoryBytes())
                        + " from the 10 MiB fallback and current direct-buffer usage, but is intentionally not hard-capped; validate Netty/NIO demand under representative load.");
        if (detectedContainerLimitBytes != null && detectedContainerLimitBytes.longValue() != limitBytes) {
            warnings.add("Detected cgroup memory limit is "
                    + formatMi(detectedContainerLimitBytes)
                    + " (rounded up for display)"
                    + ", which differs from the calculator total "
                    + formatMi(limitBytes)
                    + "; review the selected whole-MiB limit before deployment.");
        }
        if (!nativeMemoryTrackingEnabled) {
            warnings.add("Native Memory Tracking is not enabled; this model cannot attribute all native JVM memory.");
        } else {
            warnings.add(
                    "Native Memory Tracking is enabled, but BootUI does not consume its output; confidence remains model-based.");
        }
        if (calculation.threadCount() < calculation.liveThreadCount()) {
            warnings.add(
                    "Thread budget is below the current live thread count; increase it before applying these limits.");
        }
        if (burstableRequestBytes < limitBytes) {
            if (detectedContainerCurrentUsageBytes != null) {
                warnings.add(
                        "The Burstable snapshot term uses the current cgroup memory.current observation alongside the modeled-heap/non-heap floor; neither predicts demand after warmup or a workload change.");
            } else {
                warnings.add(
                        "cgroup memory.current is unavailable, so the Burstable snapshot term uses committed JVM pools plus observed direct buffers alongside the modeled-heap/non-heap floor; neither predicts demand after warmup.");
            }
        }
        return warnings;
    }

    private static String confidence(
            MemoryCalculationDto calculation,
            Long detectedContainerLimitBytes,
            Long detectedContainerCurrentUsageBytes) {
        if (!calculation.valid()) {
            return "Low";
        }
        if (detectedContainerLimitBytes != null
                && detectedContainerLimitBytes.longValue() == calculation.totalMemoryBytes()
                && detectedContainerCurrentUsageBytes != null) {
            return "Medium";
        }
        return "Low";
    }

    private static String buildYaml(
            String requestMemory,
            String limitMemory,
            String javaToolOptions,
            boolean healthProbesEnabled,
            HealthProbeManifest healthProbeManifest) {
        StringBuilder yaml = new StringBuilder(512);
        yaml.append("resources:\n")
                .append("  requests:\n")
                .append("    memory: \"")
                .append(requestMemory)
                .append("\"\n")
                .append("  limits:\n")
                .append("    memory: \"")
                .append(limitMemory)
                .append("\"\n")
                .append("env:\n")
                .append("  - name: JAVA_TOOL_OPTIONS\n")
                .append("    value: >-\n")
                .append("      ")
                .append(javaToolOptions);
        if (healthProbesEnabled) {
            // Terminate the JAVA_TOOL_OPTIONS value line before the (optional) enabling env entry or the
            // probe stanzas, so frameworks without an enabling env var (e.g. Quarkus) still yield valid YAML.
            yaml.append("\n");
            if (healthProbeManifest.enablingEnvVar() != null) {
                // The value is always literal "true"; only the variable name is framework-specific today.
                yaml.append("  - name: ")
                        .append(healthProbeManifest.enablingEnvVar())
                        .append("\n")
                        .append("    value: \"true\"\n");
            }
            yaml.append("startupProbe:\n")
                    .append("  httpGet:\n")
                    .append("    path: ")
                    .append(healthProbeManifest.startupPath())
                    .append("\n")
                    .append("    port: http\n")
                    .append("  failureThreshold: 30\n")
                    .append("  periodSeconds: 10\n")
                    .append("readinessProbe:\n")
                    .append("  httpGet:\n")
                    .append("    path: ")
                    .append(healthProbeManifest.readinessPath())
                    .append("\n")
                    .append("    port: http\n")
                    .append("  periodSeconds: 10\n")
                    .append("  timeoutSeconds: 5\n")
                    .append("  failureThreshold: 3\n")
                    .append("livenessProbe:\n")
                    .append("  httpGet:\n")
                    .append("    path: ")
                    .append(healthProbeManifest.livenessPath())
                    .append("\n")
                    .append("    port: http\n")
                    .append("  periodSeconds: 15\n")
                    .append("  timeoutSeconds: 5\n")
                    .append("  failureThreshold: 3");
        }
        return yaml.toString();
    }

    private static long nonNegative(long value) {
        return Math.max(0, value);
    }

    private static long saturatedAdd(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static long roundUpTo(long value) {
        if (value <= 0) {
            return REQUEST_GRANULARITY_BYTES;
        }
        return ((value + REQUEST_GRANULARITY_BYTES - 1) / REQUEST_GRANULARITY_BYTES) * REQUEST_GRANULARITY_BYTES;
    }

    static String formatMi(long bytes) {
        long nonNegativeBytes = nonNegative(bytes);
        long mebibytes = nonNegativeBytes / MB + (nonNegativeBytes % MB == 0 ? 0 : 1);
        return mebibytes + "Mi";
    }
}
