package io.github.jdubois.bootui.engine.resources;

import io.github.jdubois.bootui.engine.support.BootUiThreads;
import io.github.jdubois.bootui.engine.support.StackFramePrefixes;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * §5.11's opt-in JFR attribution ({@code docs/PLAN-v2.md}, D17): a <b>Profile resources</b> session that the developer
 * starts, bounded by {@code bootui.resources.jfr.max-duration}. While it runs, each request segment is a {@code
 * bootui.ExecutionSegment} event, and JFR samples CPU and allocation; when it ends, each sample is joined to the segment
 * open on its thread at its time, in JFR's own clock, virtual threads included. It never starts on its own or on page
 * load.
 *
 * <p>{@code jdk.CPUTimeSample} is used where it works, on Linux with JDK 25 and later; elsewhere {@code
 * jdk.ExecutionSample}. CPU is reported as samples, never as a measured time. Only one session runs at a time in the
 * JVM, and every JFR class is reached through a guarded nested class, so a runtime without JFR reports it unavailable.</p>
 */
public final class JfrProfiler {

    /** The segment event's name. */
    public static final String SEGMENT_EVENT = "bootui.ExecutionSegment";

    /** The CPU sampler JFR uses where {@code jdk.CPUTimeSample} does not work. */
    public static final String EXECUTION_SAMPLER = "jdk.ExecutionSample";

    /** The CPU-time sampler of JDK 25 and later, on Linux. */
    public static final String CPU_TIME_SAMPLER = "jdk.CPUTimeSample";

    /** The virtual-thread carrier-pinning event of JDK 21 and later. */
    public static final String VIRTUAL_THREAD_PINNED_EVENT = "jdk.VirtualThreadPinned";

    /** How often JFR samples running threads, or each thread's CPU time. */
    static final Duration SAMPLE_PERIOD = Duration.ofMillis(10);

    /** The shortest virtual-thread pin recorded during a session (JFR's default is 20 ms). */
    static final Duration PINNED_THRESHOLD = Duration.ofMillis(1);

    /** The most requests one session attributes samples to. */
    static final int MAX_REQUESTS = 10_000;

    /** The most distinct frames kept for one request. */
    static final int MAX_FRAMES_PER_REQUEST = 64;

    /** How long {@link #stop()} waits for the session's analysis. */
    static final Duration STOP_WAIT = Duration.ofSeconds(30);

    private static final Logger log = Logger.getLogger(JfrProfiler.class.getName());
    private static final JfrProfiler SHARED = new JfrProfiler(StackFramePrefixes::isFrameworkClass);

    private final Predicate<String> framework;

    private State state = State.IDLE;
    private String reason;
    private String sampler;
    private boolean virtualThreadPinningSupported;
    private Instant startedAt;
    private Instant endsAt;
    private Instant finishedAt;
    private Analysis analysis;
    private long sequence;
    private long completedSequence;
    private String owner;
    private String pendingOwner;
    private WeakReference<Consumer<Snapshot>> completionHook;
    private WeakReference<Consumer<Snapshot>> pendingCompletionHook;
    private boolean otherRecording;
    private Object recording;
    private Path file;
    private Thread finisher;
    private boolean stopRequested;

    JfrProfiler(Predicate<String> framework) {
        this.framework = framework;
    }

    /** The JVM's profiler: segments are JVM-wide, so one session runs at a time. */
    public static JfrProfiler shared() {
        return SHARED;
    }

    /** Why this runtime cannot profile, or {@code null} when it can. */
    public static String unavailableReason() {
        try {
            return Jfr.unavailableReason();
        } catch (RuntimeException | LinkageError ex) {
            return "This runtime does not include JDK Flight Recorder (the jdk.jfr module).";
        }
    }

    /** Whether this runtime supports {@link #VIRTUAL_THREAD_PINNED_EVENT} in JFR. */
    public static boolean virtualThreadPinningSupported() {
        try {
            return Jfr.virtualThreadPinningSupported();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** The session's state, and the last session's results once it completed. */
    public synchronized Snapshot snapshot() {
        if (state == State.IDLE || state == State.UNAVAILABLE) {
            String unavailable = unavailableReason();
            if (unavailable != null) {
                return new Snapshot(
                        State.UNAVAILABLE, unavailable, null, false, null, null, null, Analysis.EMPTY, false, 0L, null);
            }
        }
        boolean pinningSupported =
                state == State.IDLE ? virtualThreadPinningSupported() : virtualThreadPinningSupported;
        return new Snapshot(
                state,
                reason,
                sampler,
                pinningSupported,
                startedAt,
                endsAt,
                finishedAt,
                analysis == null ? Analysis.EMPTY : analysis,
                otherRecording,
                sequence,
                owner);
    }

    /**
     * Associates the next started session with {@code applicationOwner} and a weakly-held completion listener so the
     * starting application maps request ids to routes immediately when the session finishes without retaining its
     * context across reloads. Ignored while a session is already running.
     */
    public synchronized void prepareNextSession(String applicationOwner, Consumer<Snapshot> onCompleted) {
        if (state == State.RUNNING) {
            return;
        }
        this.pendingOwner = applicationOwner;
        this.pendingCompletionHook = onCompleted == null ? null : new WeakReference<>(onCompleted);
    }

    /**
     * Starts a session of {@code duration}, which ends on its own then. Does nothing while one runs, and returns the
     * snapshot either way; a runtime without JFR returns {@link State#UNAVAILABLE}.
     */
    public synchronized Snapshot start(Duration duration) {
        if (state == State.RUNNING) {
            return snapshot();
        }
        String unavailable = unavailableReason();
        if (unavailable != null) {
            return snapshot();
        }
        Path destination = null;
        try {
            destination = Files.createTempFile("bootui-profile-", ".jfr");
            boolean cpuTime = Jfr.cpuTimeSampler();
            boolean pinning = Jfr.virtualThreadPinningEventRegistered();
            recording = Jfr.start(destination, cpuTime, pinning);
            JfrSegments.activate(true);
            file = destination;
            sampler = cpuTime ? CPU_TIME_SAMPLER : EXECUTION_SAMPLER;
            virtualThreadPinningSupported = pinning;
            otherRecording = Jfr.otherRecordings(recording);
            owner = pendingOwner;
            completionHook = pendingCompletionHook;
            pendingOwner = null;
            pendingCompletionHook = null;
            startedAt = Instant.now();
            endsAt = startedAt.plus(duration);
            finishedAt = null;
            analysis = null;
            reason = null;
            stopRequested = false;
            state = State.RUNNING;
            // The shared profiler outlives a restart; its finisher keeps nothing of the run that started it.
            finisher = BootUiThreads.newDaemonThread(
                    "bootui-profile-resources", this::finishWhenDue, BootUiThreads.ENGINE_LOADER);
            finisher.start();
        } catch (IOException | RuntimeException | LinkageError ex) {
            JfrSegments.activate(false);
            closeQuietly();
            deleteQuietly(destination);
            pendingOwner = null;
            pendingCompletionHook = null;
            virtualThreadPinningSupported = false;
            state = State.FAILED;
            reason = "JDK Flight Recorder could not start: " + ex.getMessage();
            log.log(Level.FINE, "BootUI could not start a Profile resources session", ex);
        }
        return snapshot();
    }

    /** Ends the running session now and returns its results, once analysed; does nothing when none runs. */
    public Snapshot stop() {
        Thread running;
        synchronized (this) {
            if (state != State.RUNNING) {
                return snapshot();
            }
            stopRequested = true;
            notifyAll();
            running = finisher;
        }
        try {
            running.join(STOP_WAIT.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return snapshot();
    }

    private void finishWhenDue() {
        Object stopped;
        Path recorded;
        synchronized (this) {
            try {
                long wait;
                while (!stopRequested
                        && (wait = Duration.between(Instant.now(), endsAt).toMillis()) > 0) {
                    wait(wait);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            JfrSegments.activate(false);
            stopped = recording;
            recorded = file;
            recording = null;
            file = null;
        }
        Analysis result = null;
        String failure = null;
        try {
            Jfr.stop(stopped);
            result = Jfr.analyze(recorded, framework);
        } catch (IOException | RuntimeException | LinkageError ex) {
            failure = "The recording could not be read: " + ex.getMessage();
            log.log(Level.FINE, "BootUI could not analyse a Profile resources session", ex);
        } finally {
            deleteQuietly(recorded);
        }
        Consumer<Snapshot> hook = null;
        Snapshot completedSnapshot = null;
        synchronized (this) {
            finishedAt = Instant.now();
            analysis = result;
            state = result == null ? State.FAILED : State.COMPLETED;
            reason = failure;
            finisher = null;
            if (result != null) {
                sequence = ++completedSequence;
                hook = completionHook == null ? null : completionHook.get();
                completedSnapshot = snapshot();
            }
            completionHook = null;
        }
        if (hook != null && completedSnapshot != null) {
            try {
                hook.accept(completedSnapshot);
            } catch (RuntimeException ex) {
                log.log(Level.FINE, "BootUI could not run JFR completion hook", ex);
            }
        }
    }

    private void closeQuietly() {
        if (recording != null) {
            try {
                Jfr.stop(recording);
            } catch (RuntimeException | LinkageError ex) {
                // Already stopped.
            }
            recording = null;
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ex) {
                // A temporary file left behind is removed with the temporary directory.
            }
        }
    }

    /** Joins one recording's samples to its segments; for tests, with a recording made outside a session. */
    static Analysis analyze(Path recording, Predicate<String> framework) throws IOException {
        return Jfr.analyze(recording, framework);
    }

    /** Where a session stands. */
    public enum State {
        /** No session ran since the application started. */
        IDLE,
        /** A session records now. */
        RUNNING,
        /** The last session ended and its samples were joined. */
        COMPLETED,
        /** The last session could not start or be read. */
        FAILED,
        /** This runtime has no JFR. */
        UNAVAILABLE
    }

    /**
     * A session's state and the last results.
     *
     * @param sampler the CPU sampler that ran, {@link #CPU_TIME_SAMPLER} or {@link #EXECUTION_SAMPLER}
     * @param virtualThreadPinningSupported whether {@link #VIRTUAL_THREAD_PINNED_EVENT} is supported in this runtime
     * @param otherRecording whether another JFR recording ran at the start, which may have raised the sampling rate
     * @param sequence monotonic sequence of the latest completed session, or {@code 0} before any completed
     * @param owner application key that started the session, or {@code null}
     */
    public record Snapshot(
            State state,
            String reason,
            String sampler,
            boolean virtualThreadPinningSupported,
            Instant startedAt,
            Instant endsAt,
            Instant finishedAt,
            Analysis analysis,
            boolean otherRecording,
            long sequence,
            String owner) {

        public Snapshot(
                State state,
                String reason,
                String sampler,
                boolean virtualThreadPinningSupported,
                Instant startedAt,
                Instant endsAt,
                Instant finishedAt,
                Analysis analysis,
                boolean otherRecording) {
            this(
                    state,
                    reason,
                    sampler,
                    virtualThreadPinningSupported,
                    startedAt,
                    endsAt,
                    finishedAt,
                    analysis,
                    otherRecording,
                    0L,
                    null);
        }
    }

    /**
     * One session's samples joined to requests.
     *
     * @param cpuSamples every CPU sample of the session
     * @param outsideSamples CPU samples taken while no request segment was open on their thread
     * @param pinnedEvents every {@link #VIRTUAL_THREAD_PINNED_EVENT} recorded during the session
     * @param outsidePinnedEvents pinning events whose virtual thread had no overlapping request segment
     * @param pinnedDurationMicros total duration, in microseconds, of all recorded pinning events
     * @param requests each request's samples, by request id
     * @param requestsTruncated whether requests beyond {@link #MAX_REQUESTS} were left out
     */
    public record Analysis(
            long cpuSamples,
            long outsideSamples,
            long pinnedEvents,
            long outsidePinnedEvents,
            long pinnedDurationMicros,
            Map<String, RequestSamples> requests,
            boolean requestsTruncated) {

        static final Analysis EMPTY = new Analysis(0, 0, 0, 0, 0, Map.of(), false);

        public Analysis {
            requests = Collections.unmodifiableMap(new LinkedHashMap<>(requests));
        }
    }

    /**
     * One request's samples.
     *
     * @param cpuSamples CPU samples taken while one of its segments was open on the sampled thread
     * @param allocatedBytes the allocation samples' weights, JFR's estimate of the bytes it allocated
     * @param virtualThread whether any sample was taken on a virtual thread
     * @param frames each sample's first application frame, or its top frame when it has none, with its count
     * @param pinnedEvents {@link #VIRTUAL_THREAD_PINNED_EVENT} events overlapping one of the request's segments
     * @param pinnedDurationMicros total duration, in microseconds, of the request's pinned events
     * @param pinnedFrames each pinned event's first application frame, or its top frame when it has none, with its
     *     count
     */
    public record RequestSamples(
            long cpuSamples,
            long allocatedBytes,
            boolean virtualThread,
            Map<String, Long> frames,
            long pinnedEvents,
            long pinnedDurationMicros,
            Map<String, Long> pinnedFrames) {

        public RequestSamples {
            frames = Collections.unmodifiableMap(new LinkedHashMap<>(frames));
            pinnedFrames = Collections.unmodifiableMap(new LinkedHashMap<>(pinnedFrames));
        }
    }

    /** The only class that names {@code jdk.jfr}, loaded on the first use. */
    static final class Jfr {

        private static final Method IS_VIRTUAL = isVirtual();

        static String unavailableReason() {
            return jdk.jfr.FlightRecorder.isAvailable() ? null : "JDK Flight Recorder is not available in this JVM.";
        }

        static boolean cpuTimeSampler() {
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux")) {
                return false;
            }
            return hasEventType(jdk.jfr.FlightRecorder.getFlightRecorder().getEventTypes(), CPU_TIME_SAMPLER);
        }

        static boolean virtualThreadPinningSupported() {
            if (!jdk.jfr.FlightRecorder.isAvailable()) {
                return false;
            }
            if (!jdk.jfr.FlightRecorder.isInitialized()) {
                return Runtime.version().feature() >= 21;
            }
            return virtualThreadPinningEventRegistered();
        }

        static boolean virtualThreadPinningEventRegistered() {
            return hasEventType(
                    jdk.jfr.FlightRecorder.getFlightRecorder().getEventTypes(), VIRTUAL_THREAD_PINNED_EVENT);
        }

        static boolean hasEventType(Iterable<jdk.jfr.EventType> types, String name) {
            for (jdk.jfr.EventType type : types) {
                if (name.equals(type.getName())) {
                    return true;
                }
            }
            return false;
        }

        static Object start(Path destination, boolean cpuTime, boolean virtualThreadPinning) throws IOException {
            jdk.jfr.FlightRecorder.register(ExecutionSegmentEvent.class);
            jdk.jfr.Recording recording = new jdk.jfr.Recording();
            recording.setName("BootUI Profile resources");
            recording.enable(SEGMENT_EVENT).withThreshold(Duration.ZERO);
            if (cpuTime) {
                recording.enable(CPU_TIME_SAMPLER).with("throttle", SAMPLE_PERIOD.toMillis() + "ms");
            } else {
                recording.enable(EXECUTION_SAMPLER).withPeriod(SAMPLE_PERIOD);
            }
            recording.enable("jdk.ObjectAllocationSample").with("throttle", "150/s");
            if (virtualThreadPinning) {
                recording
                        .enable(VIRTUAL_THREAD_PINNED_EVENT)
                        .withThreshold(PINNED_THRESHOLD)
                        .withStackTrace();
            }
            recording.setToDisk(true);
            recording.setDestination(destination);
            recording.start();
            return recording;
        }

        static boolean otherRecordings(Object own) {
            for (jdk.jfr.Recording other :
                    jdk.jfr.FlightRecorder.getFlightRecorder().getRecordings()) {
                if (other != own && other.getState() == jdk.jfr.RecordingState.RUNNING) {
                    return true;
                }
            }
            return false;
        }

        static void stop(Object recording) {
            if (recording == null) {
                return;
            }
            jdk.jfr.Recording jfr = (jdk.jfr.Recording) recording;
            try {
                if (jfr.getState() == jdk.jfr.RecordingState.RUNNING) {
                    jfr.stop();
                }
            } finally {
                jfr.close();
            }
        }

        static Analysis analyze(Path file, Predicate<String> framework) throws IOException {
            Map<Long, List<Segment>> segments = new HashMap<>();
            try (jdk.jfr.consumer.RecordingFile in = new jdk.jfr.consumer.RecordingFile(file)) {
                while (in.hasMoreEvents()) {
                    jdk.jfr.consumer.RecordedEvent event = in.readEvent();
                    if (!SEGMENT_EVENT.equals(event.getEventType().getName())) {
                        continue;
                    }
                    jdk.jfr.consumer.RecordedThread thread = event.getThread();
                    String requestId = event.getString("requestId");
                    long owner = event.hasField("segmentThreadId") ? event.getLong("segmentThreadId") : 0;
                    if (owner <= 0 && thread != null) {
                        owner = thread.getJavaThreadId();
                    }
                    if (owner > 0 && requestId != null) {
                        segments.computeIfAbsent(owner, id -> new ArrayList<>())
                                .add(new Segment(nanos(event.getStartTime()), nanos(event.getEndTime()), requestId));
                    }
                }
            }
            segments.values().forEach(list -> list.sort(Comparator.comparingLong(Segment::start)));
            long cpuSamples = 0;
            long outside = 0;
            long pinnedEvents = 0;
            long outsidePinned = 0;
            long pinnedDurationMicros = 0;
            boolean truncated = false;
            Map<String, Samples> requests = new LinkedHashMap<>();
            try (jdk.jfr.consumer.RecordingFile in = new jdk.jfr.consumer.RecordingFile(file)) {
                while (in.hasMoreEvents()) {
                    jdk.jfr.consumer.RecordedEvent event = in.readEvent();
                    String name = event.getEventType().getName();
                    boolean cpu = EXECUTION_SAMPLER.equals(name) || CPU_TIME_SAMPLER.equals(name);
                    boolean allocation = "jdk.ObjectAllocationSample".equals(name);
                    boolean pinned = VIRTUAL_THREAD_PINNED_EVENT.equals(name);
                    if (!cpu && !allocation && !pinned) {
                        continue;
                    }
                    if (cpu && event.hasField("failed") && event.getBoolean("failed")) {
                        continue;
                    }
                    jdk.jfr.consumer.RecordedThread thread = !pinned && event.hasField("sampledThread")
                            ? event.getThread("sampledThread")
                            : event.getThread();
                    if (thread == null) {
                        continue;
                    }
                    long startNanos = nanos(event.getStartTime());
                    long endNanos = pinned ? Math.max(startNanos, nanos(event.getEndTime())) : startNanos;
                    long eventPinnedMicros = pinned ? Math.max(0L, (endNanos - startNanos) / 1_000L) : 0L;
                    if (cpu) {
                        cpuSamples++;
                    } else if (pinned) {
                        pinnedEvents++;
                        pinnedDurationMicros += eventPinnedMicros;
                    }
                    String owner = pinned
                            ? ownerOverlapping(segments.get(thread.getJavaThreadId()), startNanos, endNanos)
                            : owner(segments.get(thread.getJavaThreadId()), startNanos);
                    if (owner == null) {
                        if (cpu) {
                            outside++;
                        } else if (pinned) {
                            outsidePinned++;
                        }
                        continue;
                    }
                    Samples samples = requests.get(owner);
                    if (samples == null) {
                        if (requests.size() >= MAX_REQUESTS) {
                            truncated = true;
                            continue;
                        }
                        samples = new Samples();
                        requests.put(owner, samples);
                    }
                    samples.virtualThread |= pinned || virtual(thread);
                    if (cpu) {
                        samples.cpuSamples++;
                        String frame = frame(event.getStackTrace(), framework);
                        if (frame != null
                                && (samples.frames.containsKey(frame)
                                        || samples.frames.size() < MAX_FRAMES_PER_REQUEST)) {
                            samples.frames.merge(frame, 1L, Long::sum);
                        }
                    } else if (pinned) {
                        samples.pinnedEvents++;
                        samples.pinnedDurationMicros += eventPinnedMicros;
                        String frame = frame(event.getStackTrace(), framework);
                        if (frame != null
                                && (samples.pinnedFrames.containsKey(frame)
                                        || samples.pinnedFrames.size() < MAX_FRAMES_PER_REQUEST)) {
                            samples.pinnedFrames.merge(frame, 1L, Long::sum);
                        }
                    } else {
                        samples.allocatedBytes += Math.max(0, event.getLong("weight"));
                    }
                }
            }
            Map<String, RequestSamples> joined = new LinkedHashMap<>();
            requests.forEach((id, samples) -> joined.put(
                    id,
                    new RequestSamples(
                            samples.cpuSamples,
                            samples.allocatedBytes,
                            samples.virtualThread,
                            samples.frames,
                            samples.pinnedEvents,
                            samples.pinnedDurationMicros,
                            samples.pinnedFrames)));
            return new Analysis(
                    cpuSamples, outside, pinnedEvents, outsidePinned, pinnedDurationMicros, joined, truncated);
        }

        /** The request whose segment was open on the thread at {@code time}, or {@code null}. */
        private static String owner(List<Segment> segments, long time) {
            if (segments == null) {
                return null;
            }
            int low = 0;
            int high = segments.size() - 1;
            int found = -1;
            while (low <= high) {
                int middle = (low + high) >>> 1;
                if (segments.get(middle).start() <= time) {
                    found = middle;
                    low = middle + 1;
                } else {
                    high = middle - 1;
                }
            }
            return found >= 0 && segments.get(found).end() >= time
                    ? segments.get(found).requestId()
                    : null;
        }

        /**
         * The request whose segment overlapped {@code [eventStart, eventEnd]} on the thread
         * ({@code eventEnd >= segment.start && eventStart <= segment.end}), or {@code null}.
         */
        private static String ownerOverlapping(List<Segment> segments, long eventStart, long eventEnd) {
            return JfrProfiler.ownerOverlapping(segments, eventStart, eventEnd);
        }

        private static String frame(jdk.jfr.consumer.RecordedStackTrace stack, Predicate<String> framework) {
            if (stack == null) {
                return null;
            }
            String top = null;
            for (jdk.jfr.consumer.RecordedFrame frame : stack.getFrames()) {
                if (!frame.isJavaFrame() || frame.getMethod() == null) {
                    continue;
                }
                String type = frame.getMethod().getType().getName();
                String label = type + "." + frame.getMethod().getName()
                        + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : "");
                if (top == null) {
                    top = label;
                }
                if (!framework.test(type)) {
                    return label;
                }
            }
            return top;
        }

        private static boolean virtual(jdk.jfr.consumer.RecordedThread thread) {
            try {
                return IS_VIRTUAL != null && Boolean.TRUE.equals(IS_VIRTUAL.invoke(thread));
            } catch (ReflectiveOperationException | RuntimeException ex) {
                return false;
            }
        }

        private static Method isVirtual() {
            try {
                // RecordedThread.isVirtual() is JDK 21+; the baseline is 17.
                return jdk.jfr.consumer.RecordedThread.class.getMethod("isVirtual");
            } catch (NoSuchMethodException ex) {
                return null;
            }
        }

        private static long nanos(Instant instant) {
            return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
        }
    }

    /**
     * The request whose segment overlapped {@code [eventStart, eventEnd]} on the thread
     * ({@code eventEnd >= segment.start && eventStart <= segment.end}), or {@code null}.
     */
    static String ownerOverlapping(List<Segment> segments, long eventStart, long eventEnd) {
        if (segments == null || segments.isEmpty()) {
            return null;
        }
        long end = Math.max(eventStart, eventEnd);
        int low = 0;
        int high = segments.size() - 1;
        int found = -1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (segments.get(middle).start() <= eventStart) {
                found = middle;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        if (found >= 0) {
            Segment segment = segments.get(found);
            if (end >= segment.start() && eventStart <= segment.end()) {
                return segment.requestId();
            }
        }
        for (int i = found + 1; i < segments.size(); i++) {
            Segment segment = segments.get(i);
            if (segment.start() > end) {
                break;
            }
            if (end >= segment.start() && eventStart <= segment.end()) {
                return segment.requestId();
            }
        }
        return null;
    }

    record Segment(long start, long end, String requestId) {}

    private static final class Samples {

        private long cpuSamples;
        private long allocatedBytes;
        private boolean virtualThread;
        private final Map<String, Long> frames = new LinkedHashMap<>();
        private long pinnedEvents;
        private long pinnedDurationMicros;
        private final Map<String, Long> pinnedFrames = new LinkedHashMap<>();
    }
}
