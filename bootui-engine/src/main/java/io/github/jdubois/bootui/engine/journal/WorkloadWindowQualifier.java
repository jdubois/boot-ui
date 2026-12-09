package io.github.jdubois.bootui.engine.journal;

import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;

/**
 * Pure qualification helpers shared by workload-sensitive analyses (such as connection-pool demand in Runtime Insights
 * and JVM memory/GC tuning): anchors steady-state boundaries on run start and journal loss horizons, classifies
 * diagnostic-initiated garbage collections, and checks whether request/statement mixes stayed homogeneous across
 * observation windows.
 */
public final class WorkloadWindowQualifier {

    /** Tri-state origin of a journaled garbage collection. */
    public enum GcOrigin {
        DIAGNOSTIC,
        ORGANIC,
        UNKNOWN
    }

    private static volatile BiFunction<String, Long, GcOrigin> defaultLiveOriginClassifier;

    private WorkloadWindowQualifier() {}

    /**
     * Registers the JVM-wide live diagnostic GC origin classifier so {@code engine.journal} listeners can classify
     * diagnostic collections without importing {@code engine.memory}.
     */
    public static void registerDefaultLiveOriginClassifier(BiFunction<String, Long, GcOrigin> classifier) {
        defaultLiveOriginClassifier = classifier;
    }

    /** Classifies {@code gc} using the registered default live classifier when present. */
    public static GcOrigin classifyGc(GcPayload gc) {
        return classifyGc(gc, defaultLiveOriginClassifier);
    }

    /**
     * Whether {@code gc} reclaimed old-generation space or completed a full/major heap collection cycle whose
     * {@code heapAfterBytes} reflects whole-heap post-GC occupancy rather than young-generation promotion.
     */
    public static boolean isMajorOrOldGenReclaimingGc(GcPayload gc) {
        if (gc == null || gc.heapAfterBytes() < 0) {
            return false;
        }
        String collector = gc.collector() == null ? "" : gc.collector().toLowerCase(Locale.ROOT);
        String action = gc.action() == null ? "" : gc.action().toLowerCase(Locale.ROOT);
        // Pause checkpoint beans (ZGC Pauses / Shenandoah Pauses) and minor/young evacuations never establish a
        // whole-heap live set even if old-gen pool bytes shifted during humongous reclamation or concurrent relocation.
        if (collector.contains("pauses")
                || action.contains("minor")
                || collector.contains("minor")
                || collector.contains("young")
                || collector.equals("ps scavenge")
                || collector.equals("copy")) {
            return false;
        }
        if (gc.reclaimedOldGeneration()) {
            return true;
        }
        // Single-generation ZGC ("ZGC Cycles"), Generational ZGC ("ZGC Major Cycles"), and Shenandoah global/major
        // cycles ("Shenandoah Cycles", "Shenandoah Global", "Shenandoah Old") report whole-heap reclamation on the
        // cycle notification rather than pause checkpoints.
        if (collector.equals("zgc cycles")
                || collector.equals("zgc major cycles")
                || collector.equals("shenandoah cycles")
                || collector.contains("shenandoah global")
                || collector.contains("shenandoah old")) {
            return gc.heapBeforeBytes() < 0 || gc.heapAfterBytes() <= gc.heapBeforeBytes();
        }
        // Full/major stop-the-world collections (such as G1 Old Generation, PS MarkSweep, MarkSweepCompact) measure
        // post-compaction live heap even on a saturated heap where oldGenAfterBytes did not decrease.
        return action.contains("major") && gc.pause();
    }

    /**
     * Earliest epoch millisecond strictly after {@code lossHorizonMillis} (since events at or before the horizon may
     * have lost routine peers) and at or after {@code runStartedAtMillis + warmupMillis}. When {@code warmupMillis > 0}
     * and {@code runStartedAtMillis < 0}, returns {@link OptionalLong#empty()} because warmup completion cannot be
     * established.
     */
    public static OptionalLong steadyStateStartMillis(
            long runStartedAtMillis, long lossHorizonMillis, long warmupMillis) {
        if (warmupMillis > 0 && runStartedAtMillis < 0) {
            return OptionalLong.empty();
        }
        long warmupEnd = runStartedAtMillis >= 0 && warmupMillis > 0
                ? saturatedAdd(runStartedAtMillis, warmupMillis)
                : Math.max(0L, runStartedAtMillis);
        long postLoss = lossHorizonMillis > 0 ? saturatedAdd(lossHorizonMillis, 1L) : 0L;
        return OptionalLong.of(Math.max(warmupEnd, postLoss));
    }

    /**
     * Best-effort lower bound for steady-state filtering when an unknown run start falls back to the post-loss
     * boundary (`lossHorizonMillis + 1`, or `0` when no loss occurred).
     */
    public static long steadyStateFloorMillis(long runStartedAtMillis, long lossHorizonMillis, long warmupMillis) {
        long warmupEnd = runStartedAtMillis >= 0 && warmupMillis > 0
                ? saturatedAdd(runStartedAtMillis, warmupMillis)
                : Math.max(0L, runStartedAtMillis);
        long postLoss = lossHorizonMillis > 0 ? saturatedAdd(lossHorizonMillis, 1L) : 0L;
        return Math.max(warmupEnd, postLoss);
    }

    /**
     * Whether {@code cause} names a diagnostic or heap-inspection garbage collection rather than organic application
     * allocation pressure. Does not classify generic {@code System.gc()} alone because application code can call it;
     * live callers pair this with {@link #classifyGc(GcPayload, BiFunction)} or
     * {@link #isDiagnosticGc(GcPayload, BiPredicate)}.
     */
    public static boolean isDiagnosticGcCause(String cause) {
        if (cause == null || cause.isBlank()) {
            return false;
        }
        String normalized = cause.toLowerCase(Locale.ROOT);
        return normalized.contains("heap inspection")
                || normalized.contains("heap dump")
                || normalized.contains("diagnostic command")
                || normalized.contains("jvmti");
    }

    /**
     * Classifies {@code gc} as {@link GcOrigin#DIAGNOSTIC}, {@link GcOrigin#ORGANIC}, or {@link GcOrigin#UNKNOWN}.
     */
    public static GcOrigin classifyGc(GcPayload gc, BiFunction<String, Long, GcOrigin> liveOriginClassifier) {
        if (gc == null) {
            return GcOrigin.UNKNOWN;
        }
        if (isDiagnosticGcCause(gc.cause())) {
            return GcOrigin.DIAGNOSTIC;
        }
        if (liveOriginClassifier == null) {
            return GcOrigin.ORGANIC;
        }
        if (gc.collector() == null || gc.gcId() < 0) {
            return GcOrigin.UNKNOWN;
        }
        GcOrigin origin = liveOriginClassifier.apply(gc.collector(), gc.gcId());
        if (origin == GcOrigin.DIAGNOSTIC || origin == GcOrigin.ORGANIC) {
            return origin;
        }
        // After a tracker reset or diagnostic-window ring truncation, only explicit/ambiguous causes (such as
        // System.gc() or missing cause text) have uncertain provenance; organic ergonomic/allocation causes could not
        // have been triggered by BootUI's diagnostic actions.
        return couldBeExplicitOrDiagnosticCause(gc.cause()) ? GcOrigin.UNKNOWN : GcOrigin.ORGANIC;
    }

    private static boolean couldBeExplicitOrDiagnosticCause(String cause) {
        if (cause == null || cause.isBlank()) {
            return true;
        }
        String lower = cause.toLowerCase(Locale.ROOT);
        return lower.contains("system.gc")
                || lower.contains("explicit")
                || lower.contains("jcmd")
                || lower.contains("dcmd")
                || isDiagnosticGcCause(cause);
    }

    /**
     * Whether {@code gc} is confirmed to have been initiated by diagnostic inspection or recorded inside BootUI's own
     * live diagnostic GC tracker window.
     */
    public static boolean isDiagnosticGc(GcPayload gc, BiPredicate<String, Long> liveDiagnosticTracker) {
        if (gc == null) {
            return false;
        }
        if (isDiagnosticGcCause(gc.cause())) {
            return true;
        }
        return liveDiagnosticTracker != null
                && gc.collector() != null
                && gc.gcId() >= 0
                && liveDiagnosticTracker.test(gc.collector(), gc.gcId());
    }

    /**
     * Total-variation distance {@code 0.5 * sum_k |p_k - q_k|} in {@code [0.0, 1.0]} between two non-negative count
     * distributions, or {@link Double#NaN} when either distribution has zero positive total count. Uses {@code double}
     * totals so huge counts remain proportionally normalized without saturation skew.
     */
    public static double totalVariationDistance(Map<String, Long> leftCounts, Map<String, Long> rightCounts) {
        double leftTotal = positiveDoubleSum(leftCounts);
        double rightTotal = positiveDoubleSum(rightCounts);
        if (!(leftTotal > 0.0) || !(rightTotal > 0.0)) {
            return Double.NaN;
        }
        Set<String> keys = new HashSet<>(leftCounts.keySet());
        keys.addAll(rightCounts.keySet());
        double l1 = 0.0;
        for (String key : keys) {
            long l = positiveCount(leftCounts, key);
            long r = positiveCount(rightCounts, key);
            if (l == 0L && r == 0L) {
                continue;
            }
            double p = l / leftTotal;
            double q = r / rightTotal;
            l1 += Math.abs(p - q);
        }
        return Math.min(1.0, 0.5 * l1);
    }

    /**
     * Whether two non-empty count distributions differ by at most {@code maxTotalVariation} in total-variation
     * distance.
     */
    public static boolean mixHomogeneous(
            Map<String, Long> leftCounts, Map<String, Long> rightCounts, double maxTotalVariation) {
        if (!(maxTotalVariation >= 0.0 && maxTotalVariation <= 1.0)) {
            throw new IllegalArgumentException("maxTotalVariation must be in [0, 1]: " + maxTotalVariation);
        }
        double tv = totalVariationDistance(leftCounts, rightCounts);
        return !Double.isNaN(tv) && tv <= maxTotalVariation + 1e-12;
    }

    private static long positiveCount(Map<String, Long> counts, String key) {
        Long value = counts.get(key);
        return value != null && value > 0L ? value : 0L;
    }

    private static double positiveDoubleSum(Map<String, Long> counts) {
        if (counts == null || counts.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (Long value : counts.values()) {
            if (value != null && value > 0L) {
                sum += value.doubleValue();
            }
        }
        return sum;
    }

    private static long saturatedAdd(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }
}
