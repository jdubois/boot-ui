package io.github.jdubois.bootui.engine.hypersistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.OptimizerFindingDto;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerEventAdapterTests.MappingEvent;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerEventAdapterTests.TimedEvent;
import io.github.jdubois.bootui.engine.support.MessageExposure;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.event.Event;
import io.hypersistence.optimizer.core.event.EventHandler;
import io.hypersistence.optimizer.jdbc.event.JdbcDriverEvent;
import io.hypersistence.optimizer.jdbc.event.server.DatabaseServerEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

class OptimizerCaptureTests {
    private final ScheduledExecutorService worker = mock(ScheduledExecutorService.class);
    private final Queue<Runnable> tasks = new ArrayDeque<>();
    // A manual monotonic clock: each test advances it past the refresh interval when it wants a new snapshot.
    private final AtomicLong ticker = new AtomicLong();

    /** Runs the snapshot worker as though the minimum refresh interval had elapsed. */
    private void refreshLater() {
        ticker.addAndGet(OptimizerCapture.MIN_REFRESH_INTERVAL_MS);
        tasks.element().run();
    }

    private OptimizerCapture capture() {
        return capture(System::currentTimeMillis);
    }

    private OptimizerCapture capture(LongSupplier timestamp) {
        doAnswer(invocation -> {
                    tasks.add(invocation.getArgument(0));
                    return null;
                })
                .when(worker)
                .scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS));
        return new OptimizerCapture(worker, timestamp, ticker::get);
    }

    @Test
    void retainsSnapshotsButOnlyRecordsNewRuntimeOccurrences() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        optimizer.publish(new TimedEvent(1));
        try (OptimizerCapture capture = capture()) {
            capture.attach(optimizer, "primary");
            capture.attach(optimizer, "primary");
            assertThat(optimizer.config().getEventHandlers()).hasSize(2);
            assertThat(capture.snapshots().get(0).complete()).isFalse();
            tasks.element().run();
            assertThat(capture.snapshots().get(0).events()).hasSize(2);
            assertThat(capture.occurrences()).isEmpty();
            assertThat(capture.report(OptimizerScope.HIBERNATE).findings()).hasSize(2);

            optimizer.publish(new MappingEvent());
            optimizer.publish(new TimedEvent(42));
            assertThat(tasks).hasSize(1);
            assertThat(capture.occurrences()).singleElement().satisfies(occurrence -> {
                assertThat(occurrence.unit()).isEqualTo("primary");
                assertThat(occurrence.event().durationMs()).isEqualTo(42L);
                assertThat(occurrence.timestamp()).isPositive();
            });
            refreshLater();
            assertThat(capture.snapshots().get(0).events()).hasSize(4);
            assertThat(capture.snapshots().get(0).complete()).isTrue();
            assertThat(capture.report(OptimizerScope.HIBERNATE).findings())
                    .filteredOn(finding -> finding.eventType().equals("MappingEvent"))
                    .singleElement()
                    .extracting("occurrences")
                    .isEqualTo(2);
        }
    }

    @Test
    void reportsFindingsByImportanceWithBoundedExposedSamples() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new DescribedEvent("The [password=hunter2] setting is unsafe."));
        optimizer.publish(new MappingEvent());
        optimizer.publish(new MappingEvent());
        for (int i = 1; i <= 7; i++) {
            optimizer.publish(new TimedEvent(i));
        }
        try (OptimizerCapture capture = capture()) {
            capture.attach(optimizer, "primary");
            tasks.element().run();

            assertThat(capture.report(OptimizerScope.HIBERNATE).findings())
                    .extracting(OptimizerFindingDto::eventType)
                    .containsExactly("TimedEvent", "MappingEvent", "DescribedEvent");
            assertThat(capture.report(OptimizerScope.HIBERNATE).findings())
                    .satisfiesExactly(
                            timed -> {
                                assertThat(timed.occurrences()).isEqualTo(7);
                                assertThat(timed.samples())
                                        .hasSize(5)
                                        .allSatisfy(sample -> assertThat(sample).doesNotContain("secret title"));
                                assertThat(timed.infoUrl()).isNull();
                            },
                            mapping -> {
                                assertThat(mapping.samples()).containsExactly(MappingEvent.DESCRIPTION);
                                assertThat(mapping.infoUrl()).isEqualTo(MappingEvent.INFO_URL);
                            },
                            described -> assertThat(described.samples())
                                    .singleElement()
                                    .asString()
                                    .doesNotContain("hunter2"));

            assertThat(capture.report(
                                    MessageExposure.current(policy(ValueExposure.METADATA_ONLY)),
                                    OptimizerScope.HIBERNATE)
                            .findings())
                    .allSatisfy(finding -> assertThat(finding.samples()).isEmpty())
                    .anySatisfy(finding -> assertThat(finding.infoUrl()).isEqualTo(MappingEvent.INFO_URL));
            assertThat(capture.report(MessageExposure.current(policy(ValueExposure.FULL)), OptimizerScope.HIBERNATE)
                            .findings()
                            .get(2)
                            .samples())
                    .containsExactly("The [password=hunter2] setting is unsafe.");
        }
    }

    @Test
    void exposesRuntimeOccurrencesWhenTheyAreRead() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        try (OptimizerCapture capture = capture()) {
            capture.attach(optimizer, "primary");
            optimizer.publish(new DescribedEvent("token=abc123 was sent"));

            OptimizerCapture.Occurrence occurrence = capture.occurrences().get(0);
            assertThat(occurrence.exposed(MessageExposure.masked()).event().description())
                    .doesNotContain("abc123");
            assertThat(occurrence
                            .exposed(MessageExposure.current(policy(ValueExposure.METADATA_ONLY)))
                            .event()
                            .description())
                    .isNull();
            assertThat(occurrence.exposed(MessageExposure.current(policy(ValueExposure.FULL))))
                    .isSameAs(occurrence);
        }
    }

    private static ExposurePolicy policy(ValueExposure exposure) {
        return new ExposurePolicy() {
            @Override
            public ValueExposure valueExposure() {
                return exposure;
            }

            @Override
            public boolean maskSecrets() {
                return true;
            }
        };
    }

    public static class DescribedEvent implements Event {
        private final String description;

        DescribedEvent(String description) {
            this.description = description;
        }

        @Override
        public Priority getPriority() {
            return Priority.MINOR;
        }

        @Override
        public String getDescription() {
            return description;
        }
    }

    @Test
    void capsRuntimeBufferAndDetachesWithoutClearingHostEvents() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        OptimizerCapture capture = capture();
        capture.attach(optimizer, "primary");
        EventHandler oldHandler = optimizer.config().getEventHandlers().get(1);
        for (int i = 0; i < 1_001; i++) {
            optimizer.publish(new TimedEvent(i));
        }
        assertThat(capture.occurrences()).hasSize(1_000);
        assertThat(capture.occurrences().get(0).event().durationMs()).isEqualTo(1L);
        assertThat(capture.occurrences().get(999).event().durationMs()).isEqualTo(1_000L);
        capture.close();
        oldHandler.handle(new TimedEvent(5));
        tasks.element().run();
        assertThat(capture.occurrences()).isEmpty();
        assertThat(capture.snapshots()).isEmpty();
        assertThat(optimizer.getEvents()).hasSize(1_001);
        assertThat(optimizer.config().getEventHandlers()).hasSize(1);
        verify(worker).shutdownNow();
        assertThatThrownBy(() -> capture.attach(optimizer, "primary")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void boundsSnapshotAndRejectsUnsafeLabels() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        try (OptimizerCapture capture = capture()) {
            assertThatThrownBy(() -> capture.attach(optimizer, "secret value"))
                    .isInstanceOf(IllegalArgumentException.class);
            capture.attach(optimizer, "primary");
            tasks.element().run();
            assertThat(capture.snapshots().get(0).complete()).isTrue();
            for (int i = 0; i < 2_000; i++) {
                optimizer.publish(new MappingEvent());
            }
            refreshLater();
            assertThat(capture.snapshots()).singleElement().satisfies(snapshot -> {
                assertThat(snapshot.events()).hasSize(2_000);
                assertThat(snapshot.complete()).isFalse();
            });
        }
    }

    @Test
    void producersNeitherWaitForNorDropEachOther() throws Exception {
        CountDownLatch insideBuffer = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        LongSupplier clock = () -> {
            if (calls.incrementAndGet() > 1) {
                return 456;
            }
            insideBuffer.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting for the test");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
            return 123;
        };
        ExecutorService producers = Executors.newFixedThreadPool(2);
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        try (OptimizerCapture capture = capture(clock)) {
            capture.attach(optimizer, "primary");
            Future<?> first = producers.submit(() -> optimizer.publish(new TimedEvent(1)));
            try {
                assertThat(insideBuffer.await(5, TimeUnit.SECONDS)).isTrue();
                Future<?> second = producers.submit(() -> optimizer.publish(new TimedEvent(2)));
                second.get(5, TimeUnit.SECONDS);
                assertThat(capture.occurrences())
                        .singleElement()
                        .satisfies(
                                event -> assertThat(event.event().durationMs()).isEqualTo(2L));
            } finally {
                release.countDown();
            }
            first.get(5, TimeUnit.SECONDS);
            assertThat(capture.occurrences())
                    .extracting(OptimizerCapture.Occurrence::timestamp)
                    .containsExactlyInAnyOrder(123L, 456L);
        } finally {
            producers.shutdownNow();
        }
    }

    @Test
    void retriesFailedSnapshotsWithoutAnotherEventAndStopsAfterRecovery() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer(new ArrayList<Event>() {
            @Override
            public int size() {
                if (reads.incrementAndGet() == 2) {
                    throw new IllegalStateException("Transient read failure");
                }
                return super.size();
            }
        });
        optimizer.publish(new MappingEvent());
        try (OptimizerCapture capture = capture()) {
            capture.attach(optimizer, "primary");
            tasks.element().run();
            optimizer.publish(new TimedEvent(1));
            refreshLater();
            assertThat(capture.snapshots().get(0).complete()).isFalse();
            assertThat(capture.snapshots().get(0).events()).hasSize(1);
            tasks.element().run();
            assertThat(reads).hasValue(2);
            refreshLater();
            assertThat(capture.snapshots().get(0).complete()).isTrue();
            assertThat(capture.snapshots().get(0).events()).hasSize(2);
            refreshLater();
            assertThat(reads).hasValue(3);
        }
    }

    @Test
    void runtimeEventsRefreshTheAdvisorSnapshotAtMostOncePerInterval() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        try (OptimizerCapture capture = capture()) {
            capture.attach(optimizer, "primary");
            tasks.element().run();
            assertThat(capture.snapshots().get(0).complete()).isTrue();

            optimizer.publish(new TimedEvent(1));
            tasks.element().run();
            assertThat(capture.snapshots().get(0).events()).isEmpty();

            optimizer.publish(new TimedEvent(2));
            refreshLater();
            assertThat(capture.snapshots().get(0).events()).hasSize(2);

            tasks.element().run();
            assertThat(capture.snapshots().get(0).events()).hasSize(2);
        }
    }

    @Test
    void signalsSubscribersOnNewRuntimeEventsClearsAndClose() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        OptimizerCapture capture = capture();
        AtomicInteger signals = new AtomicInteger();
        capture.subscribe(signals::incrementAndGet);
        capture.attach(optimizer, "primary");

        optimizer.publish(new MappingEvent());
        assertThat(signals).hasValue(0);
        optimizer.publish(new TimedEvent(1));
        assertThat(signals).hasValue(1);

        capture.clearOccurrences();
        assertThat(capture.occurrences()).isEmpty();
        assertThat(optimizer.getEvents()).hasSize(2);
        assertThat(signals).hasValue(2);

        capture.close();
        assertThat(signals).hasValue(3);
        optimizer.publish(new TimedEvent(2));
        assertThat(signals).hasValue(3);
        assertThat(capture.subscribe(signals::incrementAndGet)).isNotNull();
    }

    @Test
    void reportsDatabaseFindingsToTheDatabasePanelOnly() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        optimizer.publish(new StatementTimeoutEvent());
        optimizer.publish(new SocketTimeoutEvent());
        try (OptimizerCapture capture = capture()) {
            capture.attach(optimizer, "primary");
            tasks.element().run();

            assertThat(capture.report(OptimizerScope.HIBERNATE).findings())
                    .extracting(OptimizerFindingDto::eventType)
                    .containsExactly("MappingEvent");
            assertThat(capture.report(OptimizerScope.DATABASE).findings())
                    .extracting(OptimizerFindingDto::eventType)
                    .containsExactly("StatementTimeoutEvent", "SocketTimeoutEvent");
            assertThat(capture.report(OptimizerScope.DATABASE).complete()).isTrue();
        }
    }

    @Test
    void reportsAnEmptyDatabaseSectionWhenTheAttachedOptimizerHasNoDatabaseFindings() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        try (OptimizerCapture capture = capture()) {
            assertThat(capture.report(OptimizerScope.DATABASE)).isNull();
            capture.attach(optimizer, "primary");
            tasks.element().run();
            assertThat(capture.report(OptimizerScope.DATABASE).findings()).isEmpty();
        }
    }

    /** A database server setting finding, as the Optimizer reports PostgreSQL's statement timeout. */
    public static class StatementTimeoutEvent extends DatabaseServerEvent {
        @Override
        public Priority getPriority() {
            return Priority.CRITICAL;
        }

        @Override
        public String getDescription() {
            return "The PostgreSQL [statement_timeout] setting is [0].";
        }
    }

    /** A JDBC Driver property finding. */
    public static class SocketTimeoutEvent extends JdbcDriverEvent {
        @Override
        public Priority getPriority() {
            return Priority.MINOR;
        }

        @Override
        public String getDescription() {
            return "The JDBC Driver [socketTimeout] property is not set.";
        }
    }

    @Test
    void generatesUnitLabelsOnlyForNewInstancesAndStartsTheWorkerOnFirstAttach() throws Exception {
        HypersistenceOptimizer first = new HypersistenceOptimizer();
        HypersistenceOptimizer second = new HypersistenceOptimizer();
        try (OptimizerCapture capture = capture()) {
            assertThat(tasks).isEmpty();
            assertThat(capture.attached()).isFalse();
            assertThat(capture.report(OptimizerScope.HIBERNATE)).isNull();

            capture.attach(first);
            capture.attach(first);
            capture.attach(second);

            assertThat(tasks).hasSize(1);
            assertThat(capture.attached()).isTrue();
            assertThat(capture.snapshots())
                    .extracting(OptimizerCapture.Snapshot::unit)
                    .containsExactly("unit-1", "unit-2");
            assertThat(OptimizerCapture.isValidUnitLabel("orderOptimizer")).isTrue();
            assertThat(OptimizerCapture.isValidUnitLabel("(inner bean)#1")).isFalse();
        }
    }
}
