package io.github.jdubois.bootui.engine.journal;

import io.github.jdubois.bootui.engine.journal.JournalAggregates.AggregatesSnapshot;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.ExecutionStats;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RouteStats;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Evaluates whether two {@link AggregatesSnapshot} runs exercised a sufficiently comparable workload for before/after
 * tuning evaluation (such as JVM collector/heap changes or connection-pool sizing changes).
 */
public final class WorkloadComparability {

    private WorkloadComparability() {}

    /** Thresholds governing whether two runs' observed traffic shapes are comparable. */
    public record Options(
            long minUnitsPerRun, double maxMixTotalVariation, double maxFailureRateDelta, double maxVolumeRatio) {

        public static final Options DEFAULT = new Options(10L, 0.25, 0.10, 5.0);

        public Options {
            if (minUnitsPerRun < 1) {
                throw new IllegalArgumentException("minUnitsPerRun must be >= 1: " + minUnitsPerRun);
            }
            if (!(maxMixTotalVariation >= 0.0 && maxMixTotalVariation <= 1.0)) {
                throw new IllegalArgumentException("maxMixTotalVariation must be in [0, 1]: " + maxMixTotalVariation);
            }
            if (!(maxFailureRateDelta >= 0.0 && maxFailureRateDelta <= 1.0)) {
                throw new IllegalArgumentException("maxFailureRateDelta must be in [0, 1]: " + maxFailureRateDelta);
            }
            if (!(maxVolumeRatio >= 1.0 && Double.isFinite(maxVolumeRatio))) {
                throw new IllegalArgumentException("maxVolumeRatio must be finite and >= 1.0: " + maxVolumeRatio);
            }
        }
    }

    /** Result of comparing {@code current} against {@code previous}. */
    public record Verdict(
            boolean comparable,
            long currentUnits,
            long previousUnits,
            double mixDistance,
            double currentFailureRate,
            double previousFailureRate,
            List<String> reasons,
            List<String> limitations) {

        public Verdict {
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
            limitations = List.copyOf(Objects.requireNonNull(limitations, "limitations"));
        }
    }

    /** Evaluates comparability with {@link Options#DEFAULT}. */
    public static Verdict evaluate(
            AggregatesSnapshot current, RunStart currentStart, AggregatesSnapshot previous, RunStart previousStart) {
        return evaluate(current, currentStart, previous, previousStart, Options.DEFAULT);
    }

    /** Evaluates comparability with explicit {@code options}. */
    public static Verdict evaluate(
            AggregatesSnapshot current,
            RunStart currentStart,
            AggregatesSnapshot previous,
            RunStart previousStart,
            Options options) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(options, "options");

        List<String> reasons = new ArrayList<>();
        List<String> limitations = new ArrayList<>();

        if (currentStart != null && previousStart != null) {
            reasons.addAll(currentStart.facts().notComparableReasons(previousStart.facts()));
            limitations.addAll(currentStart.facts().limitations(previousStart.facts()));
        } else {
            limitations.add("Start configuration facts are missing on at least one run, so profile, datasource, and"
                    + " cache equivalence is unverified.");
        }

        boolean includeExecutions = previous.executionsRecorded() && current.executionsRecorded();
        Map<String, Long> currentMix = unitMix(current, includeExecutions);
        Map<String, Long> previousMix = unitMix(previous, includeExecutions);
        long currentUnits = totalCount(currentMix);
        long previousUnits = totalCount(previousMix);

        if (currentUnits < options.minUnitsPerRun() || previousUnits < options.minUnitsPerRun()) {
            reasons.add("Too few attributed requests or executions to compare workloads ("
                    + currentUnits
                    + " current vs. "
                    + previousUnits
                    + " previous; need at least "
                    + options.minUnitsPerRun()
                    + " on each run).");
        }

        double mixDistance = WorkloadWindowQualifier.totalVariationDistance(currentMix, previousMix);
        if (!Double.isNaN(mixDistance) && mixDistance > options.maxMixTotalVariation() + 1e-12) {
            reasons.add(String.format(
                    Locale.ROOT,
                    "Exercised route mix differs (total-variation distance %.2f exceeds %.2f).",
                    mixDistance,
                    options.maxMixTotalVariation()));
        }

        double currentDoubleUnits = doubleCount(currentMix);
        double previousDoubleUnits = doubleCount(previousMix);
        if (currentDoubleUnits > 0.0 && previousDoubleUnits > 0.0) {
            double ratio = Math.max(currentDoubleUnits, previousDoubleUnits)
                    / Math.min(currentDoubleUnits, previousDoubleUnits);
            if (ratio > options.maxVolumeRatio() + 1e-12) {
                limitations.add(String.format(
                        Locale.ROOT,
                        "Sample volume differs by %.1fx (%d current vs. %d previous units).",
                        ratio,
                        currentUnits,
                        previousUnits));
            }
        }

        double currentFailureRate = unitFailureRate(current, includeExecutions);
        double previousFailureRate = unitFailureRate(previous, includeExecutions);
        if (!Double.isNaN(currentFailureRate)
                && !Double.isNaN(previousFailureRate)
                && Math.abs(currentFailureRate - previousFailureRate) > options.maxFailureRateDelta() + 1e-12) {
            reasons.add(String.format(
                    Locale.ROOT,
                    "Unit 5xx/execution failure rate changed materially (%.1f%% current vs. %.1f%% previous).",
                    currentFailureRate * 100.0,
                    previousFailureRate * 100.0));
        }

        appendCompletenessAndOverflowLimitations(current, "Current run", limitations);
        appendCompletenessAndOverflowLimitations(previous, "Previous run", limitations);

        if (!current.executionsRecorded() || !previous.executionsRecorded()) {
            limitations.add(
                    "At least one run summary predates background execution aggregates; scheduled and messaging work"
                            + " is excluded from mix comparison.");
        }

        return new Verdict(
                reasons.isEmpty(),
                currentUnits,
                previousUnits,
                mixDistance,
                currentFailureRate,
                previousFailureRate,
                reasons,
                limitations);
    }

    private static void appendCompletenessAndOverflowLimitations(
            AggregatesSnapshot snapshot, String label, List<String> limitations) {
        boolean lossDetected = JournalCompleteness.clears(snapshot) > 0;
        for (JournalSource source : JournalSource.values()) {
            if (JournalCompleteness.dropped(snapshot, source) > 0
                    || JournalCompleteness.missed(snapshot, source) > 0
                    || JournalCompleteness.failed(snapshot, source) > 0) {
                lossDetected = true;
                break;
            }
        }
        if (lossDetected
                || (JournalCompleteness.verified(snapshot)
                        && !snapshot.routes().isEmpty()
                        && !JournalCompleteness.windowComplete(snapshot, JournalSource.HTTP))) {
            limitations.add(label + " had dropped, missed, or cleared journal events; aggregate counts may be"
                    + " incomplete.");
        }
        long routeOverflow = snapshot.overflowed().getOrDefault("routes", 0L);
        long executionOverflow = snapshot.overflowed().getOrDefault("executions", 0L);
        if (routeOverflow > 0 || executionOverflow > 0) {
            limitations.add(label + " capped distinct route/execution buckets into Other, so fine-grained mix changes"
                    + " inside Other are not distinguishable.");
        }
    }

    private static Map<String, Long> unitMix(AggregatesSnapshot snapshot, boolean includeExecutions) {
        Map<String, Long> mix = new LinkedHashMap<>();
        for (RouteStats route : snapshot.routes()) {
            if (route != null && route.requests() > 0 && route.route() != null) {
                mix.merge("HTTP " + route.route(), route.requests(), WorkloadComparability::saturatedAdd);
            }
        }
        if (includeExecutions) {
            for (ExecutionStats execution : snapshot.executions()) {
                if (execution == null
                        || execution.stats() == null
                        || execution.stats().requests() <= 0) {
                    continue;
                }
                String route = execution.stats().route();
                if (route == null) {
                    continue;
                }
                String key;
                if (execution.source() == null) {
                    key = "EXECUTION " + route;
                } else {
                    String prefix = execution.source().propertyName();
                    key = route.startsWith(prefix + " ") ? "EXECUTION " + route : "EXECUTION " + prefix + " " + route;
                }
                mix.merge(key, execution.stats().requests(), WorkloadComparability::saturatedAdd);
            }
        }
        return mix;
    }

    private static long totalCount(Map<String, Long> counts) {
        long sum = 0L;
        for (long count : counts.values()) {
            if (count > 0L) {
                sum = saturatedAdd(sum, count);
            }
        }
        return sum;
    }

    private static double doubleCount(Map<String, Long> counts) {
        double sum = 0.0;
        for (long count : counts.values()) {
            if (count > 0L) {
                sum += (double) count;
            }
        }
        return sum;
    }

    private static double unitFailureRate(AggregatesSnapshot snapshot, boolean includeExecutions) {
        double total = 0.0;
        double failed = 0.0;
        for (RouteStats route : snapshot.routes()) {
            if (route != null && route.requests() > 0) {
                total += (double) route.requests();
                failed += (double) status5xx(route);
            }
        }
        if (includeExecutions) {
            for (ExecutionStats execution : snapshot.executions()) {
                if (execution != null
                        && execution.stats() != null
                        && execution.stats().requests() > 0) {
                    total += (double) execution.stats().requests();
                    failed += (double) status5xx(execution.stats());
                }
            }
        }
        if (!(total > 0.0)) {
            long runRequests = snapshot.run().requests();
            if (runRequests <= 0) {
                return Double.NaN;
            }
            return Math.min(1.0, (double) Math.max(0L, snapshot.run().failedRequests()) / runRequests);
        }
        return Math.min(1.0, Math.max(0.0, failed / total));
    }

    private static long status5xx(RouteStats stats) {
        List<Long> classes = stats.statusClasses();
        if (classes == null || classes.size() < 5 || classes.get(4) == null) {
            return 0L;
        }
        return Math.max(0L, classes.get(4));
    }

    private static long saturatedAdd(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }
}
