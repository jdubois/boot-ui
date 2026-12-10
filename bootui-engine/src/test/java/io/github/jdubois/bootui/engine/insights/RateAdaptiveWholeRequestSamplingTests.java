package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeRunChangeDto;
import io.github.jdubois.bootui.core.dto.RuntimeRunComparisonDto;
import io.github.jdubois.bootui.engine.cache.CacheActivityRecorder;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.exceptions.ExceptionStore;
import io.github.jdubois.bootui.engine.journal.ApplicationFrames;
import io.github.jdubois.bootui.engine.journal.ComparabilityFacts;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RouteStats;
import io.github.jdubois.bootui.engine.journal.JournalCompleteness;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.OrmSessionEvents;
import io.github.jdubois.bootui.engine.journal.RequestSamplingSettings;
import io.github.jdubois.bootui.engine.journal.RequestTiming;
import io.github.jdubois.bootui.engine.journal.RunHistory;
import io.github.jdubois.bootui.engine.journal.RunStart;
import io.github.jdubois.bootui.engine.journal.RunSummary;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.restclienttrace.RestClientTraceRecorder;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import io.github.jdubois.bootui.engine.transactions.TransactionRecorder;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RateAdaptiveWholeRequestSamplingTests {

    @Test
    void unsampledRoutineRequestsSkipRecordersWhilePreservingRouteAggregatesNotExercisedAndZeroFalsePositives()
            throws Exception {
        RuntimeJournalSettings settings =
                RuntimeJournalSettings.defaults().withSampling(new RequestSamplingSettings(true, 10, 4, 2));
        try (RuntimeJournal journal = new RuntimeJournal(settings, new RunIdentity("sampled-run", 2, 1_000L));
                OrmSessionEvents.Publisher ormPublisher = new OrmSessionEvents.Publisher()) {
            JournalAggregates aggregates = new JournalAggregates();
            List<MappingDto> mappings = List.of(
                    new MappingDto("GET", "/owners/{id}", "OwnerController#show", null, null),
                    new MappingDto("GET", "/vets", "VetController#list", null, null),
                    new MappingDto("POST", "/owners/{id}/pets", "PetController#create", null, null));
            aggregates.setDeclaredRoutes(() -> RouteTemplateResolver.of(mappings));
            journal.addListener(aggregates);
            ormPublisher.setRuntimeEventSink(journal);

            SqlTraceRecorder sql = new SqlTraceRecorder(true, true, true, true, 200, 100, 2048, 256, 3);
            sql.setRuntimeEventSink(journal);
            sql.registerCaptureSource("main", SqlPayload.Provenance.EXECUTION);

            CacheActivityRecorder cache = new CacheActivityRecorder(true, 200);
            cache.markInstrumentedManager("cacheManager");
            cache.setRuntimeEventSink(journal);

            TransactionRecorder tx = new TransactionRecorder(true, true, 200, 500, 500, sql);
            tx.setRuntimeEventSink(journal);

            RestClientTraceRecorder rest = new RestClientTraceRecorder(true, true, false, true, 200, 500, 512, 128, 5);
            rest.setRuntimeEventSink(journal);

            ExceptionStore exceptions = new ExceptionStore(50, 10, 20);
            exceptions.setRuntimeEventSink(journal);

            RuntimeInsightsService insights = new RuntimeInsightsService(
                    journal, () -> RouteTemplateResolver.of(mappings), panel -> true, InsightsStack.SPRING_MVC, null);
            insights.setDeclaredRoutes(() -> mappings, aggregates::routeLabels);
            insights.setCacheCapture(() -> CacheCapture.of(cache));
            insights.setProxyBoundaries(frame -> frame.startsWith("com.example.OwnerService#find")
                    ? new ProxyBoundaries.Boundary(true, Set.of("owners"), false, "cacheManager", null)
                    : ProxyBoundaries.Boundary.NONE);

            int sampledCount = 0;
            int unsampledCount = 0;
            // Drive 50 routine requests to GET /owners/{id} and 2 requests to GET /vets, leaving POST /owners/{id}/pets
            // unexercised.
            for (int i = 1; i <= 50; i++) {
                boolean sampled = journal.sampleRequest("GET", "/owners/" + i);
                if (sampled) {
                    sampledCount++;
                } else {
                    unsampledCount++;
                }
                CorrelationContext ctx = CorrelationContext.forRequest("req-" + i, sampled)
                        .withRoute("/owners/{id}", "OwnerController#show");
                try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(ctx)) {
                    long txId = tx.beginTransaction(
                            "com.example.OwnerService.find", true, "READ_COMMITTED", "http-1", null);
                    cache.recordMiss("cacheManager", "owners", i);
                    OrmSessionEvents.Session session = OrmSessionEvents.open();
                    if (session != null) {
                        session.statementStart();
                        session.statementEnd();
                        session.end("default");
                    }
                    var checkout = sql.checkoutConnection("main", 100_000L);
                    sql.recordNanos(
                            SqlTraceRecorder.StatementType.PREPARED,
                            SqlTraceRecorder.Category.SELECT,
                            "select id, name from owners where id = ?",
                            List.of(String.valueOf(i)),
                            1_500_000L,
                            true,
                            null,
                            null,
                            0,
                            "c1",
                            "http-1",
                            "main",
                            false);
                    sql.releaseConnection(checkout);
                    rest.record(
                            "GET",
                            "http://billing/check",
                            "billing",
                            "/check",
                            200,
                            5,
                            true,
                            null,
                            "RestClient",
                            Map.of(),
                            "http-1");
                    tx.completeTransaction(txId, TransactionRecorder.Status.COMMITTED, null);
                    if (sampled) {
                        journal.offer(RuntimeEvent.of(
                                JournalSource.HTTP,
                                2_000L + i,
                                4_000_000L,
                                ctx,
                                "http-1",
                                null,
                                false,
                                new HttpPayload(
                                        "GET",
                                        "/owners/" + i,
                                        "/owners/{id}",
                                        null,
                                        200,
                                        null,
                                        new RequestTiming(1_000_000L, -1, 100_000L, 3_500_000L),
                                        false,
                                        true)));
                    } else {
                        journal.recordUnsampledRequest(
                                "GET",
                                "/owners/" + i,
                                "/owners/{id}",
                                null,
                                200,
                                2_000L + i,
                                4_000_000L,
                                ctx.requestId());
                    }
                }
            }

            // Low-traffic /vets route is still sampled via per-route floor!
            for (int v = 1; v <= 2; v++) {
                boolean sampled = journal.sampleRequest("GET", "/vets");
                assertThat(sampled).isTrue();
                sampledCount++;
                CorrelationContext ctx =
                        CorrelationContext.forRequest("vet-" + v, true).withRoute("/vets", "VetController#list");
                try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(ctx)) {
                    journal.offer(RuntimeEvent.of(
                            JournalSource.HTTP,
                            3_000L + v,
                            2_000_000L,
                            ctx,
                            "http-1",
                            null,
                            false,
                            new HttpPayload("GET", "/vets", "/vets", null, 200)));
                }
            }

            // Simulate an unsampled request that hits a slow SQL query inside @Transactional @Cacheable and fails 500:
            // Both the slow SQL, exception, and 500 HTTP exchange are tail-rescued without false ProxyBypass!
            CorrelationContext failingUnsampled = CorrelationContext.forRequest("rescued-500", false)
                    .withRoute("/owners/{id}", "OwnerController#show");
            try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(failingUnsampled)) {
                long txId =
                        tx.beginTransaction("com.example.OwnerService.find", false, "READ_COMMITTED", "http-1", null);
                cache.recordMiss("cacheManager", "owners", 999);
                // Rescued slow SQL with @Transactional @Cacheable frame, while CACHE event was skipped!
                journal.offer(RuntimeEvent.of(
                        JournalSource.SQL,
                        4_000L,
                        150_000_000L,
                        failingUnsampled,
                        "http-1",
                        null,
                        true,
                        new SqlPayload(
                                "select id, name from owners where id = ?",
                                "OwnerService.java:42",
                                "main",
                                true,
                                ApplicationFrames.of(List.of("com.example.OwnerService#find(OwnerService.java:42)")),
                                null,
                                500_000_000L,
                                0L,
                                SqlPayload.Provenance.EXECUTION,
                                1,
                                null)));
                exceptions.record(
                        new SQLException("Lock timeout"),
                        "http-1",
                        "GET",
                        "/owners/999",
                        "OwnerController#show",
                        "web");
                tx.completeTransaction(txId, TransactionRecorder.Status.ROLLED_BACK, "Lock timeout");
                journal.offer(RuntimeEvent.of(
                        JournalSource.HTTP,
                        4_000L,
                        160_000_000L,
                        failingUnsampled,
                        "http-1",
                        null,
                        true,
                        new HttpPayload("GET", "/owners/999", "/owners/{id}", null, 500, null, null, false, false)));
            }

            // Simulate an unsampled fast 200 OK request that logged/rescued one child event: must not leak pending!
            CorrelationContext fastWithRescuedChild = CorrelationContext.forRequest("fast-rescued-child", false)
                    .withRoute("/owners/{id}", "OwnerController#show");
            try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(fastWithRescuedChild)) {
                sql.failConnectionCheckout(
                        "main", 4_500L, 600_000_000L, 5_000_000L, new SQLException("Pool busy", "08001"));
                journal.recordUnsampledRequest(
                        "GET", "/owners/1000", "/owners/{id}", null, 200, 4_500L, 8_000_000L, "fast-rescued-child");
            }

            assertThat(journal.awaitDrained(Duration.ofSeconds(10))).isTrue();

            assertThat(unsampledCount).isGreaterThan(30);
            assertThat(journal.lossHorizonMillis())
                    .as("adaptive sampling never trips lossHorizonMillis")
                    .isNull();
            assertThat(sql.recent())
                    .hasSize(sampledCount - 2); // Only the sampled /owners/{id} queries entered panel buffer!
            assertThat(cache.recentEvents()).hasSize(sampledCount - 2);
            assertThat(rest.recent()).hasSize(sampledCount - 2);

            var snap = aggregates.snapshot();
            assertThat(snap.run().unattributedRequests())
                    .as("orphan rescued children drained cleanly")
                    .isZero();
            assertThat(JournalCompleteness.limited(snap)).isFalse();

            RouteStats ownersRoute = snap.routes().stream()
                    .filter(r -> r.route().equals("GET /owners/{id}"))
                    .findFirst()
                    .orElseThrow();
            assertThat(ownersRoute.requests()).isEqualTo(52); // 50 + rescued-500 + fast-rescued-child
            assertThat(ownersRoute.sampledRequests()).isEqualTo(sampledCount - 2);
            assertThat(ownersRoute.statusClasses().get(4)).isEqualTo(1L); // rescued 500 counted!

            RuntimeInsightsReportDto report = insights.report();
            assertThat(RuntimeInsightsAgentView.list(report, "all", 50).completeWindow())
                    .as("CI runtime security gates treat adaptive-sampled runs as partial capture")
                    .isFalse();
            assertThat(report.notExercised()).containsExactly("POST /owners/{id}/pets");
            assertThat(report.observations())
                    .filteredOn(obs -> obs.kind().equals(ProxyBypass.KIND))
                    .as("tail-rescued SQL without CACHE child never triggers false ProxyBypass")
                    .isEmpty();
            assertThat(report.observations())
                    .filteredOn(obs -> obs.kind().equals(ExceptionHotspots.KIND))
                    .as("tail-rescued 500 exception still surfaces in ExceptionHotspots")
                    .isNotEmpty();
            assertThat(report.limitations())
                    .anyMatch(line -> line.contains("Adaptive sampling kept ")
                            && line.contains(
                                    "route counts, latency percentiles, errors, and slow requests cover all traffic."));
            assertThat(report.limitations())
                    .allSatisfy(line -> assertThat(UserFacingPlanJargonTests.PLAN_JARGON
                                    .matcher(line)
                                    .find())
                            .isFalse());

            // Verify RunComparison uses sampledRequests denominator rather than reporting a fake SQL drop!
            RunStart runStart = new RunStart(
                    100L,
                    List.of(),
                    new ComparabilityFacts(
                            List.of("dev"),
                            Map.of("main", "jdbc:h2:mem"),
                            "caffeine",
                            true,
                            JournalSource.all().stream()
                                    .map(JournalSource::propertyName)
                                    .toList()));
            JournalAggregates baselineAgg = new JournalAggregates();
            try (RuntimeJournal baselineJournal =
                    new RuntimeJournal(RuntimeJournalSettings.defaults(), new RunIdentity("base-run", 1, 500L))) {
                baselineJournal.addListener(baselineAgg);
                for (int i = 1; i <= 10; i++) {
                    CorrelationContext bCtx = CorrelationContext.forRequest("b-" + i);
                    baselineJournal.offer(RuntimeEvent.of(
                            JournalSource.SQL,
                            500L + i,
                            1_000_000L,
                            bCtx,
                            "http-1",
                            null,
                            false,
                            new SqlPayload("select id, name from owners where id = ?", null, "main", false)));
                    baselineJournal.offer(RuntimeEvent.of(
                            JournalSource.HTTP,
                            500L + i,
                            4_000_000L,
                            bCtx,
                            "http-1",
                            null,
                            false,
                            new HttpPayload("GET", "/owners/" + i, "/owners/{id}", null, 200)));
                }
                assertThat(baselineJournal.awaitDrained(Duration.ofSeconds(10))).isTrue();
            }
            RunSummary previousSummary = RunSummary.of(
                    new RunIdentity("base-run", 1, 500L),
                    "rate-adaptive-test-app",
                    baselineAgg.snapshot(),
                    runStart,
                    null,
                    null,
                    900L);
            RunSummary currentEncoded =
                    RunSummary.of(journal.run(), "rate-adaptive-test-app", snap, runStart, null, null, 5_000L);
            // Round-trip through RunHistory / RunSummaryCodec to verify sampledRequests persistence too!
            RunHistory history = RunHistory.shared();
            history.record(previousSummary);
            history.record(currentEncoded);
            RunSummary roundTrippedCurrent =
                    history.summaries("rate-adaptive-test-app").get(0);

            RuntimeRunComparisonDto comparison = RunComparison.compare(
                    journal.run(),
                    roundTrippedCurrent.aggregates(),
                    runStart,
                    previousSummary,
                    List.of(previousSummary.header()),
                    null,
                    null);
            assertThat(comparison.behavior())
                    .extracting(RuntimeRunChangeDto::kind)
                    .as(
                            "1 SQL statement per sampled request in both runs produces no false statements-per-request drop")
                    .doesNotContain("statements-per-request", "gone-statement");
        }
    }
}
