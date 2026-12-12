package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.RuntimeInsightCheckDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LargeResultSetTests {

    private final RuntimeJournal journal = new RuntimeJournal(
            new RuntimeJournalSettings(true, 10_000, 50_000_000, 10_000, 10, 10, JournalSource.all()),
            RunIdentity.start());
    private int requests;

    @AfterEach
    void close() {
        journal.close();
    }

    @Test
    void unpaginatedLargeFetchAndGrowthAreReportedWhileBoundedSmallPageIsNot() {
        request("/api/villains", select("select id, name from villain", "VillainService.all:46", 200L));
        request("/api/villains", select("select id, name from villain", "VillainService.all:46", 550L));
        request("/api/villains", select("select id, name from villain", "VillainService.all:46", 900L));
        for (int i = 0; i < 3; i++) {
            request(
                    "/api/villains/page",
                    select("select id, name from villain order by id limit ?", "VillainService.page:50", 20L));
        }

        RuntimeInsightsReportDto report = service().report();
        List<RuntimeObservationDto> found = observations(report);

        assertThat(found).singleElement().satisfies(o -> {
            assertThat(o.subject()).isEqualTo("GET /api/villains");
            assertThat(o.status()).isEqualTo("OBSERVED");
            assertThat(o.listed()).isTrue();
            assertThat(o.sentence())
                    .contains("traversed up to 900 JDBC rows")
                    .contains("without a row limit")
                    .contains("in 2 of 3 requests")
                    .contains("growing from 200 to 900 rows");
            assertThat(o.limitations()).anyMatch(l -> l.contains("SQL joins can multiply rows"));
        });
    }

    @Test
    void unboundedCompanionScanBesideBoundedPageOnSameTableIsReported() {
        for (int i = 0; i < 2; i++) {
            request(
                    "/api/records",
                    select(
                            "select id, amount from records where user_id = ? order by id limit ?",
                            "RecordResource.page:30",
                            20L),
                    select("select amount, type from records where user_id = ?", "RecordResource.totals:38", 180L));
        }

        List<RuntimeObservationDto> found = observations(service().report());
        assertThat(found).singleElement().satisfies(o -> {
            assertThat(o.subject()).isEqualTo("GET /api/records");
            assertThat(o.status()).isEqualTo("OBSERVED");
            assertThat(o.listed()).isTrue();
            assertThat(o.sentence()).contains("alongside a bounded 20-row page query on the same table");
            assertThat(o.whatToCheck().get(0)).contains("SQL aggregate");
        });
    }

    @Test
    void writableCtesAndShrinkingRowCountsDoNotTriggerFalseClaims() {
        for (int i = 0; i < 3; i++) {
            request(
                    "/api/cleanup",
                    select(
                            "with expired as (select id from events where ts < ?) delete from events where id in (select id from expired)",
                            "Cleanup.purge:22",
                            750L));
        }
        request("/api/shrinking", select("select id, name from villain", "VillainService.all:46", 900L));
        request("/api/shrinking", select("select id, name from villain", "VillainService.all:46", 600L));
        request("/api/shrinking", select("select id, name from villain", "VillainService.all:46", 150L));

        List<RuntimeObservationDto> found = observations(service().report());
        assertThat(found).singleElement().satisfies(o -> {
            assertThat(o.subject()).isEqualTo("GET /api/shrinking");
            assertThat(o.sentence()).contains("traversed up to 900 JDBC rows").doesNotContain("growing");
        });
    }

    @Test
    void truncatedSqlOnlyQualifiesWhenSelectIsAWholeKeyword() {
        request("/api/function", select("select_data(…", "Repo.run:1", 900L));
        request("/api/query", select("/* trace */ SELECT id from orders where id in (…", "Repo.run:1", 900L));

        var report = service().report();
        assertThat(observations(report))
                .extracting(RuntimeObservationDto::subject)
                .containsExactly("GET /api/query");
    }

    @Test
    void nullRowCountsAndPreparationsAreCountedInReasonRatherThanTreatedAsZeroRows() {
        request("/api/unknown", new SqlPayload("select id from orders", "OrderRepo.all:10", "db", false));
        request(
                "/api/prepared",
                new SqlPayload(
                        "select id from orders",
                        "OrderRepo.all:10",
                        "db",
                        false,
                        null,
                        null,
                        -1,
                        0,
                        SqlPayload.Provenance.PREPARATION));

        RuntimeInsightsReportDto report = service().report();
        assertThat(observations(report)).isEmpty();
        RuntimeInsightCheckDto check = report.checks().stream()
                .filter(c -> c.kind().equals(LargeResultSet.KIND))
                .findFirst()
                .orElseThrow();
        assertThat(check.status()).isEqualTo("INSUFFICIENT");
        assertThat(check.eligibleRequests()).isZero();
        assertThat(check.reason())
                .contains("1 executed SELECT statement had no exact traversed JDBC row count")
                .contains("1 preparation or unknown SQL event");
    }

    private RuntimeInsightsService service() {
        return new RuntimeInsightsService(journal, null, null, InsightsStack.SPRING_MVC, List::of);
    }

    private static List<RuntimeObservationDto> observations(RuntimeInsightsReportDto report) {
        return report.observations().stream()
                .filter(o -> o.kind().equals(LargeResultSet.KIND))
                .toList();
    }

    private static SqlPayload select(String sql, String callSite, long rows) {
        return new SqlPayload(sql, callSite, "db", false).withRowCount(rows);
    }

    private void request(String path, SqlPayload... statements) {
        CorrelationContext ctx = CorrelationContext.forRequest("r" + (++requests));
        for (SqlPayload sql : statements) {
            journal.offer(RuntimeEvent.of(JournalSource.SQL, 1_000, 3_000_000L, ctx, "http-1", null, false, sql));
        }
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                1_001,
                10_000_000L,
                ctx,
                "http-1",
                null,
                false,
                new HttpPayload("GET", path, path, null, 200)));
        try {
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
