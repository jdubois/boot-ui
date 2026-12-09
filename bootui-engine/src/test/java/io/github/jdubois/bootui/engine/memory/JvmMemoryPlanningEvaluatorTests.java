package io.github.jdubois.bootui.engine.memory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.JvmMemoryPlanningNotesDto;
import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmMemoryPlanningEvaluatorTests {

    private static final long MB = 1024L * 1024L;

    @TempDir
    Path tempDir;

    private final JvmMemoryPlanningEvaluator evaluator = new JvmMemoryPlanningEvaluator();

    @Test
    void preservesNullForUnknownObservationsWithoutSubstitutingZero() {
        JvmMemoryPlanningEvaluator.PlanningInputs inputs = new JvmMemoryPlanningEvaluator.PlanningInputs(
                -1L,
                -1L,
                -1L,
                -1L,
                -1L,
                -1L,
                -1L,
                OptionalLong.empty(),
                4_000,
                30,
                OptionalLong.empty(),
                OptionalLong.empty(),
                null,
                List.of());

        JvmMemoryPlanningNotesDto notes = evaluator.evaluate(inputs, null, null);

        assertThat(notes.budgetFeasible()).isTrue();
        assertThat(notes.targetBudgetBytes()).isNull();
        assertThat(notes.observedHeapUsedBytes()).isNull();
        assertThat(notes.observedHeapCommittedBytes()).isNull();
        assertThat(notes.observedHeapMaxBytes()).isNull();
        assertThat(notes.observedMetaspaceUsedBytes()).isNull();
        assertThat(notes.observedMetaspaceCommittedBytes()).isNull();
        assertThat(notes.observedCodeCacheCommittedBytes()).isNull();
        assertThat(notes.observedDirectBufferUsedBytes()).isNull();
        assertThat(notes.cgroupLimitBytes()).isNull();
        assertThat(notes.cgroupCurrentBytes()).isNull();
        assertThat(notes.recommendedMinHeapBytes()).isNull();
        assertThat(notes.recommendedMaxHeapBytes()).isNull();
        assertThat(notes.accountingNotes())
                .anyMatch(note -> note.contains("Direct NIO buffer pool metrics are unavailable"))
                .anyMatch(note -> note.contains("Named Metaspace pool commitment is unavailable"));
    }

    @Test
    void warnsWhenZgcHasEqualXmsAndXmxAndDistinguishesInitialRamPercentageAndMetaspaceCaps() {
        JvmMemoryPlanningEvaluator.PlanningInputs inputs = new JvmMemoryPlanningEvaluator.PlanningInputs(
                512 * MB,
                180 * MB,
                512 * MB,
                512 * MB,
                55 * MB,
                64 * MB,
                40 * MB,
                OptionalLong.of(12 * MB),
                9_000,
                45,
                OptionalLong.of(1536 * MB),
                OptionalLong.of(720 * MB),
                new MemoryContext.CgroupMemoryEvents(2L, 0L, 0L, 0L),
                List.of("-XX:+UseZGC", "-Xms512m", "-Xmx512m", "-XX:MaxMetaspaceSize=96m"));

        JvmWorkloadEvidenceDto zgcWorkload = workloadWithLiveSet("ZGC", true, 128 * MB, 0L);

        JvmMemoryPlanningNotesDto notes = evaluator.evaluate(inputs, null, zgcWorkload);

        assertThat(notes.budgetFeasible()).isTrue();
        assertThat(notes.targetBudgetBytes()).isEqualTo(1536 * MB);
        assertThat(notes.cgroupCurrentBytes()).isEqualTo(720 * MB);
        // ZGC concurrent headroom = 2.0x of 128 MiB live set = 256 MiB (>= 180 MiB heap used).
        assertThat(notes.recommendedMinHeapBytes()).isEqualTo(256 * MB);
        assertThat(notes.recommendedMaxHeapBytes()).isGreaterThan(notes.recommendedMinHeapBytes());
        assertThat(notes.initialMaxHeapNote())
                .contains("-Xms equal to -Xmx")
                .contains("ZUncommit")
                .contains("InitialRAMPercentage")
                .contains("MinHeapSize");
        assertThat(notes.metaspaceCapNote())
                .contains("MaxMetaspaceSize")
                .contains("OutOfMemoryError: Metaspace")
                .contains("lazy class loading");
        assertThat(notes.kubernetesRequestsVsLimitsNote())
                .contains("requests.memory")
                .contains("limits.memory")
                .contains("Guaranteed QoS");
        assertThat(notes.warnings())
                .anyMatch(w -> w.contains("ZGC is running with -Xms equal to -Xmx"))
                .anyMatch(w -> w.contains("-XX:MaxMetaspaceSize"))
                .anyMatch(w -> w.contains("memory.high throttling"));
    }

    @Test
    void reportsInfeasibleBudgetWhenLiveSetHeadroomOrNonHeapReservationsExceedTarget() {
        JvmMemoryPlanningEvaluator.PlanningInputs inputs = new JvmMemoryPlanningEvaluator.PlanningInputs(
                256 * MB,
                320 * MB,
                400 * MB,
                512 * MB,
                60 * MB,
                64 * MB,
                48 * MB,
                OptionalLong.of(16 * MB),
                8_000,
                60,
                OptionalLong.empty(),
                OptionalLong.empty(),
                null,
                List.of());

        // 300 MiB post-GC live set on ZGC with allocation stalls requires 2.5x = 750 MiB of heap, which cannot fit
        // inside a 1024 MiB total process budget once ~590 MiB of non-heap reservations and 10% headroom are taken.
        JvmWorkloadEvidenceDto stalledZgc = workloadWithLiveSet("ZGC", true, 300 * MB, 3L);

        JvmMemoryPlanningNotesDto infeasible = evaluator.evaluate(inputs, 1024L, stalledZgc);
        assertThat(infeasible.budgetFeasible()).isFalse();
        assertThat(infeasible.infeasibilityReason())
                .contains("Infeasible memory budget")
                .contains("post-GC live set");
        assertThat(infeasible.recommendedMaxHeapBytes()).isNull();

        JvmMemoryPlanningNotesDto negativeBudget = evaluator.evaluate(inputs, 0L, stalledZgc);
        assertThat(negativeBudget.budgetFeasible()).isFalse();
        assertThat(negativeBudget.targetBudgetBytes()).isNull();

        // Large uncollected host heapUsed (2560 MiB) with small post-GC live set (200 MiB) on a 2048 MiB target budget
        // must remain feasible (400 MiB required vs ~1257 MiB available) with an informational warning.
        JvmMemoryPlanningEvaluator.PlanningInputs laptopInputs = new JvmMemoryPlanningEvaluator.PlanningInputs(
                256 * MB,
                2560 * MB,
                4096 * MB,
                4096 * MB,
                60 * MB,
                64 * MB,
                48 * MB,
                OptionalLong.of(16 * MB),
                8_000,
                60,
                OptionalLong.empty(),
                OptionalLong.empty(),
                null,
                List.of("-XX:InitialHeapSize=4096m", "-XX:MaxHeapSize=4096m"));
        JvmMemoryPlanningNotesDto feasibleFromLiveSet =
                evaluator.evaluate(laptopInputs, 2048L, workloadWithLiveSet("ZGC", true, 200 * MB, 0L));
        assertThat(feasibleFromLiveSet.budgetFeasible()).isTrue();
        assertThat(feasibleFromLiveSet.recommendedMinHeapBytes()).isEqualTo(400 * MB);
        // -XX:InitialHeapSize does not set MinHeapSize, so it must NOT trigger the ZGC -Xms == -Xmx warning.
        assertThat(feasibleFromLiveSet.warnings())
                .noneMatch(w -> w.contains("ZGC is running with -Xms equal to -Xmx"))
                .anyMatch(w -> w.contains("Current uncollected heap usage"));

        // Running 512 MiB cgroup container with modest observed non-heap commitments (no explicit targetMemoryBudgetMb)
        // stays feasible with a reservation warning instead of falsely failing on Paketo's 240 MiB + 250-thread model.
        JvmMemoryPlanningEvaluator.PlanningInputs smallRunningPod = new JvmMemoryPlanningEvaluator.PlanningInputs(
                128 * MB,
                96 * MB,
                192 * MB,
                256 * MB,
                38 * MB,
                44 * MB,
                24 * MB,
                OptionalLong.of(8 * MB),
                6_500,
                24,
                OptionalLong.of(512 * MB),
                OptionalLong.of(310 * MB),
                null,
                List.of("-XX:+UseG1GC", "-Xmx256m"));
        JvmMemoryPlanningNotesDto smallPodNotes =
                evaluator.evaluate(smallRunningPod, null, workloadWithLiveSet("G1", true, 64 * MB, 0L));
        assertThat(smallPodNotes.budgetFeasible()).isTrue();
        assertThat(smallPodNotes.warnings())
                .anyMatch(w -> w.contains("Detected container memory limit (512 MiB) is tighter"));
    }

    @Test
    void containerCpuDetectorHonorsTighterAncestorQuotaAndReadsThrottlingCounters() throws IOException {
        Path root = tempDir.resolve("cgroup");
        Path pod = root.resolve("kubepods.slice/pod1");
        Path container = pod.resolve("app");
        Files.createDirectories(container);

        // Leaf container says "max 100000" while parent pod enforces 1.5 cores ("150000 100000").
        Files.writeString(container.resolve("cpu.max"), "max 100000\n");
        Files.writeString(pod.resolve("cpu.max"), "150000 100000\n");
        Files.writeString(
                pod.resolve("cpu.stat"), "usage_usec 900000\nnr_periods 200\nnr_throttled 17\nthrottled_usec 420000\n");

        ContainerCpuDetector detector = ContainerCpuDetector.fromDirectories(List.of(container, pod, root));
        ContainerCpuDetector.CgroupCpuSample sample = detector.detect();

        assertThat(sample.quotaCores()).hasValue(1.5);
        assertThat(sample.quotaMillicores()).hasValue(1500L);
        assertThat(sample.periods()).hasValue(200L);
        assertThat(sample.throttledPeriods()).hasValue(17L);
        assertThat(sample.throttledMicros()).hasValue(420_000L);

        assertThat(ContainerCpuDetector.disabled().detect().quotaCores()).isEmpty();
    }

    private static JvmWorkloadEvidenceDto workloadWithLiveSet(
            String collectorFamily, boolean generational, long liveSetBytes, long stalls) {
        return new JvmWorkloadEvidenceDto(
                true,
                "run-1",
                10_000L,
                40_000L,
                15_000L,
                true,
                "Steady-state window active.",
                collectorFamily,
                List.of(),
                generational,
                4L,
                12L,
                5L,
                null,
                2L,
                30L,
                0L,
                0L,
                stalls,
                "ZGC".equals(collectorFamily),
                liveSetBytes,
                "Post-reclaiming-GC occupancy.",
                32L * MB,
                100L,
                0L,
                3.3,
                2_000L,
                8_000L,
                15_000L,
                1L,
                45,
                50,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                List.of(),
                List.of());
    }
}
