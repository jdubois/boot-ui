package io.github.jdubois.bootui.engine.journal;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.journal.JournalAggregates.AggregatesSnapshot;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RouteStats;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RunStats;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WorkloadComparabilityTests {

    @Test
    void comparableRunsPassWhenFactsMixVolumeAndFailureRateMatch() {
        RunStart start = new RunStart(
                100L,
                List.of(),
                ComparabilityFacts.of(
                        List.of("dev"),
                        Map.of("primary", "jdbc:postgresql://localhost:5432/app"),
                        "CaffeineCacheManager",
                        true,
                        Set.of(JournalSource.HTTP, JournalSource.SQL, JournalSource.CONNECTION)));

        AggregatesSnapshot previous =
                snapshot(List.of(route("GET /owners", 80, 0), route("POST /visits", 20, 1)), 100, 1);
        AggregatesSnapshot current =
                snapshot(List.of(route("GET /owners", 76, 0), route("POST /visits", 24, 1)), 100, 1);

        WorkloadComparability.Verdict verdict = WorkloadComparability.evaluate(current, start, previous, start);

        assertThat(verdict.comparable()).isTrue();
        assertThat(verdict.reasons()).isEmpty();
        assertThat(verdict.mixDistance()).isLessThanOrEqualTo(0.05);
    }

    @Test
    void rejectsRunsWithDifferentDatabaseDifferentMixLowSampleOrHighFailureShift() {
        RunStart pgStart = new RunStart(
                100L,
                List.of(),
                ComparabilityFacts.of(
                        List.of("dev"),
                        Map.of("primary", "jdbc:postgresql://localhost:5432/app"),
                        "none",
                        false,
                        Set.of(JournalSource.HTTP)));
        RunStart h2Start = new RunStart(
                100L,
                List.of(),
                ComparabilityFacts.of(
                        List.of("dev"),
                        Map.of("primary", "jdbc:h2:mem:test"),
                        "none",
                        false,
                        Set.of(JournalSource.HTTP)));

        AggregatesSnapshot healthy = snapshot(List.of(route("GET /owners", 50, 0)), 50, 0);
        AggregatesSnapshot differentRoute = snapshot(List.of(route("GET /vets", 50, 0)), 50, 0);
        AggregatesSnapshot failing = snapshot(List.of(route("GET /owners", 50, 25)), 50, 25);
        AggregatesSnapshot tiny = snapshot(List.of(route("GET /owners", 3, 0)), 3, 0);

        assertThat(WorkloadComparability.evaluate(healthy, pgStart, healthy, h2Start)
                        .comparable())
                .isFalse();
        assertThat(WorkloadComparability.evaluate(differentRoute, pgStart, healthy, pgStart)
                        .comparable())
                .isFalse();
        assertThat(WorkloadComparability.evaluate(failing, pgStart, healthy, pgStart)
                        .comparable())
                .isFalse();
        assertThat(WorkloadComparability.evaluate(tiny, pgStart, healthy, pgStart)
                        .comparable())
                .isFalse();
    }

    @Test
    void handlesBackgroundOnlyExecutionsNullOverflowSourceAndCompletenessLimitations() {
        List<JournalAggregates.ExecutionStats> healthyJobs = List.of(
                new JournalAggregates.ExecutionStats(JournalSource.SCHEDULED, route("scheduled Jobs.sync", 40, 0)),
                new JournalAggregates.ExecutionStats(null, route("Other", 10, 0)));
        List<JournalAggregates.ExecutionStats> failingJobs = List.of(
                new JournalAggregates.ExecutionStats(JournalSource.SCHEDULED, route("scheduled Jobs.sync", 40, 20)),
                new JournalAggregates.ExecutionStats(null, route("Other", 10, 0)));

        AggregatesSnapshot before = new AggregatesSnapshot(
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new RunStats(Map.of(), Map.of(), 1_000L, 11_000L, 0L, 0L, 0L, 0L),
                Map.of("executions", 3L),
                healthyJobs,
                true);
        AggregatesSnapshot afterHealthy = new AggregatesSnapshot(
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new RunStats(Map.of(), Map.of(), 1_000L, 11_000L, 0L, 0L, 0L, 0L),
                Map.of("executions", 3L, "journal:dropped:scheduled", 2L),
                healthyJobs,
                true);
        AggregatesSnapshot afterFailing = new AggregatesSnapshot(
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new RunStats(Map.of(), Map.of(), 1_000L, 11_000L, 0L, 0L, 0L, 0L),
                Map.of(),
                failingJobs,
                true);

        WorkloadComparability.Verdict ok = WorkloadComparability.evaluate(afterHealthy, null, before, null);
        assertThat(ok.comparable()).isTrue();
        assertThat(ok.currentUnits()).isEqualTo(50L);
        assertThat(ok.limitations()).anyMatch(msg -> msg.contains("Other"));
        assertThat(ok.limitations()).anyMatch(msg -> msg.contains("dropped"));

        WorkloadComparability.Verdict failShift = WorkloadComparability.evaluate(afterFailing, null, before, null);
        assertThat(failShift.comparable()).isFalse();
        assertThat(failShift.reasons()).anyMatch(msg -> msg.contains("failure rate"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new WorkloadComparability.Options(10L, 0.25, 0.10, Double.POSITIVE_INFINITY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static RouteStats route(String name, long requests, long status5xx) {
        return new RouteStats(
                name,
                requests,
                List.of(0L, requests - status5xx, 0L, 0L, status5xx),
                new LatencyHistogram(),
                Map.of(),
                Map.of(),
                Map.of(),
                0L,
                JournalAggregates.RouteResources.NONE,
                new LatencyHistogram(),
                0L,
                0L,
                JournalAggregates.RouteAuthorization.NONE);
    }

    private static AggregatesSnapshot snapshot(List<RouteStats> routes, long requests, long failed) {
        return new AggregatesSnapshot(
                routes,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new RunStats(Map.of(), Map.of(), 1_000L, 11_000L, requests, failed, 0L, 0L),
                Map.of(),
                List.of(),
                true);
    }
}
