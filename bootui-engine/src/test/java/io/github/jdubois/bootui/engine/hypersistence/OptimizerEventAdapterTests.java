package io.github.jdubois.bootui.engine.hypersistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.event.DurationAwareEvent;
import io.hypersistence.optimizer.core.event.Event;
import io.hypersistence.optimizer.core.event.EventHandler;
import io.hypersistence.optimizer.jdbc.event.pool.ConnectionPoolEvent;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class OptimizerEventAdapterTests {

    private static final OptimizerEvent MAPPING = new OptimizerEvent(
            "MappingEvent", "MAPPING", "MAJOR", null, MappingEvent.DESCRIPTION, MappingEvent.INFO_URL);

    private static OptimizerEvent timed(long duration) {
        return new OptimizerEvent(
                "TimedEvent",
                "RUNTIME",
                "CRITICAL",
                duration,
                "The [SELECT b FROM Book b WHERE b.title = ?] query took [" + duration + "] ms.",
                null);
    }

    @Test
    void snapshotsMetadataAndLiteralFreeDescriptions() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        optimizer.publish(new TimedEvent(23));

        assertThat(new OptimizerEventAdapter(optimizer).snapshot(10).events()).containsExactly(MAPPING, timed(23));
    }

    @Test
    void reusesTheAdaptedFormOfARetainedEventAcrossSnapshots() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        OptimizerEventAdapter adapter = new OptimizerEventAdapter(optimizer);

        OptimizerEvent first = adapter.snapshot(10).events().get(0);
        assertThat(adapter.snapshot(10).events().get(0)).isSameAs(first);
    }

    @Test
    void aFailingOrUnsafeDescriptionDropsTheTextButKeepsTheFinding() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new BrokenEvent());

        assertThat(new OptimizerEventAdapter(optimizer).snapshot(10).events())
                .containsExactly(new OptimizerEvent("BrokenEvent", "RUNTIME", "MINOR", null));
    }

    @Test
    void truncatesAnOversizedSnapshotToTheOldestEventsWithoutChangingTheOptimizer() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        optimizer.publish(new TimedEvent(1));

        OptimizerEventAdapter.Batch batch = new OptimizerEventAdapter(optimizer).snapshot(1);
        assertThat(batch.truncated()).isTrue();
        assertThat(batch.events()).containsExactly(MAPPING);
        assertThat(optimizer.getEvents()).hasSize(2);
    }

    @Test
    void keepsTheOldestAndNewestEventsOfAnOversizedList() throws Exception {
        for (List<Event> events : List.<List<Event>>of(new ArrayList<>(), new SnapshottingList())) {
            HypersistenceOptimizer optimizer = new HypersistenceOptimizer(events);
            optimizer.publish(new MappingEvent());
            for (int i = 1; i <= 9; i++) {
                optimizer.publish(new TimedEvent(i));
            }

            OptimizerEventAdapter.Batch batch = new OptimizerEventAdapter(optimizer).snapshot(4);
            assertThat(batch.truncated()).isTrue();
            assertThat(batch.events()).containsExactly(MAPPING, timed(1), timed(2), timed(9));
            assertThat(new OptimizerEventAdapter(optimizer).snapshot(10).truncated())
                    .isFalse();
            assertThat(optimizer.getEvents()).hasSize(10);
        }
    }

    @Test
    void readsUnderTheLockUsedByTheVendorSnapshotList() throws Exception {
        SnapshottingList events = new SnapshottingList();
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer(events);
        optimizer.publish(new MappingEvent());
        OptimizerEventAdapter.Batch complete = new OptimizerEventAdapter(optimizer).snapshot(1);
        assertThat(complete.events()).hasSize(1);
        assertThat(complete.truncated()).isFalse();
        optimizer.publish(new TimedEvent(1));
        assertThat(new OptimizerEventAdapter(optimizer).snapshot(1).truncated()).isTrue();
        assertThat(events.snapshots).isEqualTo(2);
    }

    @Test
    void subscribesAdditivelyAndRemovesOnlyItsOwnHandler() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        List<Event> host = new ArrayList<>();
        EventHandler hostHandler = host::add;
        optimizer.config().addEventHandler(hostHandler);
        List<OptimizerEvent> captured = new ArrayList<>();
        AutoCloseable subscription = new OptimizerEventAdapter(optimizer).subscribe(captured::add);
        optimizer.publish(new TimedEvent(42));
        subscription.close();
        subscription.close();
        optimizer.publish(new MappingEvent());

        assertThat(captured).containsExactly(timed(42));
        assertThat(host).hasSize(2);
        assertThat(optimizer.getEvents()).hasSize(2);
        assertThat(optimizer.config().getEventHandlers()).contains(hostHandler).hasSize(2);
    }

    @Test
    void consumerFailuresDoNotInterruptTheHost() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        List<Event> host = new ArrayList<>();
        optimizer.config().addEventHandler(host::add);
        new OptimizerEventAdapter(optimizer).subscribe(event -> {
            throw new IllegalStateException("sensitive application data");
        });

        optimizer.publish(new TimedEvent(-1));

        assertThat(host).hasSize(1);
        assertThat(optimizer.getEvents()).hasSize(1);
        assertThat(new OptimizerEventAdapter(optimizer)
                        .snapshot(1)
                        .events()
                        .get(0)
                        .durationMs())
                .isNull();
    }

    @Test
    void classifiesServerDriverAndPoolFindingsAsDatabaseFindings() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        optimizer.publish(new PoolSizeEvent());

        assertThat(new OptimizerEventAdapter(optimizer).snapshot(10).events())
                .extracting(OptimizerEvent::type, OptimizerEvent::category, OptimizerEvent::scope)
                .containsExactly(
                        tuple("MappingEvent", "MAPPING", OptimizerScope.HIBERNATE),
                        tuple("PoolSizeEvent", "CONFIGURATION", OptimizerScope.DATABASE));
    }

    public static class PoolSizeEvent extends ConnectionPoolEvent {
        @Override
        public Priority getPriority() {
            return Priority.MAJOR;
        }

        @Override
        public String getDescription() {
            return "The pool [maximumPoolSize] is [50].";
        }
    }

    @Test
    void rejectsObjectsThatAreNotOptimizerInstances() {
        assertThatThrownBy(() -> new OptimizerEventAdapter(new Object()))
                .isInstanceOf(ReflectiveOperationException.class);
        assertThatThrownBy(() -> new OptimizerEventAdapter(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void adapterLoadsWithoutTheOptimizerOnTheApplicationClasspath() throws Exception {
        URL classes = OptimizerEventAdapter.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes}, ClassLoader.getPlatformClassLoader())) {
            Class<?> adapter = loader.loadClass(OptimizerEventAdapter.class.getName());
            assertThatThrownBy(() -> adapter.getConstructor(Object.class).newInstance(new Object()))
                    .isInstanceOf(InvocationTargetException.class)
                    .hasCauseInstanceOf(ClassNotFoundException.class);
        }
    }

    public static class MappingEvent implements Event {
        public static final String DESCRIPTION = "The [author] attribute in the [Book] entity uses FetchType.EAGER.";
        public static final String INFO_URL =
                "https://vladmihalcea.com/hypersistence-optimizer/docs/user-guide/#EagerFetchingEvent";

        @Override
        public Priority getPriority() {
            return Priority.MAJOR;
        }

        @Override
        public String getDescription() {
            return DESCRIPTION;
        }

        @Override
        public String getInfoUrl() {
            return INFO_URL;
        }
    }

    public static class BrokenEvent implements Event {
        @Override
        public Priority getPriority() {
            return Priority.MINOR;
        }

        @Override
        public String getDescription() {
            throw new IllegalStateException("vendor rendering failed");
        }

        @Override
        public String getInfoUrl() {
            return "javascript:alert(1)";
        }
    }

    public static class TimedEvent implements DurationAwareEvent {
        private final long duration;

        public TimedEvent(long duration) {
            this.duration = duration;
        }

        @Override
        public Priority getPriority() {
            return Priority.CRITICAL;
        }

        @Override
        public String getDescription() {
            return "The [SELECT b FROM Book b WHERE b.title = 'secret title'] query took [" + duration + "] ms.";
        }

        @Override
        public long getDurationMillis() {
            return duration;
        }
    }

    private static class SnapshottingList extends AbstractList<Event> {
        private final List<Event> events = new ArrayList<>();
        private int snapshots;

        @Override
        public synchronized boolean add(Event event) {
            return events.add(event);
        }

        @Override
        public synchronized Event get(int index) {
            return events.get(index);
        }

        @Override
        public synchronized int size() {
            return events.size();
        }

        @Override
        public Iterator<Event> iterator() {
            assertThat(Thread.holdsLock(this)).isTrue();
            snapshots++;
            return List.copyOf(events).iterator();
        }
    }
}
