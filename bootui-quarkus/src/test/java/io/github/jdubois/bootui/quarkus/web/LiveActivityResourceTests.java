package io.github.jdubois.bootui.quarkus.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.core.dto.ActivityEntryDto;
import io.github.jdubois.bootui.core.dto.ActivityPageInfo;
import io.github.jdubois.bootui.core.dto.ActivityPersistenceOptionDto;
import io.github.jdubois.bootui.core.dto.ActivitySwitchRequest;
import io.github.jdubois.bootui.core.dto.ActivitySwitchResult;
import io.github.jdubois.bootui.core.dto.LiveActivityReport;
import io.github.jdubois.bootui.engine.activity.ActivityCapture;
import io.github.jdubois.bootui.engine.activity.ActivityPage;
import io.github.jdubois.bootui.engine.activity.ActivityPersistenceSettings;
import io.github.jdubois.bootui.engine.activity.ActivityQuery;
import io.github.jdubois.bootui.engine.activity.ActivityStore;
import io.github.jdubois.bootui.engine.activity.BufferedActivityStore;
import io.github.jdubois.bootui.engine.activity.InMemoryActivityStore;
import io.github.jdubois.bootui.engine.activity.StoredActivityEntry;
import io.github.jdubois.bootui.engine.activity.SwitchableActivityStore;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.email.CapturedEmail;
import io.github.jdubois.bootui.engine.email.EmailCaptureService;
import io.github.jdubois.bootui.engine.email.EmailStore;
import io.github.jdubois.bootui.engine.exceptions.ExceptionStore;
import io.github.jdubois.bootui.engine.exceptions.ExceptionsService;
import io.github.jdubois.bootui.engine.faulttolerance.FaultToleranceEventRecorder;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerSource;
import io.github.jdubois.bootui.engine.insights.InsightsStack;
import io.github.jdubois.bootui.engine.journal.DurableJournalCapture;
import io.github.jdubois.bootui.engine.journal.DurableJournalIdentity;
import io.github.jdubois.bootui.engine.journal.DurableJournalRun;
import io.github.jdubois.bootui.engine.journal.DurableJournalRunMetadata;
import io.github.jdubois.bootui.engine.journal.DurableJournalRuntime;
import io.github.jdubois.bootui.engine.journal.DurableJournalScope;
import io.github.jdubois.bootui.engine.journal.DurableJournalSettings;
import io.github.jdubois.bootui.engine.journal.DurableJournalStore;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JdbcDurableJournalStore;
import io.github.jdubois.bootui.engine.journal.JournalActivityCapture;
import io.github.jdubois.bootui.engine.journal.JournalActivityFeed;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalEvidenceSnapshot;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.kafka.KafkaActivityRecorder;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.rabbit.RabbitActivityRecorder;
import io.github.jdubois.bootui.engine.restclienttrace.RestClientTraceRecorder;
import io.github.jdubois.bootui.engine.scheduled.ScheduledTaskRunStore;
import io.github.jdubois.bootui.engine.security.SecurityEventBuffer;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import io.github.jdubois.bootui.engine.web.CapturedHttpExchange;
import io.github.jdubois.bootui.engine.web.HttpExchangeBuffer;
import io.github.jdubois.bootui.quarkus.QuarkusExposurePolicy;
import io.github.jdubois.bootui.quarkus.QuarkusHypersistenceOptimizerIntegration;
import io.github.jdubois.bootui.quarkus.QuarkusPanelAvailability;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.hypersistence.optimizer.core.event.Event;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.UnsatisfiedResolutionException;
import jakarta.enterprise.util.TypeLiteral;
import jakarta.ws.rs.core.Response;
import java.lang.annotation.Annotation;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Pins {@link LiveActivityResource}'s persistence wiring: byte-identical behavior when the (always
 * produced, see {@code BootUiEngineProducer}) {@link SwitchableActivityStore} bean reports {@code
 * persistent() == false} (the default), correct entry/pagination delegation plus {@link ActivityQuery}
 * construction when it reports {@code true}, and the "Use the existing datasource" runtime switch action
 * ({@link LiveActivityResource#useExistingDatasource}) — mirroring the Spring adapter's
 * {@code LiveActivityControllerTests}.
 *
 * <p>Unlike the Spring test, which mocks {@code SwitchableActivityStore} directly with Mockito, this
 * module has no Mockito dependency and both {@link SwitchableActivityStore} and
 * {@link BufferedActivityStore} are {@code final} (so neither can be mocked or subclassed). Tests that
 * need {@code persistent() == true} instead wrap a real {@link BufferedActivityStore} (so the {@code
 * instanceof} check in {@link SwitchableActivityStore#persistent()} is genuinely satisfied) around either
 * a hand-rolled {@link RecordingActivityStore} fake durable (for pure delegation/filtering behavior, no
 * I/O) or a real, disposable H2 in-memory database (only where an actual successful JDBC schema
 * verification must be exercised, i.e. the switch-success test) — the same real-H2 approach the Spring
 * test uses for the identical scenario.
 */
class LiveActivityResourceTests {

    private static final AtomicInteger DB_COUNTER = new AtomicInteger();

    @Test
    void activityCarriesNoPageInfoAndAnInactivePersistenceOptionWhenNotPersistent() {
        // The store bean always exists (even with persistence disabled, as a bare in-memory store), so
        // the response must carry no page info at all - byte-identical to today's behavior - while still
        // always reporting a persistenceOption so the panel can render its "Use a database" affordance.
        LiveActivityResource resource =
                resourceWith(new SwitchableActivityStore(new InMemoryActivityStore(10)), disabledSettings());

        LiveActivityReport result = resource.activity(null, null, null, null, null, null, null, null);

        assertThat(result.pageInfo()).isNull();
        assertThat(result.persistenceOption())
                .isEqualTo(new ActivityPersistenceOptionDto(false, false, "bootui_activity"));
    }

    @Test
    void activityReportsADataSourceAsAvailableWhenOneIsPresentEvenWithPersistenceOff() {
        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                satisfiedDataSource(newH2DataSource()));

        LiveActivityReport result = resource.activity(null, null, null, null, null, null, null, null);

        assertThat(result.persistenceOption())
                .isEqualTo(new ActivityPersistenceOptionDto(false, true, "bootui_activity"));
    }

    @Test
    void aPersistedRowIsHiddenOnceItsPanelIsDisabled() {
        SwitchableActivityStore store = persistentStore(new RecordingActivityStore(ActivityPage.EMPTY), "instance-a");
        LiveActivityResource resource = resourceWith(
                store,
                enabledSettings("instance-a"),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of("bootui.panels." + BootUiPanels.SQL_TRACE + ".enabled", "false")));
        try {
            store.appendBatch(List.of(
                    new StoredActivityEntry("instance-a", 1L, storedRow("marker-1", "MARKER", "Application started")),
                    new StoredActivityEntry("instance-a", 2L, storedRow("req-1", "REQUEST", "GET /orders → 200")),
                    new StoredActivityEntry("instance-a", 3L, storedRow("sql-1", "SQL", "select * from audit"))));

            // Rows written while SQL Trace was enabled stay in bootui_activity, but are not read once it is off.
            LiveActivityReport first = resource.activity(0, null, null, null, null, null, null, 1);
            assertThat(first.entries()).extracting(ActivityEntryDto::id).containsExactly("req-1");
            assertThat(first.pageInfo().hasMore()).isTrue();
            LiveActivityReport second = resource.activity(
                    0, null, null, null, null, null, first.pageInfo().nextCursor(), 1);
            assertThat(second.entries()).extracting(ActivityEntryDto::id).containsExactly("marker-1");
            assertThat(second.pageInfo().hasMore()).isFalse();
        } finally {
            cleanup(resource, store);
        }
    }

    @Test
    void underMetadataOnlyAPersistedRowKeepsNoPrincipalAndIsNotFoundByItsWithheldText() {
        SwitchableActivityStore store = persistentStore(new RecordingActivityStore(ActivityPage.EMPTY), "instance-a");
        LiveActivityResource resource = resourceWith(
                store,
                enabledSettings("instance-a"),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of("bootui.expose-values", "metadata-only")));
        try {
            store.appendBatch(List.of(
                    new StoredActivityEntry("instance-a", 1L, storedRow("log-1", "LOG", "card alice-4111 declined")),
                    new StoredActivityEntry(
                            "instance-a",
                            2L,
                            new ActivityEntryDto(
                                    "req-1",
                                    "REQUEST",
                                    1_000L,
                                    "OK",
                                    "GET /orders → 200",
                                    null,
                                    null,
                                    null,
                                    "GET",
                                    "/orders",
                                    200,
                                    null,
                                    false,
                                    null,
                                    "alice",
                                    false))));

            assertThat(resource.activity(0, null, null, "alice", null, null, null, 10)
                            .entries())
                    .isEmpty();
            LiveActivityReport orders = resource.activity(0, null, null, "orders", null, null, null, 10);
            assertThat(orders.entries()).extracting(ActivityEntryDto::id).containsExactly("req-1");
            assertThat(orders.entries().get(0).securedPrincipal()).isNull();
        } finally {
            cleanup(resource, store);
        }
    }

    @Test
    void aSecretARawStoredRowStillHoldsIsNeitherShownNorSearchableUnderMasked() {
        SwitchableActivityStore store = persistentStore(new RecordingActivityStore(ActivityPage.EMPTY), "instance-a");
        LiveActivityResource resource = resourceWith(
                store,
                enabledSettings("instance-a"),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of("bootui.expose-values", "full")));
        try {
            store.appendBatch(
                    List.of(new StoredActivityEntry("instance-a", 1L, storedRow("log-1", "LOG", "password=hunter2"))));

            assertThat(resource.activity(0, null, null, "hunter2", null, null, null, 10)
                            .entries())
                    .isEmpty();
            assertThat(resource.activity(0, null, null, "password", null, null, null, 10)
                            .entries())
                    .singleElement()
                    .extracting(ActivityEntryDto::summary)
                    .asString()
                    .doesNotContain("hunter2");
        } finally {
            cleanup(resource, store);
        }
    }

    @Test
    void theBufferedFeedWithholdsRequestsWhileHttpExchangesIsDisabled() {
        HttpExchangeBuffer buffer = new HttpExchangeBuffer(50);
        buffer.record(new CapturedHttpExchange(
                Instant.ofEpochMilli(1_000L),
                "GET",
                URI.create("http://localhost:8080/orders"),
                200,
                7L,
                "127.0.0.1",
                null,
                null,
                Map.of(),
                Map.of(),
                null));
        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                buffer,
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of("bootui.panels." + BootUiPanels.HTTP_EXCHANGES + ".enabled", "false")));

        assertThat(resource.mergedReport(0).entries()).noneMatch(entry -> "REQUEST".equals(entry.type()));
    }

    private static ActivityEntryDto storedRow(String id, String type, String summary) {
        return new ActivityEntryDto(
                id, type, 1_000L, "OK", summary, null, null, null, null, null, null, null, false, null, null, false);
    }

    @Test
    void activityDelegatesEntriesAndPageInfoToStoreWhenPersistenceEnabled() {
        ActivityEntryDto storedEntry = new ActivityEntryDto(
                "sql-1",
                "SQL",
                1_000L,
                "OK",
                "select * from audit where owner = 'alice'",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                false);
        SwitchableActivityStore store = persistentStore(new RecordingActivityStore(ActivityPage.EMPTY), "instance-a");
        // SQL rows are read only while SQL Trace is available, which on Quarkus means a connection pool is present.
        LiveActivityResource resource = resourceWithSqlTrace(store, enabledSettings("instance-a"));
        try {
            store.appendBatch(List.of(new StoredActivityEntry("instance-a", 1L, storedEntry)));
            LiveActivityReport expectedLive = resource.mergedReport(0);

            LiveActivityReport result = resource.activity(0, "SQL", "OK", "select", 999L, 1_001L, null, 50);

            // A stored row is masked again under the live policy (MASKED by default) when it is read (§8).
            assertThat(result.entries()).singleElement().satisfies(entry -> {
                assertThat(entry.id()).isEqualTo(storedEntry.id());
                assertThat(entry.summary()).isEqualTo("select * from audit where owner = ?");
            });
            assertThat(result.pageInfo()).isEqualTo(new ActivityPageInfo(true, null, false));
            assertThat(result.persistenceOption())
                    .isEqualTo(new ActivityPersistenceOptionDto(true, false, "bootui_activity"));
            // The KPI strip stays a "right now" summary from the live re-merge, not scoped to whichever
            // historical page is being browsed.
            assertThat(result.available()).isEqualTo(expectedLive.available());
            assertThat(result.typeCounts()).isEqualTo(expectedLive.typeCounts());
            // heapUsedBytes is sampled live at call time via ManagementFactory, so it can drift by a few
            // bytes between these two independent mergedReport() invocations. Compare everything else
            // exactly and only sanity-check the live heap samples.
            assertThat(result.kpis())
                    .usingRecursiveComparison()
                    .ignoringFields("heapUsedBytes", "heapMaxBytes")
                    .isEqualTo(expectedLive.kpis());
            assertThat(result.kpis().heapUsedBytes()).isNotNull().isPositive();
            assertThat(result.kpis().heapMaxBytes()).isNotNull().isPositive();
            assertThat(result.sources()).isEqualTo(expectedLive.sources());
            assertThat(result.warnings()).isEqualTo(expectedLive.warnings());
        } finally {
            cleanup(resource, store);
        }
    }

    @Test
    void sinceOfZeroOrLessTranslatesToUnboundedQuery() {
        // A timestamp of exactly 0 is the only value that discriminates the "since<=0 means unbounded"
        // convention from a bug that passed since=0 straight through: entry.timestamp() <= since would
        // wrongly exclude it (0 <= 0) if the conversion to null were missing.
        ActivityEntryDto storedEntry = new ActivityEntryDto(
                "sql-2",
                "SQL",
                0L,
                "OK",
                "boundary",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                false);
        SwitchableActivityStore store = persistentStore(new RecordingActivityStore(ActivityPage.EMPTY), "instance-a");
        // SQL rows are read only while SQL Trace is available, which on Quarkus means a connection pool is present.
        LiveActivityResource resource = resourceWithSqlTrace(store, enabledSettings("instance-a"));
        try {
            store.appendBatch(List.of(new StoredActivityEntry("instance-a", 1L, storedEntry)));

            LiveActivityReport result = resource.activity(0, null, null, null, 0L, null, null, null);

            assertThat(result.entries()).containsExactly(storedEntry);
        } finally {
            cleanup(resource, store);
        }
    }

    @Test
    void mergedReportIsUnaffectedByPersistenceFields() {
        LiveActivityResource resource =
                resourceWith(new SwitchableActivityStore(new InMemoryActivityStore(10)), disabledSettings());

        LiveActivityReport report = resource.mergedReport(0);

        assertThat(report).isNotNull();
        assertThat(report.pageInfo()).isNull();
    }

    @Test
    void mergedReportIncludesOnlyNewOptimizerRuntimeEventsInTheCappedBufferFeed() {
        Map<String, String> properties = Map.of(
                QuarkusPanelAvailability.HIBERNATE_PRESENT_KEY,
                "true",
                "bootui.hypersistence-optimizer.enabled",
                "true");
        QuarkusHypersistenceOptimizerIntegration integration = new QuarkusHypersistenceOptimizerIntegration(
                new QuarkusPanelAvailability(config(properties)),
                new QuarkusExposurePolicy(config(properties)),
                config(properties));
        io.hypersistence.optimizer.HypersistenceOptimizer optimizer =
                new io.hypersistence.optimizer.HypersistenceOptimizer();
        integration.attach(optimizer);
        optimizer.publish(new QuarkusRuntimeEvent());

        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                new RabbitActivityRecorder(true, false, 200, 16),
                config(properties),
                restClientRecorder(true),
                new SatisfiedInstance<>(integration));

        LiveActivityReport report = resource.mergedReport(1);

        assertThat(report.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.type()).isEqualTo("HYPERSISTENCE_OPTIMIZER");
            assertThat(entry.summary()).contains("QuarkusRuntimeEvent");
            assertThat(entry.detail())
                    .isEqualTo("MAJOR · unit-1 — The [SELECT b FROM Book b WHERE b.id = ?] query returned [2] rows.");
        });
        assertThat(report.typeCounts()).containsEntry("HYPERSISTENCE_OPTIMIZER", 1);
        assertThat(report.sources()).contains("Hypersistence Optimizer");
        integration.close();
    }

    private static final class QuarkusRuntimeEvent implements Event {

        @Override
        public Priority getPriority() {
            return Priority.MAJOR;
        }

        @Override
        public String getDescription() {
            return "The [SELECT b FROM Book b WHERE b.id = 42] query returned [2] rows.";
        }
    }

    @Test
    void mergedReportIncludesCapturedEmailsAndCorrelatesThemByTraceId() {
        HttpExchangeBuffer buffer = new HttpExchangeBuffer(50);
        buffer.record(new CapturedHttpExchange(
                Instant.ofEpochMilli(1_000L),
                "GET",
                URI.create("http://localhost:8080/orders"),
                200,
                25L,
                "127.0.0.1",
                null,
                null,
                Map.of(),
                Map.of(),
                "trace-a"));
        EmailCaptureService emailService =
                new EmailCaptureService(new EmailStore(10), new QuarkusExposurePolicy(config(Map.of())), false, false);
        emailService.setCorrelationContextProvider(
                () -> BootUiCorrelation.current().withTrace("trace-a", null));
        emailService.capture(CapturedEmail.builder()
                .from("noreply@example.com")
                .to(List.of("user@example.com"))
                .subject("Welcome")
                .textBody("hello")
                .build());

        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                buffer,
                satisfiedEmailCaptureService(emailService),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of(QuarkusPanelAvailability.EMAIL_PRESENT_KEY, "true")));

        LiveActivityReport report = resource.mergedReport(0);

        assertThat(report.sources()).contains("email");
        String requestId = report.entries().stream()
                .filter(entry -> "REQUEST".equals(entry.type()))
                .findFirst()
                .orElseThrow()
                .id();
        assertThat(report.entries()).anySatisfy(entry -> {
            assertThat(entry.type()).isEqualTo("MAIL");
            assertThat(entry.parentId()).isEqualTo(requestId);
            assertThat(entry.correlationId()).isEqualTo("trace-a");
        });
    }

    @Test
    void mergedReportClassifiesSlowRequestsWithTheExchangeBufferThreshold() {
        assertThat(requestSeverity(new HttpExchangeBuffer(50))).isEqualTo("OK");
        assertThat(requestSeverity(new HttpExchangeBuffer(50, 25, 600L))).isEqualTo("SLOW");
        assertThat(requestSeverity(new HttpExchangeBuffer(50, 25, 0L))).isEqualTo("OK");
    }

    @Test
    void withTheJournalAsFeedSourcePersistenceIsWrittenByAJournalSubscriber() throws Exception {
        List<StoredActivityEntry> captured = new CopyOnWriteArrayList<>();
        SwitchableActivityStore store = new SwitchableActivityStore(new ActivityStore() {
            @Override
            public void appendBatch(List<StoredActivityEntry> entries) {
                captured.addAll(entries);
            }

            @Override
            public ActivityPage query(ActivityQuery query) {
                return ActivityPage.EMPTY;
            }
        });
        SmallRyeConfig config = config(Map.of("bootui.activity.feed-source", "journal"));
        LiveActivityResource resource = resourceWith(
                store,
                disabledSettings(),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(10),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config);
        resource.setFeedSource(config);
        RuntimeJournal journal = new RuntimeJournal(RuntimeJournalSettings.defaults(), RunIdentity.start());
        resource.setRuntimeJournal(new SatisfiedInstance<>(journal), new SatisfiedInstance<>(new JournalAggregates()));
        ActivityPersistenceSettings settings = new ActivityPersistenceSettings(
                true,
                ActivityPersistenceSettings.DataSourceMode.SHARED,
                null,
                null,
                null,
                null,
                "bootui_activity",
                Duration.ofSeconds(5),
                16,
                Duration.ofDays(7),
                "instance-q");
        try (ActivityCapture capture = resource.startPersistence(store, settings)) {
            assertThat(capture).isInstanceOf(JournalActivityCapture.class);
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    1_000,
                    2_000_000,
                    CorrelationContext.forRequest("r1"),
                    "vert.x-eventloop-thread-0",
                    null,
                    false,
                    new HttpPayload("GET", "/a", null, null, 200)));
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } finally {
            journal.close();
        }

        assertThat(captured).singleElement().satisfies(stored -> {
            assertThat(stored.entry().id()).isEqualTo("r1");
            assertThat(stored.instanceId()).isEqualTo("instance-q");
        });
    }

    private static String requestSeverity(HttpExchangeBuffer buffer) {
        buffer.record(new CapturedHttpExchange(
                Instant.ofEpochMilli(1_000L),
                "GET",
                URI.create("http://localhost:8080/orders"),
                200,
                700L,
                "127.0.0.1",
                null,
                null,
                Map.of(),
                Map.of(),
                null));
        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                buffer,
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of()));
        return resource.mergedReport(0).entries().stream()
                .filter(entry -> "REQUEST".equals(entry.type()))
                .findFirst()
                .orElseThrow()
                .severity();
    }

    @Test
    void mergedReportIncludesRestClientCallsAndCorrelatesThemByTraceId() {
        HttpExchangeBuffer buffer = new HttpExchangeBuffer(50);
        buffer.record(new CapturedHttpExchange(
                Instant.ofEpochMilli(1_000L),
                "GET",
                URI.create("http://localhost:8080/orders"),
                200,
                25L,
                "127.0.0.1",
                null,
                null,
                Map.of(),
                Map.of(),
                "trace-rest"));
        RestClientTraceRecorder recorder = restClientRecorder(true);
        recorder.registerClientCustomization("Quarkus REST Client Reactive");
        recorder.setCorrelationContextProvider(() -> BootUiCorrelation.current().withTrace("trace-rest", null));
        recorder.record(
                "GET",
                "https://api.example.test/inventory",
                "api.example.test",
                "/inventory",
                200,
                12L,
                true,
                null,
                "Quarkus REST Client Reactive",
                Map.of(),
                "worker-1");
        SmallRyeConfig config = config(Map.of(QuarkusPanelAvailability.REST_CLIENT_TRACE_PRESENT_KEY, "true"));
        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                buffer,
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config,
                recorder);

        LiveActivityReport report = resource.mergedReport(0);

        String requestId = report.entries().stream()
                .filter(entry -> "REQUEST".equals(entry.type()))
                .findFirst()
                .orElseThrow()
                .id();
        assertThat(report.entries()).anySatisfy(entry -> {
            assertThat(entry.type()).isEqualTo("REST_CLIENT");
            assertThat(entry.parentId()).isEqualTo(requestId);
            assertThat(entry.correlationId()).isEqualTo("trace-rest");
        });
        assertThat(report.sources()).contains("rest-client");
    }

    @Test
    void mergedReportDoesNotExposeRestClientCallsWhenItsPanelIsDisabled() {
        RestClientTraceRecorder recorder = restClientRecorder(true);
        recorder.registerClientCustomization("Quarkus REST Client Reactive");
        recorder.record(
                "GET",
                "https://api.example.test/private",
                "api.example.test",
                "/private",
                200,
                12L,
                true,
                null,
                "Quarkus REST Client Reactive",
                Map.of(),
                "worker-1");
        SmallRyeConfig config = config(Map.of(
                QuarkusPanelAvailability.REST_CLIENT_TRACE_PRESENT_KEY,
                "true",
                "bootui.panels.rest-client-trace.enabled",
                "false"));
        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config,
                recorder);

        LiveActivityReport report = resource.mergedReport(0);

        assertThat(report.entries()).noneMatch(entry -> "REST_CLIENT".equals(entry.type()));
        assertThat(report.sources()).doesNotContain("rest-client");
    }

    @Test
    void mergedReportMergesCapturedKafkaMessagesAsMessagingEntries() {
        KafkaActivityRecorder recorder = new KafkaActivityRecorder(true, true, 200, 16);
        recorder.recordProduce("orders", 2, "key-1", null, true, null);
        recorder.recordConsume("orders", 3, 42L, "key-2", 5L, true, null, null, "orders-in");
        LiveActivityResource resource = resourceWithKafka(recorder);

        LiveActivityReport report = resource.mergedReport(0);

        List<ActivityEntryDto> messaging = report.entries().stream()
                .filter(entry -> "MESSAGING".equals(entry.type()))
                .toList();
        assertThat(messaging).hasSize(2);
        assertThat(messaging).allSatisfy(entry -> {
            assertThat(entry.id()).startsWith("kafka-");
            assertThat(entry.correlationId()).isNull();
        });
        // Keys are hashed (SHA-256, truncated to 16 hex chars) before capture: these are
        // hashKey("key-1")/hashKey("key-2").
        assertThat(messaging).anySatisfy(entry -> {
            assertThat(entry.summary()).isEqualTo("→ orders [2]");
            assertThat(entry.detail()).isEqualTo("key=be2974546978e373");
            assertThat(entry.severity()).isEqualTo("OK");
        });
        assertThat(messaging).anySatisfy(entry -> {
            assertThat(entry.summary()).isEqualTo("← orders [3]");
            assertThat(entry.detail()).isEqualTo("key=7c36b0a9dedde119 offset=42");
        });
        assertThat(report.typeCounts()).containsEntry("MESSAGING", 2);
        assertThat(report.sources()).contains("kafka");
    }

    @Test
    void mergedReportHasNoMessagingEntriesWhenNoKafkaCaptured() {
        LiveActivityResource resource = resourceWithKafka(new KafkaActivityRecorder(true, true, 200, 16));

        LiveActivityReport report = resource.mergedReport(0);

        assertThat(report.entries()).noneMatch(entry -> "MESSAGING".equals(entry.type()));
        assertThat(report.typeCounts()).doesNotContainKey("MESSAGING");
        assertThat(report.sources()).contains("kafka");
    }

    @Test
    void mergedReportSortsKafkaEntriesNewestFirst() {
        KafkaActivityRecorder recorder = new KafkaActivityRecorder(true, true, 200, 16);
        recorder.recordProduce("orders", 2, "key-1", null, true, null);
        recorder.recordConsume("orders", 3, 42L, "key-2", 5L, true, null, null, "orders-in");
        LiveActivityResource resource = resourceWithKafka(recorder);

        LiveActivityReport report = resource.mergedReport(0);

        // The most-recently captured message (the consume) sorts first.
        assertThat(report.entries()).first().satisfies(entry -> {
            assertThat(entry.type()).isEqualTo("MESSAGING");
            assertThat(entry.summary()).startsWith("←");
        });
    }

    @Test
    void mergedReportAppliesLimitAcrossMergedKafkaEntries() {
        KafkaActivityRecorder recorder = new KafkaActivityRecorder(true, true, 200, 16);
        recorder.recordProduce("orders", 0, "a", null, true, null);
        recorder.recordProduce("orders", 1, "b", null, true, null);
        recorder.recordProduce("orders", 2, "c", null, true, null);
        LiveActivityResource resource = resourceWithKafka(recorder);

        LiveActivityReport report = resource.mergedReport(2);

        assertThat(report.entries()).hasSize(2);
        assertThat(report.typeCounts()).containsEntry("MESSAGING", 3);
    }

    @Test
    void mergedReportHasNoMessagingEntriesWhenRecorderDisabled() {
        KafkaActivityRecorder recorder = new KafkaActivityRecorder(false, true, 200, 16);
        // recordProduce is a no-op while disabled, so nothing is ever captured.
        recorder.recordProduce("orders", 0, "a", null, true, null);
        LiveActivityResource resource = resourceWithKafka(recorder);

        LiveActivityReport report = resource.mergedReport(0);

        assertThat(report.entries()).noneMatch(entry -> "MESSAGING".equals(entry.type()));
        assertThat(report.typeCounts()).doesNotContainKey("MESSAGING");
        assertThat(report.sources()).doesNotContain("kafka");
    }

    @Test
    void mergedReportOmitsKafkaWhenCapabilityOrPanelIsUnavailable() {
        KafkaActivityRecorder recorder = new KafkaActivityRecorder(true, true, 200, 16);
        recorder.recordProduce("orders", 0, "a", null, true, null);
        RabbitActivityRecorder rabbit = new RabbitActivityRecorder(true, false, 200, 16);

        LiveActivityReport capabilityAbsent =
                resourceWithMessaging(recorder, rabbit, config(Map.of())).mergedReport(0);
        LiveActivityReport panelDisabled = resourceWithMessaging(
                        recorder,
                        rabbit,
                        config(Map.of(
                                QuarkusPanelAvailability.KAFKA_PRESENT_KEY,
                                "true",
                                "bootui.panels.kafka.enabled",
                                "false")))
                .mergedReport(0);

        assertThat(capabilityAbsent.entries()).noneMatch(entry -> entry.id().startsWith("kafka-"));
        assertThat(capabilityAbsent.sources()).doesNotContain("kafka");
        assertThat(panelDisabled.entries()).noneMatch(entry -> entry.id().startsWith("kafka-"));
        assertThat(panelDisabled.sources()).doesNotContain("kafka");
    }

    @Test
    void mergedReportMergesRabbitMessagesAndHonorsRabbitPanelGate() {
        RabbitActivityRecorder rabbit = new RabbitActivityRecorder(true, false, 200, 16);
        rabbit.recordConsume("orders", "created", null, 4L, true, null, null);
        KafkaActivityRecorder kafka = new KafkaActivityRecorder(true, true, 200, 16);

        LiveActivityReport enabled = resourceWithMessaging(
                        kafka, rabbit, config(Map.of(QuarkusPanelAvailability.RABBIT_PRESENT_KEY, "true")))
                .mergedReport(0);
        LiveActivityReport disabled = resourceWithMessaging(
                        kafka,
                        rabbit,
                        config(Map.of(
                                QuarkusPanelAvailability.RABBIT_PRESENT_KEY,
                                "true",
                                "bootui.panels.rabbitmq.enabled",
                                "false")))
                .mergedReport(0);

        assertThat(enabled.sources()).contains("rabbitmq");
        assertThat(enabled.entries()).anySatisfy(entry -> {
            assertThat(entry.id()).startsWith("rabbit-");
            assertThat(entry.type()).isEqualTo("MESSAGING");
        });
        assertThat(disabled.sources()).doesNotContain("rabbitmq");
        assertThat(disabled.entries()).noneMatch(entry -> entry.id().startsWith("rabbit-"));
    }

    @Test
    void useExistingDatasourceReturns404WhenNoDataSourceIsAvailable() {
        LiveActivityResource resource =
                resourceWith(new SwitchableActivityStore(new InMemoryActivityStore(10)), disabledSettings());

        Response response = resource.useExistingDatasource(new ActivitySwitchRequest(true));

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(((ActivitySwitchResult) response.getEntity()).status()).isEqualTo("unavailable");
    }

    @Test
    void useExistingDatasourceReturns400WhenNotConfirmed() {
        LiveActivityResource resource = resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                satisfiedDataSource(newH2DataSource()));

        Response response = resource.useExistingDatasource(null);

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(((ActivitySwitchResult) response.getEntity()).status()).isEqualTo("blocked");
    }

    @Test
    void useExistingDatasourceReturns200AndIsANoOpWhenAlreadyPersistent() {
        SwitchableActivityStore store = persistentStore(new RecordingActivityStore(ActivityPage.EMPTY), "instance-c");
        LiveActivityResource resource =
                resourceWith(store, enabledSettings("instance-c"), satisfiedDataSource(newH2DataSource()));
        try {
            Response response = resource.useExistingDatasource(new ActivitySwitchRequest(true));

            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(((ActivitySwitchResult) response.getEntity()).status()).isEqualTo("already-active");
        } finally {
            cleanup(resource, store);
        }
    }

    @Test
    void runtimeSwitchRejectsDisabledJournalBeforeCreatingTheTable() throws Exception {
        DataSource dataSource = newH2DataSource();
        SwitchableActivityStore store = new SwitchableActivityStore(new InMemoryActivityStore(200));
        LiveActivityResource resource = resourceWith(store, disabledSettings(), satisfiedDataSource(dataSource));
        RuntimeJournal journal = new RuntimeJournal(RuntimeJournalSettings.disabled(), RunIdentity.start());
        try {
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(journal), new SatisfiedInstance<>(new JournalAggregates()));
            assertUnavailableSwitch(resource, store, dataSource);
        } finally {
            cleanup(resource, store);
            journal.close();
        }
    }

    @Test
    void runtimeSwitchRejectsAClosedJournalBeforeCreatingTheTable() throws Exception {
        DataSource dataSource = newH2DataSource();
        SwitchableActivityStore store = new SwitchableActivityStore(new InMemoryActivityStore(200));
        LiveActivityResource resource = resourceWith(store, disabledSettings(), satisfiedDataSource(dataSource));
        RuntimeJournal journal = new RuntimeJournal(RuntimeJournalSettings.defaults(), RunIdentity.start());
        try {
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(journal), new SatisfiedInstance<>(new JournalAggregates()));
            journal.close();
            assertThat(journal.settings().enabled()).isTrue();
            assertUnavailableSwitch(resource, store, dataSource);
        } finally {
            cleanup(resource, store);
            journal.close();
        }
    }

    @Test
    void runtimeSwitchRejectsMissingJournalBeforeCreatingTheTable() throws Exception {
        DataSource dataSource = newH2DataSource();
        SwitchableActivityStore store = new SwitchableActivityStore(new InMemoryActivityStore(200));
        LiveActivityResource resource = resourceWith(store, disabledSettings(), satisfiedDataSource(dataSource));
        try {
            assertUnavailableSwitch(resource, store, dataSource);
        } finally {
            cleanup(resource, store);
        }
    }

    private static void assertUnavailableSwitch(
            LiveActivityResource resource, SwitchableActivityStore store, DataSource dataSource) throws Exception {
        Response response = resource.useExistingDatasource(new ActivitySwitchRequest(true));
        try (var connection = dataSource.getConnection();
                var tables = connection.getMetaData().getTables(null, null, "BOOTUI_ACTIVITY", null)) {
            assertThat(tables.next())
                    .as(
                            "journal unavailable: response %s must not create an application database table",
                            response.getStatus())
                    .isFalse();
        }
        assertThat(response.getStatus()).isEqualTo(409);
        ActivitySwitchResult body = (ActivitySwitchResult) response.getEntity();
        assertThat(body.status()).isEqualTo("unavailable");
        assertThat(body.message()).contains("runtime journal");
        assertThat(store.persistent()).isFalse();
    }

    @Test
    void runtimeSwitchReportsCaptureRegistrationFailureWithoutPublishingTheDurableStore() {
        DataSource dataSource = newH2DataSource();
        SwitchableActivityStore store = new SwitchableActivityStore(new InMemoryActivityStore(200));
        LiveActivityResource resource = resourceWith(store, disabledSettings(), satisfiedDataSource(dataSource));
        RuntimeJournal journal = mock(RuntimeJournal.class);
        when(journal.settings()).thenReturn(RuntimeJournalSettings.defaults());
        when(journal.isOpen()).thenReturn(true);
        doThrow(new IllegalStateException("capture registration failed"))
                .when(journal)
                .addListener(any());
        try {
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(journal), new SatisfiedInstance<>(new JournalAggregates()));
            Response response = resource.useExistingDatasource(new ActivitySwitchRequest(true));
            assertThat(response.getStatus()).isEqualTo(500);
            ActivitySwitchResult body = (ActivitySwitchResult) response.getEntity();
            assertThat(body.status()).isEqualTo("failed");
            assertThat(body.message()).contains("capture", "table");
            assertThat(store.persistent()).isFalse();
        } finally {
            cleanup(resource, store);
        }
    }

    @Test
    void useExistingDatasourceSwitchesTheStoreAndStartsCapturingOnSuccess() throws Exception {
        DataSource dataSource = newH2DataSource();
        SwitchableActivityStore store = new SwitchableActivityStore(new InMemoryActivityStore(200));
        LiveActivityResource resource = resourceWith(store, disabledSettings(), satisfiedDataSource(dataSource));
        RuntimeJournal journal = new RuntimeJournal(RuntimeJournalSettings.defaults(), RunIdentity.start());
        try {
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(journal), new SatisfiedInstance<>(new JournalAggregates()));
            Response response = resource.useExistingDatasource(new ActivitySwitchRequest(true));

            assertThat(response.getStatus()).isEqualTo(200);
            ActivitySwitchResult body = (ActivitySwitchResult) response.getEntity();
            assertThat(body.status()).isEqualTo("success");
            assertThat(body.tableName()).isEqualTo("bootui_activity");

            // The switch takes effect immediately: a subsequent GET must now report persistence active
            // and start serving pagination from the (now durable) store, with no restart required.
            LiveActivityReport afterSwitch = resource.activity(null, null, null, null, null, null, null, null);
            assertThat(afterSwitch.persistenceOption())
                    .isEqualTo(new ActivityPersistenceOptionDto(true, true, "bootui_activity"));
            assertThat(afterSwitch.pageInfo()).isNotNull();
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    1_000,
                    2_000_000,
                    CorrelationContext.forRequest("persisted-request"),
                    "t",
                    null,
                    false,
                    new HttpPayload("GET", "/persisted", "/persisted", null, 200)));
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
            assertThat(store.query(ActivityQuery.firstPage("instance-a")).entryDtos())
                    .extracting(ActivityEntryDto::type)
                    .contains("REQUEST");
        } finally {
            cleanup(resource, store);
            journal.close();
        }
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT COUNT(*) FROM bootui_activity")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    void durableSwitchUsesJournalStoreAndFiltersTheMemoryFallbackOnOutage() throws Exception {
        DataSource dataSource = org.mockito.Mockito.spy(newH2DataSource());
        SwitchableActivityStore legacyStore = new SwitchableActivityStore(new InMemoryActivityStore(200));
        LiveActivityResource resource = resourceWith(legacyStore, disabledSettings(), satisfiedDataSource(dataSource));
        RunIdentity run = RunIdentity.start();
        DurableJournalSettings settings = durableSettings(run, "namespace-quarkus");
        resource.setDurableJournal(settings, new UnsatisfiedInstance<>());
        RuntimeJournal journal = new RuntimeJournal(RuntimeJournalSettings.defaults(), run);
        try {
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(journal), new SatisfiedInstance<>(new JournalAggregates()));
            assertThat(resource.useExistingDatasource(new ActivitySwitchRequest(true))
                            .getStatus())
                    .isEqualTo(200);
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    1_000,
                    2_000_000,
                    CorrelationContext.forRequest("durable-request"),
                    "t",
                    null,
                    false,
                    new HttpPayload("GET", "/durable", "/durable", null, 200)));
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
            journal.close();

            LiveActivityReport report = resource.activity(null, null, null, null, null, null, null, null);
            assertThat(report.entries()).extracting(ActivityEntryDto::id).contains("durable-request");
            assertThat(report.origins()).singleElement().satisfies(origin -> {
                assertThat(origin.namespace()).isEqualTo("namespace-quarkus");
                assertThat(origin.application()).isEqualTo("orders");
                assertThat(origin.run()).isEqualTo(run.id());
                assertThat(origin.source()).isEqualTo("http");
            });
            assertThat(legacyStore.persistent()).isFalse();

            doThrow(new java.sql.SQLException("Fixture outage", "08006"))
                    .when(dataSource)
                    .getConnection();
            LiveActivityReport outage = resource.activity(20, null, null, "DURABLE", null, 1_000L, null, 20);
            assertThat(outage.entries()).extracting(ActivityEntryDto::id).containsExactly("durable-request");
            assertThat(outage.origins()).isEmpty();
            assertThat(outage.pageInfo()).isNull();
            assertThat(outage.warnings()).anyMatch(warning -> warning.contains("showing the current run from memory"));
            assertThat(resource.activity(20, null, null, "other", null, null, null, 20)
                            .entries())
                    .isEmpty();
            assertThat(resource.activity(20, null, null, null, null, 999L, null, 20)
                            .entries())
                    .isEmpty();
            assertThat(resource.activityForMcp(20, null, "other", null, null, null, null, null)
                            .entries())
                    .extracting(ActivityEntryDto::id)
                    .containsExactly("durable-request");
        } finally {
            cleanup(resource, legacyStore);
            journal.close();
        }
    }

    @Test
    void historicalRequestProfileUsesTheSelectedDurableRun() throws Exception {
        RunIdentity currentRun = RunIdentity.start();
        RuntimeJournal current = new RuntimeJournal(RuntimeJournalSettings.defaults(), currentRun);
        RunIdentity oldRun = RunIdentity.start();
        RuntimeJournal old = new RuntimeJournal(RuntimeJournalSettings.defaults(), oldRun);
        JdbcDurableJournalStore store = newDurableStore();
        try {
            old.offer(request("historical-request"));
            assertThat(old.awaitDrained(Duration.ofSeconds(5))).isTrue();
            DurableJournalSettings settings = durableSettings(currentRun, "namespace-quarkus");
            DurableJournalScope scope =
                    new DurableJournalScope(settings.namespaceId(), settings.applicationId(), oldRun.id());
            persist(store, scope, old, settings.instanceId());
            DurableJournalRuntime runtime = new DurableJournalRuntime();
            assertThat(runtime.activate(store, mock(DurableJournalCapture.class)))
                    .isTrue();

            LiveActivityResource resource =
                    resourceWith(new SwitchableActivityStore(new InMemoryActivityStore(10)), disabledSettings());
            resource.setDurableJournal(settings, new SatisfiedInstance<>(store), runtime);
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(current), new SatisfiedInstance<>(new JournalAggregates()));

            assertThat(resource.requestJournal(
                            "historical-request",
                            null,
                            settings.namespaceId(),
                            settings.applicationId(),
                            oldRun.id(),
                            null))
                    .satisfies(profile -> {
                        assertThat(profile.available())
                                .as(profile.unavailableReason())
                                .isTrue();
                        assertThat(profile.requestId()).isEqualTo("historical-request");
                        assertThat(profile.route()).isEqualTo("GET /durable");
                    });
            assertThat(resource.requestJournal(
                            "historical-request",
                            null,
                            settings.namespaceId(),
                            settings.applicationId(),
                            "missing-run",
                            null))
                    .satisfies(profile -> {
                        assertThat(profile.available()).isFalse();
                        assertThat(profile.unavailableReason()).contains("missing-run");
                    });
            assertThatThrownBy(() -> resource.requestJournal(
                            "historical-request", null, "other-namespace", settings.applicationId(), oldRun.id(), null))
                    .isInstanceOf(jakarta.ws.rs.BadRequestException.class)
                    .hasMessageContaining("namespace");
        } finally {
            current.close();
            old.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCurrentRequestProfileReadsDurableEvidenceAfterEitherKindOfOffload(boolean memoryOffload) throws Exception {
        RunIdentity currentRun = RunIdentity.start();
        RuntimeJournal current = new RuntimeJournal(RuntimeJournalSettings.defaults(), currentRun);
        JdbcDurableJournalStore store = spy(newDurableStore());
        CountDownLatch checkpointed = new CountDownLatch(1);
        CountDownLatch allowDeletion = new CountDownLatch(1);
        doAnswer(invocation -> {
                    Object result = invocation.callRealMethod();
                    checkpointed.countDown();
                    return result;
                })
                .when(store)
                .checkpoint(any(), anyLong());
        doAnswer(invocation -> {
                    assertThat(allowDeletion.await(5, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(store)
                .clearRunThrough(any(), anyLong());
        DurableJournalSettings settings = durableSettings(currentRun, "namespace-quarkus");
        try (DurableJournalCapture capture =
                DurableJournalCapture.start(current, settings, store, new JournalActivityFeed(0, 2, null))) {
            current.offer(request("offloaded-request"));
            assertThat(current.awaitDrained(Duration.ofSeconds(5))).isTrue();
            capture.flushNow();
            assertThat(checkpointed.await(5, TimeUnit.SECONDS)).isTrue();
            if (memoryOffload) {
                assertThat(current.offloadRetainedData()).isEqualTo(1);
                assertThat(current.status().offloadedEvents()).isZero();
            } else {
                assertThat(current.offloadDurableThrough(current.lastSequence(), 0))
                        .isEqualTo(1);
            }
            DurableJournalRuntime runtime = new DurableJournalRuntime();
            assertThat(runtime.activate(store, capture)).isTrue();

            LiveActivityResource resource =
                    resourceWith(new SwitchableActivityStore(new InMemoryActivityStore(10)), disabledSettings());
            resource.setDurableJournal(settings, new SatisfiedInstance<>(store), runtime);
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(current), new SatisfiedInstance<>(new JournalAggregates()));

            assertThat(resource.requestJournal("offloaded-request")).satisfies(profile -> {
                assertThat(profile.available()).isTrue();
                assertThat(profile.requestId()).isEqualTo("offloaded-request");
            });
            try {
                current.clear();
                assertThat(store.query(settings.scope()).entries()).hasSize(1);
                assertThat(resource.requestJournal("offloaded-request").available())
                        .isFalse();
            } finally {
                allowDeletion.countDown();
            }
        } finally {
            current.close();
        }
    }

    @Test
    void aHotUnselectedRequestProfileDoesNotReadDurableStorage() {
        RunIdentity currentRun = RunIdentity.start();
        RuntimeJournal current = new RuntimeJournal(RuntimeJournalSettings.defaults(), currentRun);
        DurableJournalStore store = mock(DurableJournalStore.class);
        try {
            DurableJournalSettings settings = durableSettings(currentRun, "namespace-quarkus");
            DurableJournalRuntime runtime = new DurableJournalRuntime();
            assertThat(runtime.activate(store, mock(DurableJournalCapture.class)))
                    .isTrue();
            LiveActivityResource resource =
                    resourceWith(new SwitchableActivityStore(new InMemoryActivityStore(10)), disabledSettings());
            resource.setDurableJournal(settings, new SatisfiedInstance<>(store), runtime);
            resource.setRuntimeJournal(
                    new SatisfiedInstance<>(current), new SatisfiedInstance<>(new JournalAggregates()));

            assertThat(resource.requestJournal("not-retained").available()).isFalse();
            verifyNoInteractions(store);
        } finally {
            current.close();
        }
    }

    private static DurableJournalSettings durableSettings(RunIdentity run, String namespace) {
        return new DurableJournalSettings(
                new DurableJournalIdentity(namespace, "orders", run.id(), "process", "instance"),
                true,
                Duration.ofMillis(20),
                100,
                1024 * 1024,
                100,
                "bootui_activity",
                Duration.ofDays(7),
                false);
    }

    private static JdbcDurableJournalStore newDurableStore() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:durable-profile-" + DB_COUNTER.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        JdbcDurableJournalStore store = new JdbcDurableJournalStore(dataSource, "bootui_activity");
        store.verifySchema();
        return store;
    }

    private static void persist(
            JdbcDurableJournalStore store, DurableJournalScope scope, RuntimeJournal journal, String instanceId) {
        persistMetadata(store, scope, journal, instanceId);
        store.appendBatch(scope, JournalEvidenceSnapshot.hot(journal).entries());
    }

    private static void persistMetadata(
            JdbcDurableJournalStore store, DurableJournalScope scope, RuntimeJournal journal, String instanceId) {
        DurableJournalRunMetadata metadata = DurableJournalRunMetadata.snapshot(
                DurableJournalRunMetadata.Phase.CHECKPOINT,
                journal,
                new DurableJournalIdentity(scope.namespace(), scope.application(), scope.run(), "process", instanceId),
                InsightsStack.QUARKUS,
                Map.of(),
                null,
                null);
        store.upsertRun(new DurableJournalRun(
                scope,
                journal.run().startedAtEpochMillis(),
                System.currentTimeMillis(),
                "RUNNING",
                null,
                journal.lastSequence(),
                instanceId,
                metadata));
    }

    private static RuntimeEvent request(String requestId) {
        return RuntimeEvent.of(
                JournalSource.HTTP,
                1_000,
                2_000_000,
                CorrelationContext.forRequest(requestId),
                "worker",
                null,
                false,
                new HttpPayload("GET", "/durable", "/durable", null, 200));
    }

    private static ActivityPersistenceSettings disabledSettings() {
        return new ActivityPersistenceSettings(
                false,
                ActivityPersistenceSettings.DataSourceMode.SHARED,
                null,
                null,
                null,
                null,
                "bootui_activity",
                Duration.ofSeconds(5),
                500,
                Duration.ofDays(7),
                "instance-a");
    }

    private static ActivityPersistenceSettings enabledSettings(String instanceId) {
        return new ActivityPersistenceSettings(
                true,
                ActivityPersistenceSettings.DataSourceMode.SHARED,
                null,
                null,
                null,
                null,
                "bootui_activity",
                Duration.ofSeconds(5),
                500,
                Duration.ofDays(7),
                instanceId);
    }

    /**
     * A {@link SwitchableActivityStore} whose delegate is a real {@link BufferedActivityStore} (so
     * {@link SwitchableActivityStore#persistent()} is genuinely {@code true}) wrapping {@code durable} —
     * a fake, in this test module, since neither class can be mocked. The wrapping hot cache starts
     * empty; entries appended through the returned store are immediately visible via the hot cache side
     * of the real merge-for-reads {@code query()} logic, with no JDBC/H2 involved.
     */
    private static SwitchableActivityStore persistentStore(ActivityStore durable, String instanceId) {
        return new SwitchableActivityStore(new BufferedActivityStore(
                new InMemoryActivityStore(200), durable, Duration.ofSeconds(5), 500, instanceId, Duration.ofDays(7)));
    }

    private static DataSource newH2DataSource() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:live-activity-resource-" + DB_COUNTER.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    /** Stops any capture poller the test started and closes the store, so no test leaks a live thread. */
    private static void cleanup(LiveActivityResource resource, SwitchableActivityStore store) {
        resource.onStop(null);
        store.close();
    }

    private static LiveActivityResource resourceWith(
            SwitchableActivityStore activityStore, ActivityPersistenceSettings settings) {
        return resourceWith(
                activityStore,
                settings,
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of()));
    }

    private static LiveActivityResource resourceWithSqlTrace(
            SwitchableActivityStore activityStore, ActivityPersistenceSettings settings) {
        return resourceWith(
                activityStore,
                settings,
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of(QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY, "true")));
    }

    private static LiveActivityResource resourceWithKafka(KafkaActivityRecorder kafkaRecorder) {
        return resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                kafkaRecorder,
                config(Map.of(QuarkusPanelAvailability.KAFKA_PRESENT_KEY, "true")));
    }

    private static LiveActivityResource resourceWithMessaging(
            KafkaActivityRecorder kafkaRecorder, RabbitActivityRecorder rabbitRecorder, SmallRyeConfig config) {
        return resourceWith(
                new SwitchableActivityStore(new InMemoryActivityStore(10)),
                disabledSettings(),
                unsatisfiedDataSource(),
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                kafkaRecorder,
                rabbitRecorder,
                config,
                restClientRecorder(true));
    }

    private static LiveActivityResource resourceWith(
            SwitchableActivityStore activityStore,
            ActivityPersistenceSettings settings,
            Instance<DataSource> dataSources) {
        return resourceWith(
                activityStore,
                settings,
                dataSources,
                new HttpExchangeBuffer(50),
                unsatisfiedEmailCaptureService(),
                new KafkaActivityRecorder(true, true, 200, 16),
                config(Map.of()));
    }

    private static LiveActivityResource resourceWith(
            SwitchableActivityStore activityStore,
            ActivityPersistenceSettings settings,
            Instance<DataSource> dataSources,
            HttpExchangeBuffer buffer,
            Instance<EmailCaptureService> emailCaptureService,
            KafkaActivityRecorder kafkaRecorder,
            SmallRyeConfig config) {
        return resourceWith(
                activityStore,
                settings,
                dataSources,
                buffer,
                emailCaptureService,
                kafkaRecorder,
                config,
                restClientRecorder(true));
    }

    private static LiveActivityResource resourceWith(
            SwitchableActivityStore activityStore,
            ActivityPersistenceSettings settings,
            Instance<DataSource> dataSources,
            HttpExchangeBuffer buffer,
            Instance<EmailCaptureService> emailCaptureService,
            KafkaActivityRecorder kafkaRecorder,
            SmallRyeConfig config,
            RestClientTraceRecorder restClientTraceRecorder) {
        return resourceWith(
                activityStore,
                settings,
                dataSources,
                buffer,
                emailCaptureService,
                kafkaRecorder,
                new RabbitActivityRecorder(true, false, 200, 16),
                config,
                restClientTraceRecorder);
    }

    private static LiveActivityResource resourceWith(
            SwitchableActivityStore activityStore,
            ActivityPersistenceSettings settings,
            Instance<DataSource> dataSources,
            HttpExchangeBuffer buffer,
            Instance<EmailCaptureService> emailCaptureService,
            KafkaActivityRecorder kafkaRecorder,
            RabbitActivityRecorder rabbitRecorder,
            SmallRyeConfig config,
            RestClientTraceRecorder restClientTraceRecorder) {
        return resourceWith(
                activityStore,
                settings,
                dataSources,
                buffer,
                emailCaptureService,
                kafkaRecorder,
                rabbitRecorder,
                config,
                restClientTraceRecorder,
                new UnsatisfiedInstance<>());
    }

    private static LiveActivityResource resourceWith(
            SwitchableActivityStore activityStore,
            ActivityPersistenceSettings settings,
            Instance<DataSource> dataSources,
            HttpExchangeBuffer buffer,
            Instance<EmailCaptureService> emailCaptureService,
            KafkaActivityRecorder kafkaRecorder,
            RabbitActivityRecorder rabbitRecorder,
            SmallRyeConfig config,
            RestClientTraceRecorder restClientTraceRecorder,
            Instance<OptimizerSource> optimizerIntegration) {
        return new LiveActivityResource(
                buffer,
                new QuarkusExposurePolicy(config),
                unsatisfiedSqlTraceRecorder(),
                new ExceptionStore(10, 10, 10),
                new ExceptionsService(new QuarkusExposurePolicy(config)),
                emailCaptureService,
                new SecurityEventBuffer(10),
                new ScheduledTaskRunStore(10),
                new QuarkusPanelAvailability(config),
                null, // TracesService: unused by activity()/mergedReport(), only by the request() drill-down
                activityStore,
                settings,
                dataSources,
                kafkaRecorder,
                rabbitRecorder,
                new FaultToleranceEventRecorder(true, 200),
                restClientTraceRecorder,
                optimizerIntegration);
    }

    private static RestClientTraceRecorder restClientRecorder(boolean enabled) {
        return new RestClientTraceRecorder(enabled, true, false, false, 200, 1000, 256, 256, 5);
    }

    private static SmallRyeConfig config(Map<String, String> properties) {
        return new SmallRyeConfigBuilder()
                .withSources(new PropertiesConfigSource(properties, "test", 1000))
                .build();
    }

    private static Instance<SqlTraceRecorder> unsatisfiedSqlTraceRecorder() {
        return new UnsatisfiedInstance<>();
    }

    private static Instance<DataSource> unsatisfiedDataSource() {
        return new UnsatisfiedInstance<>();
    }

    private static Instance<DataSource> satisfiedDataSource(DataSource dataSource) {
        return new SatisfiedInstance<>(dataSource);
    }

    private static Instance<EmailCaptureService> unsatisfiedEmailCaptureService() {
        return new UnsatisfiedInstance<>();
    }

    private static Instance<EmailCaptureService> satisfiedEmailCaptureService(EmailCaptureService service) {
        return new SatisfiedInstance<>(service);
    }

    /** Records the last {@link ActivityQuery} it was asked and answers a fixed page, like a test spy. */
    private static final class RecordingActivityStore implements ActivityStore {

        private final ActivityPage page;
        private ActivityQuery lastQuery;

        RecordingActivityStore(ActivityPage page) {
            this.page = page;
        }

        @Override
        public void appendBatch(List<StoredActivityEntry> entries) {
            // No-op: BufferedActivityStore.close()'s bounded final flush calls this synchronously during
            // test cleanup once entries are pending; this fake durable does not need to actually persist
            // them since these tests only assert on the hot-cache side of the merge.
        }

        @Override
        public ActivityPage query(ActivityQuery query) {
            this.lastQuery = query;
            return page;
        }
    }

    /**
     * A minimal always-unsatisfied {@link Instance}, standing in for an absent {@code SqlTraceRecorder}
     * bean (no datasource configured). No Mockito dependency exists in this module, and CDI {@link
     * Instance} resolution glue is otherwise proven end-to-end by {@code @QuarkusTest} integration
     * coverage rather than mocked here, matching this module's established practice.
     */
    private static final class UnsatisfiedInstance<T> implements Instance<T> {

        @Override
        public Instance<T> select(Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends T> Instance<U> select(Class<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends T> Instance<U> select(TypeLiteral<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isUnsatisfied() {
            return true;
        }

        @Override
        public boolean isAmbiguous() {
            return false;
        }

        @Override
        public void destroy(T instance) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instance.Handle<T> getHandle() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Iterable<? extends Instance.Handle<T>> handles() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Iterator<T> iterator() {
            throw new UnsupportedOperationException();
        }

        @Override
        public T get() {
            throw new UnsatisfiedResolutionException("no SqlTraceRecorder bean produced in this test");
        }
    }

    /**
     * A minimal always-satisfied {@link Instance} wrapping a fixed value, standing in for a present
     * {@code DataSource} bean (a configured datasource). See {@link UnsatisfiedInstance} for why this
     * module hand-rolls {@link Instance} fakes rather than using Mockito.
     */
    private static final class SatisfiedInstance<T> implements Instance<T> {

        private final T value;

        SatisfiedInstance(T value) {
            this.value = value;
        }

        @Override
        public Instance<T> select(Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends T> Instance<U> select(Class<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends T> Instance<U> select(TypeLiteral<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isUnsatisfied() {
            return false;
        }

        @Override
        public boolean isAmbiguous() {
            return false;
        }

        @Override
        public void destroy(T instance) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instance.Handle<T> getHandle() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Iterable<? extends Instance.Handle<T>> handles() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Iterator<T> iterator() {
            throw new UnsupportedOperationException();
        }

        @Override
        public T get() {
            return value;
        }
    }
}
