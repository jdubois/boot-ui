package io.github.jdubois.bootui.engine.memory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.JvmRunComparisonDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.ComparabilityFacts;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RunBaselineFile;
import io.github.jdubois.bootui.engine.journal.RunHistory;
import io.github.jdubois.bootui.engine.journal.RunJvmFacts;
import io.github.jdubois.bootui.engine.journal.RunStart;
import io.github.jdubois.bootui.engine.journal.RunSummary;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmRunComparatorTests {

    private static final long MB = 1024L * 1024L;

    @TempDir
    Path tempDir;

    @Test
    void declaresWinnerOnlyWhenComparableRunsExceedUnitFloorAndSatisfyObjectiveWithoutRegressions() {
        RunStart coLocatedPg = new RunStart(
                500_000_000L,
                List.of(),
                ComparabilityFacts.of(
                        List.of("dev"),
                        Map.of("primary", "jdbc:postgresql://localhost:5432/shop"),
                        "CaffeineCacheManager",
                        false,
                        Set.of(JournalSource.HTTP, JournalSource.GC)));

        // Baseline run: G1 with 80 ms p99 latency and 60 ms max STW pause across 40 requests over 10 seconds.
        JournalAggregates baselineAgg = buildHttpRun(40, 80_000_000L, 0, 10_000L);
        RunJvmFacts baselineFacts = new RunJvmFacts(
                "G1",
                true,
                1024 * MB,
                1024 * MB,
                4,
                2048 * MB,
                2000L,
                25,
                "Eclipse Adoptium",
                "OpenJDK 64-Bit Server VM",
                8L,
                180_000_000L,
                60_000_000L,
                0L,
                0L,
                0L,
                0L,
                220 * MB,
                600 * MB,
                900_000_000L,
                1_000L,
                11_000L,
                List.of("-XX:+UseG1GC", "-Xmx1024m"));
        RunSummary previous = RunSummary.of(
                new RunIdentity("run-g1", 1, 1_000L),
                "dev:shop",
                baselineAgg.snapshot(),
                coLocatedPg,
                null,
                baselineFacts,
                12_000L);

        // Candidate run: Generational ZGC with 20 ms p99 latency and 1 ms max STW pause across 40 requests over 10 s.
        JournalAggregates currentAgg = buildHttpRun(40, 20_000_000L, 0, 10_000L);
        RunJvmFacts currentFacts = new RunJvmFacts(
                "ZGC",
                true,
                1024 * MB,
                256 * MB,
                4,
                2048 * MB,
                2000L,
                25,
                "Eclipse Adoptium",
                "OpenJDK 64-Bit Server VM",
                6L,
                4_000_000L,
                1_000_000L,
                10L,
                120_000_000L,
                0L,
                0L,
                240 * MB,
                650 * MB,
                1_020_000_000L,
                20_000L,
                30_000L,
                List.of("-XX:+UseZGC", "-Xmx1024m"));

        JvmRunComparisonDto latencyWin = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc", 2, 20_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                currentFacts,
                previous,
                "baseline-file",
                "Loaded from baseline file.",
                "LATENCY",
                50L);

        assertThat(latencyWin.status()).isEqualTo("CURRENT_BETTER");
        assertThat(latencyWin.comparable()).isTrue();
        assertThat(latencyWin.recommendedWinner()).isEqualTo("current");
        assertThat(latencyWin.previousCollector()).isEqualTo("G1 GC");
        assertThat(latencyWin.currentCollector()).isEqualTo("Generational ZGC");
        assertThat(latencyWin.limitations())
                .anyMatch(l -> l.contains("co-located/local database"))
                .anyMatch(l -> l.contains("coordinated omission"))
                .anyMatch(l -> l.contains("JVM tuning flags changed"));

        // Under FOOTPRINT objective, ZGC used 240 MiB vs G1's 220 MiB (< 15% difference) -> NO_CLEAR_WINNER.
        JvmRunComparisonDto footprintTie = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc", 2, 20_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                currentFacts,
                previous,
                "baseline-file",
                "Loaded from baseline file.",
                "FOOTPRINT",
                null);
        assertThat(footprintTie.status()).isEqualTo("NO_CLEAR_WINNER");
        assertThat(footprintTie.recommendedWinner()).isNull();

        // Hardware constraint change (2 cores -> 8 cores) makes runs INCOMPARABLE with null winner.
        RunJvmFacts eightCoreFacts = new RunJvmFacts(
                "ZGC",
                true,
                1024 * MB,
                256 * MB,
                8,
                2048 * MB,
                2000L,
                25,
                "Eclipse Adoptium",
                "OpenJDK 64-Bit Server VM",
                6L,
                4_000_000L,
                1_000_000L,
                10L,
                120_000_000L,
                0L,
                0L,
                240 * MB,
                650 * MB,
                1_020_000_000L);
        JvmRunComparisonDto incomparableHardware = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc-8c", 2, 20_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                eightCoreFacts,
                previous,
                "baseline-file",
                "Loaded from baseline file.",
                "LATENCY",
                50L);
        assertThat(incomparableHardware.status()).isEqualTo("INCOMPARABLE");
        assertThat(incomparableHardware.comparable()).isFalse();
        assertThat(incomparableHardware.recommendedWinner()).isNull();
        assertThat(incomparableHardware.incomparabilityReasons())
                .anyMatch(r -> r.contains("available processor count changed"));

        // Sample volume between 10 and 29 passes comparability but reports INSUFFICIENT_EVIDENCE with null winner.
        JournalAggregates smallCurrentAgg = buildHttpRun(15, 20_000_000L, 0, 10_000L);
        JvmRunComparisonDto insufficient = JvmRunComparator.compareRuns(
                new RunIdentity("run-small", 2, 20_000L),
                smallCurrentAgg.snapshot(),
                coLocatedPg,
                currentFacts,
                previous,
                "memory",
                null,
                "LATENCY",
                50L);
        assertThat(insufficient.status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(insufficient.comparable()).isTrue();
        assertThat(insufficient.recommendedWinner()).isNull();

        // Legacy v15 summary without RunJvmFacts withholds winner and marks hardware unverified.
        RunSummary legacyV15 = RunSummary.of(
                new RunIdentity("run-v15", 1, 1_000L), "dev:shop", baselineAgg.snapshot(), coLocatedPg, null, 12_000L);
        JvmRunComparisonDto unverifiedJvm = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc", 2, 20_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                currentFacts,
                legacyV15,
                "memory",
                null,
                "LATENCY",
                50L);
        assertThat(unverifiedJvm.status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(unverifiedJvm.comparable()).isFalse();
        assertThat(unverifiedJvm.recommendedWinner()).isNull();

        // Identical JVM collector, heap, and flags returns NO_CLEAR_WINNER even if latency fluctuated.
        JvmRunComparisonDto noConfigChange = JvmRunComparator.compareRuns(
                new RunIdentity("run-g1-repeat", 2, 20_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                baselineFacts,
                previous,
                "baseline-file",
                "Loaded from baseline file.",
                "LATENCY",
                50L);
        assertThat(noConfigChange.status()).isEqualTo("NO_CLEAR_WINNER");
        assertThat(noConfigChange.recommendedWinner()).isNull();

        // Unspecified objective (null) withholds recommendedWinner even when SLO is provided.
        JvmRunComparisonDto unspecifiedObjective = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc", 2, 20_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                currentFacts,
                previous,
                "baseline-file",
                "Loaded from baseline file.",
                null,
                50L);
        assertThat(unspecifiedObjective.status()).isEqualTo("NO_CLEAR_WINNER");
        assertThat(unspecifiedObjective.recommendedWinner()).isNull();

        // Disabled GC capture (HTTP-only source) marks GC metrics UNAVAILABLE and withholds LATENCY winner.
        RunStart httpOnlyStart = new RunStart(
                500_000_000L,
                List.of(),
                ComparabilityFacts.of(
                        List.of("dev"),
                        Map.of("primary", "jdbc:postgresql://localhost:5432/shop"),
                        "CaffeineCacheManager",
                        false,
                        Set.of(JournalSource.HTTP)));
        JvmRunComparisonDto disabledGc = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc", 2, 20_000L),
                currentAgg.snapshot(),
                httpOnlyStart,
                currentFacts,
                new RunSummary(
                        new RunSummary.Header(
                                "run-g1-nogc", 1, 1_000L, 12_000L, 40L, 0L, 40L, 0, 0, 0, httpOnlyStart, "dev:shop"),
                        baselineAgg.snapshot(),
                        null,
                        baselineFacts),
                "baseline-file",
                null,
                "LATENCY",
                50L);
        assertThat(disabledGc.status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(disabledGc.recommendedWinner()).isNull();
        assertThat(disabledGc.metrics())
                .filteredOn(m -> "stw_gc_pause_max".equals(m.metric()))
                .singleElement()
                .satisfies(m -> assertThat(m.assessment()).isEqualTo("UNAVAILABLE"));

        // Trimmed summary (omittedEntries > 0) uses untrimmed header request count and withholds winner.
        RunSummary trimmedPrevious = new RunSummary(
                new RunSummary.Header(
                        "run-g1-trimmed", 1, 1_000L, 12_000L, 100L, 0L, 100L, 3, 0, 1024, coLocatedPg, "dev:shop"),
                baselineAgg.snapshot(),
                null,
                baselineFacts);
        JvmRunComparisonDto trimmedResult = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc", 2, 20_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                currentFacts,
                trimmedPrevious,
                "baseline-file",
                null,
                "LATENCY",
                50L);
        assertThat(trimmedResult.status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(trimmedResult.recommendedWinner()).isNull();
        assertThat(trimmedResult.metrics())
                .filteredOn(m -> "throughput".equals(m.metric()))
                .singleElement()
                .satisfies(m -> assertThat(m.previousValue()).isEqualTo("10.0 req/s"));

        // Baseline run whose HTTP traffic ended inside its warmup window followed by idle waiting withholds winner.
        RunSummary warmupOnlyBaseline = new RunSummary(
                new RunSummary.Header(
                        "run-warmup-only", 1, 1_000L, 40_000L, 40L, 0L, 40L, 0, 0, 0, coLocatedPg, "dev:shop"),
                baselineAgg.snapshot(),
                null,
                baselineFacts);
        JvmRunComparisonDto warmupOnlyVerdict = JvmRunComparator.compareRuns(
                new RunIdentity("run-zgc", 2, 50_000L),
                currentAgg.snapshot(),
                coLocatedPg,
                currentFacts,
                warmupOnlyBaseline,
                "baseline-file",
                null,
                "LATENCY",
                50L);
        assertThat(warmupOnlyVerdict.status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(warmupOnlyVerdict.recommendedWinner()).isNull();
    }

    @Test
    void developmentObjectiveScoresColdStartTimeToReadyWithoutTrafficMinimums() {
        Set<JournalSource> sources = Set.of(JournalSource.HTTP, JournalSource.GC, JournalSource.LIFECYCLE);
        RunStart slowStart = new RunStart(
                4_000_000_000L, List.of(), ComparabilityFacts.of(List.of("dev"), Map.of(), null, false, sources));
        RunStart fastStart = new RunStart(
                2_500_000_000L, List.of(), ComparabilityFacts.of(List.of("dev"), Map.of(), null, false, sources));
        RunStart nearlySameStart = new RunStart(
                3_800_000_000L, List.of(), ComparabilityFacts.of(List.of("dev"), Map.of(), null, false, sources));
        // Startup-only runs: two requests each, far below the 30-request floor of the production objectives.
        JournalAggregates fewRequests = buildHttpRun(2, 5_000_000L, 0, 1_000L);
        RunJvmFacts defaultFlags = developmentFacts(200 * MB, List.of("-Xmx512m"));
        RunJvmFacts c1Only = developmentFacts(200 * MB, List.of("-Xmx512m", "-XX:TieredStopAtLevel=1"));
        RunSummary coldBaseline = RunSummary.of(
                new RunIdentity("cold-default", 1, 1_000L),
                "dev:shop",
                fewRequests.snapshot(),
                slowStart,
                null,
                defaultFlags,
                12_000L);

        JvmRunComparisonDto faster = JvmRunComparator.compareRuns(
                new RunIdentity("cold-c1", 1, 20_000L),
                fewRequests.snapshot(),
                fastStart,
                c1Only,
                coldBaseline,
                "baseline-file",
                null,
                "development",
                null);
        assertThat(faster.status()).isEqualTo("CURRENT_BETTER");
        assertThat(faster.recommendedWinner()).isEqualTo("current");
        assertThat(faster.metrics())
                .filteredOn(m -> "time_to_ready".equals(m.metric()))
                .singleElement()
                .satisfies(m -> assertThat(m.assessment()).isEqualTo("IMPROVED"));
        assertThat(faster.limitations()).anyMatch(l -> l.startsWith("Traffic difference ignored"));

        JvmRunComparisonDto hotRestart = JvmRunComparator.compareRuns(
                new RunIdentity("devtools-restart", 2, 20_000L),
                fewRequests.snapshot(),
                fastStart,
                c1Only,
                coldBaseline,
                "memory",
                null,
                "DEVELOPMENT",
                null);
        assertThat(hotRestart.status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(hotRestart.recommendedWinner()).isNull();
        assertThat(hotRestart.summary()).contains("DevTools restart");

        JvmRunComparisonDto withinNoise = JvmRunComparator.compareRuns(
                new RunIdentity("cold-c1", 1, 20_000L),
                fewRequests.snapshot(),
                nearlySameStart,
                c1Only,
                coldBaseline,
                "baseline-file",
                null,
                "DEVELOPMENT",
                null);
        assertThat(withinNoise.status()).isEqualTo("NO_CLEAR_WINNER");

        JvmRunComparisonDto fasterButHeavier = JvmRunComparator.compareRuns(
                new RunIdentity("cold-c1", 1, 20_000L),
                fewRequests.snapshot(),
                fastStart,
                developmentFacts(260 * MB, List.of("-Xmx512m", "-XX:TieredStopAtLevel=1")),
                coldBaseline,
                "baseline-file",
                null,
                "DEVELOPMENT",
                null);
        assertThat(fasterButHeavier.status()).isEqualTo("NO_CLEAR_WINNER");
        assertThat(fasterButHeavier.recommendedWinner()).isNull();
    }

    private static RunJvmFacts developmentFacts(long peakPostGcHeapBytes, List<String> flags) {
        return new RunJvmFacts(
                "G1",
                true,
                512 * MB,
                64 * MB,
                10,
                -1L,
                -1L,
                25,
                "Eclipse Adoptium",
                "OpenJDK 64-Bit Server VM",
                2L,
                10_000_000L,
                6_000_000L,
                0L,
                0L,
                0L,
                0L,
                peakPostGcHeapBytes,
                300 * MB,
                2_000_000_000L,
                1_000L,
                2_000L,
                flags);
    }

    @Test
    void excludesPreReadinessStartupGcsFromJournalJvmFactsSnapshot() {
        JournalAggregates aggregates = new JournalAggregates();
        // Pre-readiness startup GC pause of 120 ms at t = 1_200 ms (before readiness at t = 2_000 ms).
        aggregates.onEntries(List.of(
                new JournalEntry(
                        1L,
                        RuntimeEvent.of(
                                JournalSource.GC,
                                1_200L,
                                120_000_000L,
                                CorrelationContext.NONE,
                                "VM Thread",
                                null,
                                false,
                                new io.github.jdubois.bootui.engine.journal.GcPayload(
                                        "G1 Old Generation",
                                        1L,
                                        "end of major GC",
                                        "Metadata GC Threshold",
                                        true,
                                        100 * MB,
                                        60 * MB)),
                        128),
                new JournalEntry(
                        2L,
                        RuntimeEvent.of(
                                JournalSource.LIFECYCLE,
                                1_000L,
                                1_000_000_000L,
                                CorrelationContext.NONE,
                                "main",
                                null,
                                false,
                                new io.github.jdubois.bootui.engine.journal.LifecyclePayload(
                                        io.github.jdubois.bootui.engine.journal.LifecyclePayload.RUN_STARTED,
                                        null,
                                        new RunStart(
                                                1_000_000_000L,
                                                List.of(),
                                                ComparabilityFacts.of(
                                                        List.of("dev"),
                                                        Map.of(),
                                                        null,
                                                        false,
                                                        Set.of(JournalSource.HTTP, JournalSource.GC))))),
                        128),
                // Post-readiness GC pause of 8 ms at t = 2_500 ms.
                new JournalEntry(
                        3L,
                        RuntimeEvent.of(
                                JournalSource.GC,
                                2_500L,
                                8_000_000L,
                                CorrelationContext.NONE,
                                "VM Thread",
                                null,
                                false,
                                new io.github.jdubois.bootui.engine.journal.GcPayload(
                                        "G1 Young Generation",
                                        2L,
                                        "end of minor GC",
                                        "G1 Evacuation Pause",
                                        true,
                                        140 * MB,
                                        70 * MB)),
                        128)));

        RunJvmFacts facts = aggregates.jvmFactsSnapshot();
        assertThat(facts.stwGcPauseCount()).isEqualTo(1L);
        assertThat(facts.stwGcPauseMaxNanos()).isEqualTo(8_000_000L);
    }

    @Test
    void reportsMissingBaselineFileWithOomKillHintWhenConfiguredFileIsAbsent() throws Exception {
        Path absentBaseline = tempDir.resolve("target-baseline.bin");
        java.lang.reflect.Constructor<RunHistory> ctor =
                RunHistory.class.getDeclaredConstructor(int.class, int.class, String.class);
        ctor.setAccessible(true);
        RunHistory isolatedHistory = ctor.newInstance(5, RunHistory.MAX_SUMMARY_BYTES, null);
        try (RuntimeJournal journal = new RuntimeJournal(
                RuntimeJournalSettings.defaults(), new RunIdentity("isolated-oom-test", 1, 1_000L))) {
            JournalAggregates aggregates = new JournalAggregates();
            aggregates.recordRunIn(
                    isolatedHistory,
                    journal.run(),
                    new RunBaselineFile(absentBaseline, "isolated-oom-app"),
                    "dev:isolated-oom-app");
            journal.addListener(aggregates);

            JvmRunComparator comparator = new JvmRunComparator(journal, aggregates, isolatedHistory);
            JvmRunComparisonDto dto = comparator.compare(null, null);

            assertThat(dto.status()).isEqualTo("NO_BASELINE");
            assertThat(dto.recommendedWinner()).isNull();
            assertThat(dto.baselineNote()).contains(absentBaseline.toString()).contains("OOM kill");
        }
    }

    private static JournalAggregates buildHttpRun(int count, long latencyNanos, int status5xxCount, long spanMillis) {
        JournalAggregates aggregates = new JournalAggregates();
        List<JournalEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long epoch = 1_000L + (spanMillis * i) / Math.max(1, count - 1);
            int status = i < status5xxCount ? 500 : 200;
            entries.add(new JournalEntry(
                    i + 1L,
                    RuntimeEvent.of(
                            JournalSource.HTTP,
                            epoch,
                            latencyNanos,
                            CorrelationContext.forRequest("req-" + i),
                            "http-worker",
                            null,
                            status >= 500,
                            new HttpPayload("GET", "/api/orders", "/api/orders", null, status)),
                    128));
        }
        aggregates.onEntries(entries);
        return aggregates;
    }
}
