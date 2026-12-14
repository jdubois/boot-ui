package io.github.jdubois.bootui.engine.hypersistence;

import io.github.jdubois.bootui.core.dto.OptimizerFindingDto;
import io.github.jdubois.bootui.core.dto.OptimizerReportDto;
import io.github.jdubois.bootui.engine.support.MessageExposure;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Collects metadata from application-owned Optimizer instances. It never creates or stops those instances.
 *
 * <p>Snapshot work runs on one BootUI worker, started by the first attachment, and is coalesced: attaching reads the
 * vendor list at once, while later changes refresh it at most once per {@link #MIN_REFRESH_INTERVAL_MS}. Runtime
 * observations stay in a bounded, lock-free in-memory buffer, so concurrent producers never wait for each other or for
 * a reader, and a full buffer evicts its oldest occurrence.</p>
 */
public final class OptimizerCapture implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(OptimizerCapture.class.getName());
    private static final int MAX_UNITS = 16;
    private static final int MAX_SNAPSHOT_EVENTS = 2_000;
    private static final int MAX_RUNTIME_EVENTS = 1_000;
    private static final int MAX_FINDINGS = 1_000;
    private static final int MAX_SAMPLES = 5;
    private static final int MAX_UNIT_LENGTH = 100;
    private static final Pattern UNIT_LABEL = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final long POLL_INTERVAL_MS = 100;

    /** The shortest time between two snapshots of one unit after its first. */
    static final long MIN_REFRESH_INTERVAL_MS = 1_000;

    private record FindingKey(String unit, String type, String category, String priority) {}

    private final Map<Object, Unit> units = new IdentityHashMap<>();
    private final ConcurrentLinkedDeque<Occurrence> occurrences = new ConcurrentLinkedDeque<>();
    private final AtomicInteger occurrenceCount = new AtomicInteger();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicInteger unitSequence = new AtomicInteger();
    private final Supplier<ScheduledExecutorService> workerFactory;
    private final LongSupplier timestamp;
    private final LongSupplier ticker;
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private ScheduledExecutorService worker;
    private volatile boolean closed;

    public OptimizerCapture() {
        this(
                () -> Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "bootui-optimizer-snapshot");
                    thread.setDaemon(true);
                    return thread;
                }),
                System::currentTimeMillis,
                () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    OptimizerCapture(ScheduledExecutorService worker, LongSupplier timestamp, LongSupplier ticker) {
        this(() -> worker, timestamp, ticker);
    }

    private OptimizerCapture(
            Supplier<ScheduledExecutorService> workerFactory, LongSupplier timestamp, LongSupplier ticker) {
        this.workerFactory = workerFactory;
        this.timestamp = timestamp;
        this.ticker = ticker;
    }

    /** One newly observed runtime event; retained bootstrap events do not acquire a fabricated timestamp. */
    public record Occurrence(long id, long timestamp, String unit, OptimizerEvent event) {
        /** This occurrence as the given exposure rule allows it to be displayed. */
        public Occurrence exposed(MessageExposure exposure) {
            OptimizerEvent visible = event.exposed(exposure);
            return visible == event ? this : new Occurrence(id, timestamp, unit, visible);
        }
    }

    /** A unit's last completed snapshot and whether its coverage is complete. */
    public record Snapshot(String unit, List<OptimizerEvent> events, boolean complete) {
        public Snapshot {
            events = List.copyOf(events);
        }
    }

    /** Whether {@code label} is a safe, bounded unit label that {@link #attach(Object, String)} accepts. */
    public static boolean isValidUnitLabel(String label) {
        return label != null
                && label.length() <= MAX_UNIT_LENGTH
                && UNIT_LABEL.matcher(label).matches();
    }

    /** Attaches under a generated {@code unit-N} label, numbered only when the instance is new. */
    public void attach(Object instance) throws ReflectiveOperationException {
        attach(instance, null);
    }

    /**
     * Attach once by instance identity. The caller supplies a safe, non-sensitive unit label, or {@code null} for a
     * generated one, and owns any framework discovery. An incompatibility is reported to the caller, rather than being
     * mistaken for an empty result.
     */
    public synchronized void attach(Object instance, String unit) throws ReflectiveOperationException {
        if (closed) {
            throw new IllegalStateException("Optimizer capture is closed");
        }
        if (units.containsKey(instance)) {
            return;
        }
        if (units.size() >= MAX_UNITS) {
            throw new IllegalStateException("Optimizer instance limit reached");
        }
        if (unit != null && !isValidUnitLabel(unit)) {
            throw new IllegalArgumentException("Invalid Optimizer unit label");
        }
        OptimizerEventAdapter adapter = new OptimizerEventAdapter(instance);
        String label = unit != null ? unit : "unit-" + (unitSequence.get() + 1);
        Unit captured = new Unit(label, adapter);
        captured.subscription = adapter.subscribe(event -> accept(captured, event));
        if (unit == null) {
            unitSequence.incrementAndGet();
        }
        units.put(instance, captured);
        captured.dirty.set(true);
        if (worker == null) {
            worker = workerFactory.get();
            worker.scheduleWithFixedDelay(this::refreshAll, 0, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** Whether any Optimizer instance is attached. */
    public synchronized boolean attached() {
        return !units.isEmpty();
    }

    public synchronized List<Snapshot> snapshots() {
        return units.values().stream()
                .map(unit -> unit.snapshot)
                .sorted(Comparator.comparing(Snapshot::unit))
                .toList();
    }

    /** The {@code scope} report under the default masked display rule. */
    public OptimizerReportDto report(OptimizerScope scope) {
        return report(MessageExposure.masked(), scope);
    }

    /**
     * The retained findings one advisor panel shows, grouped by unit, type, category, and priority, most important
     * first: by priority, then by how often the event occurred. Descriptions pass through {@code exposure} now, so a
     * live policy change applies. {@code null} while no instance is attached; an attached instance without findings
     * for {@code scope} gives an empty report.
     */
    public OptimizerReportDto report(MessageExposure exposure, OptimizerScope scope) {
        List<Snapshot> retained = snapshots();
        if (retained.isEmpty()) {
            return null;
        }
        Map<FindingKey, Group> groups = new LinkedHashMap<>();
        boolean complete = true;
        int omitted = 0;
        for (Snapshot snapshot : retained) {
            complete &= snapshot.complete();
            for (OptimizerEvent event : snapshot.events()) {
                if (event.scope() != scope) {
                    continue;
                }
                FindingKey key = new FindingKey(snapshot.unit(), event.type(), event.category(), event.priority());
                Group group = groups.get(key);
                if (group == null) {
                    if (groups.size() >= MAX_FINDINGS) {
                        omitted++;
                        continue;
                    }
                    group = new Group();
                    groups.put(key, group);
                }
                group.add(event, exposure);
            }
        }
        List<OptimizerFindingDto> findings = groups.entrySet().stream()
                .map(entry -> new OptimizerFindingDto(
                        entry.getKey().unit(),
                        entry.getKey().type(),
                        entry.getKey().category(),
                        entry.getKey().priority(),
                        entry.getValue().count,
                        entry.getValue().infoUrl,
                        List.copyOf(entry.getValue().samples)))
                .sorted(Comparator.comparingInt((OptimizerFindingDto finding) -> priorityRank(finding.priority()))
                        .thenComparing(Comparator.comparingInt(OptimizerFindingDto::occurrences)
                                .reversed())
                        .thenComparing(OptimizerFindingDto::eventType)
                        .thenComparing(OptimizerFindingDto::unit))
                .toList();
        return new OptimizerReportDto(complete, findings, omitted);
    }

    /** Vendor priorities in order of importance; an unknown value is rejected by the adapter. */
    static int priorityRank(String priority) {
        return switch (priority) {
            case "BLOCKER" -> 0;
            case "CRITICAL" -> 1;
            case "MAJOR" -> 2;
            default -> 3;
        };
    }

    private static final class Group {
        private int count;
        private String infoUrl;
        private final Set<String> samples = new LinkedHashSet<>();

        private void add(OptimizerEvent event, MessageExposure exposure) {
            count++;
            if (infoUrl == null) {
                infoUrl = event.infoUrl();
            }
            if (event.description() != null && samples.size() < MAX_SAMPLES) {
                String visible = exposure.apply(event.description());
                if (visible != null) {
                    samples.add(visible);
                }
            }
        }
    }

    /** The buffered runtime occurrences, oldest first, as recorded. */
    public List<Occurrence> occurrences() {
        return List.copyOf(occurrences);
    }

    /** The buffered runtime occurrences, oldest first, as {@code exposure} allows them to be displayed. */
    public List<Occurrence> occurrences(MessageExposure exposure) {
        return occurrences.stream()
                .map(occurrence -> occurrence.exposed(exposure))
                .toList();
    }

    /**
     * Registers a change signal, run on the producer's thread after a runtime occurrence is buffered, after the buffer
     * is cleared, and once when the capture closes. It must only schedule work, such as an SSE refresh.
     */
    public AutoCloseable subscribe(Runnable listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener must not be null");
        }
        if (closed) {
            return () -> {};
        }
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** Discards the buffered runtime occurrences; retained vendor events and the advisor snapshot are unaffected. */
    public void clearOccurrences() {
        drainOccurrences();
        signal();
    }

    private void drainOccurrences() {
        while (occurrences.pollFirst() != null) {
            occurrenceCount.decrementAndGet();
        }
    }

    private void accept(Unit unit, OptimizerEvent event) {
        if (!unit.active.get()) {
            return;
        }
        if ("RUNTIME".equals(event.category())) {
            Occurrence added = new Occurrence(sequence.incrementAndGet(), timestamp.getAsLong(), unit.label, event);
            occurrences.addLast(added);
            if (occurrenceCount.incrementAndGet() > MAX_RUNTIME_EVENTS && occurrences.pollFirst() != null) {
                occurrenceCount.decrementAndGet();
            }
            if (!unit.active.get()) {
                // The capture closed while this callback raced it: a stale occurrence must not repopulate the feed.
                if (occurrences.removeLastOccurrence(added)) {
                    occurrenceCount.decrementAndGet();
                }
                return;
            }
            signal();
        }
        unit.dirty.set(true);
    }

    private void signal() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException | LinkageError ex) {
                LOGGER.warning(
                        "Optimizer capture listener failed (" + ex.getClass().getSimpleName() + ")");
            }
        }
    }

    private void refreshAll() {
        List<Unit> activeUnits;
        synchronized (this) {
            activeUnits = new ArrayList<>(units.values());
        }
        for (Unit unit : activeUnits) {
            refresh(unit);
        }
    }

    private void refresh(Unit unit) {
        if (!unit.active.get() || !unit.dirty.get()) {
            return;
        }
        long now = ticker.getAsLong();
        if (unit.refreshed && now - unit.lastRefresh < MIN_REFRESH_INTERVAL_MS) {
            return;
        }
        unit.dirty.set(false);
        unit.refreshed = true;
        unit.lastRefresh = now;
        try {
            OptimizerEventAdapter.Batch batch = unit.adapter.snapshot(MAX_SNAPSHOT_EVENTS);
            if (unit.active.get()) {
                unit.snapshot = new Snapshot(unit.label, batch.events(), !batch.truncated());
                unit.lastFailure = null;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            if (unit.active.get()) {
                unit.snapshot = new Snapshot(unit.label, unit.snapshot.events(), false);
                // Bootstrap findings may be the last events this unit ever publishes.
                unit.dirty.set(true);
                String failure = ex.getClass().getSimpleName();
                if (!failure.equals(unit.lastFailure)) {
                    LOGGER.warning("Could not read Optimizer events (" + failure + ")");
                    unit.lastFailure = failure;
                }
            }
        }
    }

    /**
     * Invalidates this capture first, so a racing callback or snapshot cannot repopulate it, then discards BootUI's
     * data, signals subscribers once so open views refresh, and removes only BootUI's handlers.
     */
    @Override
    public void close() {
        List<Unit> toClose;
        ScheduledExecutorService running;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            toClose = new ArrayList<>(units.values());
            units.clear();
            running = worker;
            worker = null;
        }
        for (Unit unit : toClose) {
            unit.active.set(false);
        }
        drainOccurrences();
        signal();
        listeners.clear();
        if (running != null) {
            running.shutdownNow();
        }
        for (Unit unit : toClose) {
            try {
                unit.subscription.close();
            } catch (Exception ex) {
                LOGGER.warning(
                        "Could not detach Optimizer handler (" + ex.getClass().getSimpleName() + ")");
            }
        }
    }

    private static final class Unit {
        private final String label;
        private final OptimizerEventAdapter adapter;
        private final AtomicBoolean active = new AtomicBoolean(true);
        private final AtomicBoolean dirty = new AtomicBoolean();
        private volatile Snapshot snapshot;
        // Read and written only by the single snapshot worker.
        private boolean refreshed;
        private long lastRefresh;
        private String lastFailure;
        private AutoCloseable subscription;

        private Unit(String label, OptimizerEventAdapter adapter) {
            this.label = label;
            this.adapter = adapter;
            this.snapshot = new Snapshot(label, List.of(), false);
        }
    }
}
