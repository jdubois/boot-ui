package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.ConnectionPayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.OpenConnectionLease;
import io.github.jdubois.bootui.engine.journal.RestClientPayload;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.ThreadKind;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PoolDemandTests {

    private static final long MS = 1_000_000L;

    private final RuntimeJournal journal = new RuntimeJournal(
            new RuntimeJournalSettings(true, 50_000, 50_000_000L, 50_000, 10, 10, JournalSource.all()),
            RunIdentity.start());

    @AfterEach
    void close() {
        journal.close();
    }

    @Test
    void classifiesLiveExhaustionUsingInFlightOpenLeasesAndLabelsReplayAsLowerBound() throws Exception {
        // Two connections are still open (not yet released) when a third checkout times out on Quarkus <default>.
        OpenConnectionLease.Snapshot liveOpen = new OpenConnectionLease.Snapshot(
                List.of(
                        new OpenConnectionLease("<default>", 1_000L, 10 * MS, MS, "0000000000000001", null),
                        new OpenConnectionLease("<default>", 1_000L, 12 * MS, MS, "0000000000000002", null)),
                400 * MS,
                false,
                1L);

        CorrelationContext waiter = CorrelationContext.forRequest("0000000000000003");
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                1_020L,
                0L,
                waiter,
                "worker-3",
                ThreadKind.WORKER,
                true,
                new ConnectionFailurePayload("<default>", 250 * MS, 20 * MS, "java.sql.SQLException", null)));
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                1_020L,
                260 * MS,
                waiter,
                "worker-3",
                ThreadKind.WORKER,
                true,
                new HttpPayload("GET", "/orders/1", "/orders/{id}", null, 503)));
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        RuntimeInsightsService service = new RuntimeInsightsService(journal, null, null, InsightsStack.QUARKUS, null);
        service.setPoolFacts(name -> "default".equals(PoolFacts.canonicalizeDataSourceName(name))
                ? new PoolFacts("default", 2, 250L, true, 2)
                : null);
        service.setOpenConnections(() -> liveOpen);

        RuntimeInsightsReportDto report = service.report();
        RuntimeObservationDto found = report.observations().stream()
                .filter(o -> o.kind().equals(PoolDemand.KIND))
                .findFirst()
                .orElseThrow();

        assertThat(found.status()).isEqualTo("OBSERVED");
        assertThat(found.subject()).isEqualTo("default");
        assertThat(found.listed()).isFalse();
        assertThat(found.sentence()).contains("1 of 3 checkouts timed out").contains("needed at least 3 connections");
        assertThat(found.limitations())
                .anyMatch(l -> l.contains("loopback"))
                .anyMatch(l -> l.contains("garbage-collected without close()"));
    }

    @Test
    void ignoresColdCreationWaitAndMixedLongBackgroundLeasesWithoutFalseRetrogradeOrQueueing() throws Exception {
        long seq = 9_000L;
        for (int i = 0; i < 40; i++) {
            String reqId = String.format("%016x", ++seq);
            CorrelationContext ctx = CorrelationContext.forRequest(reqId);
            long wait = i == 0 ? 80 * MS : 100_000L;
            long obtain = (i + 1L) * 20 * MS;
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    3_000L + i * 20L,
                    2 * MS,
                    ctx,
                    "w-cold",
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("coldPool", wait, 1, obtain)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    3_000L + i * 20L,
                    wait + 3 * MS,
                    ctx,
                    "w-cold",
                    ThreadKind.WORKER,
                    false,
                    new HttpPayload("GET", "/cold/" + (i % 4), "/cold/{id}", null, 200)));
        }

        // Mixed cohort: two 5-second background leases overlapping fast 1 ms HTTP leases (kappa == 0) must not
        // manufacture retrograde.
        for (int bg = 0; bg < 2; bg++) {
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    4_000L,
                    5_000 * MS,
                    CorrelationContext.NONE,
                    "bg-" + bg,
                    ThreadKind.WORKER,
                    true,
                    new ConnectionPayload("mixedCohort", 0L, 1, 10 * MS + bg * 1_000L)));
        }
        for (int w = 0; w < 10; w++) {
            int lanes = 2 + w * 2;
            long wBase = 100 * MS + w * 300 * MS;
            for (int r = 0; r < 10; r++) {
                for (int lane = 0; lane < lanes; lane++) {
                    String reqId = String.format("%016x", ++seq);
                    CorrelationContext ctx = CorrelationContext.forRequest(reqId);
                    journal.offer(RuntimeEvent.of(
                            JournalSource.CONNECTION,
                            4_100L + w * 300L,
                            MS,
                            ctx,
                            "fast-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new ConnectionPayload("mixedCohort", 50_000L, 1, wBase + r * 5 * MS + lane * 1_000L)));
                }
            }
        }
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        RuntimeInsightsService service =
                new RuntimeInsightsService(journal, null, null, InsightsStack.SPRING_MVC, null);
        service.setPoolFacts(name -> switch (name) {
            case "coldPool" -> new PoolFacts("coldPool", 10, 30_000L, false, null);
            case "mixedCohort" -> new PoolFacts("mixedCohort", 40, 30_000L, false, null);
            default -> null;
        });

        assertThat(service.report().observations().stream()
                        .filter(o -> o.kind().equals(PoolDemand.KIND))
                        .toList())
                .isEmpty();
    }

    @Test
    void detectsRetrogradeLeaseTimeStretchingAcrossSteadyWindowsAndStaysSilentOnConnectErrorsAndMixShifts()
            throws Exception {
        UslModel retrogradeTruth = new UslModel(500.0, 0.08, 0.004); // N* = floor/ceil(sqrt(0.92 / 0.004)) = 15
        int[] windowConcurrencies = {2, 4, 6, 8, 12, 16, 20, 24, 28, 32};
        long cursorNanos = 10 * MS;
        long reqSeq = 100L;

        for (int w = 0; w < windowConcurrencies.length; w++) {
            int c = windowConcurrencies[w];
            long windowSpan = 200 * MS;
            long leaseNanos = Math.round(retrogradeTruth.leaseSecondsAt(c) * 1_000_000_000.0);
            int rounds = Math.max(4, (int) (windowSpan / Math.max(MS, leaseNanos)));
            for (int r = 0; r < rounds; r++) {
                long roundStart = cursorNanos + r * leaseNanos;
                for (int lane = 0; lane < c; lane++) {
                    String reqId = String.format("%016x", ++reqSeq);
                    CorrelationContext ctx = CorrelationContext.forRequest(reqId);
                    long obtain = roundStart + lane * 1_000L;
                    journal.offer(RuntimeEvent.of(
                            JournalSource.SQL,
                            2_000L + w * 200L,
                            leaseNanos,
                            ctx,
                            "worker-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new SqlPayload(
                                    "select * from accounts where id = ?",
                                    null,
                                    "primary",
                                    false,
                                    null,
                                    null,
                                    obtain + leaseNanos,
                                    0)));
                    journal.offer(RuntimeEvent.of(
                            JournalSource.CONNECTION,
                            2_000L + w * 200L,
                            leaseNanos,
                            ctx,
                            "worker-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new ConnectionPayload("primary", 50_000L, 1, obtain)));
                    journal.offer(RuntimeEvent.of(
                            JournalSource.HTTP,
                            2_000L + w * 200L,
                            leaseNanos + MS,
                            ctx,
                            "worker-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new HttpPayload("GET", "/accounts/1", "/accounts/{id}", null, 200)));
                }
            }
            cursorNanos += rounds * leaseNanos + 5 * MS;
        }
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        RuntimeInsightsService service =
                new RuntimeInsightsService(journal, null, null, InsightsStack.SPRING_MVC, null);
        service.setPoolFacts(
                name -> "primary".equals(name) ? new PoolFacts("primary", 40, 30_000L, false, null) : null);

        RuntimeObservationDto found = service.report().observations().stream()
                .filter(o -> o.kind().equals(PoolDemand.KIND))
                .findFirst()
                .orElseThrow();
        assertThat(found.status()).isEqualTo("OBSERVED");
        assertThat(found.sentence()).contains("USL fit R²=").containsPattern("peak throughput at 1[456] connections");
    }

    @Test
    void doesNotFabricateRetrogradeOnZeroCoherencyWorkloadWithRouteMixShiftOrNonSqlRemoteHold() throws Exception {
        // Windows 0..4 run fast route GET /ping (2 ms SQL); windows 5..9 switch to slow route POST /checkout (40 ms
        // remote call inside tx, kappa=0).
        Random rng = new Random(42L);
        long cursor = 10 * MS;
        long seq = 5_000L;
        for (int w = 0; w < 10; w++) {
            boolean slowMix = w >= 5;
            int lanes = slowMix ? 12 : 3;
            long hold = slowMix ? 40 * MS : 2 * MS;
            for (int r = 0; r < 6; r++) {
                long start = cursor + r * hold;
                for (int lane = 0; lane < lanes; lane++) {
                    String reqId = String.format("%016x", ++seq);
                    CorrelationContext ctx = CorrelationContext.forRequest(reqId);
                    long jitteredHold = hold + rng.nextInt(500_000);
                    long obtain = start + lane * 2_000L;
                    if (slowMix) {
                        journal.offer(RuntimeEvent.of(
                                JournalSource.REST_CLIENT,
                                5_000L + w * 300L,
                                38 * MS,
                                ctx,
                                "w-" + lane,
                                ThreadKind.WORKER,
                                false,
                                new RestClientPayload(
                                        "POST",
                                        "billing:8080",
                                        "/charge",
                                        200,
                                        "RestClient",
                                        false,
                                        null,
                                        obtain + 39 * MS,
                                        0)));
                    }
                    journal.offer(RuntimeEvent.of(
                            JournalSource.CONNECTION,
                            5_000L + w * 300L,
                            jitteredHold,
                            ctx,
                            "w-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new ConnectionPayload("mixed", 100_000L, 1, obtain)));
                    journal.offer(RuntimeEvent.of(
                            JournalSource.HTTP,
                            5_000L + w * 300L,
                            jitteredHold + MS,
                            ctx,
                            "w-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new HttpPayload(
                                    slowMix ? "POST" : "GET",
                                    slowMix ? "/checkout" : "/ping",
                                    slowMix ? "/checkout" : "/ping",
                                    null,
                                    200)));
                }
            }
            cursor += 6 * hold + 5 * MS;
        }
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        RuntimeInsightsService service =
                new RuntimeInsightsService(journal, null, null, InsightsStack.SPRING_MVC, null);
        service.setPoolFacts(name -> "mixed".equals(name) ? new PoolFacts("mixed", 30, 30_000L, false, null) : null);

        assertThat(service.report().observations().stream()
                        .filter(o -> o.kind().equals(PoolDemand.KIND))
                        .toList())
                .isEmpty();
    }

    @Test
    void deduplicatesOpenAndCompletedLeasesWithholdsOverlappingSqlAndDoesNotForceGrowthWhenP99MeetsTarget()
            throws Exception {
        // 1,000 sequential 1 ms checkouts + 2 concurrent 40 ms checkouts + 1 timeout at t=10_000 ms on a 2-conn pool:
        // replay at size=2 has p99 wait == 0 ms (<= 50 ms), so the sentence must not claim size >= 3 is needed.
        long seq = 20_000L;
        for (int i = 0; i < 1_000; i++) {
            String reqId = String.format("%016x", ++seq);
            CorrelationContext ctx = CorrelationContext.forRequest(reqId);
            long obtain = (i + 1L) * 5 * MS;
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    1_000L + i * 5L,
                    MS,
                    ctx,
                    "w-fast",
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("dupPool", 0L, 0, obtain)));
        }

        // Request holding 2 overlapping 40 ms leases where SQL ran for 35 ms on only one connection:
        // SQL hold decomposition must withhold overlapping multi-lease requests rather than counting 70 ms SQL.
        String multiReqId = String.format("%016x", ++seq);
        CorrelationContext multiCtx = CorrelationContext.forRequest(multiReqId);
        long spikeStart = 10_000L * MS;
        journal.offer(RuntimeEvent.of(
                JournalSource.SQL,
                11_000L,
                35 * MS,
                multiCtx,
                "w-multi",
                ThreadKind.WORKER,
                false,
                new SqlPayload("select 1", null, "dupPool", false, null, null, spikeStart + 36 * MS, 0)));
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                11_000L,
                40 * MS,
                multiCtx,
                "w-multi",
                ThreadKind.WORKER,
                false,
                new ConnectionPayload("dupPool", 0L, 1, spikeStart)));
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                11_000L,
                40 * MS,
                multiCtx,
                "w-multi",
                ThreadKind.WORKER,
                false,
                new ConnectionPayload("dupPool", 0L, 0, spikeStart + MS)));
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                11_000L,
                45 * MS,
                multiCtx,
                "w-multi",
                ThreadKind.WORKER,
                false,
                new HttpPayload("GET", "/multi", "/multi", null, 200)));

        // One timeout while both leases were held.
        String waiterId = String.format("%016x", ++seq);
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                11_005L,
                0L,
                CorrelationContext.forRequest(waiterId),
                "w-waiter",
                ThreadKind.WORKER,
                true,
                new ConnectionFailurePayload("dupPool", 30 * MS, spikeStart + 2 * MS, "java.sql.SQLException", null)));

        // PostgreSQL 57P03 (cannot_connect_now) and 53200 (out_of_memory) on an idle pool must classify as
        // connect/server errors rather than pool exhaustion or unclassified failures.
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                12_000L,
                0L,
                CorrelationContext.forRequest(String.format("%016x", ++seq)),
                "w-pg",
                ThreadKind.WORKER,
                true,
                new ConnectionFailurePayload(
                        "pgRecovering", 250 * MS, 50 * MS, "org.postgresql.util.PSQLException", "57P03")));
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                12_100L,
                0L,
                CorrelationContext.forRequest(String.format("%016x", ++seq)),
                "w-pg",
                ThreadKind.WORKER,
                true,
                new ConnectionFailurePayload(
                        "pgRecovering", 250 * MS, 400 * MS, "org.postgresql.util.PSQLException", "53200")));

        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        // Simulate openConnectionsSnapshot taken just before `spikeStart` lease completed (same obtainedNanos).
        OpenConnectionLease.Snapshot raceSnapshot = new OpenConnectionLease.Snapshot(
                List.of(new OpenConnectionLease("dupPool", 11_000L, spikeStart, 0L, multiReqId, null)),
                spikeStart + 20 * MS,
                false,
                0L);

        RuntimeInsightsService service =
                new RuntimeInsightsService(journal, null, null, InsightsStack.SPRING_MVC, null);
        service.setPoolFacts(name -> switch (name) {
            case "dupPool" -> new PoolFacts("dupPool", 2, 30L, false, null);
            case "pgRecovering" -> new PoolFacts("pgRecovering", 5, 250L, false, null);
            default -> null;
        });
        service.setOpenConnections(() -> raceSnapshot);

        List<RuntimeObservationDto> found = service.report().observations().stream()
                .filter(o -> o.kind().equals(PoolDemand.KIND))
                .toList();
        assertThat(found).singleElement().satisfies(obs -> {
            assertThat(obs.subject()).isEqualTo("dupPool");
            // Total attempts = 1,000 + 2 + 1 = 1003 (not 1004 — race open lease was deduplicated).
            assertThat(obs.sentence()).contains("1 of 1003 checkouts timed out after up to 30 ms");
            assertThat(obs.sentence()).doesNotContain("replaying the recorded arrivals needed");
            assertThat(obs.whatToCheck()).anyMatch(c -> c.contains("verify whether those checkouts were nested"));
        });
    }

    @Test
    void doesNotCountMicrosecondSubCapacityHandoffSpinsAsQueuedWaiters() throws Exception {
        // 8 concurrent checkouts on a max-10 pool where all 8 call getConnection() within the same 5 microseconds.
        long baseObtain = 50 * MS;
        for (int i = 0; i < 8; i++) {
            String reqId = String.format("%016x", 70_000 + i);
            CorrelationContext ctx = CorrelationContext.forRequest(reqId);
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    5_000L,
                    20 * MS,
                    ctx,
                    "w-" + i,
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("subCapPool", 5_000L, 1, baseObtain + i * 500L)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    5_000L,
                    22 * MS,
                    ctx,
                    "w-" + i,
                    ThreadKind.WORKER,
                    false,
                    new HttpPayload("GET", "/fast", "/fast", null, 200)));
        }
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        InsightsSnapshot snapshot = RuntimeInsightsService.projectHotForPoolSizing(
                journal,
                null,
                panel -> true,
                InsightsStack.SPRING_MVC,
                name -> "subCapPool".equals(name) ? new PoolFacts("subCapPool", 10, 30_000L, true, 10) : null,
                OpenConnectionLease.Snapshot.EMPTY);

        PoolDemand.Measurement m = PoolDemand.measure(snapshot).get("subCapPool");
        assertThat(m).isNotNull();
        assertThat(m.peakActiveConnections()).isEqualTo(8);
        assertThat(m.peakQueuedWaiters()).isZero();
        assertThat(m.p99QueueWaitNanos()).isZero();
    }

    @Test
    void countsSimultaneousBurstFullPoolWaitersAndAttributesTopNonSqlHoldRoute() throws Exception {
        // Simultaneous burst on a max-2 pool: all 4 requests call getConnection() at t = 10 ms before the first 2
        // finish obtaining connections at t = 10.01 ms; requests 3 and 4 wait 80 ms until t = 90.01 ms.
        long burstStart = 10 * MS;
        for (int i = 0; i < 4; i++) {
            String reqId = String.format("%016x", 80_000 + i);
            CorrelationContext ctx = CorrelationContext.forRequest(reqId);
            boolean waiter = i >= 2;
            long obtain = waiter ? burstStart + 80 * MS + i * 1_000L : burstStart + 10_000L + i * 1_000L;
            long wait = obtain - burstStart;
            long hold = 80 * MS;
            journal.offer(RuntimeEvent.of(
                    JournalSource.SQL,
                    6_000L,
                    5 * MS,
                    ctx,
                    "w-" + i,
                    ThreadKind.WORKER,
                    false,
                    new SqlPayload("select 1", null, "burstPool", true, null, null, obtain + 5 * MS, 1)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.REST_CLIENT,
                    6_000L,
                    70 * MS,
                    ctx,
                    "w-" + i,
                    ThreadKind.WORKER,
                    false,
                    new RestClientPayload(
                            "GET", "pricing:8080", "/quote", 200, "RestClient", false, null, obtain + 78 * MS, 0)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    6_000L,
                    hold,
                    ctx,
                    "w-" + i,
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("burstPool", wait, 1, obtain)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    6_000L,
                    wait + hold + MS,
                    ctx,
                    "w-" + i,
                    ThreadKind.WORKER,
                    false,
                    new HttpPayload("GET", "/orders/quote", "/orders/quote", null, 200)));
        }
        for (int i = 0; i < 12; i++) {
            String reqId = String.format("%016x", 81_000 + i);
            CorrelationContext ctx = CorrelationContext.forRequest(reqId);
            long obtain = 500 * MS + i * 10 * MS;
            journal.offer(RuntimeEvent.of(
                    JournalSource.SQL,
                    6_500L + i,
                    2 * MS,
                    ctx,
                    "w-fast",
                    ThreadKind.WORKER,
                    false,
                    new SqlPayload("select 1", null, "burstPool", true, null, null, obtain + 2 * MS, 1)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    6_500L + i,
                    2 * MS,
                    ctx,
                    "w-fast",
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("burstPool", 1_000L, 1, obtain)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    6_500L + i,
                    3 * MS,
                    ctx,
                    "w-fast",
                    ThreadKind.WORKER,
                    false,
                    new HttpPayload("GET", "/orders/fast", "/orders/fast", null, 200)));
        }
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        RuntimeInsightsService service =
                new RuntimeInsightsService(journal, null, null, InsightsStack.SPRING_MVC, null);
        service.setPoolFacts(name -> "burstPool".equals(name) ? new PoolFacts("burstPool", 2, 30_000L, true, 2) : null);

        RuntimeObservationDto obs = service.report().observations().stream()
                .filter(o -> o.kind().equals(PoolDemand.KIND) && "burstPool".equals(o.subject()))
                .findFirst()
                .orElseThrow();
        assertThat(obs.sentence()).contains("peak queue 2");
        assertThat(obs.whatToCheck()).anyMatch(c -> c.contains("led by `GET /orders/quote`"));
    }
}
