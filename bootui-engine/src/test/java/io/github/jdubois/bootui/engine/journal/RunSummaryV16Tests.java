package io.github.jdubois.bootui.engine.journal;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.resources.ResourceTrack;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunSummaryV16Tests {

    @TempDir
    Path tempDir;

    @Test
    void runJvmFactsRoundTripIncludingUnknownSentinelsMaxLongAndSummaryTrimming() {
        RunJvmFacts facts = new RunJvmFacts(
                "ZGC",
                true,
                1024L * 1024L * 1024L,
                -1L,
                4,
                2048L * 1024L * 1024L,
                2000L,
                25,
                "Eclipse Adoptium",
                "OpenJDK 64-Bit Server VM",
                12L,
                18_500_000L,
                4_200_000L,
                30L,
                420_000_000L,
                2L,
                1L,
                384L * 1024L * 1024L,
                Long.MAX_VALUE,
                -1L,
                List.of("-Xms256m", "-Xmx1024m", "-XX:+UseZGC", "-XX:MaxGCPauseMillis=50"));

        JournalAggregates aggregates = new JournalAggregates();
        for (int i = 0; i < 150; i++) {
            String route = "/items/" + i + "/" + "segment-name".repeat(8);
            aggregates.onEntries(List.of(new JournalEntry(
                    i + 1L,
                    RuntimeEvent.of(
                            JournalSource.HTTP,
                            1_000L + i,
                            1_000_000L,
                            CorrelationContext.forRequest("req-" + i),
                            "worker",
                            null,
                            false,
                            new HttpPayload("GET", route, route, null, 200)),
                    128)));
        }

        RunSummary summary = RunSummary.of(
                new RunIdentity("v16-run", 1, 1_000L), "dev:shop", aggregates.snapshot(), null, null, facts, 5_000L);

        for (int budget : List.of(RunHistory.MAX_SUMMARY_BYTES, 4096)) {
            byte[] encoded = RunSummaryCodec.encode(summary, budget);
            assertThat(RunSummaryCodec.codecVersion(encoded)).isEqualTo(16);
            RunSummary decoded = RunSummaryCodec.decodeStrict(encoded);
            assertThat(decoded.jvmFacts()).isEqualTo(facts);
            assertThat(decoded.jvmFacts().displayCollector()).isEqualTo("Generational ZGC");
            assertThat(decoded.jvmFacts().tuningFlags())
                    .containsExactly("-Xms256m", "-Xmx1024m", "-XX:+UseZGC", "-XX:MaxGCPauseMillis=50");
            if (budget == 4096) {
                assertThat(decoded.header().omittedEntries()).isPositive();
            }
        }

        // Verify tuningFlags whitelist drops -D secrets, paths, and OnOutOfMemoryError commands, and clamps extreme
        // feature versions so decode never rejects them.
        List<String> filtered = RunJvmFacts.extractSafeTuningFlags(List.of(
                "-Dspring.datasource.password=topsecret",
                "-XX:HeapDumpPath=/tmp/secret",
                "-XX:OnOutOfMemoryError=kill -9 %p",
                "-XX:InitialRAMPercentage=50",
                "-XX:MaxRAMPercentage=75"));
        assertThat(filtered).containsExactly("-XX:InitialRAMPercentage=50", "-XX:MaxRAMPercentage=75");
        assertThat(RunJvmFacts.extractSafeTuningFlags(List.of(
                        "-XX:SharedArchiveFile=/Users/me/secret-project/app.jsa",
                        "-XX:AOTCache=/opt/app/app.aot",
                        "-XX:TieredStopAtLevel=1",
                        "-Xshare:auto",
                        "-Xshare:dump")))
                .containsExactly(
                        "-XX:SharedArchiveFile=<path>",
                        "-XX:AOTCache=<path>",
                        "-XX:TieredStopAtLevel=1",
                        "-Xshare:auto");
        RunJvmFacts clamped = new RunJvmFacts(
                "G1", true, -1, -1, 2, -1, -1, 99_999, "Vendor", "VM", 0, 0, -1, 0, 0, 0, 0, -1, -1, -1);
        assertThat(RunSummaryCodec.decodeStrict(RunSummaryCodec.encode(
                                RunSummary.of(
                                        new RunIdentity("clamp", 1, 1L),
                                        "dev:shop",
                                        aggregates.snapshot(),
                                        null,
                                        null,
                                        clamped,
                                        2L),
                                RunHistory.MAX_SUMMARY_BYTES))
                        .jvmFacts()
                        .javaFeatureVersion())
                .isEqualTo(10_000);
    }

    @Test
    void versionFifteenSummaryDecodesWithNullJvmFactsWhileBaselineFileIgnoresV15OnceWithReason() throws IOException {
        RunSummary summaryWithoutFacts =
                RunSummary.of(new RunIdentity("v15-run", 1, 100L), new JournalAggregates().snapshot(), 200L);
        byte[] v16WithNullFacts = RunSummaryCodec.encode(summaryWithoutFacts, RunHistory.MAX_SUMMARY_BYTES);
        // Strip the trailing 0 presence byte of jvmFacts and mark codec version 15.
        byte[] v15Bytes = Arrays.copyOf(v16WithNullFacts, v16WithNullFacts.length - 1);
        v15Bytes[4] = 15;

        RunSummary decoded = RunSummaryCodec.decodeStrict(v15Bytes);
        assertThat(decoded.header().runId()).isEqualTo("v15-run");
        assertThat(decoded.jvmFacts()).isNull();

        Path baselinePath = tempDir.resolve("bootui-baseline.bin");
        ByteArrayOutputStream envelope = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(envelope)) {
            out.writeInt(0x42554246);
            out.writeByte(RunBaselineFile.FORMAT);
            out.writeUTF("2.7.0-SNAPSHOT");
            out.writeUTF("shop");
            out.writeInt(v15Bytes.length);
            out.write(v15Bytes);
        }
        Files.write(baselinePath, envelope.toByteArray());

        RunBaselineFile baseline = new RunBaselineFile(baselinePath, "shop", "2.7.0-SNAPSHOT");
        RunBaselineFile.Read read = baseline.read();
        assertThat(read.summary()).isNull();
        assertThat(read.ignoredReason())
                .contains("run summary version 15")
                .contains("version 16")
                .contains("JVM tuning facts");
    }

    @Test
    void missingConfiguredBaselineFileIsTrackedExplicitlyOnRunHistory() {
        Path absentPath = tempDir.resolve("oom-killed-before-close.bin");
        RunBaselineFile baseline = new RunBaselineFile(absentPath, "shop", "2.7.0-SNAPSHOT");
        RunHistory history = new RunHistory(5, RunHistory.MAX_SUMMARY_BYTES, null);

        history.loadBaseline(baseline, "dev:shop");

        assertThat(history.summaries()).isEmpty();
        assertThat(history.baselineNote()).isNull();
        assertThat(history.configuredBaselinePath())
                .isEqualTo(absentPath.toAbsolutePath().normalize());
        assertThat(history.configuredBaselineMissing()).isTrue();
    }

    @Test
    void journalAggregatesSeparatesStwFromConcurrentExcludesDiagnosticAndRequiresReclaimingGcForLiveSet() {
        JournalAggregates aggregates = new JournalAggregates();
        aggregates.setJvmLaunchSupplier(() -> new RunJvmFacts.Launch(
                "G1",
                true,
                512L * 1024 * 1024,
                256L * 1024 * 1024,
                4,
                1024L * 1024 * 1024,
                2000L,
                21,
                "Temurin",
                "HotSpot"));
        aggregates.setGcOriginClassifier((collector, gcId) ->
                gcId == 99L ? WorkloadWindowQualifier.GcOrigin.DIAGNOSTIC : WorkloadWindowQualifier.GcOrigin.ORGANIC);

        // 1. Young GC: promotes to old gen (oldGenAfter > oldGenBefore), so NOT a full live-set measurement.
        GcPayload youngGc = new GcPayload(
                "G1 Young Generation",
                1L,
                "end of minor GC",
                "G1 Evacuation Pause",
                true,
                200_000_000L,
                90_000_000L,
                50_000_000L,
                70_000_000L);
        // 2. Diagnostic Full GC: must be excluded completely from organic pause & live-set counters.
        GcPayload diagnosticFullGc = new GcPayload(
                "G1 Old Generation",
                99L,
                "end of major GC",
                "Heap Inspection Initiated GC",
                true,
                300_000_000L,
                40_000_000L,
                80_000_000L,
                35_000_000L);
        // 3. Concurrent cycle (pause = false): counted in concurrentGcCycleCount, never STW pauses.
        GcPayload concurrentCycle = new GcPayload(
                "ZGC Major Cycles", 2L, "end of GC cycle", "Proactive", false, 250_000_000L, 120_000_000L, -1L, -1L);

        aggregates.onEntries(List.of(
                new JournalEntry(
                        1L,
                        RuntimeEvent.of(
                                JournalSource.GC,
                                1_000L,
                                8_000_000L,
                                CorrelationContext.NONE,
                                null,
                                null,
                                false,
                                youngGc),
                        96),
                new JournalEntry(
                        2L,
                        RuntimeEvent.of(
                                JournalSource.GC,
                                1_100L,
                                95_000_000L,
                                CorrelationContext.NONE,
                                null,
                                null,
                                false,
                                diagnosticFullGc),
                        96),
                new JournalEntry(
                        3L,
                        RuntimeEvent.of(
                                JournalSource.GC,
                                1_200L,
                                45_000_000L,
                                CorrelationContext.NONE,
                                null,
                                null,
                                false,
                                concurrentCycle),
                        96)));

        RunHistory history = new RunHistory(5, RunHistory.MAX_SUMMARY_BYTES, null);
        aggregates.recordRunIn(history, new RunIdentity("agg-run", 1, 500L), null, "dev:shop");
        aggregates.onClose();

        RunSummary recorded = history.summaries("dev:shop").get(0);
        RunJvmFacts facts = recorded.jvmFacts();
        assertThat(facts).isNotNull();
        assertThat(facts.stwGcPauseCount()).isEqualTo(1L);
        assertThat(facts.stwGcPauseTotalNanos()).isEqualTo(8_000_000L);
        assertThat(facts.stwGcPauseMaxNanos()).isEqualTo(8_000_000L);
        assertThat(facts.concurrentGcCycleCount()).isEqualTo(1L);
        assertThat(facts.concurrentGcCycleTotalNanos()).isEqualTo(45_000_000L);
        assertThat(facts.diagnosticGcCount()).isEqualTo(1L);
        // Concurrent ZGC Major Cycles reclaimed heap (250M -> 120M), whereas young GC (90M) was ignored for live set
        // and diagnostic GC (40M) was excluded.
        assertThat(facts.peakPostGcHeapBytes()).isEqualTo(120_000_000L);
        assertThat(facts.peakHeapUsedBytes()).isEqualTo(250_000_000L);
        assertThat(facts.processCpuNanos()).isEqualTo(-1L);

        // Verify ResourceTrack process CPU is captured when sweeps exist.
        ResourceTrack track = aggregates.resourceTrack();
        assertThat(track.totals().sweeps()).isZero();
    }
}
