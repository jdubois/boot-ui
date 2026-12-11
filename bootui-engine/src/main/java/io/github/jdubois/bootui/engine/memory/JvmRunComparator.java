package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.JvmRunComparisonDto;
import io.github.jdubois.bootui.core.dto.JvmRunMetricDeltaDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.ComparabilityFacts;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.AggregatesSnapshot;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RouteStats;
import io.github.jdubois.bootui.engine.journal.JournalCompleteness;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LatencyHistogram;
import io.github.jdubois.bootui.engine.journal.RunHistory;
import io.github.jdubois.bootui.engine.journal.RunJvmFacts;
import io.github.jdubois.bootui.engine.journal.RunStart;
import io.github.jdubois.bootui.engine.journal.RunSummary;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.WorkloadComparability;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Controlled previous-versus-current run comparator for JVM collector and heap experiments.
 *
 * <p>Gates comparisons on {@link WorkloadComparability} plus hardware/container equivalence, surfaces explicit
 * load-generation and measurement caveats (including coordinated omission and virtual-thread CPU limits), and declares
 * a {@code recommendedWinner} only when comparable runs with sufficient sample volume show an unambiguous objective
 * improvement without material regressions.</p>
 */
public final class JvmRunComparator {

    static final long MIN_UNITS_FOR_WINNER = 30L;
    static final long MIN_WARM_SAMPLES_FOR_WINNER = 20L;
    static final long MIN_WARM_SAMPLES_FOR_P99_ONLY = 100L;
    private static final double IMPROVEMENT_THRESHOLD = 0.15;
    private static final double REGRESSION_TOLERANCE = 0.10;
    private static final double DEVELOPMENT_LATENCY_TOLERANCE = 0.25;
    private static final long MEBIBYTE = 1024L * 1024L;

    private final RuntimeJournal journal;
    private final JournalAggregates aggregates;
    private final RunHistory history;

    public JvmRunComparator(RuntimeJournal journal, JournalAggregates aggregates) {
        this(journal, aggregates, RunHistory.shared());
    }

    public JvmRunComparator(RuntimeJournal journal, JournalAggregates aggregates, RunHistory history) {
        this.journal = journal;
        this.aggregates = aggregates;
        this.history = history;
    }

    public JvmRunComparisonDto compare(String objective, Long latencySloMs) {
        return compare(objective, latencySloMs, true);
    }

    public JvmRunComparisonDto compare(String objective, Long latencySloMs, boolean currentSteadyStateReached) {
        if (journal == null || !journal.settings().enabled() || aggregates == null) {
            return unavailable("The runtime journal is disabled (bootui.runtime-journal.enabled=false), so previous"
                    + " and current runs cannot be compared.");
        }
        if (history == null) {
            return unavailable("Run history is unavailable in this configuration.");
        }
        String application = aggregates.application();
        List<RunSummary> candidates = history.summaries(application).stream()
                .filter(summary ->
                        !summary.header().runId().equals(journal.run().id()))
                .toList();

        AggregatesSnapshot currentSnapshot = aggregates.snapshot();
        long currentHttpUnits = currentSnapshot.routes().stream()
                .mapToLong(RouteStats::requests)
                .sum();

        if (candidates.isEmpty()) {
            if (history.unavailableReason() != null) {
                return new JvmRunComparisonDto(
                        "UNAVAILABLE",
                        false,
                        null,
                        history.unavailableReason(),
                        "unavailable",
                        history.unavailableReason(),
                        null,
                        journal.run().id(),
                        null,
                        aggregates.jvmFactsSnapshot().displayCollector(),
                        null,
                        positiveOrNull(aggregates.jvmFactsSnapshot().maxHeapBytes()),
                        0L,
                        currentHttpUnits,
                        null,
                        List.of(),
                        List.of(),
                        defaultLimitations());
            }
            String note = buildMissingBaselineNote(history);
            return new JvmRunComparisonDto(
                    "NO_BASELINE",
                    false,
                    null,
                    note,
                    "none",
                    note,
                    null,
                    journal.run().id(),
                    null,
                    aggregates.jvmFactsSnapshot().displayCollector(),
                    null,
                    positiveOrNull(aggregates.jvmFactsSnapshot().maxHeapBytes()),
                    0L,
                    currentHttpUnits,
                    null,
                    List.of(),
                    List.of(),
                    defaultLimitations());
        }

        RunSummary previous = candidates.get(0);
        boolean fromBaselineFile = Objects.equals(previous.header().runId(), history.baselineRunId());
        String baselineSource = fromBaselineFile ? "baseline-file" : "memory";
        String baselineNote = fromBaselineFile
                ? history.baselineNote()
                : "Compared against the most recent in-memory application run kept across live reload.";

        return compareRuns(
                journal.run(),
                currentSnapshot,
                aggregates.runStart(),
                aggregates.jvmFactsSnapshot(),
                previous,
                baselineSource,
                baselineNote,
                objective,
                latencySloMs,
                currentSteadyStateReached);
    }

    /** Pure comparison entry point over explicit current and previous run snapshots. */
    public static JvmRunComparisonDto compareRuns(
            RunIdentity currentRun,
            AggregatesSnapshot currentAggregates,
            RunStart currentStart,
            RunJvmFacts currentJvm,
            RunSummary previous,
            String baselineSource,
            String baselineNote,
            String objective,
            Long latencySloMs) {
        return compareRuns(
                currentRun,
                currentAggregates,
                currentStart,
                currentJvm,
                previous,
                baselineSource,
                baselineNote,
                objective,
                latencySloMs,
                true);
    }

    /** Pure comparison entry point including current-run steady-state qualification. */
    public static JvmRunComparisonDto compareRuns(
            RunIdentity currentRun,
            AggregatesSnapshot currentAggregates,
            RunStart currentStart,
            RunJvmFacts currentJvm,
            RunSummary previous,
            String baselineSource,
            String baselineNote,
            String objective,
            Long latencySloMs,
            boolean currentSteadyStateReached) {
        Objects.requireNonNull(currentRun, "currentRun");
        Objects.requireNonNull(currentAggregates, "currentAggregates");
        Objects.requireNonNull(previous, "previous");

        RunJvmFacts prevJvm = previous.jvmFacts();
        WorkloadComparability.Verdict workloadVerdict = WorkloadComparability.evaluate(
                currentAggregates,
                currentStart,
                previous.aggregates(),
                previous.header().runStart());

        boolean development = isDevelopment(objective);
        List<String> incomparabilityReasons = new ArrayList<>();
        List<String> limitations = new ArrayList<>(workloadVerdict.limitations());
        if (development) {
            // Startup and footprint need no traffic: only start configuration and hardware keep runs incomparable.
            RunStart previousStart = previous.header().runStart();
            List<String> startReasons = currentStart != null && previousStart != null
                    ? currentStart.facts().notComparableReasons(previousStart.facts())
                    : List.of();
            for (String reason : workloadVerdict.reasons()) {
                if (startReasons.contains(reason)) {
                    incomparabilityReasons.add(reason);
                } else {
                    limitations.add("Traffic difference ignored for the development objective: " + reason);
                }
            }
        } else {
            incomparabilityReasons.addAll(workloadVerdict.reasons());
        }

        if (prevJvm == null || currentJvm == null) {
            limitations.add("At least one run summary lacks version-16 JVM facts, so hardware/container equivalence,"
                    + " collector identity, organic STW GC totals, and process CPU could not be verified.");
        } else {
            appendHardwareConstraintChanges(prevJvm, currentJvm, incomparabilityReasons);
            if (prevJvm.javaFeatureVersion() != currentJvm.javaFeatureVersion()
                    || !prevJvm.jvmVendor().equals(currentJvm.jvmVendor())) {
                limitations.add("Runtime distribution changed from Java "
                        + prevJvm.javaFeatureVersion()
                        + " ("
                        + prevJvm.jvmVendor()
                        + ") to Java "
                        + currentJvm.javaFeatureVersion()
                        + " ("
                        + currentJvm.jvmVendor()
                        + ").");
            }
            if (!prevJvm.tuningFlags().equals(currentJvm.tuningFlags())
                    && (!prevJvm.tuningFlags().isEmpty()
                            || !currentJvm.tuningFlags().isEmpty())) {
                limitations.add("JVM tuning flags changed from "
                        + formatFlags(prevJvm.tuningFlags())
                        + " to "
                        + formatFlags(currentJvm.tuningFlags())
                        + ".");
            }
            if (prevJvm.diagnosticGcCount() > 0 || currentJvm.diagnosticGcCount() > 0) {
                limitations.add("BootUI excluded "
                        + prevJvm.diagnosticGcCount()
                        + " diagnostic GC(s) in the previous run and "
                        + currentJvm.diagnosticGcCount()
                        + " in the current run, but diagnostic heap operations can still perturb page cache and JIT"
                        + " warmup.");
            }
            if (prevJvm.unknownOriginGcCount() > 0 || currentJvm.unknownOriginGcCount() > 0) {
                limitations.add("Diagnostic GC attribution was incomplete for at least one collection ("
                        + prevJvm.unknownOriginGcCount()
                        + " previous, "
                        + currentJvm.unknownOriginGcCount()
                        + " current).");
            }
        }

        if (hasCoLocatedDatabase(currentStart)
                || hasCoLocatedDatabase(previous.header().runStart())) {
            limitations.add("At least one datasource points to a co-located/local database, so concurrent GC threads"
                    + " and database workers contend for the same host CPUs.");
        }
        limitations.addAll(defaultLimitations());

        boolean comparable = incomparabilityReasons.isEmpty();
        Double mixDistance = Double.isFinite(workloadVerdict.mixDistance()) ? workloadVerdict.mixDistance() : null;

        boolean routeBucketsIncomplete = previous.header().omittedEntries() > 0
                || previous.aggregates().overflowed().getOrDefault("routes", 0L) > 0
                || currentAggregates.overflowed().getOrDefault("routes", 0L) > 0;
        if (routeBucketsIncomplete) {
            limitations.add("Aggregate route buckets were trimmed or overflowed in at least one run, so per-route warm"
                    + " latency histograms and route-mix shares are incomplete.");
        }

        boolean prevGcCaptured = isGcCaptured(previous.header().runStart(), previous.aggregates());
        boolean currGcCaptured = isGcCaptured(currentStart, currentAggregates);
        if (!prevGcCaptured || !currGcCaptured) {
            limitations.add("Runtime journal 'gc' source was disabled in at least one run, so organic STW GC pause"
                    + " totals and post-GC heap occupancy are unavailable.");
        }

        RunExtractedMetrics prevMetrics = extractMetrics(
                previous.aggregates(),
                prevJvm,
                previous.header().requests(),
                previous.header().failedRequests(),
                prevGcCaptured);
        RunExtractedMetrics currMetrics = extractMetrics(
                currentAggregates,
                currentJvm,
                currentAggregates.run().requests(),
                currentAggregates.run().failedRequests(),
                currGcCaptured);
        Long prevReadyMillis = readyMillis(previous.header().runStart());
        Long currReadyMillis = readyMillis(currentStart);
        List<JvmRunMetricDeltaDto> metricRows = new ArrayList<>(buildMetricDeltas(prevMetrics, currMetrics));
        metricRows.add(lowerIsBetterMillis("time_to_ready", "Time to ready", prevReadyMillis, currReadyMillis));
        metricRows = List.copyOf(metricRows);

        String prevCollector = prevJvm != null ? prevJvm.displayCollector() : null;
        String currCollector = currentJvm != null ? currentJvm.displayCollector() : null;
        Long prevMaxHeap = prevJvm != null ? positiveOrNull(prevJvm.maxHeapBytes()) : null;
        Long currMaxHeap = currentJvm != null ? positiveOrNull(currentJvm.maxHeapBytes()) : null;

        if (!comparable) {
            return new JvmRunComparisonDto(
                    "INCOMPARABLE",
                    false,
                    null,
                    "Runs are not comparable (" + incomparabilityReasons.get(0) + "); no winner can be declared.",
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    incomparabilityReasons,
                    limitations);
        }

        if (prevJvm == null || currentJvm == null) {
            return new JvmRunComparisonDto(
                    "INSUFFICIENT_EVIDENCE",
                    false,
                    null,
                    "JVM launch and container constraint metadata is missing on at least one run, so hardware"
                            + " equivalence cannot be verified to declare a tuning winner.",
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    List.of(),
                    limitations);
        }

        if (development) {
            WinnerDecision decision = decideDevelopmentWinner(
                    previous.header().ordinal(),
                    currentRun.ordinal(),
                    prevReadyMillis,
                    currReadyMillis,
                    hasJvmTuningDelta(prevJvm, currentJvm),
                    prevMetrics,
                    currMetrics);
            return new JvmRunComparisonDto(
                    decision.status(),
                    true,
                    decision.winner(),
                    decision.summary(),
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    List.of(),
                    limitations);
        }

        if (routeBucketsIncomplete) {
            return new JvmRunComparisonDto(
                    "INSUFFICIENT_EVIDENCE",
                    true,
                    null,
                    "Aggregate route buckets were trimmed or overflowed in at least one run, so complete warm latency"
                            + " percentiles cannot be verified to declare a tuning winner.",
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    List.of(),
                    limitations);
        }

        if (!currentSteadyStateReached) {
            return new JvmRunComparisonDto(
                    "INSUFFICIENT_EVIDENCE",
                    true,
                    null,
                    "Current run has not yet accumulated sufficient post-warmup steady-state traffic; wait for steady"
                            + " state and exercise representative traffic before comparing runs.",
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    List.of(),
                    limitations);
        }

        if (isWarmupOnlyTraffic(
                previous.header().startedAtEpochMillis(),
                previous.header().endedAtEpochMillis(),
                previous.header().runStart(),
                prevJvm)) {
            return new JvmRunComparisonDto(
                    "INSUFFICIENT_EVIDENCE",
                    true,
                    null,
                    "Baseline run recorded HTTP traffic only during its startup/warmup window followed by idle waiting;"
                            + " capture post-warmup steady-state load before comparing runs.",
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    List.of(),
                    limitations);
        }

        if (prevMetrics.httpRequests < MIN_UNITS_FOR_WINNER
                || currMetrics.httpRequests < MIN_UNITS_FOR_WINNER
                || prevMetrics.warmSampleCount < MIN_WARM_SAMPLES_FOR_WINNER
                || currMetrics.warmSampleCount < MIN_WARM_SAMPLES_FOR_WINNER) {
            return new JvmRunComparisonDto(
                    "INSUFFICIENT_EVIDENCE",
                    true,
                    null,
                    String.format(
                            Locale.ROOT,
                            "Workloads match in shape, but HTTP sample volume (%d/%d total requests, %d/%d warm"
                                    + " samples) is below the minimum (%d requests and %d warm samples per run)"
                                    + " required to declare a measured tuning winner.",
                            prevMetrics.httpRequests,
                            currMetrics.httpRequests,
                            prevMetrics.warmSampleCount,
                            currMetrics.warmSampleCount,
                            MIN_UNITS_FOR_WINNER,
                            MIN_WARM_SAMPLES_FOR_WINNER),
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    List.of(),
                    limitations);
        }

        if (!hasJvmTuningDelta(prevJvm, currentJvm)) {
            return new JvmRunComparisonDto(
                    "NO_CLEAR_WINNER",
                    true,
                    null,
                    "Both runs executed with identical collector, max heap, JVM version, and tuning flags; observed"
                            + " metric deltas reflect run-to-run variance rather than a configuration change.",
                    baselineSource,
                    baselineNote,
                    previous.header().runId(),
                    currentRun.id(),
                    prevCollector,
                    currCollector,
                    prevMaxHeap,
                    currMaxHeap,
                    workloadVerdict.previousUnits(),
                    workloadVerdict.currentUnits(),
                    mixDistance,
                    metricRows,
                    List.of(),
                    limitations);
        }

        WinnerDecision decision = decideWinner(prevMetrics, currMetrics, objective, latencySloMs, limitations);
        return new JvmRunComparisonDto(
                decision.status(),
                true,
                decision.winner(),
                decision.summary(),
                baselineSource,
                baselineNote,
                previous.header().runId(),
                currentRun.id(),
                prevCollector,
                currCollector,
                prevMaxHeap,
                currMaxHeap,
                workloadVerdict.previousUnits(),
                workloadVerdict.currentUnits(),
                mixDistance,
                metricRows,
                List.of(),
                limitations);
    }

    private static boolean hasJvmTuningDelta(RunJvmFacts prev, RunJvmFacts curr) {
        return !Objects.equals(prev.collector(), curr.collector())
                || prev.generational() != curr.generational()
                || prev.maxHeapBytes() != curr.maxHeapBytes()
                || prev.initialHeapBytes() != curr.initialHeapBytes()
                || prev.javaFeatureVersion() != curr.javaFeatureVersion()
                || !Objects.equals(prev.jvmVendor(), curr.jvmVendor())
                || !Objects.equals(prev.tuningFlags(), curr.tuningFlags());
    }

    private static WinnerDecision decideWinner(
            RunExtractedMetrics prev,
            RunExtractedMetrics curr,
            String rawObjective,
            Long latencySloMs,
            List<String> limitations) {
        if (rawObjective == null) {
            return new WinnerDecision(
                    "NO_CLEAR_WINNER",
                    null,
                    "Select an optimization objective (Latency, Throughput, Footprint, Balanced, or Development) to"
                            + " evaluate a measured winner across these comparable runs; metric deltas are shown"
                            + " below.");
        }
        String objective = rawObjective.toUpperCase(Locale.ROOT);
        if ((!prev.gcCaptured || !curr.gcCaptured) && !JvmGcAdvisor.OBJECTIVE_THROUGHPUT.equals(objective)) {
            return new WinnerDecision(
                    "INSUFFICIENT_EVIDENCE",
                    null,
                    "Runtime journal 'gc' capture was disabled in at least one run, so pause-time and post-GC heap"
                            + " guardrails cannot be verified to declare a winner.");
        }

        if (latencySloMs != null && (prev.warmP99Micros == null || curr.warmP99Micros == null)) {
            return new WinnerDecision(
                    "INSUFFICIENT_EVIDENCE",
                    null,
                    "Warm latency percentiles are unavailable, so compliance with the "
                            + latencySloMs
                            + " ms latency SLO cannot be verified.");
        }

        boolean currentErrorRegressed =
                prev.failureRate != null && curr.failureRate != null && curr.failureRate - prev.failureRate > 0.01;
        boolean prevErrorRegressed =
                prev.failureRate != null && curr.failureRate != null && prev.failureRate - curr.failureRate > 0.01;

        long sloMicros = latencySloMs != null ? latencySloMs * 1_000L : Long.MAX_VALUE;
        boolean currBreachesSlo = latencySloMs != null && curr.warmP99Micros > sloMicros;
        boolean prevBreachesSlo = latencySloMs != null && prev.warmP99Micros > sloMicros;

        // Material regression guards (>10% worse relative to the opponent) across all core latency/pause/rate metrics.
        boolean currLatencyOrPauseRegressed = regressedLower(curr.warmP50Micros, prev.warmP50Micros)
                || regressedLower(curr.warmP95Micros, prev.warmP95Micros)
                || regressedLower(curr.warmP99Micros, prev.warmP99Micros)
                || regressedPauseNanos(curr.stwMaxNanos, prev.stwMaxNanos);
        boolean prevLatencyOrPauseRegressed = regressedLower(prev.warmP50Micros, curr.warmP50Micros)
                || regressedLower(prev.warmP95Micros, curr.warmP95Micros)
                || regressedLower(prev.warmP99Micros, curr.warmP99Micros)
                || regressedPauseNanos(prev.stwMaxNanos, curr.stwMaxNanos);
        boolean currThroughputRegressed = regressedHigher(curr.throughputPerSec, prev.throughputPerSec);
        boolean prevThroughputRegressed = regressedHigher(prev.throughputPerSec, curr.throughputPerSec);

        if (regressedLower(curr.processCpuMicrosPerReq, prev.processCpuMicrosPerReq)
                || regressedLower(prev.processCpuMicrosPerReq, curr.processCpuMicrosPerReq)) {
            limitations.add("Process CPU per request differed by more than 10% between runs; review concurrent GC"
                    + " CPU overhead against available core headroom.");
        }
        if (regressedLower(curr.peakPostGcHeapBytes, prev.peakPostGcHeapBytes)
                || regressedLower(prev.peakPostGcHeapBytes, curr.peakPostGcHeapBytes)) {
            limitations.add("Peak post-reclaiming-GC heap occupancy differed by more than 10% between runs.");
        }

        boolean p99SampleReliable = prev.warmSampleCount >= MIN_WARM_SAMPLES_FOR_P99_ONLY
                && curr.warmSampleCount >= MIN_WARM_SAMPLES_FOR_P99_ONLY;

        if (JvmGcAdvisor.OBJECTIVE_LATENCY.equals(objective)) {
            boolean currTailImproved = improvesLower(curr.warmP95Micros, prev.warmP95Micros)
                    || (p99SampleReliable && improvesLower(curr.warmP99Micros, prev.warmP99Micros))
                    || improvesPauseNanos(curr.stwMaxNanos, prev.stwMaxNanos);
            boolean prevTailImproved = improvesLower(prev.warmP95Micros, curr.warmP95Micros)
                    || (p99SampleReliable && improvesLower(prev.warmP99Micros, curr.warmP99Micros))
                    || improvesPauseNanos(prev.stwMaxNanos, curr.stwMaxNanos);

            boolean currOk = currTailImproved
                    && !currLatencyOrPauseRegressed
                    && !currThroughputRegressed
                    && !currentErrorRegressed
                    && (!currBreachesSlo || (prevBreachesSlo && curr.warmP99Micros < prev.warmP99Micros));
            boolean prevOk = prevTailImproved
                    && !prevLatencyOrPauseRegressed
                    && !prevThroughputRegressed
                    && !prevErrorRegressed
                    && (!prevBreachesSlo || (currBreachesSlo && prev.warmP99Micros < curr.warmP99Micros));

            if (currOk && !prevOk) {
                return new WinnerDecision(
                        "CURRENT_BETTER",
                        "current",
                        (currBreachesSlo
                                        ? "Current run reduced tail latency by at least 15% (though p99 still exceeds"
                                                + " the "
                                                + latencySloMs
                                                + " ms SLO)"
                                        : "Current run reduced tail latency / STW GC pauses by at least 15%")
                                + " without regressions in p50/p95/p99, STW max pause, throughput, or 5xx rate.");
            }
            if (prevOk && !currOk) {
                return new WinnerDecision(
                        "BASELINE_BETTER",
                        "previous",
                        "Baseline (previous) run achieved at least 15% lower tail latency / STW GC pauses without"
                                + " regressions in p50/p95/p99, STW max pause, throughput, or 5xx rate.");
            }
        } else if (JvmGcAdvisor.OBJECTIVE_THROUGHPUT.equals(objective)) {
            boolean currOk = improvesHigher(curr.throughputPerSec, prev.throughputPerSec)
                    && !currLatencyOrPauseRegressed
                    && !currentErrorRegressed
                    && !currBreachesSlo;
            boolean prevOk = improvesHigher(prev.throughputPerSec, curr.throughputPerSec)
                    && !prevLatencyOrPauseRegressed
                    && !prevErrorRegressed
                    && !prevBreachesSlo;
            if (currOk && !prevOk) {
                return new WinnerDecision(
                        "CURRENT_BETTER",
                        "current",
                        "Current run increased HTTP request throughput by at least 15% without latency, pause, or 5xx"
                                + " regressions; verify load-generator saturation and repeat before promoting.");
            }
            if (prevOk && !currOk) {
                return new WinnerDecision(
                        "BASELINE_BETTER",
                        "previous",
                        "Baseline (previous) run achieved at least 15% higher HTTP request throughput without latency,"
                                + " pause, or 5xx regressions.");
            }
        } else if (JvmGcAdvisor.OBJECTIVE_FOOTPRINT.equals(objective)) {
            // Require measured post-reclaiming-GC heap occupancy, never configured -Xmx alone.
            boolean currOk = improvesLower(curr.peakPostGcHeapBytes, prev.peakPostGcHeapBytes)
                    && !currLatencyOrPauseRegressed
                    && !currThroughputRegressed
                    && !currentErrorRegressed
                    && !currBreachesSlo;
            boolean prevOk = improvesLower(prev.peakPostGcHeapBytes, curr.peakPostGcHeapBytes)
                    && !prevLatencyOrPauseRegressed
                    && !prevThroughputRegressed
                    && !prevErrorRegressed
                    && !prevBreachesSlo;
            if (currOk && !prevOk) {
                return new WinnerDecision(
                        "CURRENT_BETTER",
                        "current",
                        "Current run reduced measured post-reclaiming-GC heap occupancy by at least 15% while keeping"
                                + " latency, pauses, throughput, and errors within tolerance.");
            }
            if (prevOk && !currOk) {
                return new WinnerDecision(
                        "BASELINE_BETTER",
                        "previous",
                        "Baseline (previous) run maintained at least 15% lower measured post-reclaiming-GC heap"
                                + " occupancy without latency, pause, or throughput regressions.");
            }
        } else {
            boolean currImproved = improvesLower(curr.warmP95Micros, prev.warmP95Micros)
                    || (p99SampleReliable && improvesLower(curr.warmP99Micros, prev.warmP99Micros))
                    || improvesHigher(curr.throughputPerSec, prev.throughputPerSec)
                    || improvesPauseNanos(curr.stwMaxNanos, prev.stwMaxNanos);
            boolean prevImproved = improvesLower(prev.warmP95Micros, curr.warmP95Micros)
                    || (p99SampleReliable && improvesLower(prev.warmP99Micros, curr.warmP99Micros))
                    || improvesHigher(prev.throughputPerSec, curr.throughputPerSec)
                    || improvesPauseNanos(prev.stwMaxNanos, curr.stwMaxNanos);

            boolean currOk = currImproved
                    && !prevImproved
                    && !currLatencyOrPauseRegressed
                    && !currThroughputRegressed
                    && !currentErrorRegressed
                    && !currBreachesSlo;
            boolean prevOk = prevImproved
                    && !currImproved
                    && !prevLatencyOrPauseRegressed
                    && !prevThroughputRegressed
                    && !prevErrorRegressed
                    && !prevBreachesSlo;

            if (currOk) {
                return new WinnerDecision(
                        "CURRENT_BETTER",
                        "current",
                        "Current run improved primary balanced metrics by at least 15% with no material latency,"
                                + " pause, throughput, or 5xx regressions; repeat to rule out run-to-run variance.");
            }
            if (prevOk) {
                return new WinnerDecision(
                        "BASELINE_BETTER",
                        "previous",
                        "Baseline (previous) run outperformed the current run by at least 15% on primary balanced"
                                + " metrics with no material regressions.");
            }
        }

        if (currBreachesSlo && prevBreachesSlo) {
            return new WinnerDecision(
                    "NO_CLEAR_WINNER",
                    null,
                    "Both runs breached the "
                            + latencySloMs
                            + " ms p99 latency SLO without an unambiguous regression-free winner; investigate route"
                            + " work or test a lower-pause collector.");
        }

        return new WinnerDecision(
                "NO_CLEAR_WINNER",
                null,
                "Comparable runs show mixed tradeoffs or differences below the symmetric 15% improvement threshold;"
                        + " keep the baseline setting or run repeated open-loop trials.");
    }

    private static boolean isDevelopment(String objective) {
        return objective != null
                && JvmGcAdvisor.OBJECTIVE_DEVELOPMENT.equals(objective.strip().toUpperCase(Locale.ROOT));
    }

    private static Long readyMillis(RunStart start) {
        return start != null && start.readyNanos() != null && start.readyNanos() > 0
                ? start.readyNanos() / 1_000_000L
                : null;
    }

    /**
     * Scores two runs for the local-development objective: faster time to ready or a smaller post-GC heap, between two
     * cold JVM starts, without traffic minimums.
     */
    private static WinnerDecision decideDevelopmentWinner(
            int prevOrdinal,
            int currOrdinal,
            Long prevReadyMillis,
            Long currReadyMillis,
            boolean tuningChanged,
            RunExtractedMetrics prev,
            RunExtractedMetrics curr) {
        if (prevReadyMillis == null || currReadyMillis == null) {
            return new WinnerDecision(
                    "INSUFFICIENT_EVIDENCE",
                    null,
                    "Time to ready is missing on at least one run, so startup cannot be compared; keep the runtime"
                            + " journal 'lifecycle' source enabled.");
        }
        if (prevOrdinal > 1 || currOrdinal > 1) {
            return new WinnerDecision(
                    "INSUFFICIENT_EVIDENCE",
                    null,
                    (currOrdinal > 1 ? "The current run" : "The previous run")
                            + " was a DevTools restart or live reload, which reuses the warm JVM; compare two cold"
                            + " JVM starts by setting bootui.runtime-journal.baseline-file and restarting the JVM.");
        }
        if (!tuningChanged) {
            return new WinnerDecision(
                    "NO_CLEAR_WINNER",
                    null,
                    "Both runs executed with identical collector, max heap, JVM version, and tuning flags; observed"
                            + " metric deltas reflect run-to-run variance rather than a configuration change.");
        }
        boolean heapMeasured = prev.gcCaptured && curr.gcCaptured;
        boolean currOk = developmentImproved(currReadyMillis, prevReadyMillis, curr, prev, heapMeasured)
                && !developmentRegressed(currReadyMillis, prevReadyMillis, curr, prev, heapMeasured);
        boolean prevOk = developmentImproved(prevReadyMillis, currReadyMillis, prev, curr, heapMeasured)
                && !developmentRegressed(prevReadyMillis, currReadyMillis, prev, curr, heapMeasured);
        if (currOk && !prevOk) {
            return new WinnerDecision(
                    "CURRENT_BETTER",
                    "current",
                    "Current run reached ready or reduced post-GC heap by at least 15% without slowing startup,"
                            + " growing the heap, or raising errors; repeat a cold start to rule out laptop noise.");
        }
        if (prevOk && !currOk) {
            return new WinnerDecision(
                    "BASELINE_BETTER",
                    "previous",
                    "Baseline (previous) run reached ready or kept post-GC heap at least 15% lower without"
                            + " slowing startup, growing the heap, or raising errors.");
        }
        return new WinnerDecision(
                "NO_CLEAR_WINNER",
                null,
                "Startup and post-GC heap differ by less than 15%, or one improved while the other regressed; keep the"
                        + " current flags or repeat each cold start a few times.");
    }

    private static boolean developmentImproved(
            Long readyMillis,
            Long otherReadyMillis,
            RunExtractedMetrics run,
            RunExtractedMetrics other,
            boolean heapMeasured) {
        return improvesLower(readyMillis, otherReadyMillis)
                || (heapMeasured && improvesLower(run.peakPostGcHeapBytes, other.peakPostGcHeapBytes));
    }

    private static boolean developmentRegressed(
            Long readyMillis,
            Long otherReadyMillis,
            RunExtractedMetrics run,
            RunExtractedMetrics other,
            boolean heapMeasured) {
        boolean errorRegressed =
                run.failureRate != null && other.failureRate != null && run.failureRate - other.failureRate > 0.01;
        boolean latencyRegressed = run.warmSampleCount >= MIN_WARM_SAMPLES_FOR_WINNER
                && other.warmSampleCount >= MIN_WARM_SAMPLES_FOR_WINNER
                && run.warmP95Micros != null
                && other.warmP95Micros != null
                && other.warmP95Micros > 0
                && (run.warmP95Micros.doubleValue() - other.warmP95Micros.doubleValue()) / other.warmP95Micros
                        > DEVELOPMENT_LATENCY_TOLERANCE;
        return regressedLower(readyMillis, otherReadyMillis)
                || (heapMeasured && regressedLower(run.peakPostGcHeapBytes, other.peakPostGcHeapBytes))
                || errorRegressed
                || latencyRegressed;
    }

    private static boolean improvesLower(Long challenger, Long defender) {
        if (challenger == null || defender == null || defender <= 0L) {
            return false;
        }
        return (defender.doubleValue() - challenger.doubleValue()) / defender.doubleValue() >= IMPROVEMENT_THRESHOLD;
    }

    private static boolean regressedLower(Long challenger, Long defender) {
        if (challenger == null || defender == null || defender <= 0L) {
            return false;
        }
        return (challenger.doubleValue() - defender.doubleValue()) / defender.doubleValue() > REGRESSION_TOLERANCE;
    }

    private static boolean improvesPauseNanos(Long challengerNanos, Long defenderNanos) {
        if (challengerNanos == null || defenderNanos == null || defenderNanos <= 1_000_000L) {
            return false;
        }
        return (defenderNanos.doubleValue() - challengerNanos.doubleValue()) / defenderNanos.doubleValue()
                >= IMPROVEMENT_THRESHOLD;
    }

    private static boolean regressedPauseNanos(Long challengerNanos, Long defenderNanos) {
        if (challengerNanos == null || defenderNanos == null) {
            return false;
        }
        if (defenderNanos <= 1_000_000L) {
            // Sub-ms defender pause: only treat > 5 ms jump as a material pause regression to avoid quantization noise.
            return challengerNanos > 5_000_000L;
        }
        return (challengerNanos.doubleValue() - defenderNanos.doubleValue()) / defenderNanos.doubleValue()
                > REGRESSION_TOLERANCE;
    }

    private static boolean improvesHigher(Double challenger, Double defender) {
        if (challenger == null || defender == null || defender <= 0.0) {
            return false;
        }
        return (challenger - defender) / defender >= IMPROVEMENT_THRESHOLD;
    }

    private static boolean regressedHigher(Double challenger, Double defender) {
        if (challenger == null || defender == null || defender <= 0.0) {
            return false;
        }
        return (defender - challenger) / defender > REGRESSION_TOLERANCE;
    }

    private static void appendHardwareConstraintChanges(
            RunJvmFacts prev, RunJvmFacts curr, List<String> incomparabilityReasons) {
        if (prev.availableProcessors() > 0
                && curr.availableProcessors() > 0
                && prev.availableProcessors() != curr.availableProcessors()) {
            incomparabilityReasons.add("JVM available processor count changed ("
                    + prev.availableProcessors()
                    + " before vs. "
                    + curr.availableProcessors()
                    + " now).");
        }
        if (prev.containerCpuQuotaMillicores() != curr.containerCpuQuotaMillicores()
                && (prev.containerCpuQuotaMillicores() > 0 || curr.containerCpuQuotaMillicores() > 0)) {
            incomparabilityReasons.add("Container CPU quota changed ("
                    + formatMillicores(prev.containerCpuQuotaMillicores())
                    + " before vs. "
                    + formatMillicores(curr.containerCpuQuotaMillicores())
                    + " now).");
        }
        if (prev.containerMemoryLimitBytes() != curr.containerMemoryLimitBytes()
                && (prev.containerMemoryLimitBytes() > 0 || curr.containerMemoryLimitBytes() > 0)) {
            incomparabilityReasons.add("Container cgroup memory limit changed ("
                    + formatMiB(prev.containerMemoryLimitBytes())
                    + " before vs. "
                    + formatMiB(curr.containerMemoryLimitBytes())
                    + " now).");
        }
    }

    private static boolean isWarmupOnlyTraffic(
            long startedAtEpochMillis, long endedAtEpochMillis, RunStart runStart, RunJvmFacts jvm) {
        if (jvm == null || jvm.httpLastEpochMillis() < 0) {
            return false;
        }
        long readyAt = startedAtEpochMillis
                + (runStart != null && runStart.readyNanos() != null && runStart.readyNanos() > 0
                        ? runStart.readyNanos() / 1_000_000L
                        : 0L);
        if (jvm.httpLastEpochMillis() < readyAt) {
            return true;
        }
        long warmupEnd = readyAt + JvmWorkloadEvidenceCollector.DEFAULT_WARMUP_MILLIS;
        return endedAtEpochMillis >= warmupEnd && jvm.httpLastEpochMillis() < warmupEnd;
    }

    private static boolean isGcCaptured(RunStart runStart, AggregatesSnapshot snap) {
        if (runStart != null && runStart.facts() != null) {
            return runStart.facts().journalSources().contains(JournalSource.GC.propertyName());
        }
        if (JournalCompleteness.verified(snap)) {
            return JournalCompleteness.sourceRecorded(snap, JournalSource.GC);
        }
        return true;
    }

    private static RunExtractedMetrics extractMetrics(
            AggregatesSnapshot snap,
            RunJvmFacts jvm,
            long headerRequests,
            long headerFailedRequests,
            boolean gcCaptured) {
        LatencyHistogram mergedWarm = new LatencyHistogram();
        long routeRequests = 0L;
        long routeStatus5xx = 0L;
        for (RouteStats route : snap.routes()) {
            routeRequests += route.requests();
            if (route.statusClasses().size() >= 5 && route.statusClasses().get(4) != null) {
                routeStatus5xx += Math.max(0L, route.statusClasses().get(4));
            }
            mergedWarm.merge(route.warmLatency());
        }
        long totalRequests = Math.max(routeRequests, headerRequests);
        long status5xx = Math.max(routeStatus5xx, headerFailedRequests);
        Double throughputPerSec = null;
        if (jvm != null
                && jvm.httpFirstEpochMillis() >= 0
                && jvm.httpLastEpochMillis() >= 0
                && jvm.httpLastEpochMillis() - jvm.httpFirstEpochMillis() >= 1_000L
                && totalRequests > 0) {
            double rate = (totalRequests * 1000.0) / (jvm.httpLastEpochMillis() - jvm.httpFirstEpochMillis());
            if (Double.isFinite(rate)) {
                throughputPerSec = rate;
            }
        }
        Double failureRate = totalRequests > 0 ? (double) status5xx / (double) totalRequests : null;

        Long stwCount = gcCaptured && jvm != null ? jvm.stwGcPauseCount() : null;
        Long stwMicrosPerReq = gcCaptured && jvm != null && totalRequests > 0
                ? (jvm.stwGcPauseTotalNanos() / 1_000L) / totalRequests
                : null;
        Long stwMaxNanos = gcCaptured && jvm != null
                ? (jvm.stwGcPauseMaxNanos() >= 0 ? jvm.stwGcPauseMaxNanos() : (jvm.stwGcPauseCount() == 0 ? 0L : null))
                : null;
        Long stwMaxMillis = stwMaxNanos != null ? stwMaxNanos / 1_000_000L : null;
        Long peakPostGcHeap =
                gcCaptured && jvm != null && jvm.peakPostGcHeapBytes() >= 0 ? jvm.peakPostGcHeapBytes() : null;
        Long maxHeapBytes = jvm != null && jvm.maxHeapBytes() > 0 ? jvm.maxHeapBytes() : null;
        Long processCpuMicrosPerReq = jvm != null && jvm.processCpuNanos() >= 0 && totalRequests > 0
                ? (jvm.processCpuNanos() / 1_000L) / totalRequests
                : null;

        return new RunExtractedMetrics(
                gcCaptured,
                totalRequests,
                mergedWarm.count(),
                mergedWarm.percentileMicros(50),
                mergedWarm.percentileMicros(95),
                mergedWarm.percentileMicros(99),
                throughputPerSec,
                failureRate,
                stwCount,
                stwMicrosPerReq,
                stwMaxNanos,
                stwMaxMillis,
                peakPostGcHeap,
                maxHeapBytes,
                processCpuMicrosPerReq);
    }

    private static List<JvmRunMetricDeltaDto> buildMetricDeltas(RunExtractedMetrics prev, RunExtractedMetrics curr) {
        List<JvmRunMetricDeltaDto> rows = new ArrayList<>(9);
        rows.add(lowerIsBetterMicros(
                "warm_p50_latency", "Warm route latency p50", prev.warmP50Micros, curr.warmP50Micros));
        rows.add(lowerIsBetterMicros(
                "warm_p95_latency", "Warm route latency p95", prev.warmP95Micros, curr.warmP95Micros));
        rows.add(lowerIsBetterMicros(
                "warm_p99_latency", "Warm route latency p99", prev.warmP99Micros, curr.warmP99Micros));
        rows.add(throughputDelta(prev.throughputPerSec, curr.throughputPerSec));
        rows.add(failureRateDelta(prev.failureRate, curr.failureRate));
        rows.add(lowerIsBetterMicros(
                "stw_gc_pause_per_req",
                "Organic STW GC pause per request",
                prev.stwMicrosPerReq,
                curr.stwMicrosPerReq));
        rows.add(lowerIsBetterMillis(
                "stw_gc_pause_max", "Max organic STW GC pause", prev.stwMaxMillis, curr.stwMaxMillis));
        rows.add(lowerIsBetterBytes(
                "peak_post_gc_heap",
                "Peak post-reclaiming-GC heap",
                prev.peakPostGcHeapBytes,
                curr.peakPostGcHeapBytes));
        rows.add(lowerIsBetterMicros(
                "process_cpu_per_req",
                "Measured process CPU per request",
                prev.processCpuMicrosPerReq,
                curr.processCpuMicrosPerReq));
        return List.copyOf(rows);
    }

    private static JvmRunMetricDeltaDto lowerIsBetterMicros(String id, String label, Long prev, Long curr) {
        if (prev == null || curr == null) {
            return new JvmRunMetricDeltaDto(id, label, formatMicros(prev), formatMicros(curr), "—", "UNAVAILABLE");
        }
        return numericDelta(
                id, label, formatMicros(prev), formatMicros(curr), prev.doubleValue(), curr.doubleValue(), true);
    }

    private static JvmRunMetricDeltaDto lowerIsBetterMillis(String id, String label, Long prev, Long curr) {
        if (prev == null || curr == null) {
            return new JvmRunMetricDeltaDto(id, label, formatMillis(prev), formatMillis(curr), "—", "UNAVAILABLE");
        }
        return numericDelta(
                id, label, formatMillis(prev), formatMillis(curr), prev.doubleValue(), curr.doubleValue(), true);
    }

    private static JvmRunMetricDeltaDto lowerIsBetterBytes(String id, String label, Long prev, Long curr) {
        if (prev == null || curr == null) {
            return new JvmRunMetricDeltaDto(id, label, formatBytes(prev), formatBytes(curr), "—", "UNAVAILABLE");
        }
        return numericDelta(
                id, label, formatBytes(prev), formatBytes(curr), prev.doubleValue(), curr.doubleValue(), true);
    }

    private static JvmRunMetricDeltaDto throughputDelta(Double prev, Double curr) {
        String pText = prev == null ? "unavailable" : String.format(Locale.ROOT, "%.1f req/s", prev);
        String cText = curr == null ? "unavailable" : String.format(Locale.ROOT, "%.1f req/s", curr);
        if (prev == null || curr == null) {
            return new JvmRunMetricDeltaDto(
                    "throughput", "Observed request throughput", pText, cText, "—", "UNAVAILABLE");
        }
        return numericDelta("throughput", "Observed request throughput", pText, cText, prev, curr, false);
    }

    private static JvmRunMetricDeltaDto failureRateDelta(Double prev, Double curr) {
        String pText = prev == null ? "unavailable" : String.format(Locale.ROOT, "%.2f%%", prev * 100.0);
        String cText = curr == null ? "unavailable" : String.format(Locale.ROOT, "%.2f%%", curr * 100.0);
        if (prev == null || curr == null) {
            return new JvmRunMetricDeltaDto("failure_rate", "HTTP 5xx failure rate", pText, cText, "—", "UNAVAILABLE");
        }
        double ppDelta = (curr - prev) * 100.0;
        String deltaText = String.format(Locale.ROOT, "%+.2f pp", ppDelta);
        String assessment = Math.abs(ppDelta) < 0.1 ? "UNCHANGED" : (ppDelta < 0 ? "IMPROVED" : "REGRESSED");
        return new JvmRunMetricDeltaDto("failure_rate", "HTTP 5xx failure rate", pText, cText, deltaText, assessment);
    }

    private static JvmRunMetricDeltaDto numericDelta(
            String id,
            String label,
            String prevText,
            String currText,
            double prev,
            double curr,
            boolean lowerIsBetter) {
        if (prev == 0.0 && curr == 0.0) {
            return new JvmRunMetricDeltaDto(id, label, prevText, currText, "0%", "UNCHANGED");
        }
        if (prev == 0.0) {
            return new JvmRunMetricDeltaDto(
                    id, label, prevText, currText, curr > 0 ? "+inf" : "0%", lowerIsBetter ? "REGRESSED" : "IMPROVED");
        }
        double pct = ((curr - prev) / prev) * 100.0;
        String deltaText = String.format(Locale.ROOT, "%+.1f%%", pct);
        String assessment;
        if (Math.abs(pct) < 5.0) {
            assessment = "UNCHANGED";
        } else if (lowerIsBetter) {
            assessment = pct < 0 ? "IMPROVED" : "REGRESSED";
        } else {
            assessment = pct > 0 ? "IMPROVED" : "REGRESSED";
        }
        return new JvmRunMetricDeltaDto(id, label, prevText, currText, deltaText, assessment);
    }

    private static Double ratioChange(Long prev, Long curr) {
        if (prev == null || curr == null || prev <= 0L) {
            return null;
        }
        return (curr.doubleValue() - prev.doubleValue()) / prev.doubleValue();
    }

    private static boolean hasCoLocatedDatabase(RunStart start) {
        if (start == null) {
            return false;
        }
        for (Map.Entry<String, String> entry : start.facts().dataSources().entrySet()) {
            if (ComparabilityFacts.isCoLocatedUrl(entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    private static String buildMissingBaselineNote(RunHistory history) {
        if (history.baselineRunId() == null && history.baselineNote() != null) {
            return history.baselineNote();
        }
        Path configuredPath = history.configuredBaselinePath();
        if (history.configuredBaselineMissing() && configuredPath != null) {
            return "No baseline file was found at "
                    + configuredPath
                    + ". Complete and gracefully stop one baseline run first (an abrupt process kill or container OOM"
                    + " kill terminates the JVM before shutdown can write the baseline file).";
        }
        return "No previous run is kept yet. Set bootui.runtime-journal.baseline-file (for example"
                + " target/bootui-baseline.bin) so full JVM restarts preserve a baseline run for collector and heap"
                + " comparison.";
    }

    private static JvmRunComparisonDto unavailable(String reason) {
        return new JvmRunComparisonDto(
                "UNAVAILABLE",
                false,
                null,
                reason,
                "unavailable",
                reason,
                null,
                null,
                null,
                null,
                null,
                null,
                0L,
                0L,
                null,
                List.of(),
                List.of(),
                defaultLimitations());
    }

    private static List<String> defaultLimitations() {
        return List.of(
                "Use an open-loop load generator (fixed arrival rate) rather than a closed-loop client so coordinated"
                        + " omission does not hide GC pause stalls, and verify the generator achieved the intended"
                        + " request rate.",
                "Per-segment CPU and allocation counters are unavailable on virtual threads; process-wide CPU totals"
                        + " come from the resource sampler when enabled.",
                "A single before/after pair does not bound run-to-run JIT, cache, or host-neighbor variance; repeat"
                        + " candidate runs before committing production flag changes.");
    }

    private static Long positiveOrNull(long value) {
        return value > 0 ? value : null;
    }

    private static String formatMicros(Long micros) {
        if (micros == null) {
            return "unavailable";
        }
        if (micros >= 1_000L) {
            return String.format(Locale.ROOT, "%.2f ms", micros / 1_000.0);
        }
        return micros + " us";
    }

    private static String formatMillis(Long millis) {
        return millis == null ? "unavailable" : millis + " ms";
    }

    private static String formatBytes(Long bytes) {
        return bytes == null ? "unavailable" : formatMiB(bytes);
    }

    private static String formatMiB(long bytes) {
        if (bytes < 0) {
            return "unbounded";
        }
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (double) MEBIBYTE);
    }

    private static String formatMillicores(long millicores) {
        if (millicores <= 0) {
            return "unlimited";
        }
        return String.format(Locale.ROOT, "%.2f cores", millicores / 1000.0);
    }

    private static String formatFlags(List<String> flags) {
        return flags == null || flags.isEmpty() ? "(default ergonomics)" : String.join(" ", flags);
    }

    private record RunExtractedMetrics(
            boolean gcCaptured,
            long httpRequests,
            long warmSampleCount,
            Long warmP50Micros,
            Long warmP95Micros,
            Long warmP99Micros,
            Double throughputPerSec,
            Double failureRate,
            Long stwCount,
            Long stwMicrosPerReq,
            Long stwMaxNanos,
            Long stwMaxMillis,
            Long peakPostGcHeapBytes,
            Long maxHeapBytes,
            Long processCpuMicrosPerReq) {}

    private record WinnerDecision(String status, String winner, String summary) {}
}
