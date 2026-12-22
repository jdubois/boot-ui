package io.github.jdubois.bootui.engine.journal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.jdubois.bootui.core.dto.ActivityEntryDto;
import io.github.jdubois.bootui.core.dto.ActivityKpiDto;
import io.github.jdubois.bootui.core.dto.EmailMessageDto;
import io.github.jdubois.bootui.core.dto.ExceptionGroupDto;
import io.github.jdubois.bootui.core.dto.HttpExchangeDto;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.engine.journal.JournalActivityFeed.Feed;
import io.github.jdubois.bootui.engine.journal.JournalActivityFeed.Filter;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class JournalActivityFeedTests {

    private static final Function<JournalEntry, String> EVENT_ID = entry -> "run-" + entry.sequence();

    private final List<JournalEntry> entries = new ArrayList<>();
    private final JournalActivityFeed feed = new JournalActivityFeed(
            1_000,
            3,
            () -> RouteTemplateResolver.of(List.of(new MappingDto("GET", "/api/customers/{id}", "h", null, null))));

    @Test
    void rendersOnlyTheSelectedRowsAndStillCountsEarlierSqlAndFilteredTypes() {
        add(http("other", "GET", "/other", null, 200, 30), 2_500);
        add(sql("selected", "select * from customers", 1, "worker", false), 999);
        for (int i = 0; i < 3; i++) {
            add(sql("selected", "select * from orders where id = " + i, 1, "worker", false), 1_000 + i);
        }
        add(http("lower-sequence", "GET", "/a", null, 500, 35), 2_000);
        add(http("selected", "GET", "/b", null, 500, 40), 2_000);
        var renderedIds = new ArrayList<Long>();

        Feed result = feed.render(
                entries,
                entry -> {
                    renderedIds.add(entry.sequence());
                    return EVENT_ID.apply(entry);
                },
                "run",
                new Filter("request", "error", 0, null, null, null, false),
                1);

        assertThat(result.entries()).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo("selected");
            assertThat(row.sqlNPlusOneSuspected()).isTrue();
        });
        assertThat(result.typeCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("REQUEST", 3, "SQL", 4));
        assertThat(renderedIds).containsExactly(entries.get(entries.size() - 1).sequence());
    }

    @Test
    void childrenNestUnderTheirRequestByRequestIdWhateverThreadTheyRanOn() {
        add(sql("r1", "select * from orders where id = ?", 2, "worker-1", false), 1_000);
        add(event("r1", null, JournalSource.CACHE, 0, "other-thread", new CachePayload("orders", "MISS")), 1_001);
        add(event("r1", null, JournalSource.SECURITY, 0, null, new SecurityPayload("AUTHENTICATION_FAILURE")), 1_002);
        add(
                event(
                        "r1",
                        null,
                        JournalSource.EXCEPTION,
                        0,
                        null,
                        new ExceptionPayload("g1", "java.lang.IllegalState")),
                1_003);
        add(http("r1", "GET", "/api/orders/42", "/api/orders/{id}", 500, 30), 1_004);
        add(sql("r2", "select count(*) from audit", 1, "worker-2", false), 1_005);

        Feed rendered = feed.render(entries, EVENT_ID, "run", Filter.NONE, 0);

        Map<String, ActivityEntryDto> byType = rendered.entries().stream()
                .filter(entry -> !entry.summary().equals("select count(*) from audit"))
                .collect(Collectors.toMap(ActivityEntryDto::type, entry -> entry));
        ActivityEntryDto request = byType.get("REQUEST");
        assertThat(request.id()).isEqualTo("r1");
        assertThat(request.summary()).isEqualTo("GET /api/orders/42 → 500");
        assertThat(request.detail()).isEqualTo("/api/orders/{id}");
        assertThat(request.severity()).isEqualTo("ERROR");
        assertThat(request.profileable()).isTrue();
        assertThat(request.durationMs()).isEqualTo(30);
        assertThat(byType.get("SQL").parentId()).isEqualTo("r1");
        assertThat(byType.get("CACHE").parentId()).isEqualTo("r1");
        assertThat(byType.get("CACHE").severity()).isEqualTo("WARN");
        assertThat(byType.get("SECURITY").severity()).isEqualTo("WARN");
        assertThat(byType.get("EXCEPTION").summary()).isEqualTo("java.lang.IllegalState");
        assertThat(byType.get("EXCEPTION").method()).isEqualTo("GET");
        assertThat(byType.get("EXCEPTION").path()).isEqualTo("/api/orders/42");
        assertThat(byType.get("EXCEPTION").exceptionGroupId())
                .as("the group id get_exception_detail takes, unlike the entry's own id")
                .isEqualTo("g1");
        assertThat(request.exceptionGroupId()).isNull();
        assertThat(rendered.entries())
                .filteredOn(entry -> entry.summary().equals("select count(*) from audit"))
                .singleElement()
                .as("a request still in flight has no entry yet, so its child stays top-level")
                .satisfies(entry -> assertThat(entry.parentId()).isNull());
        assertThat(rendered.entries())
                .extracting(ActivityEntryDto::timestamp)
                .isSortedAccordingTo((a, b) -> Long.compare(b, a));
        assertThat(rendered.typeCounts()).containsEntry("SQL", 2).containsEntry("REQUEST", 1);
    }

    @Test
    void workOfAScheduledRunOrConsumedMessageNestsUnderItsExecution() {
        add(sql(null, "update stock set count = ?", 1, "scheduling-1", false, "e1"), 1_000);
        add(
                event(
                        null,
                        "e1",
                        JournalSource.SCHEDULED,
                        2_000_000_000L,
                        "scheduling-1",
                        new ScheduledPayload("StockJob.run", null)),
                1_001);
        add(
                event(
                        null,
                        "e2",
                        JournalSource.MESSAGING,
                        4,
                        "kafka-1",
                        new MessagingPayload("kafka", false, "orders", false, null)),
                1_002);
        add(
                event(
                        null,
                        "e2",
                        JournalSource.MESSAGING,
                        0,
                        "kafka-1",
                        new MessagingPayload("kafka", true, "invoices", false, null)),
                1_003);

        List<ActivityEntryDto> rendered =
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries();

        ActivityEntryDto scheduled = only(rendered, "SCHEDULED");
        assertThat(scheduled.id()).isEqualTo("e1");
        assertThat(scheduled.severity()).as("2 s against the 1 s threshold").isEqualTo("SLOW");
        assertThat(scheduled.parentId()).isNull();
        assertThat(only(rendered, "SQL").parentId()).isEqualTo(scheduled.id());
        ActivityEntryDto consumed = rendered.stream()
                .filter(entry -> entry.summary().equals("← orders"))
                .findFirst()
                .orElseThrow();
        assertThat(consumed.parentId()).isNull();
        assertThat(rendered)
                .filteredOn(entry -> entry.summary().equals("→ invoices"))
                .singleElement()
                .satisfies(entry -> assertThat(entry.parentId()).isEqualTo(consumed.id()));
    }

    @Test
    void aWebSocketMessageIsAnExecutionRowThatOwnsItsHandlersWork() {
        add(sql(null, "insert into chat_line values (?)", 1, "clientInboundChannel-1", false, "w1"), 1_000);
        add(
                event(
                        null,
                        "w1",
                        JournalSource.WEBSOCKET,
                        3,
                        "clientInboundChannel-1",
                        WebSocketPayload.handled("stomp:/ws", "/app/chat/{room}", 12L, true)),
                1_001);

        List<ActivityEntryDto> rendered =
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries();

        ActivityEntryDto message = only(rendered, "WEBSOCKET");
        assertThat(message.id()).isEqualTo("w1");
        assertThat(message.summary()).isEqualTo("← /app/chat/{room}");
        assertThat(message.detail()).isEqualTo("websocket stomp:/ws");
        assertThat(message.severity()).isEqualTo("ERROR");
        assertThat(message.parentId()).isNull();
        assertThat(only(rendered, "SQL").parentId()).isEqualTo("w1");
    }

    @Test
    void aHibernateSessionIsARowUnderItsRequestNamingItsStatementsFlushesAndEntities() {
        add(
                event(
                        "r1",
                        null,
                        JournalSource.ORM,
                        3,
                        "http-1",
                        new OrmPayload(null, 7, 1, 1, 1, 1, 1, 3, 1, 0, 540, 0, 0, 0)),
                1_000);

        ActivityEntryDto orm =
                only(feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries(), "ORM");

        assertThat(orm.summary()).isEqualTo("Hibernate session");
        assertThat(orm.detail()).isEqualTo("7 statements · 4 flushes (3 auto) · 540 entities");
        assertThat(orm.severity()).isEqualTo("WARN");
    }

    @Test
    void transactionsAndLogsAreRowsAndConnectionsAndCollectionsAreNot() {
        add(
                event("r1", null, JournalSource.TRANSACTION, 5, null, new TransactionPayload("OrderService.pay", true)),
                1_000);
        add(
                event(
                        "r1",
                        null,
                        JournalSource.LOG,
                        0,
                        null,
                        new LogPayload("com.acme.Orders", "ERROR", "Order {} failed", "java.io.IOException")),
                1_001);
        add(event("r1", null, JournalSource.CONNECTION, 5, null, new ConnectionPayload("db", 1, 2)), 1_002);
        add(
                new RuntimeEvent(
                        JournalSource.GC,
                        1_003,
                        1,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        new GcPayload("G1 Young Generation", 1, "a", "c", true, 2, 1)),
                1_003);
        add(http("r1", "POST", "/api/orders", "/api/orders", 201, 10), 1_004);

        List<ActivityEntryDto> rendered =
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries();

        assertThat(rendered)
                .extracting(ActivityEntryDto::type)
                .containsExactlyInAnyOrder("REQUEST", "TRANSACTION", "LOG");
        ActivityEntryDto transaction = only(rendered, "TRANSACTION");
        assertThat(transaction.severity()).isEqualTo("WARN");
        assertThat(transaction.detail()).isEqualTo("rolled back");
        ActivityEntryDto log = only(rendered, "LOG");
        assertThat(log.summary()).isEqualTo("Order {} failed");
        assertThat(log.detail()).isEqualTo("com.acme.Orders · java.io.IOException");
        assertThat(log.severity()).isEqualTo("ERROR");
        assertThat(log.parentId()).isEqualTo("r1");
    }

    @Test
    void failedBeginsRemainVisibleWhenFilteringTransactionErrors() {
        TransactionPayload failed = new TransactionPayload(
                "OrderService.place",
                false,
                false,
                false,
                -1,
                false,
                null,
                false,
                "java.lang.IllegalStateException",
                -1,
                -1,
                -1,
                false);
        add(event(null, null, JournalSource.TRANSACTION, 0, "http-1", failed), 1_000);
        List<ActivityEntryDto> rendered = feed.render(
                        entries, EVENT_ID, "run", new Filter("transaction", "error", 0, null, null, null, false), 0)
                .entries();
        assertThat(rendered).singleElement().satisfies(entry -> {
            assertThat(entry.severity()).isEqualTo("ERROR");
            assertThat(entry.detail()).isEqualTo("begin failed · UNKNOWN · IllegalStateException");
        });
    }

    @Test
    void emailsAndFaultToleranceOutcomesAreRowsCarryingOnlyMetadata() {
        add(event("r1", null, JournalSource.MAIL, -1, null, new MailPayload(2, 0, false)), 1_000);
        add(
                event(
                        "r1",
                        null,
                        JournalSource.FAULT_TOLERANCE,
                        40_000_000,
                        null,
                        new FaultTolerancePayload(
                                "payments",
                                "CIRCUIT_BREAKER",
                                "Gateway#pay",
                                "STATE_TRANSITION",
                                null,
                                "OPEN",
                                null,
                                false,
                                true)),
                1_001);
        add(http("r1", "POST", "/api/pay", "/api/pay", 503, 50), 1_002);

        List<ActivityEntryDto> rendered =
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries();

        ActivityEntryDto mail = only(rendered, "MAIL");
        assertThat(mail.summary()).isEqualTo("Email to 2 recipients");
        assertThat(mail.detail()).isEqualTo("dev-trap: not sent");
        assertThat(mail.severity()).isEqualTo("WARN");
        assertThat(mail.parentId()).isEqualTo("r1");
        ActivityEntryDto ft = only(rendered, "FAULT_TOLERANCE");
        assertThat(ft.summary()).isEqualTo("STATE_TRANSITION payments (circuit breaker)");
        assertThat(ft.detail()).isEqualTo("Gateway#pay · state OPEN");
        assertThat(ft.severity()).isEqualTo("WARN");
        assertThat(ft.durationMs()).isEqualTo(40);
        assertThat(ft.parentId()).isEqualTo("r1");
    }

    @Test
    void liveRowsAreCompletedWithTheMaskedDetailTheBuffersStillHoldJoinedByIdentity() {
        add(
                event(
                        "r1",
                        null,
                        JournalSource.EXCEPTION,
                        -1,
                        null,
                        new ExceptionPayload("g1", "java.lang.IllegalStateException")),
                1_000);
        add(event("r1", null, JournalSource.MAIL, -1, null, new MailPayload(1, 0, true)), 1_001);
        add(
                event(
                        "r1",
                        null,
                        JournalSource.EXCEPTION,
                        -1,
                        null,
                        new ExceptionPayload("evicted", "java.io.IOException")),
                1_002);
        add(http("r1", "GET", "/api/secure", "/api/secure", 500, 5), 1_003);
        JournalRowDetails details = JournalRowDetails.of(
                List.of(new HttpExchangeDto(
                        "x1",
                        Instant.EPOCH,
                        "GET",
                        "/api/secure",
                        null,
                        null,
                        500,
                        null,
                        5L,
                        null,
                        null,
                        "admin",
                        null,
                        null,
                        List.of(),
                        List.of(),
                        null,
                        null,
                        "r1")),
                List.of(new ExceptionGroupDto(
                        "g1",
                        "java.lang.IllegalStateException",
                        "boom ****",
                        2,
                        0,
                        0,
                        "OrderService.java:42",
                        true,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        "r1",
                        null)),
                List.of(new EmailMessageDto(
                        "email-7",
                        1_001,
                        "noreply@example.com",
                        List.of("a@example.com"),
                        List.of(),
                        List.of(),
                        "Welcome",
                        null,
                        null,
                        List.of(),
                        true,
                        null,
                        null,
                        "r1")));

        List<ActivityEntryDto> rendered =
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0, details).entries();
        List<ActivityEntryDto> plain =
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries();

        assertThat(only(rendered, "REQUEST").securedPrincipal()).isEqualTo("admin");
        assertThat(rendered)
                .filteredOn(entry -> entry.type().equals("EXCEPTION"))
                .extracting(ActivityEntryDto::summary, ActivityEntryDto::detail)
                .containsExactlyInAnyOrder(
                        tuple("java.lang.IllegalStateException: boom ****", "OrderService.java:42"),
                        tuple("java.io.IOException", null));
        ActivityEntryDto mail = only(rendered, "MAIL");
        assertThat(mail.id())
                .as("the Email panel's id, so the row opens that message")
                .isEqualTo("email-7");
        assertThat(mail.summary()).isEqualTo("Welcome");
        assertThat(mail.detail()).isEqualTo("to a@example.com");
        assertThat(only(plain, "MAIL").summary())
                .as("without details, metadata only")
                .isEqualTo("Email to 1 recipient");
        assertThat(only(plain, "REQUEST").securedPrincipal()).isNull();
    }

    @Test
    void onlyARepeatWithAnEarlierParentIsFlaggedEvenWhenTheParentIsPublishedLast() {
        for (int i = 0; i < 3; i++) {
            add(sql("r1", "select * from lines   where order_id = ?", 1, "t", false), 1_000 + i);
            add(sql("r2", "select * from lines where order_id = ?", 1, "t", false), 1_000 + i);
        }
        add(sql("r2", "update lines set qty = ?", 1, "t", false), 1_010);
        add(sql("r1", "select * from orders", 1, "t", false), 990);
        add(http("r1", "GET", "/api/a", "/api/a", 200, 1), 1_020);
        add(http("r2", "GET", "/api/b", "/api/b", 200, 1), 1_021);
        add(http("r3", "GET", "/api/c", "/api/c", 200, 1), 1_022);

        Map<String, Boolean> flagged = feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries().stream()
                .filter(entry -> entry.type().equals("REQUEST"))
                .collect(Collectors.toMap(ActivityEntryDto::id, ActivityEntryDto::sqlNPlusOneSuspected));

        assertThat(flagged).containsEntry("r1", true).containsEntry("r2", false).containsEntry("r3", false);
    }

    @Test
    void liveAndArchivedRequestsRecognizeTheSelectKeywordAfterSqlComments() {
        add(sql("read", "select * from customers", 1, "t", false), 990);
        add(sql("other", "select * from customers", 1, "t", false), 990);
        for (String prefix : List.of("/* Order.find */ ", "-- trace\n", "")) {
            add(sql("read", prefix + "SELECT * from orders where id = ?", 1, "t", false), 1_000);
            add(sql("other", "select_into_orders(?)", 1, "t", false), 1_000);
        }
        add(http("read", "GET", "/a", null, 200, 5), 1_010);
        add(http("other", "GET", "/b", null, 200, 5), 1_011);

        var pending = new java.util.HashMap<String, JournalActivityFeed.RequestSelects>();
        feed.renderForCapture(entries.subList(0, 6), EVENT_ID, pending);
        for (var rows : List.of(
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries(),
                feed.renderForCapture(entries.subList(6, entries.size()), EVENT_ID, pending))) {
            assertThat(rows)
                    .filteredOn(ActivityEntryDto::sqlNPlusOneSuspected)
                    .extracting(ActivityEntryDto::id)
                    .containsExactly("read");
        }
        assertThat(pending).isEmpty();
    }

    @Test
    void untimedSqlContributesToThroughputButNotToTheSlowestQuery() {
        add(sql("r1", "select 1", -1, "t", false), 0);
        ActivityKpiDto untimed = feed.kpis(entries, null);
        assertThat(untimed.sqlPerMinute()).isEqualTo(1);
        assertThat(untimed.slowestQueryMs()).isNull();

        add(sql("r2", "select 2", 0, "t", false), 60_000);
        assertThat(feed.kpis(entries, null).slowestQueryMs()).isZero();
        add(sql("r3", "select 3", 9, "t", false), 90_000);
        add(sql("r4", "select 4", -1, "t", false), 120_000);
        ActivityKpiDto mixed = feed.kpis(entries, null);
        assertThat(mixed.sqlPerMinute()).isEqualTo(2);
        assertThat(mixed.slowestQueryMs()).isEqualTo(9);
    }

    @Test
    void filtersSelectARouteARequestARunWorkOutsideRequestsTypeSeveritySinceAndLimit() {
        add(sql("r1", "select 1", 1, "t", false), 1_000);
        add(http("r1", "GET", "/api/customers/7", null, 200, 1), 1_001);
        add(sql("r2", "select 2", 1, "t", true), 1_002);
        add(http("r2", "GET", "/api/orders/9", "/api/orders/{id}", 200, 1), 1_003);
        add(
                event(null, "e1", JournalSource.SCHEDULED, 1, "scheduling-1", new ScheduledPayload("Job.run", null)),
                1_004);
        add(sql(null, "select 3", 1, "pool-1-thread-1", false), 1_005);

        assertThat(ids(new Filter(null, null, 0, "GET /api/customers/{id}", null, null, false)))
                .as("by declared route, with the request's children")
                .containsExactly("r1", "run-1");
        assertThat(ids(new Filter(null, null, 0, "/api/orders/{id}", null, null, false)))
                .containsExactly("r2", "run-3");
        assertThat(ids(new Filter(null, null, 0, null, null, "r2", false))).containsExactly("r2", "run-3");
        assertThat(ids(new Filter(null, null, 0, null, null, null, true)))
                .as("a scheduled run is identified by its execution id")
                .containsExactly("run-6", "e1");
        assertThat(ids(new Filter(null, null, 0, null, "another-run", null, false)))
                .isEmpty();
        assertThat(ids(new Filter(null, null, 0, null, "run", null, false))).hasSize(6);
        assertThat(ids(new Filter("sql", "error", 0, null, null, null, false))).containsExactly("run-3");
        assertThat(ids(new Filter(null, null, 1_003, null, null, null, false))).containsExactly("run-6", "e1");
        assertThat(feed.render(entries, EVENT_ID, "run", Filter.NONE, 2).entries())
                .hasSize(2);
    }

    @Test
    void kpisAreComputedFromTheRetainedEvents() {
        add(http("r1", "GET", "/api/a", "/api/a", 200, 10), 0);
        add(http("r2", "GET", "/api/b/1", "/api/b/{id}", 500, 90), 60_000);
        add(sql("r1", "select 1", 7, "t", false), 1);
        add(
                event(
                        "r1",
                        null,
                        JournalSource.REST_CLIENT,
                        20_000_000,
                        null,
                        new RestClientPayload("GET", "x:443", "/y", 503, "RestClient", false)),
                2);
        add(event("r1", null, JournalSource.CACHE, 0, null, new CachePayload("c", "HIT")), 3);
        add(event("r1", null, JournalSource.CACHE, 0, null, new CachePayload("c", "MISS")), 4);
        add(event("r1", null, JournalSource.CACHE, 0, null, new CachePayload("c", "PUT")), 5);
        add(event("r1", null, JournalSource.EXCEPTION, 0, null, new ExceptionPayload("g1", "E")), 6);
        add(event("r2", null, JournalSource.EXCEPTION, 0, null, new ExceptionPayload("g1", "E")), 7);
        add(event(null, "e1", JournalSource.SCHEDULED, 1, null, new ScheduledPayload("Job", "java.lang.Error")), 8);

        ActivityKpiDto kpis = feed.kpis(entries, "UP");

        assertThat(kpis.requestsPerMinute()).isEqualTo(2);
        assertThat(kpis.errorRatePercent()).isEqualTo(50);
        assertThat(kpis.latencySampleCount()).isEqualTo(2);
        assertThat(kpis.slowestEndpoint()).isEqualTo("/api/b/1");
        assertThat(kpis.slowestEndpointRoute()).isEqualTo("/api/b/{id}");
        assertThat(kpis.slowestEndpointRouteId()).isEqualTo("GET /api/b/{id}");
        assertThat(kpis.slowestQueryMs()).isEqualTo(7);
        assertThat(kpis.restCallErrorRatePercent()).isEqualTo(100);
        assertThat(kpis.restCallP95LatencyMs()).isEqualTo(20);
        assertThat(kpis.cacheHitRatioPercent()).isEqualTo(50);
        assertThat(kpis.activeExceptionCount()).isEqualTo(1);
        assertThat(kpis.scheduledTaskFailureCount()).isEqualTo(1);
        assertThat(kpis.healthStatus()).isEqualTo("UP");
        assertThat(feed.kpis(List.of(), null).p50LatencyMs()).isNull();
    }

    @Test
    void aiCallsAreRowsNestedUnderTheRequestRecordedWithTheirTraceId() {
        add(ai("trace-1", new AiPayload("chat", "openai", "gpt-4o", 1200L, 300L, "stop", false)), 1_020);
        add(ai("trace-1", new AiPayload("embeddings", "openai", "text-embedding-3", 40L, null, null, false)), 1_021);
        add(ai("trace-2", new AiPayload("chat", "openai", "gpt-4o", 900L, 4096L, "length", false)), 1_022);
        add(ai("trace-3", new AiPayload("chat", null, null, null, null, null, true)), 1_023);
        add(traced(http("r1", "POST", "/api/chat", "/api/chat", 200, 50), "trace-1"), 1_010);

        List<ActivityEntryDto> rendered =
                feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries();

        assertThat(rendered)
                .filteredOn(entry -> entry.type().equals(JournalActivityFeed.TYPE_AI))
                .extracting(
                        ActivityEntryDto::summary,
                        ActivityEntryDto::detail,
                        ActivityEntryDto::severity,
                        ActivityEntryDto::parentId)
                .containsExactly(
                        tuple("chat", null, "ERROR", null),
                        tuple(
                                "chat gpt-4o (openai)",
                                "900 input tokens · 4096 output tokens · finish length",
                                "WARN",
                                null),
                        tuple("embeddings text-embedding-3 (openai)", "40 input tokens", "OK", "r1"),
                        tuple(
                                "chat gpt-4o (openai)",
                                "1200 input tokens · 300 output tokens · finish stop",
                                "OK",
                                "r1"));
        assertThat(feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).typeCounts())
                .containsEntry(JournalActivityFeed.TYPE_AI, 4);
        assertThat(ids(new Filter(null, null, 0, null, null, "r1", false)))
                .as("an AI call joined by trace id belongs to its request")
                .containsExactly("run-2", "run-1", "r1");
        assertThat(ids(new Filter(null, null, 0, "/api/chat", null, null, false)))
                .containsExactly("run-2", "run-1", "r1");
        assertThat(ids(new Filter(null, null, 0, null, null, null, true))).containsExactly("run-4", "run-3");
    }

    @Test
    void anAiCallStaysTopLevelWhenTheRequestsSharingItsTraceOverlapAtItsStart() {
        add(traced(http("r1", "GET", "/api/a", "/api/a", 200, 50), "trace-1"), 990);
        add(traced(http("r2", "GET", "/api/b", "/api/b", 200, 50), "trace-1"), 995);
        add(ai("trace-1", new AiPayload("chat", "openai", "gpt-4o", 1L, 1L, "stop", false)), 1_000);

        assertThat(only(feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries(), "AI")
                        .parentId())
                .isNull();
    }

    @Test
    void anAiCallNestsUnderTheRequestSharingItsTraceThatWasRunningWhenItStarted() {
        add(traced(http("r1", "GET", "/api/a", "/api/a", 200, 50), "trace-1"), 1_000);
        add(traced(http("r2", "GET", "/api/b", "/api/b", 200, 50), "trace-1"), 2_000);
        add(ai("trace-1", new AiPayload("chat", "openai", "gpt-4o", 1L, 1L, "stop", false)), 2_010);
        add(ai("trace-1", new AiPayload("chat", "openai", "gpt-4o", 1L, 1L, "stop", false)), 1_010);

        assertThat(feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries())
                .filteredOn(entry -> entry.type().equals(JournalActivityFeed.TYPE_AI))
                .extracting(ActivityEntryDto::parentId)
                .containsExactly("r2", "r1");
    }

    @Test
    void anAiCallOfAnEvictedRequestIsNotClaimedByALaterRequestSharingItsTrace() {
        // r1, which made the call, was evicted; r2 shares its trace but started after the call ended.
        add(ai("trace-1", new AiPayload("chat", "openai", "gpt-4o", 1L, 1L, "stop", true)), 1_010);
        add(traced(http("r2", "GET", "/api/b", "/api/b", 200, 50), "trace-1"), 2_000);

        assertThat(only(feed.render(entries, EVENT_ID, "run", Filter.NONE, 0).entries(), "AI")
                        .parentId())
                .isNull();
        assertThat(ids(new Filter(null, null, 0, null, null, "r2", false))).containsExactly("r2");
    }

    @Test
    void capturedAiCallsNestOnlyUnderTheRequestThatStartedTheirSpan() {
        add(traced(http("r1", "POST", "/api/chat", "/api/chat", 200, 50), "trace-1"), 1_010);
        add(ai("trace-1", new AiPayload("chat", "openai", "gpt-4o", 1L, 1L, "stop", false)), 1_020);
        AiPayload stamped = new AiPayload("embeddings", "openai", "text-embedding-3", 1L, null, null, false);
        add(traced(event("r1", null, JournalSource.AI, 1_000_000, null, stamped), "trace-1"), 1_021);

        List<ActivityEntryDto> captured = feed.renderForCapture(entries, EVENT_ID, new java.util.HashMap<>());

        assertThat(captured)
                .filteredOn(entry -> entry.type().equals(JournalActivityFeed.TYPE_AI))
                .extracting(ActivityEntryDto::parentId)
                .as("a call linked only by trace and time is written on its own, since a written row is never revised")
                .containsExactly("r1", null);
    }

    private List<String> ids(Filter filter) {
        return feed.render(entries, EVENT_ID, "run", filter, 0).entries().stream()
                .map(ActivityEntryDto::id)
                .toList();
    }

    private static ActivityEntryDto only(List<ActivityEntryDto> rendered, String type) {
        return rendered.stream()
                .filter(entry -> entry.type().equals(type))
                .reduce((a, b) -> {
                    throw new AssertionError("more than one " + type);
                })
                .orElseThrow();
    }

    private void add(RuntimeEvent event, long epochMillis) {
        RuntimeEvent timed = new RuntimeEvent(
                event.source(),
                epochMillis,
                event.durationNanos(),
                event.requestId(),
                event.executionId(),
                event.traceId(),
                event.thread(),
                event.threadKind(),
                event.failedOrSlow(),
                event.payload());
        entries.add(new JournalEntry(entries.size() + 1, timed, timed.estimatedBytes()));
    }

    private static RuntimeEvent ai(String traceId, AiPayload payload) {
        return new RuntimeEvent(
                JournalSource.AI, 0, 45_000_000, null, null, traceId, null, null, payload.failed(), payload);
    }

    private static RuntimeEvent traced(RuntimeEvent event, String traceId) {
        return new RuntimeEvent(
                event.source(),
                event.epochMillis(),
                event.durationNanos(),
                event.requestId(),
                event.executionId(),
                traceId,
                event.thread(),
                event.threadKind(),
                event.failedOrSlow(),
                event.payload());
    }

    private static RuntimeEvent http(
            String requestId, String method, String path, String template, int status, long millis) {
        return event(
                requestId,
                null,
                JournalSource.HTTP,
                millis * 1_000_000,
                "http-1",
                new HttpPayload(method, path, template, null, status));
    }

    private static RuntimeEvent sql(String requestId, String sql, long millis, String thread, boolean failed) {
        return sql(requestId, sql, millis, thread, failed, null);
    }

    private static RuntimeEvent sql(
            String requestId, String sql, long millis, String thread, boolean failed, String executionId) {
        return event(
                requestId,
                executionId,
                JournalSource.SQL,
                millis * 1_000_000,
                thread,
                new SqlPayload(sql, null, "dataSource", failed));
    }

    private static RuntimeEvent event(
            String requestId,
            String executionId,
            JournalSource source,
            long nanos,
            String thread,
            RuntimeEventPayload payload) {
        CorrelationContext context = requestId != null
                ? CorrelationContext.forRequest(requestId)
                : executionId != null ? CorrelationContext.forExecution(executionId) : CorrelationContext.NONE;
        boolean failed = payload instanceof SqlPayload sql && sql.failed();
        return RuntimeEvent.of(source, 0, nanos, context, thread, null, failed, payload);
    }

    @Test
    void aTransactionRowStatesItsOutcomeAndDeclaredAttributes() {
        assertThat(JournalActivityFeed.transactionDetail(new TransactionPayload(
                        "OrderService.place",
                        true,
                        true,
                        false,
                        -1,
                        true,
                        "SERIALIZABLE",
                        true,
                        "org.springframework.transaction.UnexpectedRollbackException")))
                .isEqualTo("rolled back (rollback-only) · read-only · REQUIRES_NEW · SERIALIZABLE"
                        + " · UnexpectedRollbackException");
        assertThat(JournalActivityFeed.transactionDetail(new TransactionPayload("OrderService.place", false)))
                .isEqualTo("committed");
        TransactionPayload failed = new TransactionPayload(
                "OrderService.place",
                false,
                true,
                false,
                -1,
                false,
                null,
                false,
                "java.lang.IllegalStateException",
                -1,
                -1,
                -1,
                false);
        assertThat(JournalActivityFeed.transactionDetail(failed))
                .isEqualTo("begin failed · UNKNOWN · IllegalStateException");
        assertThat(failed.independent()).isFalse();
        assertThat(((TransactionPayload) failed.interned(new JournalDictionary(100, 10_000))).begun())
                .isFalse();
    }

    @Test
    void deniedAuthorizationDecisionsRenderAsSecurityRowsWhileGrantedChecksStayOutOfTheFeed() {
        add(
                event(
                        "r1",
                        null,
                        JournalSource.AUTHORIZATION,
                        2_000_000,
                        "http-1",
                        new AuthorizationPayload(
                                AuthorizationPayload.REQUEST,
                                null,
                                "hasAnyAuthority(ROLE_ADMIN)",
                                AuthorizationPayload.AUTHENTICATED,
                                true,
                                2)),
                1_000);
        add(
                event(
                        "r1",
                        null,
                        JournalSource.AUTHORIZATION,
                        3_000_000,
                        "http-1",
                        new AuthorizationPayload(
                                AuthorizationPayload.METHOD,
                                "OrderService#cancel",
                                "ExpressionAuthorizationDecision",
                                AuthorizationPayload.AUTHENTICATED,
                                false,
                                1)),
                1_001);
        add(
                event(
                        "r2",
                        null,
                        JournalSource.AUTHORIZATION,
                        0,
                        "vert.x-eventloop-1",
                        new AuthorizationPayload(
                                AuthorizationPayload.REQUEST,
                                null,
                                "RolesAllowedCheck",
                                AuthorizationPayload.ANONYMOUS,
                                false,
                                0)),
                1_002);
        add(http("r1", "POST", "/api/orders/1/cancel", "/api/orders/{id}/cancel", 403, 10), 1_003);
        add(http("r2", "GET", "/api/secure", "/api/secure", 401, 5), 1_004);

        Feed rendered = feed.render(entries, EVENT_ID, "run", Filter.NONE, 0);

        List<ActivityEntryDto> security = rendered.entries().stream()
                .filter(entry -> entry.type().equals(JournalActivityFeed.TYPE_SECURITY))
                .toList();
        assertThat(security)
                .extracting(
                        ActivityEntryDto::summary,
                        ActivityEntryDto::detail,
                        ActivityEntryDto::severity,
                        ActivityEntryDto::durationMs,
                        ActivityEntryDto::parentId)
                .containsExactly(
                        tuple("Request authorization denied", "ANONYMOUS · RolesAllowedCheck", "WARN", null, "r2"),
                        tuple(
                                "Method authorization denied: OrderService#cancel",
                                "AUTHENTICATED (1 authority) · ExpressionAuthorizationDecision",
                                "WARN",
                                3L,
                                "r1"));
        assertThat(rendered.typeCounts()).containsEntry(JournalActivityFeed.TYPE_SECURITY, 2);
    }
}
