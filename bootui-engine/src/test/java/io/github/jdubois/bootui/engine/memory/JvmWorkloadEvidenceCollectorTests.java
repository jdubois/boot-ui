package io.github.jdubois.bootui.engine.memory;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.GcPayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RunStartEvents;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.resources.GcPauseRange;
import io.github.jdubois.bootui.engine.resources.JfrProfiler;
import io.github.jdubois.bootui.engine.resources.ResourceUsage;
import io.github.jdubois.bootui.engine.threads.ThreadDumpService;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.io.IOException;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmWorkloadEvidenceCollectorTests {

    @TempDir
    Path tempDir;

    @Test
    void passiveEvidenceClassesNeverInvokeSafepointThreadDumpHistogramOrJfrStart() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importClasses(
                        JvmWorkloadEvidenceCollector.class,
                        JvmMemoryPlanningEvaluator.class,
                        ContainerCpuDetector.class);

        classes.forEach(clazz -> {
            clazz.getMethodCallsFromSelf().forEach(call -> {
                String targetOwner = call.getTargetOwner().getName();
                String targetName = call.getName();
                assertThat(targetOwner)
                        .as("%s must not call ThreadDumpService or MemoryCollector", clazz.getSimpleName())
                        .isNotIn(ThreadDumpService.class.getName(), MemoryCollector.class.getName());
                if (targetOwner.equals(ThreadMXBean.class.getName())) {
                    assertThat(targetName)
                            .as("%s must only read lightweight thread counts", clazz.getSimpleName())
                            .isNotIn(
                                    "dumpAllThreads",
                                    "findDeadlockedThreads",
                                    "findMonitorDeadlockedThreads",
                                    "getThreadInfo");
                }
                if (targetOwner.equals(JfrProfiler.class.getName())) {
                    assertThat(targetName)
                            .as("%s must never start a JFR session passively", clazz.getSimpleName())
                            .isNotEqualTo("start");
                }
            });
        });
    }

    @Test
    void excludesWarmupAndDiagnosticGcsAndHandlesSingleGenerationZgcMajorCyclesAndQuantization()
            throws InterruptedException, IOException {
        RunIdentity run = new RunIdentity("zgc-run", 1, 1_000L);
        try (RuntimeJournal journal = new RuntimeJournal(RuntimeJournalSettings.defaults(), run)) {
            JournalAggregates aggregates = new JournalAggregates();
            journal.addListener(aggregates);

            // Application ready at t = 2_000 ms; warmup = 10_000 ms -> steady-state starts at 12_000 ms.
            RunStartEvents.publish(journal, 2_000L, 1_000_000_000L, List.of(), List.of("dev"), Map.of(), null, false);

            AtomicLong uptime = new AtomicLong(1_000L);
            AtomicLong zgcCycles = new AtomicLong(1L);
            BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(
                    () -> new MemoryContext.GcSample(uptime.get(), 0L, 0L, Map.of("ZGC Cycles", zgcCycles.get())),
                    MemoryContext.GcEvent::unavailable,
                    true,
                    uptime::get);

            // Record diagnostic window covering ZGC Cycles id 2.
            tracker.run(() -> {
                uptime.set(15_000L);
                zgcCycles.set(2L);
            });

            // Pre-warmup request & GC at t = 5_000 ms (must be excluded).
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    5_000L,
                    50_000_000L,
                    CorrelationContext.forRequest("warmup-req"),
                    "worker",
                    null,
                    false,
                    new HttpPayload("GET", "/orders", "/orders", null, 200)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.GC,
                    5_500L,
                    2_000_000L,
                    CorrelationContext.NONE,
                    null,
                    null,
                    false,
                    new GcPayload("ZGC Cycles", 1L, "end of GC cycle", "Warmup", false, 400_000_000L, 350_000_000L)));

            // Steady-state diagnostic GC at t = 15_000 ms (id = 2 -> DIAGNOSTIC, must be excluded).
            journal.offer(RuntimeEvent.of(
                    JournalSource.GC,
                    15_000L,
                    10_000_000L,
                    CorrelationContext.NONE,
                    null,
                    null,
                    false,
                    new GcPayload(
                            "ZGC Cycles", 2L, "end of GC cycle", "System.gc()", false, 300_000_000L, 50_000_000L)));

            // Steady-state organic sub-ms ZGC pauses (0 ms and 1 ms) and major concurrent cycle (id = 3).
            journal.offer(RuntimeEvent.of(
                    JournalSource.GC,
                    16_000L,
                    0L,
                    CorrelationContext.NONE,
                    null,
                    null,
                    false,
                    new GcPayload(
                            "ZGC Pauses",
                            10L,
                            "end of GC pause",
                            "Allocation Rate",
                            true,
                            220_000_000L,
                            220_000_000L)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.GC,
                    16_050L,
                    1_000_000L,
                    CorrelationContext.NONE,
                    null,
                    null,
                    false,
                    new GcPayload(
                            "ZGC Pauses",
                            11L,
                            "end of GC pause",
                            "Allocation Stall",
                            true,
                            240_000_000L,
                            240_000_000L)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.GC,
                    16_200L,
                    35_000_000L,
                    CorrelationContext.NONE,
                    null,
                    null,
                    false,
                    new GcPayload(
                            "ZGC Cycles",
                            3L,
                            "end of GC cycle",
                            "Allocation Rate",
                            false,
                            240_000_000L,
                            140_000_000L,
                            -1L,
                            -1L)));

            // Steady-state HTTP requests at t = 17_000..22_000 ms (one overlapping ZGC pause 11).
            ResourceUsage pausedUsage = new ResourceUsage(
                    2_000_000L, 65_536L, 1, 0, null, 1L, List.of(new GcPauseRange("ZGC Pauses", 10L, 11L)), false);
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    17_000L,
                    8_000_000L,
                    CorrelationContext.forRequest("steady-1"),
                    "worker",
                    null,
                    false,
                    new HttpPayload("GET", "/orders", "/orders", null, 200, pausedUsage, null, false)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    20_000L,
                    4_000_000L,
                    CorrelationContext.forRequest("steady-2"),
                    "worker",
                    null,
                    false,
                    new HttpPayload("GET", "/orders", "/orders", null, 200)));

            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

            Path cgroupDir = tempDir.resolve("cgroup-v2");
            Files.createDirectories(cgroupDir);
            Files.writeString(cgroupDir.resolve("cpu.max"), "200000 100000\n");
            Files.writeString(cgroupDir.resolve("cpu.stat"), "nr_periods 100\nnr_throttled 4\nthrottled_usec 25000\n");
            ContainerCpuDetector cpuDetector = ContainerCpuDetector.fromDirectories(List.of(cgroupDir));

            // 1. Before warmup completes (now = 8_000 < 12_000): steadyStateReached = false, zero steady-state counts.
            JvmWorkloadEvidenceCollector duringWarmup = new JvmWorkloadEvidenceCollector(
                    journal,
                    aggregates,
                    tracker,
                    ContainerMemoryLimitDetector.disabled(),
                    cpuDetector,
                    () -> JfrProfiler.shared().snapshot(),
                    () -> new JvmWorkloadEvidenceCollector.ThreadCounts(32, 40),
                    () -> new JvmWorkloadEvidenceCollector.CollectorObservation(
                            "ZGC", List.of("ZGC Pauses", "ZGC Cycles"), false),
                    () -> 8_000L,
                    10_000L);
            JvmWorkloadEvidenceDto warmupDto = duringWarmup.collect();
            assertThat(warmupDto.steadyStateReached()).isFalse();
            assertThat(warmupDto.steadyStateRequestCount()).isZero();
            assertThat(warmupDto.organicStwGcCount()).isZero();
            assertThat(warmupDto.liveSetEstimateBytes()).isNull();

            // 2. After warmup completes (now = 22_000 >= 12_000): steady-state evidence populated accurately.
            JvmWorkloadEvidenceCollector steadyCollector = new JvmWorkloadEvidenceCollector(
                    journal,
                    aggregates,
                    tracker,
                    ContainerMemoryLimitDetector.disabled(),
                    cpuDetector,
                    () -> JfrProfiler.shared().snapshot(),
                    () -> new JvmWorkloadEvidenceCollector.ThreadCounts(32, 40),
                    () -> new JvmWorkloadEvidenceCollector.CollectorObservation(
                            "ZGC", List.of("ZGC Pauses", "ZGC Cycles"), false),
                    () -> 22_000L,
                    10_000L);

            JvmWorkloadEvidenceDto dto = steadyCollector.collect();
            assertThat(dto.steadyStateReached()).isTrue();
            assertThat(dto.windowStartEpochMillis()).isEqualTo(12_000L);
            assertThat(dto.collectorFamily()).isEqualTo("ZGC");
            assertThat(dto.generationalCollector()).isFalse();
            assertThat(dto.diagnosticGcExcludedCount()).isEqualTo(1L);
            assertThat(dto.organicStwGcCount()).isEqualTo(2L);
            assertThat(dto.organicStwGcTotalMillis()).isEqualTo(1L);
            assertThat(dto.organicStwGcMaxMillis()).isEqualTo(1L);
            assertThat(dto.concurrentCycleCount()).isEqualTo(1L);
            assertThat(dto.concurrentCycleTotalMillis()).isEqualTo(35L);
            assertThat(dto.allocationStallCount()).isEqualTo(1L);
            assertThat(dto.pauseQuantizationApplies()).isTrue();
            // Single-generation ZGC major cycle 3 reclaimed 240M -> 140M; warmup (350M) and diagnostic (50M) excluded.
            assertThat(dto.liveSetEstimateBytes()).isEqualTo(140_000_000L);
            assertThat(dto.steadyStateRequestCount()).isEqualTo(2L);
            assertThat(dto.gcOverlappingRequestCount()).isEqualTo(1L);
            assertThat(dto.cgroupCpuQuotaCores()).isEqualTo(2.0);
            assertThat(dto.cgroupCpuThrottledPeriods()).isEqualTo(4L);
            assertThat(dto.cgroupCpuThrottledMillis()).isEqualTo(25L);
            assertThat(dto.limitations())
                    .anyMatch(l -> l.contains("whole milliseconds") && l.contains("0-1 ms"))
                    .anyMatch(l -> l.contains("neither stop-the-world pause time nor CPU time"))
                    .anyMatch(l -> l.contains("correlation, not proof"));
        }
    }

    @Test
    void generationalYoungOnlyGcNeverPromotesYoungOccupancyToLiveSetEstimate() throws InterruptedException {
        RunIdentity run = new RunIdentity("g1-young-only", 1, 1_000L);
        try (RuntimeJournal journal = new RuntimeJournal(RuntimeJournalSettings.defaults(), run)) {
            JournalAggregates aggregates = new JournalAggregates();
            journal.addListener(aggregates);

            journal.offer(RuntimeEvent.of(
                    JournalSource.GC,
                    2_000L,
                    5_000_000L,
                    CorrelationContext.NONE,
                    null,
                    null,
                    false,
                    new GcPayload(
                            "G1 Young Generation",
                            1L,
                            "end of minor GC",
                            "G1 Evacuation Pause",
                            true,
                            180_000_000L,
                            95_000_000L,
                            60_000_000L,
                            80_000_000L)));
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

            JvmWorkloadEvidenceCollector collector = new JvmWorkloadEvidenceCollector(
                    journal,
                    aggregates,
                    new BootUiDiagnosticGcTracker(),
                    ContainerMemoryLimitDetector.disabled(),
                    ContainerCpuDetector.disabled(),
                    () -> JfrProfiler.shared().snapshot(),
                    () -> new JvmWorkloadEvidenceCollector.ThreadCounts(20, 25),
                    () -> new JvmWorkloadEvidenceCollector.CollectorObservation(
                            "G1", List.of("G1 Young Generation", "G1 Old Generation"), true),
                    () -> 10_000L,
                    0L);

            JvmWorkloadEvidenceDto dto = collector.collect();
            assertThat(dto.liveSetEstimateBytes()).isNull();
            assertThat(dto.liveSetBasis()).contains("Only minor/young GC collections occurred");
        }
    }
}
