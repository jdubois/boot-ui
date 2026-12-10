package io.github.jdubois.bootui.engine.journal;

import io.github.jdubois.bootui.engine.correlation.CorrelationSource;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.correlation.ThreadKinds;
import io.github.jdubois.bootui.engine.resources.GcEventSource;
import io.github.jdubois.bootui.engine.resources.ResourceSampler;
import io.github.jdubois.bootui.engine.resources.ResourceSettings;
import io.github.jdubois.bootui.engine.resources.ResourceTrack;
import io.github.jdubois.bootui.engine.sqltrace.SqlShapes;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.CorrelationContextProvider;
import io.github.jdubois.bootui.spi.LowFootprintSuspendable;
import io.github.jdubois.bootui.spi.MemoryOffloadable;
import io.github.jdubois.bootui.spi.ThreadKindClassifier;
import java.lang.System.Logger.Level;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.SoftReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

/**
 * The runtime journal of one application run ({@code docs/PLAN-v2.md} §5.2): every runtime event recorded once, in a
 * push-based, bounded, in-memory structure.
 *
 * <p>Recorders {@link #offer} events on the application thread. Offering only checks the source, then puts the event
 * in a bounded queue without blocking, with one lock acquisition ({@link JournalQueue}). The last
 * {@link RuntimeJournalSettings#reservedQueueSharePercent()} of the queue admits only failed or slow events, so a burst
 * drops routine events first, and every dropped event is counted per source. One daemon thread, {@value #DISPATCHER_THREAD}, drains the queue in batches of up to {@value #BATCH_SIZE}: it
 * gives each event its sequence number, retains it in the {@link EvidenceRing}, and hands the batch to the listeners,
 * such as the incremental aggregates, which therefore see every accepted event, including those later evicted.</p>
 *
 * <p>BootUI's own work is never recorded: work on its threads, named {@value #BOOTUI_THREAD_PREFIX}…, and work
 * its own requests do, which the adapters mark with {@link CorrelationContext#BOOTUI}.</p>
 *
 * <p>Sequence numbers are unique within the run, and each event's id joins the run id and its sequence, so a restart
 * never collides with an earlier run.</p>
 */
public final class RuntimeJournal
        implements RuntimeEventSink, AutoCloseable, MemoryOffloadable, LowFootprintSuspendable {

    /** The dispatcher thread's name. */
    public static final String DISPATCHER_THREAD = "bootui-journal-dispatch";

    /** The name prefix of BootUI's own threads, whose work is never recorded. */
    public static final String BOOTUI_THREAD_PREFIX = "bootui-";

    /** The most events the dispatcher processes at once. */
    public static final int BATCH_SIZE = 512;

    /**
     * How long the dispatcher pauses after a batch smaller than {@link #BATCH_SIZE} before it takes the next, so under
     * load it drains events in batches rather than being woken, by the offering thread, for each one. An event is
     * recorded about this much later at most, rounded up to the operating system's timer resolution: on Windows, whose
     * default timer tick is about 15.6 ms, the pause can last that long. An offer that brings the queue to half its
     * routine share ends the pause early ({@link JournalQueue#awaitFilling}), so a burst never waits for it.
     */
    static final long DISPATCH_LINGER_NANOS = TimeUnit.MILLISECONDS.toNanos(1);

    /** How long the dispatcher waits for an event while recording is paused; an offered marker wakes it at once. */
    static final long PAUSED_POLL_MILLIS = 10_000;

    /** The dictionary's share of the byte bound, beyond which it interns nothing more. */
    static final int DICTIONARY_BYTES_PERCENT = 25;

    /** The most strings one run's dictionary interns. */
    static final int DICTIONARY_MAX_ENTRIES = 100_000;

    private static final System.Logger log = System.getLogger(RuntimeJournal.class.getName());

    private final RuntimeJournalSettings settings;
    private final RunIdentity run;
    private final int routineQueueLimit;
    private final JournalDictionary dictionary;
    private final EvidenceRing ring;
    private final AdaptiveRequestSampler requestSampler;
    private final List<JournalListener> listeners = new CopyOnWriteArrayList<>();
    private final SqlCaptureScopes sqlCaptureScopes = new SqlCaptureScopes();
    private final LongAdder[] accepted = adders();
    private final LongAdder[] dropped = adders();

    @Override
    public void registerSqlCapture(String dataSource, SqlPayload.Provenance provenance) {
        sqlCaptureScopes.register(dataSource, provenance);
    }

    /** The installed feeders' declared scope, not a proof of universal or historical database coverage. */
    public SqlCaptureScopes.Snapshot sqlCaptureScope() {
        return sqlCaptureScopes.snapshot();
    }

    boolean coversSqlExecution(String dataSource) {
        return sqlCaptureScopes.coversExecution(dataSource);
    }
    /** Per source, when the journal last dropped one of its offered events, by the wall clock; 0 while it dropped none. */
    private final java.util.concurrent.atomic.AtomicLongArray droppedAt =
            new java.util.concurrent.atomic.AtomicLongArray(JournalSource.values().length);

    private final LongAdder acceptedTotal = new LongAdder();
    private final AtomicLong processed = new AtomicLong();
    private final AtomicLong lastSequence = new AtomicLong();
    private volatile boolean unsequencedLoss;
    private final long[] processedSources = new long[JournalSource.values().length];
    private final LongAdder listenerFailures = new LongAdder();
    private final CorrelationSource correlation = new CorrelationSource();
    private final ThreadKinds threadKinds = new ThreadKinds();
    private final Thread dispatcher;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object lifecycle = new Object();
    private final Object deferredLifecycle = new Object();
    private long deferredGeneration;
    private final Runnable beforeQueueOffer;
    private final IntConsumer beforeQueueDrain;
    private final long dispatcherPollMillis;
    private final long dispatchLingerNanos;

    /**
     * Serializes processing a batch with clearing the recording, so a batch is either processed before the clear, and
     * cleared with everything else, or not at all. The queue is replaced only while it is held.
     */
    private final Object processing = new Object();

    /**
     * The queue of the current recording generation, the one application threads offer to now. A clear replaces it
     * and detaches the old one in constant time ({@link JournalQueue#detach()}), so an offer never waits for work
     * proportional to the old queue's depth. A clear replaces it only by compare-and-set, so it never replaces the closed
     * journal's queue that a {@link #close()} installs without {@link #processing} when the dispatcher is stuck.
     */
    private volatile JournalQueue admission;

    private static final VarHandle ADMISSION;

    static {
        try {
            ADMISSION = MethodHandles.lookup().findVarHandle(RuntimeJournal.class, "admission", JournalQueue.class);
        } catch (ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    // Counted when a clear is wholly done, listeners included, and read first by status().
    private static final long POLLING_REUSE_WINDOW_NANOS = 250_000_000L;

    private volatile long clearsCompleted;
    private volatile ClearBoundary clearBoundary = new ClearBoundary(0, 0, Map.of());
    private volatile long offloadedEvents;
    private volatile long durableOffloadedThrough;
    private final Object offloadState = new Object();
    private volatile PollingEvidence pollingEvidence;
    private volatile long pollingFootprintGeneration;
    private volatile LongSupplier pollingClock = System::nanoTime;
    private volatile Runnable afterRingSnapshot;

    record ClearBoundary(long clears, long epochMillis, Map<JournalSource, Long> dropped) {
        ClearBoundary {
            dropped = Map.copyOf(dropped);
        }
    }

    ClearBoundary clearBoundary() {
        return clearBoundary;
    }

    /** The current clear generation, or {@code -1} while its listeners and hot reset may still be running. */
    long stableClearGeneration() {
        long completed = clearsCompleted;
        return clearBoundary.clears() == completed ? completed : -1;
    }

    /** Retained evidence must never be reused across one of these boundaries. */
    public PollingBoundary pollingBoundary() {
        return new PollingBoundary(stableClearGeneration(), offloadedEvents, paused, pollingFootprintGeneration);
    }

    public record PollingBoundary(long clears, long offloaded, boolean paused, long footprintGeneration) {

        /**
         * Whether both boundaries belong to the same recording state, ignoring routine durable hot-ring compaction
         * ({@link #offloadDurableThrough(long, int)}) which preserves recording continuity and records no loss.
         */
        public boolean sameRecording(PollingBoundary other) {
            return other != null
                    && clears >= 0
                    && clears == other.clears
                    && paused == other.paused
                    && footprintGeneration == other.footprintGeneration;
        }
    }

    void setPollingClock(LongSupplier pollingClock) {
        this.pollingClock = Objects.requireNonNull(pollingClock, "pollingClock must not be null");
    }

    void setAfterRingSnapshot(Runnable afterRingSnapshot) {
        this.afterRingSnapshot = afterRingSnapshot;
    }

    boolean hasPollingEvidence() {
        PollingEvidence current = pollingEvidence;
        return current != null && current.evidence().get() != null;
    }

    Map<JournalSource, Long> droppedCounts() {
        return perSource(dropped);
    }

    private Map<JournalSource, Long> processedSourceCounts() {
        Map<JournalSource, Long> counts = new EnumMap<>(JournalSource.class);
        for (JournalSource source : JournalSource.values()) {
            if (processedSources[source.ordinal()] > 0) {
                counts.put(source, processedSources[source.ordinal()]);
            }
        }
        return Map.copyOf(counts);
    }

    private GcEventSource gcSource;
    private ResourceSampler resourceSampler;
    private volatile boolean running;

    /**
     * Whether low-footprint mode paused recording: every {@code offer*} but {@link #offerMarker} refuses without
     * counting a drop, at the price of one volatile read, and the dispatcher waits for {@link #PAUSED_POLL_MILLIS}.
     */
    private volatile boolean paused;

    private boolean gcSuspended;
    private boolean samplerSuspended;
    private ResourceSettings resourceSettings;
    private ResourceTrack resourceTrack;

    /** A journal whose dispatcher starts now, when {@code settings} enable it. */
    public RuntimeJournal(RuntimeJournalSettings settings, RunIdentity run) {
        this(settings, run, true, null, null, 250);
    }

    RuntimeJournal(RuntimeJournalSettings settings, RunIdentity run, boolean startDispatcher) {
        this(settings, run, startDispatcher, null, null, 250);
    }

    RuntimeJournal(
            RuntimeJournalSettings settings, RunIdentity run, boolean startDispatcher, Runnable beforeQueueOffer) {
        this(settings, run, startDispatcher, beforeQueueOffer, null, 250);
    }

    RuntimeJournal(
            RuntimeJournalSettings settings,
            RunIdentity run,
            boolean startDispatcher,
            Runnable beforeQueueOffer,
            IntConsumer beforeQueueDrain) {
        this(settings, run, startDispatcher, beforeQueueOffer, beforeQueueDrain, 250);
    }

    RuntimeJournal(
            RuntimeJournalSettings settings,
            RunIdentity run,
            boolean startDispatcher,
            Runnable beforeQueueOffer,
            IntConsumer beforeQueueDrain,
            long dispatcherPollMillis) {
        this(
                settings,
                run,
                startDispatcher,
                beforeQueueOffer,
                beforeQueueDrain,
                dispatcherPollMillis,
                DISPATCH_LINGER_NANOS);
    }

    RuntimeJournal(
            RuntimeJournalSettings settings,
            RunIdentity run,
            boolean startDispatcher,
            Runnable beforeQueueOffer,
            IntConsumer beforeQueueDrain,
            long dispatcherPollMillis,
            long dispatchLingerNanos) {
        this(
                settings,
                run,
                startDispatcher,
                beforeQueueOffer,
                beforeQueueDrain,
                dispatcherPollMillis,
                dispatchLingerNanos,
                System::nanoTime);
    }

    RuntimeJournal(
            RuntimeJournalSettings settings,
            RunIdentity run,
            boolean startDispatcher,
            Runnable beforeQueueOffer,
            IntConsumer beforeQueueDrain,
            long dispatcherPollMillis,
            long dispatchLingerNanos,
            java.util.function.LongSupplier samplerNanoClock) {
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.run = Objects.requireNonNull(run, "run must not be null");
        this.beforeQueueOffer = beforeQueueOffer;
        this.beforeQueueDrain = beforeQueueDrain;
        this.dispatcherPollMillis = dispatcherPollMillis;
        this.dispatchLingerNanos = dispatchLingerNanos;
        this.routineQueueLimit = settings.routineQueueLimit();
        this.requestSampler = new AdaptiveRequestSampler(settings.sampling(), samplerNanoClock);
        this.dictionary =
                new JournalDictionary(DICTIONARY_MAX_ENTRIES, settings.maxBytes() * DICTIONARY_BYTES_PERCENT / 100);
        this.ring = new EvidenceRing(
                settings.maxEvents(), settings.maxBytes(), settings.reservedSharePercent(), dictionary::bytes);
        this.admission = newQueue(ring.recording());
        if (settings.enabled() && startDispatcher) {
            running = true;
            dispatcher = new Thread(this::dispatchLoop, DISPATCHER_THREAD);
            dispatcher.setDaemon(true);
            dispatcher.start();
        } else {
            dispatcher = null;
        }
    }

    @Override
    public boolean sampleRequest(String method, String path) {
        if (!settings.enabled() || paused || isBootUiWork()) {
            return true;
        }
        boolean sampled = requestSampler.sampleRequest(method, path);
        if (!sampled) {
            io.github.jdubois.bootui.engine.javaagent.AgentRequestValues.recordUnsampledRequest();
        }
        return sampled;
    }

    @Override
    public void recordUnsampledRequest(
            String method,
            String path,
            String routeTemplate,
            String operation,
            int status,
            long epochMillis,
            long durationNanos,
            String requestId) {
        if (paused || !settings.records(JournalSource.HTTP) || isBootUiWork()) {
            return;
        }
        for (JournalListener listener : listeners) {
            if (listener instanceof JournalAggregates aggregates) {
                try {
                    aggregates.recordUnsampledHttp(
                            method, path, routeTemplate, operation, status, epochMillis, durationNanos, requestId);
                } catch (RuntimeException ex) {
                    listenerFailures.increment();
                    log.log(
                            Level.WARNING,
                            "A runtime journal listener failed to record an unsampled request aggregate",
                            ex);
                }
            }
        }
    }

    /** The journal's adaptive whole-request sampler. */
    public AdaptiveRequestSampler requestSampler() {
        return requestSampler;
    }

    /**
     * Offers {@code event} without blocking. Never throws: an event the journal cannot take is dropped and counted.
     */
    @Override
    public boolean offer(RuntimeEvent event) {
        if (paused || event == null || !settings.records(event.source()) || isBootUiWork()) {
            return false;
        }
        return enqueue(event);
    }

    /**
     * Offers an imported application AI event whose span identity was classified before publication. The receiver's
     * {@link CorrelationContext#BOOTUI} scope is deliberately ignored, but BootUI's own worker threads remain excluded.
     */
    @Override
    public boolean offerImported(RuntimeEvent event) {
        if (paused
                || event == null
                || event.source() != JournalSource.AI
                || !settings.records(event.source())
                || isBootUiThread()) {
            return false;
        }
        return enqueue(event);
    }

    /**
     * Offers an event of the {@code agent.caught-exceptions} source, which BootUI's drain thread publishes for the
     * application thread that recorded it: that thread's BootUI work was already left out by the agent, so the
     * publishing thread being BootUI's own is not a reason to drop it. Any other source is refused here.
     */
    @Override
    public boolean offerAgentRecord(RuntimeEvent event) {
        if (paused
                || event == null
                || event.source() != JournalSource.AGENT_CAUGHT_EXCEPTIONS
                || !settings.records(event.source())) {
            return false;
        }
        return enqueue(event);
    }

    @Override
    public DeferredCapture beginCapture(JournalSource source) {
        if (source == null || !settings.enabled() || !settings.records(source) || isBootUiWork()) {
            return null;
        }
        synchronized (deferredLifecycle) {
            if (paused || closed.get()) {
                return null;
            }
            JournalQueue queue = admission;
            long generation = deferredGeneration;
            return new DeferredCapture() {
                @Override
                public boolean offer(RuntimeEvent event) {
                    return offerDeferred(queue, generation, event);
                }

                @Override
                public void discard(RuntimeEvent event) {
                    ring.lostDeferred(event, queue.recording());
                }
            };
        }
    }

    private boolean offerDeferred(JournalQueue queue, long generation, RuntimeEvent event) {
        if (event == null || event.source() != JournalSource.SQL) {
            return false;
        }
        synchronized (deferredLifecycle) {
            if (generation != deferredGeneration
                    || paused
                    || closed.get()
                    || !settings.records(event.source())
                    || admission != queue) {
                ring.lostDeferred(event, queue.recording());
                return false;
            }
            int outcome;
            try {
                outcome = queue.offer(event, event.failedOrSlow());
            } catch (RuntimeException ex) {
                outcome = JournalQueue.FULL;
            }
            if (outcome == JournalQueue.ACCEPTED) {
                return true;
            }
            if (outcome == JournalQueue.DETACHED) {
                ring.lostDeferred(event, queue.recording());
                return false;
            }
            int source = event.source().ordinal();
            dropped[source].increment();
            droppedAt.set(source, System.currentTimeMillis());
            return false;
        }
    }

    /**
     * Offers a {@code lifecycle} marker that BootUI publishes about its own action ({@link ControlMarkers}), which runs
     * in BootUI's own request and would otherwise be dropped as BootUI's work. It is accepted while recording is
     * paused: a marker is rare and bounded, and it is what makes a pause explicit in the history.
     */
    boolean offerMarker(RuntimeEvent event) {
        if (event == null || event.source() != JournalSource.LIFECYCLE || !settings.records(event.source())) {
            return false;
        }
        return enqueue(event);
    }

    /**
     * Puts {@code event} in the current queue with one lock acquisition. An offer racing a clear may find the queue it
     * read already detached; it is then retried once more on the replacement, as an offer made after the clear.
     */
    private boolean enqueue(RuntimeEvent event) {
        int source = event.source().ordinal();
        try {
            event = withThreadKind(event);
            boolean failedOrSlow = event.failedOrSlow();
            int outcome;
            do {
                outcome = admission.offer(event, failedOrSlow);
            } while (outcome == JournalQueue.DETACHED);
            if (outcome == JournalQueue.ACCEPTED) {
                // Counted by the queue as it took the event, before the dispatcher could process it.
                return true;
            }
        } catch (RuntimeException ex) {
            // Fall through: the event is dropped and counted, never propagated to the application.
        }
        dropped[source].increment();
        droppedAt.set(source, System.currentTimeMillis());
        return false;
    }

    /** Counts an accepted event; the queue calls it with its lock held, before the dispatcher can take the event. */
    private void countAccepted(int source) {
        accepted[source].increment();
        acceptedTotal.increment();
    }

    /**
     * BootUI's own work never enters the journal: its threads, such as its pollers and flushers, and the work its own
     * requests do, such as a panel's SQL, which the adapters mark with {@link CorrelationContext#BOOTUI}.
     */
    private boolean isBootUiWork() {
        return isBootUiThread() || correlation.current().bootUi();
    }

    private static boolean isBootUiThread() {
        return Thread.currentThread().getName().startsWith(BOOTUI_THREAD_PREFIX);
    }

    /**
     * Fills in the thread kind of an event offered on the thread it ran on, so every event knows whether it ran on a
     * pooled worker, a virtual thread, or an event loop ({@code docs/PLAN-v2.md} §5.1). An event offered elsewhere, such
     * as a message acknowledged on the broker client's I/O thread, keeps the kind its recorder gave it, if any.
     */
    private RuntimeEvent withThreadKind(RuntimeEvent event) {
        if (event.threadKind() != null || event.thread() == null) {
            return event;
        }
        return event.thread().equals(Thread.currentThread().getName())
                ? event.withThreadKind(threadKinds.current())
                : event;
    }

    /**
     * Starts the {@code gc} source, which publishes one event per completed collection until the journal closes
     * ({@code docs/PLAN-v2.md} §5.11). Does nothing when the journal is disabled, does not record {@code gc}, has no
     * dispatcher, or already started it.
     *
     * @return whether the source listens to at least one collector
     */
    public synchronized boolean startGcSource() {
        if (gcSource == null
                && !gcSuspended
                && dispatcher != null
                && !closed.get()
                && settings.records(JournalSource.GC)) {
            gcSource = GcEventSource.start(this);
        }
        return gcSource != null && gcSource.collectors() > 0;
    }

    /**
     * Starts the CPU ledger and resource track, which sweep the JVM into {@code track} until the journal closes
     * ({@code docs/PLAN-v2.md} §5.11). Does nothing when the journal is disabled, does not record {@code resources}, has
     * no dispatcher, or already started it.
     *
     * @return whether the sampler runs
     */
    public synchronized boolean startResourceSampler(ResourceSettings resourceSettings, ResourceTrack track) {
        if (resourceSampler == null
                && !samplerSuspended
                && dispatcher != null
                && !closed.get()
                && settings.records(JournalSource.RESOURCES)) {
            this.resourceSettings = resourceSettings;
            this.resourceTrack = track;
            resourceSampler = ResourceSampler.start(resourceSettings, track, this::lastSequence);
        }
        return resourceSampler != null && !closed.get();
    }

    /** Whether the resource sampler runs: it was started and the journal has not closed. */
    public synchronized boolean resourceSamplerRunning() {
        return resourceSampler != null && !closed.get();
    }

    /** The sequence number of the last event the dispatcher processed in this run, {@code 0} before the first. */
    public long lastSequence() {
        return lastSequence.get();
    }

    /** Installs this stack's classifier of the thread an event is offered on; {@code null} restores the default. */
    public void setThreadKindClassifier(ThreadKindClassifier classifier) {
        threadKinds.set(classifier);
    }

    /**
     * Installs where the journal reads the correlation of the work offering an event, to recognize BootUI's own. The
     * default is the thread's scope; the Quarkus adapter also reads the request's Vert.x context.
     */
    public void setCorrelationContextProvider(CorrelationContextProvider provider) {
        correlation.set(provider);
    }

    private void dispatchLoop() {
        List<RuntimeEvent> batch = new ArrayList<>(BATCH_SIZE);
        while (running) {
            try {
                JournalQueue queue = admission;
                // Paused, nothing is offered but the rare marker, which wakes the wait: no need to wake every 250 ms.
                long pollMillis = paused ? Math.max(dispatcherPollMillis, PAUSED_POLL_MILLIS) : dispatcherPollMillis;
                if (!queue.poll(pollMillis, TimeUnit.MILLISECONDS)) {
                    continue;
                }
                synchronized (processing) {
                    if (queue != admission || queue.drainPolledTo(batch, BATCH_SIZE) == 0) {
                        // Detach owns the discarded reservation once this queue has been replaced.
                        continue;
                    }
                    process(batch);
                }
                if (batch.size() < BATCH_SIZE) {
                    // Lets the next events gather instead of waking the dispatcher for each one: an offer that wakes
                    // it pays for the unpark on the application thread (M4-18d). A burst ends the pause early.
                    queue.awaitFilling(dispatchLingerNanos);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable ex) {
                // The dispatcher must survive anything a batch throws, or the journal would silently stop recording.
                log.log(Level.WARNING, "BootUI's runtime journal could not process a batch of events", ex);
            } finally {
                batch.clear();
            }
        }
    }

    /** Drains and processes every queued event on the calling thread; for tests without a dispatcher. */
    void dispatchPending() {
        synchronized (processing) {
            drain(admission);
        }
    }

    /** Processes every event of {@code queue}, with {@link #processing} held. */
    private void drain(JournalQueue queue) {
        List<RuntimeEvent> batch = new ArrayList<>(BATCH_SIZE);
        while (queue.drainTo(batch, BATCH_SIZE) > 0) {
            process(batch);
            batch.clear();
        }
    }

    private void process(List<RuntimeEvent> batch) {
        List<JournalEntry> entries = new ArrayList<>(batch.size());
        int sequenced = 0;
        try {
            for (RuntimeEvent offered : batch) {
                RuntimeEvent event = interned(offered);
                long sequence = lastSequence.get() + 1;
                JournalEntry entry = new JournalEntry(sequence, event, event.estimatedBytes(dictionary));
                ring.add(entry);
                lastSequence.set(sequence);
                sequenced++;
                processedSources[event.source().ordinal()]++;
                entries.add(entry);
            }
            PollingEvidence cachedPolling = pollingEvidence;
            if (cachedPolling != null
                    && lastSequence.get() > cachedPolling.lastSequence()
                    && pollingClock.getAsLong() - cachedPolling.readAt() >= POLLING_REUSE_WINDOW_NANOS) {
                pollingEvidence = null;
            }
            List<JournalEntry> view = Collections.unmodifiableList(entries);
            for (JournalListener listener : listeners) {
                try {
                    listener.onEntries(view);
                } catch (RuntimeException ex) {
                    listenerFailures.increment();
                    if (listener instanceof JournalAggregates aggregates) {
                        aggregates.failedEntries(view);
                    }
                    log.log(Level.WARNING, "A runtime journal listener failed to process a batch of events", ex);
                }
            }
        } finally {
            if (sequenced < batch.size()) {
                unsequencedLoss = true;
            }
            processed.addAndGet(batch.size());
        }
    }

    private RuntimeEvent interned(RuntimeEvent event) {
        RuntimeEventPayload payload = event.payload();
        if (payload == null) {
            return event;
        }
        try {
            RuntimeEventPayload shared = payload.interned(dictionary);
            return shared == payload ? event : event.withPayload(shared);
        } catch (RuntimeException ex) {
            return event;
        }
    }

    /**
     * Waits until every event accepted before this call has been processed, or {@code timeout} passes.
     *
     * @return whether they all were
     */
    public boolean awaitDrained(Duration timeout) throws InterruptedException {
        long target = acceptedTotal.sum();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (processed.get() < target) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            Thread.sleep(2);
        }
        return true;
    }

    @Override
    public boolean records(JournalSource source) {
        return settings.records(source);
    }

    /**
     * Registers a listener for every batch accepted from now on; a closed journal rejects registration.
     * Registering the same aggregate listener again is a no-op, preserving its counts and completeness.
     */
    public void addListener(JournalListener listener) {
        Objects.requireNonNull(listener, "listener must not be null");
        if (closed.get()) {
            throw new IllegalStateException("The runtime journal is closed.");
        }
        if (listener instanceof JournalAggregates aggregates) {
            synchronized (processing) {
                if (listeners.contains(aggregates)) {
                    return;
                }
                aggregates.bind(this, processedSourceCounts());
                try {
                    registerListener(listener);
                } catch (RuntimeException ex) {
                    try {
                        aggregates.unbind(this);
                    } catch (RuntimeException cleanup) {
                        ex.addSuppressed(cleanup);
                    }
                    throw ex;
                }
            }
        } else {
            registerListener(listener);
        }
    }

    /**
     * Atomically copies the retained recording in sequence order and registers {@code listener} for subsequent
     * batches. No journal batch can be processed between those operations, so a new listener observes every retained
     * entry and every future accepted entry without a hand-off gap.
     *
     * @return the retained entries, oldest first
     * @throws IllegalStateException if the journal has already closed
     */
    public List<JournalEntry> snapshotAndSubscribe(JournalListener listener) {
        return Collections.unmodifiableList(snapshotAndSubscribe(listener, retained -> {}));
    }

    /** Installs the owned snapshot before the listener can receive a batch, clear, or close. The install does no I/O. */
    List<JournalEntry> snapshotAndSubscribe(JournalListener listener, Consumer<List<JournalEntry>> install) {
        Objects.requireNonNull(listener, "listener must not be null");
        synchronized (processing) {
            synchronized (lifecycle) {
                if (closed.get()) {
                    throw new IllegalStateException("The runtime journal is closed.");
                }
                List<JournalEntry> retained = ring.oldestFirst();
                install.accept(retained);
                listeners.add(listener);
                return retained;
            }
        }
    }

    private void registerListener(JournalListener listener) {
        synchronized (lifecycle) {
            if (closed.get()) {
                throw new IllegalStateException("The runtime journal is closed.");
            }
            listeners.add(listener);
        }
    }

    /** Whether this enabled journal is still open for new capture work. */
    public boolean isOpen() {
        return settings.enabled() && !closed.get();
    }

    /**
     * Commits a bounded state publication while the journal is still open, atomically with close admission.
     * The commit must perform no I/O, registration, cleanup, or other blocking work; any required application
     * lock must already be held. Capture setup and teardown belong outside this gate.
     *
     * @throws IllegalStateException when the journal closed or is disabled before the commit
     */
    public boolean commitWhileOpen(BooleanSupplier commit) {
        Objects.requireNonNull(commit, "commit must not be null");
        synchronized (lifecycle) {
            if (!isOpen()) {
                throw new IllegalStateException("The runtime journal is closed or disabled.");
            }
            return commit.getAsBoolean();
        }
    }

    public void removeListener(JournalListener listener) {
        listeners.remove(listener);
        if (listener instanceof JournalAggregates aggregates) {
            aggregates.unbind(this);
        }
    }

    /**
     * Calls {@code onChange} on the dispatcher after each batch of recorded events, so a view can refresh when the
     * journal records anything, whichever source it came from ({@code docs/PLAN-v2.md} §5.3). BootUI's own work is
     * never recorded, so a view's refresh never triggers another.
     *
     * @return the action that stops the calls
     */
    public Runnable subscribe(Runnable onChange) {
        JournalListener listener = entries -> {
            if (!entries.isEmpty()) {
                onChange.run();
            }
        };
        addListener(listener);
        return () -> removeListener(listener);
    }

    /** The retained events, newest first. */
    public List<JournalEntry> entries() {
        return ring.newestFirst();
    }

    /**
     * The retained events recorded after the event with sequence {@code sequence}, newest first: a reader that already
     * read up to it, as {@link #lastSequence()} before its read, copies only what is new.
     */
    public List<JournalEntry> entriesAfter(long sequence) {
        return ring.newestFirstAfter(sequence);
    }

    /** The stable id of {@code entry}: its run id and its sequence number. */
    public String eventId(JournalEntry entry) {
        return run.id() + "-" + entry.sequence();
    }

    /** The run's dictionary, which payloads intern repeated strings into. */
    public JournalDictionary dictionary() {
        return dictionary;
    }

    public RuntimeJournalSettings settings() {
        return settings;
    }

    public RunIdentity run() {
        return run;
    }

    /**
     * Whether a request recorded with {@code traceId} was evicted from the retained events, so a reader attributes no
     * AI call linked only by that trace ({@link AiCallOwners}): the evicted request may have made it.
     */
    public boolean evictedARequestOf(String traceId) {
        return evictedARequestOf(traceId, false);
    }

    boolean evictedARequestOf(String traceId, boolean currentArchive) {
        return ring.evictedARequestOf(traceId, currentArchive);
    }

    boolean lostArchiveTrace(String traceId) {
        return ring.lostArchiveTrace(traceId);
    }

    /**
     * The latest start, by the wall clock, of an event of a request, an execution, or a trace that the journal evicted,
     * could not fit, or cleared, or {@code null} while it lost none. A request or an execution that started then or
     * before may be missing some of its events, so a reader that judges what a unit did not do leaves it out; one that
     * started later is complete, since its events start no earlier than it does.
     */
    public Long lossHorizonMillis() {
        return lossHorizonMillis(false);
    }

    Long lossHorizonMillis(boolean recoveredOffload) {
        return ring.lossHorizonMillis(recoveredOffload);
    }

    Long explicitClearLossHorizon() {
        return ring.explicitClearLossHorizon();
    }

    /**
     * When the latest request whose HTTP event the journal evicted, could not fit, or cleared ended, by the wall clock,
     * or {@code null} while it lost none: an {@code ERROR} logged without a request id shortly after, as a container
     * logs a failure once the request's id is gone, may have been that request's.
     */
    public Long lostRequestEndMillis() {
        return lostRequestEndMillis(false);
    }

    Long lostRequestEndMillis(boolean recoveredOffload) {
        return ring.lostRequestEndMillis(recoveredOffload);
    }

    /**
     * Whether a request whose events the journal evicted, could not fit, or cleared ran on {@code thread}, as far as it
     * remembers the most recent {@value EvidenceRing#MAX_LOST_REQUEST_THREADS} such threads: only an error logged without
     * a request id on such a thread may have been that request's.
     */
    public boolean lostARequestOn(String thread) {
        return lostARequestOn(thread, false);
    }

    boolean lostARequestOn(String thread, boolean recoveredOffload) {
        return ring.lostARequestOn(thread, recoveredOffload);
    }

    public List<String> lostRequestTraces() {
        return ring.lostRequestTraces();
    }

    record DurableTraceSnapshot(
            JournalStatus status,
            DurableJournalRunMetadata.OffloadTraceLoss offloadTraceLoss,
            Long deferredSqlLossHorizonMillis) {}

    DurableTraceSnapshot durableTraceSnapshot(DurableJournalScope scope) {
        JournalStatus status;
        EvidenceRing.OffloadTraceSnapshot traceLoss;
        synchronized (processing) {
            // A checkpoint must not associate pre-Clear loss with the new recording's sequence window.
            status = status();
            traceLoss = ring.offloadTraceSnapshot();
        }
        return new DurableTraceSnapshot(status, traceLoss.fingerprint(scope), traceLoss.deferredSqlLossHorizonMillis());
    }

    public List<String> lostRequestThreads() {
        return ring.lostRequestThreads();
    }

    /**
     * The latest time an event of {@code source} was lost, by the wall clock: the latest start of one the journal
     * evicted, could not fit, or cleared, or the latest time it dropped one it was offered; {@code null} while it lost
     * none. A reader that judges that something did <em>not</em> happen after a time, as a caught exception that was
     * not logged, knows its evidence is complete only when this is earlier.
     */
    public Long lostMillis(JournalSource source) {
        return lostMillis(source, false);
    }

    Long lostMillis(JournalSource source, boolean recoveredOffload) {
        Long evicted = ring.lostMillis(source, recoveredOffload);
        long drop = droppedAt.get(source.ordinal());
        if (drop == 0L) {
            return evicted;
        }
        return evicted == null ? Long.valueOf(drop) : Long.valueOf(Math.max(evicted, drop));
    }

    /** Whether {@code listener} is told of each batch and of each clear. */
    boolean notifies(JournalListener listener) {
        return listeners.contains(listener);
    }

    @Override
    public String suspendId() {
        return "runtime-journal";
    }

    @Override
    public String suspendLabel() {
        return "Runtime journal recording";
    }

    /** Whether low-footprint mode paused recording. */
    @Override
    public boolean paused() {
        return paused;
    }

    /**
     * Stops recording events until {@link #resumeFromLowFootprint()}; the retained events stay until cleared. Events
     * offered meanwhile are refused without being counted as dropped, apart from {@link ControlMarkers}.
     */
    @Override
    public void suspendForLowFootprint() {
        synchronized (deferredLifecycle) {
            if (!paused) {
                paused = true;
                deferredGeneration++;
                pollingFootprintGeneration++;
            }
        }
    }

    /**
     * Records events again. Every source is marked as having lost events up to now, so a reader that judges what did
     * not happen knows its evidence has a gap.
     */
    @Override
    public void resumeFromLowFootprint() {
        synchronized (deferredLifecycle) {
            if (!paused) {
                return;
            }
            long now = System.currentTimeMillis();
            for (int source = 0; source < droppedAt.length(); source++) {
                droppedAt.set(source, now);
            }
            paused = false;
            deferredGeneration++;
            pollingFootprintGeneration++;
        }
    }

    /** The journal's recording, its GC listener, and its resource sampler, which low-footprint mode reports apart. */
    @Override
    public List<LowFootprintSuspendable> suspendableParts() {
        return List.of(this, new GcPart(), new SamplerPart());
    }

    private synchronized void suspendGc() {
        if (gcSource != null) {
            gcSource.close();
            gcSource = null;
            gcSuspended = true;
        }
    }

    private synchronized void resumeGc() {
        if (gcSuspended) {
            gcSuspended = false;
            if (!closed.get() && settings.records(JournalSource.GC)) {
                gcSource = GcEventSource.start(this);
            }
        }
    }

    private synchronized void suspendSampler() {
        if (resourceSampler != null) {
            resourceSampler.close();
            resourceSampler = null;
            samplerSuspended = true;
        }
    }

    private synchronized void resumeSampler() {
        if (samplerSuspended) {
            samplerSuspended = false;
            if (!closed.get() && resourceSettings != null && settings.records(JournalSource.RESOURCES)) {
                // A new sampler, so its first sweep takes a fresh baseline instead of one spanning the pause.
                resourceSampler = ResourceSampler.start(resourceSettings, resourceTrack, this::lastSequence);
            }
        }
    }

    private final class GcPart implements LowFootprintSuspendable {
        @Override
        public String suspendId() {
            return "gc-events";
        }

        @Override
        public String suspendLabel() {
            return "GC event listener";
        }

        @Override
        public void suspendForLowFootprint() {
            suspendGc();
        }

        @Override
        public void resumeFromLowFootprint() {
            resumeGc();
        }
    }

    private final class SamplerPart implements LowFootprintSuspendable {
        @Override
        public String suspendId() {
            return "resource-sampler";
        }

        @Override
        public String suspendLabel() {
            return "Resource sampler";
        }

        @Override
        public void suspendForLowFootprint() {
            suspendSampler();
        }

        @Override
        public void resumeFromLowFootprint() {
            resumeSampler();
        }
    }

    @Override
    public String offloadId() {
        return "runtime-journal";
    }

    @Override
    public String offloadLabel() {
        return "Runtime journal events";
    }

    /**
     * Drops the hot recording for <b>Free BootUI memory</b> and counts the retained and still-queued events it
     * discarded. Recording settings, durable history, and work already submitted to the durable writer are kept.
     */
    @Override
    public long offloadRetainedData() {
        return clearAndCount(true);
    }

    /**
     * Drops every retained event and every event still queued: the confirmation-gated <b>Clear recording</b> action.
     * Counts since startup are kept, the run's dictionary is emptied once the ring is, the statements derived from the
     * dropped events are forgotten, and every listener is told ({@link JournalListener#onClear}) to forget what it keeps
     * about them; the aggregates are theirs to clear.
     * It waits for a batch being processed, so no event recorded before the clear is processed after it.
     */
    public void clear() {
        clearAndCount(false);
    }

    /**
     * Compacts acknowledged evidence from memory, preserving a recent hot tail and all currently open units of work.
     * This is deliberately separate from {@link #clear()}: it does not clear aggregates or listeners, counts neither
     * eviction nor loss, and never reports the compacted entries as missing to completeness checks.
     *
     * @param sequence greatest original journal sequence acknowledged by a durable backend
     * @param keepNewest newest retained entries to leave hot regardless of acknowledgement
     * @return the number of entries removed from the in-memory ring
     */
    public int offloadDurableThrough(long sequence, int keepNewest) {
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must not be negative");
        }
        if (keepNewest < 0) {
            throw new IllegalArgumentException("keepNewest must not be negative");
        }
        synchronized (processing) {
            long acknowledged = Math.min(sequence, lastSequence.get());
            synchronized (offloadState) {
                int removed = ring.offloadDurableThrough(acknowledged, keepNewest);
                if (removed > 0) {
                    pollingEvidence = null;
                }
                offloadedEvents += removed;
                durableOffloadedThrough = Math.max(durableOffloadedThrough, acknowledged);
                return removed;
            }
        }
    }

    boolean durableCaptureLost(JournalEntry entry) {
        return ring.durableCaptureLost(entry);
    }

    long currentWriterLosses() {
        return ring.writerLosses();
    }

    long compactedEventCount() {
        return offloadedEvents;
    }

    /** An admission in the current recording was lost before it received a sequence the archive can account for. */
    boolean hasUnsequencedLoss() {
        return unsequencedLoss || ring.hasDeferredSqlLoss();
    }

    private void finishDiscarded(int count, boolean evidenceLost) {
        if (count > 0) {
            if (evidenceLost) {
                unsequencedLoss = true;
            }
            processed.addAndGet(count);
        }
    }

    /** Clears the hot recording and notifies listeners, counting retained and queued events under the same lock. */
    private long clearAndCount(boolean memoryOffload) {
        synchronized (processing) {
            clearBoundary = new ClearBoundary(
                    clearsCompleted + 1,
                    Math.max(System.currentTimeMillis(), clearBoundary.epochMillis()),
                    perSource(dropped));
            pollingEvidence = null;
            try {
                if (!memoryOffload) {
                    unsequencedLoss = false;
                }
                Object recording = memoryOffload ? ring.recording() : ring.beginRecording(lastSequence.get());
                JournalQueue detached = admission;
                int queued = 0;
                int discarded = 0;
                // A closed journal's queue stays: compare-and-set, since a close with a stuck dispatcher installs it
                // without holding processing.
                if (!detached.refusing() && ADMISSION.compareAndSet(this, detached, newQueue(recording))) {
                    // Offers already admitted to the old queue are cleared with it; any later offer finds it detached
                    // and goes to the replacement. Detaching also wakes a dispatcher waiting on it.
                    JournalQueue.Detached cleared = detached.detach();
                    queued = cleared.count();
                    discarded = cleared.discardedCount();
                    // Outside the queue's lock: their requests and executions lost them to the clear.
                    cleared.forEach(memoryOffload ? ring::lostBeforeOffload : ring::lostBeforeClear);
                }
                if (beforeQueueDrain != null) {
                    beforeQueueDrain.accept(queued);
                }
                finishDiscarded(discarded, memoryOffload);
                long dropped = ring.counts().retained() + queued;
                ring.clear(memoryOffload);
                dictionary.clear();
                SqlShapes.clear();
                Arrays.fill(processedSources, 0);
                for (JournalListener listener : listeners) {
                    try {
                        if (memoryOffload) {
                            listener.onMemoryOffload();
                        } else {
                            listener.onClear();
                        }
                    } catch (RuntimeException ex) {
                        listenerFailures.increment();
                        if (listener instanceof JournalAggregates aggregates) {
                            aggregates.unbind(this);
                        }
                        log.log(Level.WARNING, "A listener of BootUI's runtime journal failed to clear its state", ex);
                    }
                }
                return dropped;
            } finally {
                clearsCompleted++;
            }
        }
    }

    public JournalStatus status() {
        return status(lastSequence.get(), ring.counts());
    }

    private JournalStatus status(long lastProcessedSequence, EvidenceRing.Counts counts) {
        long clearsDone = clearsCompleted;
        JournalQueue current = admission;
        return new JournalStatus(
                settings.enabled(),
                RunIdentity.instanceId(),
                run.id(),
                lastProcessedSequence,
                counts.retained(),
                counts.retainedBytes(),
                dictionary.size(),
                dictionary.bytes(),
                settings.maxEvents(),
                settings.maxBytes(),
                counts.reserved(),
                counts.reservedCapacity(),
                counts.evictedByCount(),
                counts.evictedByBytes(),
                counts.lastBound() == null ? null : counts.lastBound().name(),
                counts.oldestRetainedEpochMillis(),
                current.size(),
                settings.enabled() ? settings.queueCapacity() : 0,
                perSource(accepted),
                perSource(dropped),
                listenerFailures.sum(),
                clearsDone,
                offloadedEvents,
                durableOffloadedThrough,
                requestSampler.active(),
                settings.enabled() && settings.sampling().enabled()
                        ? settings.sampling().thresholdPerSecond()
                        : 0,
                requestSampler.sampledRequests(),
                requestSampler.unsampledRequests());
    }

    HotEvidence hotEvidence() {
        synchronized (offloadState) {
            long sequenceBefore = lastSequence.get();
            EvidenceRing.Snapshot retained = ring.snapshot();
            Runnable hook = afterRingSnapshot;
            if (hook != null) {
                hook.run();
            }
            long newest = retained.entries().isEmpty()
                    ? sequenceBefore
                    : Math.max(sequenceBefore, retained.entries().get(0).sequence());
            return new HotEvidence(status(newest, retained.counts()), retained.entries());
        }
    }

    HotEvidence hotEvidenceForPolling(boolean allowRecent) {
        synchronized (offloadState) {
            long now = pollingClock.getAsLong();
            PollingBoundary boundary = pollingBoundary();
            JournalStatus status = status();
            PollingEvidence previous = pollingEvidence;
            HotEvidence priorEvidence =
                    previous == null ? null : previous.evidence().get();
            if (previous != null && priorEvidence == null) {
                pollingEvidence = null;
            } else if (priorEvidence != null && boundary.clears() >= 0 && boundary.equals(previous.boundary())) {
                JournalStatus prior = priorEvidence.status();
                long advanced = status.lastSequence() - prior.lastSequence();
                boolean exact = advanced == 0
                        && status.retainedEvents() == prior.retainedEvents()
                        && status.evictedByCount() == prior.evictedByCount()
                        && status.evictedByBytes() == prior.evictedByBytes()
                        && status.unsampledRequests() == prior.unsampledRequests();
                boolean recent = allowRecent && advanced >= 128 && now - previous.readAt() < POLLING_REUSE_WINDOW_NANOS;
                if ((exact || recent) && status.dropped().equals(prior.dropped())) {
                    return priorEvidence;
                }
                if (advanced > 0 && now - previous.readAt() >= POLLING_REUSE_WINDOW_NANOS) {
                    pollingEvidence = null;
                }
            }
            HotEvidence evidence = hotEvidence();
            PollingBoundary currentBoundary = pollingBoundary();
            if (currentBoundary.clears() >= 0 && boundary.sameRecording(currentBoundary)) {
                pollingEvidence = new PollingEvidence(
                        currentBoundary, evidence.status().lastSequence(), new SoftReference<>(evidence), now);
            }
            return evidence;
        }
    }

    private record PollingEvidence(
            PollingBoundary boundary, long lastSequence, SoftReference<HotEvidence> evidence, long readAt) {}

    record HotEvidence(JournalStatus status, List<JournalEntry> entries) {}

    private JournalQueue newQueue(Object recording) {
        return new JournalQueue(
                settings.enabled() ? settings.queueCapacity() : 1,
                routineQueueLimit,
                beforeQueueOffer,
                this::countAccepted,
                recording);
    }

    /**
     * Ends the run: stops the dispatcher, processes the events still queued on the calling thread, and tells every
     * listener the run ended, so the run summary counts the run's last events. Only the first call does anything.
     */
    @Override
    public void close() {
        synchronized (lifecycle) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            running = false;
        }
        synchronized (this) {
            if (gcSource != null) {
                gcSource.close();
            }
            if (resourceSampler != null) {
                resourceSampler.close();
            }
        }
        if (dispatcher != null) {
            dispatcher.interrupt();
            try {
                dispatcher.join(TimeUnit.SECONDS.toMillis(2));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        if (dispatcher != null && dispatcher.isAlive()) {
            // A dispatcher stuck past the join still processes its batch, but its listeners are not told the run
            // ended. Without waiting for processing, which it holds: later offers are refused and counted as dropped,
            // and the events still queued are dropped with their frames, counted as processed as a clear counts them.
            JournalQueue last = (JournalQueue) ADMISSION.getAndSet(this, JournalQueue.closed());
            JournalQueue.Detached discarded = last.detach();
            // Counted as processed, not dropped, so no check is made partial by them: their work lost them instead.
            discarded.forEach(ring::lost);
            finishDiscarded(discarded.discardedCount(), true);
            return;
        }
        if (settings.enabled()) {
            synchronized (processing) {
                // Later offers are refused and counted as dropped; those already admitted are processed now.
                JournalQueue last = (JournalQueue) ADMISSION.getAndSet(this, JournalQueue.closed());
                last.seal();
                drain(last);
            }
            for (JournalListener listener : listeners) {
                try {
                    listener.onClose();
                } catch (Throwable ex) {
                    listenerFailures.increment();
                    log.log(Level.WARNING, "A listener of BootUI's runtime journal failed when the run ended", ex);
                }
            }
        }
        // After the run's last events are processed, so the next run starts with its own statements
        // (docs/PLAN-v2.md §5.4).
        SqlShapes.clear();
    }

    private static LongAdder[] adders() {
        LongAdder[] adders = new LongAdder[JournalSource.values().length];
        for (int i = 0; i < adders.length; i++) {
            adders[i] = new LongAdder();
        }
        return adders;
    }

    private static Map<JournalSource, Long> perSource(LongAdder[] adders) {
        Map<JournalSource, Long> counts = new EnumMap<>(JournalSource.class);
        for (JournalSource source : JournalSource.values()) {
            long count = adders[source.ordinal()].sum();
            if (count > 0) {
                counts.put(source, count);
            }
        }
        return counts;
    }
}
