package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.RuntimeInsightCheckDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDto;
import io.github.jdubois.bootui.engine.correlation.ExecutionIds;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.AsyncHandoffPayload;
import io.github.jdubois.bootui.engine.journal.ExceptionPayload;
import io.github.jdubois.bootui.engine.journal.FaultTolerancePayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.RestClientPayload;
import io.github.jdubois.bootui.engine.journal.RunSummary;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventPayload;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.journal.ScheduledPayload;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.journal.TransactionPayload;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.ThreadKind;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class JournalFactObservationsTests {

    private static final String ORDERS = "GET /api/orders/{id}";

    private RuntimeJournal journal = journal(JournalSource.all());
    private int requests;

    @AfterEach
    void close() {
        journal.close();
    }

    @Test
    void exceptionHotspotsMarkWhatThePreviousRunNeverRaisedOnARouteItServed() {
        RuntimeJournal previousJournal = journal;
        request(previousJournal, "/api/orders/{id}", 200, exception("old", "java.lang.IllegalStateException"));
        request(previousJournal, "/api/orders/{id}", 200);
        RunSummary previous = summaryOf(previousJournal);
        journal = journal(JournalSource.all());

        request("/api/orders/{id}", 500, exception("lazy", "org.hibernate.LazyInitializationException"));
        request("/api/orders/{id}", 500, exception("lazy", "org.hibernate.LazyInitializationException"));
        request("/api/orders/{id}", 200, exception("old", "java.lang.IllegalStateException"));
        request("/api/customers/{id}", 500, exception("lazy", "org.hibernate.LazyInitializationException"));

        RuntimeInsightsReportDto report =
                service(InsightsStack.SPRING_MVC, previous).report();
        List<RuntimeObservationDto> hotspots = byKind(report, ExceptionHotspots.KIND);

        RuntimeObservationDto lazy = hotspots.stream()
                .filter(o -> o.subject().equals(ORDERS) && o.sentence().contains("LazyInitializationException"))
                .findFirst()
                .orElseThrow();
        assertThat(lazy.sentence())
                .isEqualTo("`" + ORDERS + "` recorded `LazyInitializationException` in 2 of 3 requests (2"
                        + " occurrences), not observed in the previous run, which served this route 2 times.");
        assertThat(lazy.whatToCheck().get(0)).contains("join fetch");
        assertThat(lazy.affected()).isEqualTo(2);
        RuntimeObservationDto old = hotspots.stream()
                .filter(o -> o.sentence().contains("IllegalStateException"))
                .findFirst()
                .orElseThrow();
        assertThat(old.sentence()).doesNotContain("previous run");
        assertThat(old.whatToCheck()).containsExactly(ExceptionHotspots.GENERIC_CHECK);
        RuntimeObservationDto customers = hotspots.stream()
                .filter(o -> o.subject().equals("GET /api/customers/{id}"))
                .findFirst()
                .orElseThrow();
        assertThat(customers.sentence())
                .as("the previous run never served this route, so nothing can be new on it")
                .doesNotContain("previous run");
        assertThat(service(InsightsStack.SPRING_MVC, previous).report().observations())
                .extracting(RuntimeObservationDto::id)
                .as("ids are stable across reads")
                .containsAll(report.observations().stream()
                        .map(RuntimeObservationDto::id)
                        .toList());
    }

    @Test
    void wellKnownFrameworkExceptionsCarryTheirSpecificCheckBeforeTheGenericOne() {
        request(
                "/api/orders/{id}",
                500,
                exception("rb", "org.springframework.transaction.UnexpectedRollbackException"));

        RuntimeObservationDto hotspot =
                byKind(service(null, null).report(), ExceptionHotspots.KIND).get(0);

        assertThat(hotspot.whatToCheck()).hasSize(2);
        assertThat(hotspot.whatToCheck().get(0)).contains("rollback-only").contains("REQUIRES_NEW");
        assertThat(hotspot.whatToCheck().get(1)).isEqualTo(ExceptionHotspots.GENERIC_CHECK);
    }

    @Test
    void exceptionChecksPreferCausesAndIncludeSubtypeAdviceAcrossOccurrencesOfOneGroup() {
        String wrapper = "org.springframework.http.converter.HttpMessageNotWritableException";
        request(
                "/api/orders/{id}",
                500,
                child(
                        JournalSource.EXCEPTION,
                        new ExceptionPayload(
                                "wrapped",
                                wrapper,
                                "wrapped",
                                List.of("org.hibernate.LazyInitializationException", wrapper))));
        request(
                "/api/orders/{id}",
                500,
                child(
                        JournalSource.EXCEPTION,
                        new ExceptionPayload(
                                "wrapped",
                                wrapper,
                                "wrapped",
                                List.of(
                                        "com.example.DuplicateKeyException",
                                        "org.springframework.dao.DataIntegrityViolationException",
                                        wrapper))));
        request(
                "/api/pool",
                500,
                child(
                        JournalSource.EXCEPTION,
                        new ExceptionPayload(
                                "pool",
                                "java.lang.IllegalStateException",
                                "pool",
                                List.of(
                                        "com.example.DriverConnectionException",
                                        "java.sql.SQLTransientConnectionException"))));
        request(
                "/api/orders/{id}",
                500,
                child(
                        JournalSource.EXCEPTION,
                        new ExceptionPayload(
                                "wrapped",
                                wrapper,
                                "wrapped",
                                List.of("jakarta.persistence.OptimisticLockException", wrapper))));

        List<RuntimeObservationDto> found = byKind(service(null, null).report(), ExceptionHotspots.KIND);
        assertThat(found.get(0).whatToCheck()).hasSize(3);
        assertThat(found.get(0).whatToCheck().get(0)).contains("join fetch");
        assertThat(found.get(0).whatToCheck().get(1)).contains("constraint");
        assertThat(found.get(0).whatToCheck()).last().isEqualTo(ExceptionHotspots.GENERIC_CHECK);
        assertThat(found.get(0).whatToCheck()).noneMatch(check -> check.contains("bidirectional"));
        assertThat(found.get(0).limitations()).anyMatch(text -> text.contains("first two"));
        assertThat(found.get(1).whatToCheck().get(0)).contains("pool timed out", "connectivity");
    }

    @Test
    void parsingExceptionSubclassesDoNotGetSerializationRecursionAdvice() {
        request(
                "/api/orders/{id}",
                400,
                child(
                        JournalSource.EXCEPTION,
                        new ExceptionPayload(
                                "input",
                                "org.springframework.http.converter.HttpMessageNotReadableException",
                                "input",
                                List.of(
                                        "com.fasterxml.jackson.databind.exc.MismatchedInputException",
                                        "com.fasterxml.jackson.databind.JsonMappingException"))));
        assertThat(byKind(service(null, null).report(), ExceptionHotspots.KIND))
                .filteredOn(observation -> observation.subject().equals("GET /api/orders/{id}"))
                .singleElement()
                .satisfies(observation ->
                        assertThat(observation.whatToCheck()).containsExactly(ExceptionHotspots.GENERIC_CHECK));
    }

    @Test
    void errorsBehind2xxCountsSeveralRequestsInPlainWords() {
        for (int i = 0; i < 2; i++) {
            request(
                    "/api/orders/{id}",
                    200,
                    exception("e" + i, "java.lang.IllegalStateException"),
                    child(
                            JournalSource.TRANSACTION,
                            new TransactionPayload("OrderService.place", true, false, false, 1)));
        }

        assertThat(byKind(service(null, null).report(), ErrorsBehind2xx.KIND))
                .singleElement()
                .satisfies(observation -> assertThat(observation.sentence())
                        .isEqualTo("`" + ORDERS + "` answered 2xx in 2 of 2 successful requests: 2 requests whose"
                                + " transaction rolled back, 2 requests that recorded an exception."));
    }

    @Test
    void errorsBehind2xxOrderEvidenceByStrengthAndReportRecoveredRequestsApart() {
        request(
                "/api/orders/{id}",
                200,
                exception("e", "java.lang.IllegalStateException"),
                child(JournalSource.TRANSACTION, new TransactionPayload("OrderService.place", true, false, false, 1)));
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException"),
                child(
                        JournalSource.FAULT_TOLERANCE,
                        new FaultTolerancePayload(
                                "pricing",
                                "RETRY",
                                "Pricing.lookup",
                                "RETRY",
                                1,
                                null,
                                "IllegalArgumentException",
                                true,
                                true)),
                child(
                        JournalSource.FAULT_TOLERANCE,
                        new FaultTolerancePayload(
                                "pricing", "RETRY", "Pricing.lookup", "SUCCESS", 2, null, null, false, true)));
        // Counterexamples: a 4xx the client library threw, a nested savepoint rolling back alone, and a 500.
        request(
                "/api/orders/{id}",
                200,
                child(
                        JournalSource.REST_CLIENT,
                        new RestClientPayload("GET", "stock:8080", "/items/1", 404, "RestClient", true)),
                child(JournalSource.TRANSACTION, new TransactionPayload("StockService.reserve", true, true, true, 2)));
        request("/api/orders/{id}", 500, exception("e", "java.lang.IllegalStateException"));
        request(
                "/api/orders/{id}",
                201,
                child(
                        JournalSource.REST_CLIENT,
                        new RestClientPayload("POST", "stock:8080", "/reserve", 503, "RestClient", true)));

        Map<String, RuntimeObservationDto> found = byKind(service(null, null).report(), ErrorsBehind2xx.KIND).stream()
                .collect(Collectors.toMap(RuntimeObservationDto::id, Function.identity()));

        RuntimeObservationDto unrecovered =
                found.get(RuntimeInsightsService.idOf(ErrorsBehind2xx.KIND, ORDERS + ":unrecovered"));
        assertThat(unrecovered.sentence())
                .isEqualTo("`" + ORDERS + "` answered 2xx in 2 of 4 successful requests: 1 request whose transaction"
                        + " rolled back, 1 request that recorded an exception, 1 request that received a 5xx or failed"
                        + " downstream call.");
        assertThat(unrecovered.exemplarRequestIds()).containsExactly("r1", "r5");
        assertThat(unrecovered.whatToCheck()).hasSize(2);
        RuntimeObservationDto recovered =
                found.get(RuntimeInsightsService.idOf(ErrorsBehind2xx.KIND, ORDERS + ":recovered"));
        assertThat(recovered.affected()).isEqualTo(1);
        assertThat(recovered.sentence())
                .endsWith("in 1 of 4 successful requests: 1 request that recorded an exception; a retry or fallback"
                        + " recovered.");
        assertThat(found).hasSize(2);
    }

    @Test
    void aRecoveredRetryDoesNotHideUnrelatedErrorsOrConsumeEveryExceptionOfItsClass() {
        request(
                "/api/orders/{id}",
                200,
                exception("unrelated", "java.lang.IllegalArgumentException"),
                exception("pricing", "java.lang.IllegalArgumentException"),
                policy("pricing", "Pricing.lookup", "RETRY", "IllegalArgumentException"),
                policy("pricing", "Pricing.lookup", "SUCCESS", null),
                exception("late", "java.lang.IllegalStateException"),
                child(JournalSource.LOG, new LogPayload("com.example.Stock", "ERROR", "Stock failed", null)),
                child(
                        JournalSource.REST_CLIENT,
                        new RestClientPayload("GET", "stock:8080", "/items/1", 503, "RestClient", true)),
                child(JournalSource.TRANSACTION, new TransactionPayload("OrderService.place", true, false, false, 1)));

        RuntimeInsightsService insights = service(null, null);
        List<RuntimeObservationDto> found = byKind(insights.report(), ErrorsBehind2xx.KIND);

        assertThat(found).hasSize(2);
        assertThat(found.get(0).sentence()).contains("transaction rolled back", "ERROR log", "downstream");
        assertThat(insights.insight(found.get(0).id()).rows().get(0).cells().get(2))
                .contains("IllegalArgumentException", "IllegalStateException");
        assertThat(found.get(1).sentence()).contains("a retry or fallback recovered");
        assertThat(insights.insight(found.get(1).id()).rows().get(0).cells().get(2))
                .isEqualTo("exception: IllegalArgumentException");
        assertThat(found).allSatisfy(observation -> {
            assertThat(observation.affected()).isEqualTo(1);
            assertThat(observation.exemplarRequestIds()).containsExactly("r1");
        });
    }

    @Test
    void recoveryRequiresTheSamePolicyTypeTargetAndTerminalOutcome() {
        for (String outcome : List.of("SUCCESS", "RETRY_EXHAUSTED")) {
            request(
                    "/api/orders/{id}",
                    200,
                    exception("pricing", "java.lang.IllegalArgumentException"),
                    policy("pricing", "Pricing.lookup", "RETRY", "IllegalArgumentException"),
                    policy(outcome.equals("SUCCESS") ? "stock" : "pricing", "Pricing.lookup", outcome, null));
        }
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException"),
                policy("pricing", "Pricing.lookup", "RETRY", "IllegalArgumentException"),
                policy("pricing", "Stock.lookup", "SUCCESS", null));
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException"),
                policy("pricing", "Pricing.lookup", "RETRY", "IllegalArgumentException"));
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException"),
                policy("pricing", "Pricing.lookup", "FALLBACK", "IllegalStateException"));
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException"),
                policy("pricing", "Pricing.lookup", "RETRY", "IllegalArgumentException"),
                child(
                        JournalSource.FAULT_TOLERANCE,
                        new FaultTolerancePayload(
                                "pricing",
                                "CIRCUIT_BREAKER",
                                "Pricing.lookup",
                                "SUCCESS",
                                1,
                                null,
                                null,
                                false,
                                false)));

        assertThat(byKind(service(null, null).report(), ErrorsBehind2xx.KIND))
                .singleElement()
                .satisfies(observation -> {
                    assertThat(observation.affected()).isEqualTo(6);
                    assertThat(observation.sentence()).doesNotContain("recovered");
                });
    }

    @Test
    void successfulFallbackRecoversOnlyItsEarlierMatchingException() {
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException"),
                policy("pricing", "Pricing.lookup", "FALLBACK", "IllegalArgumentException"),
                exception("fallback", "java.lang.IllegalArgumentException"));

        assertThat(byKind(service(null, null).report(), ErrorsBehind2xx.KIND))
                .hasSize(2)
                .allSatisfy(observation -> assertThat(observation.affected()).isEqualTo(1));
    }

    @Test
    void nestedExceptionClassNamesMatchTheProvidersSimpleFailureCategory() {
        request(
                "/api/orders/{id}",
                200,
                exception("server", "org.springframework.web.client.HttpServerErrorException$InternalServerError"),
                policy("pricing", "Pricing.lookup", "RETRY", "InternalServerError"),
                policy("pricing", "Pricing.lookup", "SUCCESS", null));
        assertThat(byKind(service(null, null).report(), ErrorsBehind2xx.KIND))
                .singleElement()
                .satisfies(observation -> assertThat(observation.sentence()).contains("recovered"));
    }

    private static Child policy(String name, String target, String outcome, String category) {
        return child(
                JournalSource.FAULT_TOLERANCE,
                new FaultTolerancePayload(
                        name,
                        "RETRY",
                        target,
                        outcome,
                        1,
                        null,
                        category,
                        "RETRY".equals(outcome) || "RETRY_EXHAUSTED".equals(outcome),
                        true));
    }

    @Test
    void errorsBehind2xxReportsTheFailureOfARequestsOwnTaskAsTheTasksJHipsterShaped() {
        // JHipster's MailService: an @Async task catches the MailException and logs it at WARN with the exception,
        // which
        // BootUI records twice, as a log event and as an exception, both on the request's task.
        String register = "/api/register";
        request(
                journal,
                "POST",
                register,
                201,
                child(
                                JournalSource.LOG,
                                new LogPayload(
                                        "io.github.jhipster.sample.service.MailService",
                                        "WARN",
                                        "Email could not be sent to user '{}'",
                                        "org.springframework.mail.MailSendException"))
                        .inTask("1"),
                exception("mail", "org.springframework.mail.MailSendException").inTask("1"));
        // Counterexamples: a task's WARN without an exception, a WARN with an exception on the request's own thread,
        // and a task failure behind a 4xx.
        request(
                journal,
                "POST",
                register,
                201,
                child(JournalSource.LOG, new LogPayload("MailService", "WARN", "Mail server slow", null))
                        .inTask("2"),
                child(
                        JournalSource.LOG,
                        new LogPayload("AccountResource", "WARN", "Login already used", "LoginAlreadyUsedException")));
        request(
                journal,
                "POST",
                register,
                400,
                exception("mail", "org.springframework.mail.MailSendException").inTask("3"));

        List<RuntimeObservationDto> found = byKind(service(null, null).report(), ErrorsBehind2xx.KIND);

        assertThat(found).singleElement().satisfies(observation -> {
            assertThat(observation.subject()).isEqualTo("POST " + register);
            assertThat(observation.sentence())
                    .isEqualTo("`POST " + register + "` answered 2xx in 1 of 2 successful requests: 1 request whose"
                            + " own task failed.");
            assertThat(observation.exemplarRequestIds()).containsExactly("r1");
            assertThat(observation.whatToCheck())
                    .anySatisfy(check -> assertThat(check).contains("handed to another thread failed"));
        });
    }

    @Test
    void errorsBehind2xxCountsATaskTheAgentSawFailAndNotARetriedTasksWarning() {
        request(
                "/api/orders/{id}",
                200,
                child(
                                JournalSource.AGENT_EXECUTORS,
                                new AsyncHandoffPayload(
                                        "async-1",
                                        null,
                                        "FutureTask",
                                        "ThreadPoolExecutor.runWorker",
                                        1_000,
                                        0,
                                        null,
                                        true,
                                        "java.io.UncheckedIOException",
                                        true,
                                        10L,
                                        false))
                        .inAsync("1"));
        // Counterexample: a task that logs the exception it then retries successfully.
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException").inTask("2"),
                child(
                                JournalSource.LOG,
                                new LogPayload("Pricing", "WARN", "retrying", "java.lang.IllegalArgumentException"))
                        .inTask("2"),
                child(
                                JournalSource.FAULT_TOLERANCE,
                                new FaultTolerancePayload(
                                        "pricing",
                                        "RETRY",
                                        "Pricing.lookup",
                                        "RETRY",
                                        1,
                                        null,
                                        "IllegalArgumentException",
                                        true,
                                        true))
                        .inTask("2"),
                child(
                                JournalSource.FAULT_TOLERANCE,
                                new FaultTolerancePayload(
                                        "pricing", "RETRY", "Pricing.lookup", "SUCCESS", 2, null, null, false, true))
                        .inTask("2"));

        // Counterexample: a failed task the request joined and handled before its response.
        request(
                "/api/orders/{id}",
                200,
                child(
                                JournalSource.AGENT_EXECUTORS,
                                new AsyncHandoffPayload(
                                        "async-3",
                                        null,
                                        "CompletableFuture$AsyncSupply",
                                        "ThreadPoolExecutor.runWorker",
                                        1_000,
                                        0,
                                        null,
                                        true,
                                        "java.io.UncheckedIOException",
                                        false,
                                        null,
                                        false))
                        .inAsync("3"));
        // A warning in one task is not excused by a retry another task recovered.
        request(
                "/api/orders/{id}",
                200,
                exception("pricing", "java.lang.IllegalArgumentException").inTask("4"),
                child(
                                JournalSource.FAULT_TOLERANCE,
                                new FaultTolerancePayload(
                                        "pricing",
                                        "RETRY",
                                        "Pricing.lookup",
                                        "RETRY",
                                        1,
                                        null,
                                        "IllegalArgumentException",
                                        true,
                                        true))
                        .inTask("4"),
                child(
                                JournalSource.FAULT_TOLERANCE,
                                new FaultTolerancePayload(
                                        "pricing", "RETRY", "Pricing.lookup", "SUCCESS", 2, null, null, false, true))
                        .inTask("4"),
                child(
                                JournalSource.LOG,
                                new LogPayload("Pricing", "WARN", "gave up", "java.lang.IllegalArgumentException"))
                        .inTask("5"));

        Map<String, RuntimeObservationDto> found = byKind(service(null, null).report(), ErrorsBehind2xx.KIND).stream()
                .collect(Collectors.toMap(RuntimeObservationDto::id, Function.identity()));

        RuntimeObservationDto unrecovered =
                found.get(RuntimeInsightsService.idOf(ErrorsBehind2xx.KIND, ORDERS + ":unrecovered"));
        assertThat(unrecovered.sentence()).endsWith("in 2 of 4 successful requests: 2 requests whose own task failed.");
        assertThat(unrecovered.exemplarRequestIds()).containsExactly("r1", "r4");
        assertThat(found.get(RuntimeInsightsService.idOf(ErrorsBehind2xx.KIND, ORDERS + ":recovered"))
                        .exemplarRequestIds())
                .as("the retried tasks' exceptions are recovered, and the retrying task's warning is not a failure")
                .containsExactly("r2", "r4");
    }

    @Test
    void whatTheJournalCannotRecordComesFirstAmongTheReportsLimitations() {
        request("/api/orders/{id}", 200);
        RuntimeInsightsService insights = service(null, null);
        insights.setSqlCapture(() -> SqlCapture.notRecorded(SqlCapture.R2DBC_ONLY));
        insights.setUnrecordedWork(UnrecordedWork.detect(UnrecordedWork.KAFKA_STREAMS_CLASS::equals));
        assertThat(UnrecordedWork.present(String.class.getName(), getClass().getClassLoader()))
                .isTrue();
        assertThat(UnrecordedWork.present("com.example.Missing", getClass().getClassLoader()))
                .isFalse();

        assertThat(insights.report().limitations()).startsWith(SqlCapture.R2DBC_ONLY, UnrecordedWork.KAFKA_STREAMS);

        insights.setSqlCapture(() -> SqlCapture.notRecorded(SqlCapture.NOT_RECORDED));
        insights.setUnrecordedWork(UnrecordedWork.detect(new ClassLoader(null) {}));
        assertThat(insights.report().limitations())
                .as("an application without a database or Kafka Streams gets neither line")
                .doesNotContain(SqlCapture.NOT_RECORDED, UnrecordedWork.KAFKA_STREAMS);
    }

    @Test
    void errorsBehind2xxSayWhichEvidenceTheJournalDoesNotRecord() {
        journal.close();
        journal = journal(EnumSet.of(JournalSource.HTTP, JournalSource.EXCEPTION));
        request("/api/orders/{id}", 200, exception("e", "java.lang.IllegalStateException"));

        RuntimeInsightsReportDto report = service(null, null).report();

        RuntimeInsightCheckDto check = checks(report).get(ErrorsBehind2xx.KIND);
        assertThat(check.status()).isEqualTo("EVALUATED");
        assertThat(check.reason()).contains("Without the transaction source").contains("Without the log source");
        assertThat(byKind(report, ErrorsBehind2xx.KIND).get(0).limitations())
                .anySatisfy(limitation -> assertThat(limitation).contains("Without the rest-client source"));

        journal.close();
        journal = journal(EnumSet.of(JournalSource.HTTP, JournalSource.SQL));
        assertThat(checks(service(null, null).report())
                        .get(ErrorsBehind2xx.KIND)
                        .status())
                .isEqualTo("NOT_APPLICABLE");
    }

    @Test
    void eventLoopBlockingCountsStatementsStartedOnAnEventLoopAndDoesNotApplyToSpringMvc() {
        for (int i = 0; i < 3; i++) {
            request(
                    "/api/orders/{id}",
                    200,
                    sql(ThreadKind.EVENT_LOOP, "select * from orders where id = 1"),
                    sql(ThreadKind.REACTOR_SCHEDULER, "select * from lines where order_id = 1"));
        }
        request("/api/customers/{id}", 200, sql(ThreadKind.REACTOR_SCHEDULER, "select 1"));

        List<RuntimeObservationDto> blocking =
                byKind(service(InsightsStack.SPRING_WEBFLUX, null).report(), EventLoopBlocking.KIND);

        assertThat(blocking).singleElement().satisfies(observation -> {
            assertThat(observation.sentence())
                    .isEqualTo("`" + ORDERS + "` started 3 JDBC statements on an event-loop thread, in 3 of 3"
                            + " requests that captured this JDBC site, at `OrderRepository.find:12`; it recurs.");
            assertThat(observation.whatToCheck().get(0)).contains("boundedElastic");
        });
        assertThat(byKind(service(InsightsStack.QUARKUS, null).report(), EventLoopBlocking.KIND)
                        .get(0)
                        .whatToCheck()
                        .get(0))
                .contains("@Blocking");
        RuntimeInsightCheckDto mvc =
                checks(service(InsightsStack.SPRING_MVC, null).report()).get(EventLoopBlocking.KIND);
        assertThat(mvc.status()).isEqualTo("NOT_APPLICABLE");
        assertThat(mvc.reason()).contains("Spring MVC");
    }

    @Test
    void frameworkWarningsAreGroupedPerRouteWithAKnownCodesCheckAndApplicationLoggersAreLeftOut() {
        String template = "HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory";
        request(
                "/api/orders/{id}",
                200,
                child(JournalSource.LOG, new LogPayload("org.hibernate.orm.query", "WARN", template, null)),
                child(JournalSource.LOG, new LogPayload("org.hibernate.orm.query", "WARN", template, null)));
        request("/api/orders/{id}", 200);
        request(
                "/api/orders/{id}",
                200,
                child(JournalSource.LOG, new LogPayload("com.example.Orders", "WARN", "Slow order {}", null)));

        RuntimeInsightsService service = service(null, null);
        service.setLogCoverage(() -> new io.github.jdubois.bootui.engine.exceptions.LogCoverage() {
            @Override
            public String gap(long from, long to) {
                return null;
            }

            @Override
            public List<String> bypassingLoggers() {
                return List.of();
            }
        });
        List<RuntimeObservationDto> warnings = byKind(service.report(), FrameworkWarningsByRoute.KIND);

        assertThat(warnings).singleElement().satisfies(observation -> {
            assertThat(observation.sentence())
                    .startsWith("`" + ORDERS + "` logged `WARN` from `query` in 1 of 3 requests (2 events): ");
            assertThat(observation.whatToCheck())
                    .first()
                    .satisfies(check -> assertThat(check).contains("paginated in memory"));
            assertThat(observation.whatToCheck()).hasSize(2);
            assertThat(observation.listed())
                    .as("a known message is listed by default")
                    .isTrue();
        });
    }

    /**
     * The default list ({@code docs/PLAN-v2.md} M4-19) shows a group seen behind a 5xx, a redirect, or not observed in
     * the previous run, and collapses the groups seen only behind 4xx responses into one counted row listed last.
     */
    @Test
    void exceptionHotspotsListFailedNewAndRedirectGroupsAndCountThoseOnlyBehind4xx() {
        RuntimeJournal previousJournal = journal;
        for (String signature : List.of("s500", "s400", "s200", "s302")) {
            request(previousJournal, "/api/orders/{id}", 200, exception(signature, "java.lang.IllegalStateException"));
        }
        RunSummary previous = summaryOf(previousJournal);
        journal = journal(JournalSource.all());

        request("/api/orders/{id}", 500, exception("s500", "java.lang.IllegalStateException"));
        request("/api/orders/{id}", 400, exception("s400", "java.lang.IllegalArgumentException"));
        request("/api/orders/{id}", 404, exception("s400", "java.lang.IllegalArgumentException"));
        request("/api/orders/{id}", 200, exception("s200", "java.lang.IllegalStateException"));
        request("/api/orders/{id}", 400, exception("s200", "java.lang.IllegalStateException"));
        request("/api/orders/{id}", 302, exception("s302", "java.lang.IllegalStateException"));
        request("/api/orders/{id}", 400, exception("fresh", "java.lang.UnsupportedOperationException"));

        RuntimeInsightsService service = service(InsightsStack.SPRING_MVC, previous);
        List<RuntimeObservationDto> hotspots = byKind(service.report(), ExceptionHotspots.KIND);
        Map<String, RuntimeObservationDto> byGroup = hotspots.stream()
                .filter(observation -> observation.subject().equals(ORDERS))
                .collect(Collectors.toMap(
                        observation -> service.insight(observation.id())
                                .rows()
                                .get(0)
                                .cells()
                                .get(3),
                        Function.identity()));

        assertThat(byGroup.get("g-s500").listed()).as("behind a 5xx").isTrue();
        assertThat(byGroup.get("g-s302").listed())
                .as("behind a redirect, which no other check reports")
                .isTrue();
        assertThat(byGroup.get("g-fresh").listed())
                .as("not observed in the previous run")
                .isTrue();
        assertThat(byGroup.get("g-s400").listed()).isFalse();
        assertThat(byGroup.get("g-s400").unlistedReason()).isEqualTo(ExceptionHotspots.ONLY_4XX);
        assertThat(byGroup.get("g-s200").unlistedReason()).isEqualTo(ExceptionHotspots.ONLY_2XX_OR_4XX);

        RuntimeObservationDto counted = hotspots.stream()
                .filter(observation -> observation.subject().equals(ExceptionHotspots.BEHIND_4XX))
                .findFirst()
                .orElseThrow();
        assertThat(counted.listed()).isFalse();
        assertThat(counted.unlistedReason()).isEqualTo(ExceptionHotspots.EXCEPTIONS_PANEL);
        assertThat(counted.sentence())
                .isEqualTo("1 exception group on 1 route was recorded only behind 4xx responses: 2 occurrences in 2"
                        + " requests.");
        assertThat(counted.affected())
                .as("ranked after the groups it does not collapse")
                .isZero();
        assertThat(service.insight(counted.id()).rows())
                .singleElement()
                .satisfies(row -> assertThat(row.cells())
                        .containsExactly(ORDERS, "IllegalArgumentException", "2", "2", "400, 404"));
        assertThat(hotspots.indexOf(counted)).isEqualTo(hotspots.size() - 1);
    }

    /**
     * A route on which every request answers 4xx with the same exception may never succeed (M4-20's adjudication
     * follow-up 3, the WebFlux gateway's {@code PUT /api/admin/users/{login}}): its group is its own row, listed with a
     * check saying so, never counted in the row Behind 4xx responses, which still counts an occasional rejection.
     */
    @Test
    void aRouteWhoseEveryRequestAnswers4xxWithOneExceptionIsItsOwnRowNotCountedBehind4xx() {
        for (int i = 0; i < 4; i++) {
            request(
                    journal,
                    "PUT",
                    "/api/admin/users/{login}",
                    400,
                    exception("email", "com.example.EmailAlreadyUsedException"));
        }
        for (int i = 0; i < 3; i++) {
            request("/api/orders/{id}", 200);
        }
        request("/api/orders/{id}", 400, exception("bad", "java.lang.IllegalArgumentException"));
        request("/api/orders/{id}", 404, exception("bad", "java.lang.IllegalArgumentException"));

        List<RuntimeObservationDto> hotspots =
                byKind(service(InsightsStack.SPRING_MVC, null).report(), ExceptionHotspots.KIND);

        RuntimeObservationDto always = hotspots.stream()
                .filter(observation -> observation.subject().equals("PUT /api/admin/users/{login}"))
                .findFirst()
                .orElseThrow();
        assertThat(always.listed()).isTrue();
        assertThat(always.sentence()).contains("in 4 of 4 requests");
        assertThat(always.whatToCheck()).first().isEqualTo(ExceptionHotspots.EVERY_REQUEST_CHECK);
        assertThat(hotspots)
                .filteredOn(observation -> observation.subject().equals(ORDERS))
                .singleElement()
                .satisfies(observation -> {
                    assertThat(observation.unlistedReason()).isEqualTo(ExceptionHotspots.ONLY_4XX);
                    assertThat(observation.whatToCheck()).doesNotContain(ExceptionHotspots.EVERY_REQUEST_CHECK);
                });
        assertThat(hotspots)
                .filteredOn(observation -> observation.subject().equals(ExceptionHotspots.BEHIND_4XX))
                .singleElement()
                .satisfies(counted -> assertThat(counted.sentence())
                        .startsWith("1 exception group on 1 route was recorded only behind 4xx responses"));
    }

    /** Fewer than three requests are not a route that always fails: one rejected request is counted behind 4xx. */
    @Test
    void oneRejectedRequestIsCountedBehind4xxEvenWhenItIsTheRoutesOnlyOne() {
        request(journal, "PUT", "/api/admin/users/{login}", 400, exception("email", "com.example.Taken"));

        assertThat(byKind(service(InsightsStack.SPRING_MVC, null).report(), ExceptionHotspots.KIND))
                .filteredOn(observation -> observation.subject().equals("PUT /api/admin/users/{login}"))
                .singleElement()
                .satisfies(
                        observation -> assertThat(observation.unlistedReason()).isEqualTo(ExceptionHotspots.ONLY_4XX));
    }

    /** A completed run's exception is listed when the previous run ran the same job without it. */
    @Test
    void anExceptionNewInACompletedScheduledRunIsListed() {
        RuntimeJournal previousJournal = journal;
        scheduledRun(previousJournal, "x-0", "Jobs.retry", null, null);
        RunSummary previous = summaryOf(previousJournal);
        journal = journal(JournalSource.all());
        scheduledRun(journal, "x-1", "Jobs.retry", "fresh", null);

        assertThat(byKind(service(null, previous).report(), ExceptionHotspots.KIND))
                .singleElement()
                .satisfies(observation -> {
                    assertThat(observation.subject()).isEqualTo("@Scheduled Jobs.retry");
                    assertThat(observation.sentence()).contains("not observed in the previous run");
                    assertThat(observation.listed()).isTrue();
                });
    }

    private void scheduledRun(
            RuntimeJournal target, String executionId, String task, String signature, String failure) {
        CorrelationContext run = CorrelationContext.forExecution(executionId);
        if (signature != null) {
            target.offer(RuntimeEvent.of(
                    JournalSource.EXCEPTION,
                    1_000,
                    0,
                    run,
                    "sched-1",
                    null,
                    false,
                    new ExceptionPayload("g-" + signature, "java.lang.IllegalStateException", signature)));
        }
        target.offer(RuntimeEvent.of(
                JournalSource.SCHEDULED,
                1_000,
                1_000_000,
                run,
                "sched-1",
                null,
                failure != null,
                new ScheduledPayload(task, failure)));
        try {
            assertThat(target.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    @Test
    void anExceptionInAFailedScheduledRunIsListedAndOneItCaughtIsNot() {
        CorrelationContext failedRun = CorrelationContext.forExecution("x-failed");
        journal.offer(RuntimeEvent.of(
                JournalSource.EXCEPTION,
                1_000,
                0,
                failedRun,
                "sched-1",
                null,
                false,
                new ExceptionPayload("g-job", "java.lang.IllegalStateException", "job")));
        journal.offer(RuntimeEvent.of(
                JournalSource.SCHEDULED,
                1_000,
                1_000_000,
                failedRun,
                "sched-1",
                null,
                true,
                new ScheduledPayload("Jobs.sync", "java.lang.IllegalStateException")));
        CorrelationContext completedRun = CorrelationContext.forExecution("x-completed");
        journal.offer(RuntimeEvent.of(
                JournalSource.EXCEPTION,
                1_000,
                0,
                completedRun,
                "sched-1",
                null,
                false,
                new ExceptionPayload("g-caught", "java.lang.IllegalStateException", "caught")));
        journal.offer(RuntimeEvent.of(
                JournalSource.SCHEDULED,
                1_000,
                1_000_000,
                completedRun,
                "sched-1",
                null,
                false,
                new ScheduledPayload("Jobs.retry", null)));
        try {
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }

        Map<String, RuntimeObservationDto> bySubject =
                byKind(service(null, null).report(), ExceptionHotspots.KIND).stream()
                        .collect(Collectors.toMap(RuntimeObservationDto::subject, Function.identity()));

        assertThat(bySubject.get("@Scheduled Jobs.sync").listed()).isTrue();
        assertThat(bySubject.get("@Scheduled Jobs.retry").unlistedReason())
                .isEqualTo(ExceptionHotspots.CAUGHT_IN_EXECUTION);
        RuntimeObservationDto caught = bySubject.get(ExceptionHotspots.CAUGHT_IN_RUNS);
        assertThat(caught.listed())
                .as("caught exceptions in completed runs stay folded into the Exceptions panel unless expanded")
                .isFalse();
        assertThat(caught.unlistedReason()).isEqualTo(ExceptionHotspots.EXCEPTIONS_PANEL);
        assertThat(caught.sentence())
                .isEqualTo("1 exception group was recorded in 1 scheduled job or listener whose runs or messages"
                        + " completed: 1 occurrence in 1 run or message.");
        assertThat(caught.affected()).isZero();
    }

    /**
     * The default list keeps every {@code ERROR} group and the {@code WARN} groups with a specific check, except Spring
     * MVC's note that it resolved an exception into the 4xx every request answered, and counts the framework errors that
     * carried no request id in one row of their own (M4-19).
     */
    @Test
    void frameworkWarningsListErrorsAndKnownWarningsAndCountErrorsWithoutARequest() {
        request(
                "/api/orders/{id}",
                200,
                child(JournalSource.LOG, new LogPayload("org.springframework.web.Some", "WARN", "Odd {}", null)));
        request(
                "/api/orders/{id}",
                400,
                child(
                        JournalSource.LOG,
                        new LogPayload(
                                "org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver",
                                "WARN",
                                "Resolved [{}]",
                                null)));
        request(
                "/api/orders/{id}",
                500,
                child(JournalSource.LOG, new LogPayload("org.springframework.web.Some", "ERROR", "Broke {}", null)));
        for (int i = 0; i < 3; i++) {
            unownedLog(new LogPayload("org.apache.catalina.core.ContainerBase", "ERROR", "Servlet.service() {}", null));
        }
        unownedLog(new LogPayload("org.apache.coyote.http11.Http11Processor", "ERROR", "Error parsing {}", null));
        unownedLog(new LogPayload("org.apache.coyote.http11.Http11Processor", "WARN", "Slow {}", null));
        unownedLog(new LogPayload("com.example.Orders", "ERROR", "Application failure {}", null));
        // Tomcat logs the exception a servlet threw after the request's filters, and so its id, are gone: the last
        // request on loop-1 answered 500.
        unownedLog(
                1_020,
                "loop-1",
                new LogPayload("org.apache.catalina.core.StandardWrapperValve", "ERROR", "Servlet.service() {}", null));

        RuntimeInsightsService service = service(null, null);
        RuntimeObservationDto unowned = byKind(service.report(), FrameworkWarningsByRoute.KIND).stream()
                .filter(observation -> observation.subject().equals(FrameworkWarningsByRoute.NO_REQUEST))
                .findFirst()
                .orElseThrow();
        assertThat(unowned.listed()).isTrue();
        assertThat(unowned.sentence())
                .isEqualTo("Framework loggers wrote 4 `ERROR` events that carried no request or execution id, from 2"
                        + " messages; the most frequent from `ContainerBase`, 3 times.");
        assertThat(unowned.eligible()).isZero();
        assertThat(unowned.affected()).as("ranked by its ERROR events").isEqualTo(4);
        assertThat(unowned.exemplarRequestIds()).isEmpty();
        assertThat(service.insight(unowned.id()).rows())
                .extracting(row -> row.cells().get(2))
                .containsExactly("3", "1");
        assertThat(unowned.limitations())
                .anyMatch(limitation -> limitation.startsWith(
                        "1 more event written on the thread of a request that failed, within 1000 ms"));

        List<RuntimeObservationDto> routed = byKind(service.report(), FrameworkWarningsByRoute.KIND).stream()
                .filter(observation -> observation.subject().equals(ORDERS))
                .toList();
        assertThat(routed)
                .filteredOn(observation -> observation.sentence().contains("`ERROR`"))
                .singleElement()
                .satisfies(observation -> assertThat(observation.listed()).isTrue());
        assertThat(routed)
                .filteredOn(observation -> observation.sentence().contains("`Some`")
                        && observation.sentence().contains("`WARN`"))
                .singleElement()
                .satisfies(observation ->
                        assertThat(observation.unlistedReason()).isEqualTo(FrameworkWarningsByRoute.UNKNOWN_MESSAGE));
        assertThat(routed)
                .filteredOn(observation -> observation.sentence().contains("DefaultHandlerExceptionResolver"))
                .singleElement()
                .satisfies(observation ->
                        assertThat(observation.unlistedReason()).isEqualTo(FrameworkWarningsByRoute.RESOLVED_4XX));
    }

    /**
     * Quarkus's error handler writes the request path and a per-request error id into the message it logs, so without
     * normalization each failed request became a group of its own (found on a holdout application, M4-20).
     */
    @Test
    void frameworkMessagesThatDifferOnlyByIdsOrPathNumbersAreOneGroup() {
        String handler = "io.quarkus.vertx.http.runtime.QuarkusErrorHandler";
        String base = "2878fa40-6f44-40d9-8381-ae15903c0b3d";
        for (int i = 1; i <= 3; i++) {
            request(
                    "/api/orders/{id}",
                    500,
                    child(
                            JournalSource.LOG,
                            new LogPayload(
                                    handler,
                                    "ERROR",
                                    "HTTP Request to /api/orders/" + (40 + i) + " failed, error id: " + base + "-" + i,
                                    "java.lang.NullPointerException")));
        }
        request(
                "/api/orders/{id}",
                500,
                child(JournalSource.LOG, new LogPayload(handler, "ERROR", "Request body too large", null)));

        List<RuntimeObservationDto> warnings =
                byKind(service(null, null).report(), FrameworkWarningsByRoute.KIND).stream()
                        .filter(observation -> observation.subject().equals(ORDERS))
                        .toList();

        assertThat(warnings).hasSize(2);
        assertThat(warnings)
                .filteredOn(observation -> observation.sentence().contains("HTTP Request"))
                .singleElement()
                .satisfies(observation -> {
                    assertThat(observation.sentence())
                            .startsWith("Captured `ERROR` from `QuarkusErrorHandler` for `" + ORDERS
                                    + "` in 3 requests (3 events): ")
                            .contains("/api/orders/<n> failed, error id: <id>")
                            .doesNotContain(base);
                    assertThat(observation.affected()).isEqualTo(3);
                    assertThat(observation.limitations())
                            .anyMatch(reason -> reason.contains("not a request-wide frequency"));
                });
    }

    @Test
    void recoveredRetryDoesNotExcuseAnEarlierUnrecoveredExceptionBeforeItsWindow() {
        CorrelationContext ctx = CorrelationContext.forRequest("r-window");
        // Unrecovered IOException at t=1000 ms, before an earlier completed invocation of quoteRetry at t=1100 ms.
        journal.offer(RuntimeEvent.of(
                JournalSource.EXCEPTION,
                1_000,
                0,
                ctx,
                "loop-1",
                null,
                false,
                new ExceptionPayload("g-io-1", "java.io.IOException", "early")));
        journal.offer(RuntimeEvent.of(
                JournalSource.FAULT_TOLERANCE,
                1_100,
                10_000_000L,
                ctx,
                "loop-1",
                null,
                false,
                new FaultTolerancePayload(
                        "quoteRetry", "retry", "QuoteClient#fetch", "SUCCESS", 1, null, null, false, false)));
        // Second invocation of quoteRetry retries without recording its own ExceptionPayload, then succeeds:
        // floorByPolicy prevents it from reaching back past invocation #1 to steal the t=1000 ms IOException.
        journal.offer(RuntimeEvent.of(
                JournalSource.FAULT_TOLERANCE,
                1_500,
                20_000_000L,
                ctx,
                "loop-1",
                null,
                true,
                new FaultTolerancePayload(
                        "quoteRetry", "retry", "QuoteClient#fetch", "RETRY", 1, null, "IOException", true, true)));
        journal.offer(RuntimeEvent.of(
                JournalSource.FAULT_TOLERANCE,
                1_530,
                10_000_000L,
                ctx,
                "loop-1",
                null,
                false,
                new FaultTolerancePayload(
                        "quoteRetry", "retry", "QuoteClient#fetch", "SUCCESS", 2, null, null, false, false)));
        // Fallback starting at t=1480 ms also cannot reach back to the t=1000 ms IOException.
        journal.offer(RuntimeEvent.of(
                JournalSource.FAULT_TOLERANCE,
                1_480,
                20_000_000L,
                ctx,
                "loop-1",
                null,
                false,
                new FaultTolerancePayload(
                        "quoteFallback",
                        "fallback",
                        "QuoteClient#fetch",
                        "FALLBACK",
                        1,
                        null,
                        "IOException",
                        false,
                        true)));
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                1_550,
                550_000_000L,
                ctx,
                "loop-1",
                null,
                false,
                new HttpPayload("GET", "/api/orders/1", ORDERS, null, 200)));
        try {
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }

        List<RuntimeObservationDto> behind =
                byKind(service(InsightsStack.SPRING_MVC, null).report(), ErrorsBehind2xx.KIND);
        assertThat(behind).singleElement().satisfies(o -> {
            assertThat(o.sentence()).contains("recorded an exception").doesNotContain("recovered");
        });
    }

    @Test
    void aMessageKeyDropsIdsAndNumericPathSegmentsOnly() {
        assertThat(
                        FrameworkWarningsByRoute.messageKey(
                                "HTTP Request to /api/records/12?page=2 failed, error id: 2878fa40-6f44-40d9-8381-ae15903c0b3d-7"))
                .isEqualTo("HTTP Request to /api/records/<n>?page=2 failed, error id: <id>");
        assertThat(FrameworkWarningsByRoute.messageKey("trace 4bf92f3577b34da6a3ce929d0e0e4736 broke"))
                .isEqualTo("trace <id> broke");
        assertThat(FrameworkWarningsByRoute.messageKey(
                        "HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory"))
                .as("codes, words, and short hexadecimal-looking text are kept")
                .isEqualTo("HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory");
        assertThat(FrameworkWarningsByRoute.messageKey("Pool HikariPool-1 has 10 of 10 connections in use"))
                .isEqualTo("Pool HikariPool-1 has 10 of 10 connections in use");
        assertThat(FrameworkWarningsByRoute.messageKey(null)).isNull();
    }

    private void unownedLog(LogPayload log) {
        unownedLog(1_000, "http-nio-1", log);
    }

    /** An event without a request or execution id, drained before the projection reads it. */
    private void unownedLog(long epochMillis, String thread, LogPayload log) {
        journal.offer(RuntimeEvent.of(JournalSource.LOG, epochMillis, 0, null, thread, null, true, log));
        try {
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    /** The service, reading each kind's own listing rules apart from its external validation (M4-20). */
    private RuntimeInsightsService service(InsightsStack stack, RunSummary previous) {
        RuntimeInsightsService service = new RuntimeInsightsService(
                journal, null, null, stack, previous == null ? List::of : () -> List.of(previous));
        service.assumeValidated();
        return service;
    }

    private static List<RuntimeObservationDto> byKind(RuntimeInsightsReportDto report, String kind) {
        return report.observations().stream()
                .filter(observation -> observation.kind().equals(kind))
                .toList();
    }

    private static Map<String, RuntimeInsightCheckDto> checks(RuntimeInsightsReportDto report) {
        return report.checks().stream().collect(Collectors.toMap(RuntimeInsightCheckDto::kind, Function.identity()));
    }

    private static RunSummary summaryOf(RuntimeJournal journal) {
        JournalAggregates aggregates = new JournalAggregates();
        aggregates.onEntries(journal.entries());
        RunSummary summary = RunSummary.of(journal.run(), aggregates.snapshot(), System.currentTimeMillis());
        journal.close();
        return summary;
    }

    private static Child exception(String signature, String className) {
        return child(JournalSource.EXCEPTION, new ExceptionPayload("g-" + signature, className, signature));
    }

    private static Child sql(ThreadKind kind, String sql) {
        return new Child(
                JournalSource.SQL, 2_000_000, kind, new SqlPayload(sql, "OrderRepository.find:12", "db", false));
    }

    private static Child child(JournalSource source, RuntimeEventPayload payload) {
        return new Child(source, 1_000_000, ThreadKind.WORKER, payload);
    }

    private void request(String template, int status, Child... children) {
        request(journal, template, status, children);
    }

    private void request(RuntimeJournal target, String template, int status, Child... children) {
        request(target, "GET", template, status, children);
    }

    private void request(RuntimeJournal target, String method, String template, int status, Child... children) {
        String requestId = "r" + (++requests);
        CorrelationContext context = CorrelationContext.forRequest(requestId);
        for (Child child : children) {
            target.offer(RuntimeEvent.of(
                    child.source(),
                    1_000,
                    child.nanos(),
                    child.executionId() == null ? context : context.withExecutionId(child.executionId()),
                    child.executionId() == null ? "loop-1" : "task-1",
                    child.kind(),
                    false,
                    child.payload()));
        }
        target.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                1_000,
                30_000_000,
                context,
                "loop-1",
                null,
                false,
                new HttpPayload(method, template.replace("{id}", "42"), template, null, status)));
        try {
            assertThat(target.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private static RuntimeJournal journal(Set<JournalSource> sources) {
        return new RuntimeJournal(
                new RuntimeJournalSettings(true, 10_000, 50_000_000, 10_000, 10, 10, sources), RunIdentity.start());
    }

    private record Child(
            JournalSource source, long nanos, ThreadKind kind, RuntimeEventPayload payload, String executionId) {

        Child(JournalSource source, long nanos, ThreadKind kind, RuntimeEventPayload payload) {
            this(source, nanos, kind, payload, null);
        }

        /** This event, recorded by a task the request handed to a managed executor. */
        Child inTask(String taskId) {
            return new Child(source, nanos, kind, payload, ExecutionIds.TASK_PREFIX + taskId);
        }

        /** This event, recorded by a task the BootUI agent propagated. */
        Child inAsync(String taskId) {
            return new Child(source, nanos, kind, payload, ExecutionIds.ASYNC_PREFIX + taskId);
        }
    }
}
