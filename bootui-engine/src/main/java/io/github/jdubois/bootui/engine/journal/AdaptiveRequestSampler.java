package io.github.jdubois.bootui.engine.journal;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

/**
 * Lock-free, zero-allocation rate-adaptive whole-request sampler ({@code #1876}).
 *
 * <p>Arrival rate is tracked across {@value #SUB_WINDOWS} rolling {@code 250 ms} sub-windows packed as
 * {@code (windowId << 24) | count} in a fixed {@link AtomicLongArray}. As long as the rolling 1-second arrival count
 * stays at or below {@link RequestSamplingSettings#thresholdPerSecond()}, {@link #sampleRequest(String, String)}
 * returns {@code true} for every request.</p>
 *
 * <p>Once arrival exceeds {@link RequestSamplingSettings#thresholdPerSecond()}, routine sampling combines:</p>
 * <ul>
 *   <li>a per-slot minimum floor ({@link RequestSamplingSettings#perRouteFloorPerSecond()}) over {@value #SLOTS}
 *       pre-allocated route slots hashed from {@code (method, normalizedPath)} without heap allocation, so quiet
 *       endpoints remain sampled while another endpoint floods; and</li>
 *   <li>a lock-free GCRA pacer targeting {@link RequestSamplingSettings#targetPerSecond()} evenly across time rather
 *       than clustering samples at second boundaries.</li>
 * </ul>
 */
public final class AdaptiveRequestSampler {

    static final int SLOTS = 256;
    private static final int SLOT_MASK = SLOTS - 1;
    static final int SUB_WINDOWS = 4;
    private static final int SUB_WINDOW_MASK = SUB_WINDOWS - 1;
    static final long SUB_WINDOW_NANOS = 250_000_000L;
    private static final long ONE_SECOND_NANOS = 1_000_000_000L;
    private static final long COUNT_MASK = 0xFF_FFFFL;
    private static final int MAX_SEGMENTS = 12;
    private static final long PARAM_SENTINEL = 0x9E3779B97F4A7C15L;

    private final RequestSamplingSettings settings;
    private final LongSupplier nanoClock;
    private final long originNanos;
    private final long intervalNanos;
    private final int safetyCeilingPerSecond;
    private final AtomicLongArray subWindows = new AtomicLongArray(SUB_WINDOWS);
    private final AtomicLongArray slotSamples = new AtomicLongArray(SLOTS);
    private final AtomicLong globalSecondSamples = new AtomicLong(-1L);
    private final AtomicLong nextPacedNanos = new AtomicLong(0L);
    private final LongAdder sampledRequests = new LongAdder();
    private final LongAdder unsampledRequests = new LongAdder();
    private volatile boolean activeInLastWindow;

    public AdaptiveRequestSampler(RequestSamplingSettings settings) {
        this(settings, System::nanoTime);
    }

    public AdaptiveRequestSampler(RequestSamplingSettings settings, LongSupplier nanoClock) {
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
        this.originNanos = nanoClock.getAsLong();
        this.intervalNanos = ONE_SECOND_NANOS / Math.max(1, settings.targetPerSecond());
        this.safetyCeilingPerSecond = settings.thresholdPerSecond() + settings.targetPerSecond();
        for (int i = 0; i < SUB_WINDOWS; i++) {
            subWindows.set(i, -1L);
        }
        for (int i = 0; i < SLOTS; i++) {
            slotSamples.set(i, -1L);
        }
    }

    public RequestSamplingSettings settings() {
        return settings;
    }

    /**
     * Decides once at inbound request entry whether routine per-request capture is sampled for {@code method} and
     * {@code path}. Never throws and allocates nothing on the hot path.
     */
    public boolean sampleRequest(String method, String path) {
        if (!settings.enabled()) {
            sampledRequests.increment();
            return true;
        }
        long relNanos = Math.max(0L, nanoClock.getAsLong() - originNanos);
        long subWindowId = relNanos / SUB_WINDOW_NANOS;
        long rollingPerSecond = recordArrivalAndSumRollingSecond(subWindowId);
        long secondId = relNanos / ONE_SECOND_NANOS;
        int slot = routeSlot(method, path);

        if (rollingPerSecond <= settings.thresholdPerSecond()) {
            activeInLastWindow = false;
            incrementWindowCounterUnbounded(slotSamples, slot, secondId);
            incrementWindowCounterUnbounded(globalSecondSamples, secondId);
            advancePacerToAtLeast(relNanos + intervalNanos);
            sampledRequests.increment();
            return true;
        }

        activeInLastWindow = true;
        int floor = settings.perRouteFloorPerSecond();
        if (floor > 0
                && windowCount(slotSamples.get(slot), secondId) < floor
                && tryIncrementWindowCounter(globalSecondSamples, secondId, safetyCeilingPerSecond)) {
            if (tryIncrementWindowCounter(slotSamples, slot, secondId, floor)) {
                advancePacerByInterval(relNanos);
                sampledRequests.increment();
                return true;
            }
        }

        long next = nextPacedNanos.get();
        if (relNanos >= next) {
            long updated = Math.max(relNanos - intervalNanos, next) + intervalNanos;
            if (nextPacedNanos.compareAndSet(next, updated)) {
                incrementWindowCounterUnbounded(slotSamples, slot, secondId);
                incrementWindowCounterUnbounded(globalSecondSamples, secondId);
                sampledRequests.increment();
                return true;
            }
        }

        unsampledRequests.increment();
        return false;
    }

    /** Total inbound requests sampled since sampler creation. */
    public long sampledRequests() {
        return sampledRequests.sum();
    }

    /** Total inbound routine requests skipped above threshold since sampler creation. */
    public long unsampledRequests() {
        return unsampledRequests.sum();
    }

    /** Whether adaptive sampling shed at least one request or is currently above threshold. */
    public boolean active() {
        return settings.enabled() && (activeInLastWindow || unsampledRequests.sum() > 0);
    }

    /** Whether the most recent rolling 1-second arrival rate exceeded {@link RequestSamplingSettings#thresholdPerSecond()}. */
    public boolean currentlyAboveThreshold() {
        if (!settings.enabled()) {
            return false;
        }
        long relNanos = Math.max(0L, nanoClock.getAsLong() - originNanos);
        long subWindowId = relNanos / SUB_WINDOW_NANOS;
        long sum = 0L;
        for (int i = 0; i < SUB_WINDOWS; i++) {
            long packed = subWindows.get(i);
            if (packed >= 0) {
                long id = packed >>> 24;
                if (id <= subWindowId && subWindowId - id < SUB_WINDOWS) {
                    sum += packed & COUNT_MASK;
                }
            }
        }
        return sum > settings.thresholdPerSecond();
    }

    private long recordArrivalAndSumRollingSecond(long subWindowId) {
        int index = (int) (subWindowId & SUB_WINDOW_MASK);
        while (true) {
            long current = subWindows.get(index);
            long currentId = current < 0 ? -1L : (current >>> 24);
            long next;
            if (currentId == subWindowId) {
                long nextCount = Math.min(COUNT_MASK, (current & COUNT_MASK) + 1L);
                next = (subWindowId << 24) | nextCount;
            } else if (currentId < subWindowId) {
                next = (subWindowId << 24) | 1L;
            } else {
                break;
            }
            if (subWindows.compareAndSet(index, current, next)) {
                break;
            }
        }
        long sum = 0L;
        for (int i = 0; i < SUB_WINDOWS; i++) {
            long packed = subWindows.get(i);
            if (packed >= 0) {
                long id = packed >>> 24;
                if (id <= subWindowId && subWindowId - id < SUB_WINDOWS) {
                    sum += packed & COUNT_MASK;
                }
            }
        }
        return sum;
    }

    private static long windowCount(long packed, long windowId) {
        return packed >= 0 && (packed >>> 24) == windowId ? (packed & COUNT_MASK) : 0L;
    }

    private static boolean tryIncrementWindowCounter(
            AtomicLongArray array, int index, long windowId, int limitExclusive) {
        while (true) {
            long current = array.get(index);
            long currentId = current < 0 ? -1L : (current >>> 24);
            long nextCount;
            if (currentId == windowId) {
                long count = current & COUNT_MASK;
                if (count >= limitExclusive) {
                    return false;
                }
                nextCount = count + 1L;
            } else if (currentId < windowId) {
                if (limitExclusive <= 0) {
                    return false;
                }
                nextCount = 1L;
            } else {
                return false;
            }
            long next = (windowId << 24) | Math.min(COUNT_MASK, nextCount);
            if (array.compareAndSet(index, current, next)) {
                return true;
            }
        }
    }

    private static boolean tryIncrementWindowCounter(AtomicLong counter, long windowId, int limitExclusive) {
        while (true) {
            long current = counter.get();
            long currentId = current < 0 ? -1L : (current >>> 24);
            long nextCount;
            if (currentId == windowId) {
                long count = current & COUNT_MASK;
                if (count >= limitExclusive) {
                    return false;
                }
                nextCount = count + 1L;
            } else if (currentId < windowId) {
                if (limitExclusive <= 0) {
                    return false;
                }
                nextCount = 1L;
            } else {
                return false;
            }
            long next = (windowId << 24) | Math.min(COUNT_MASK, nextCount);
            if (counter.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    private static void incrementWindowCounterUnbounded(AtomicLongArray array, int index, long windowId) {
        while (true) {
            long current = array.get(index);
            long currentId = current < 0 ? -1L : (current >>> 24);
            long next;
            if (currentId == windowId) {
                next = (windowId << 24) | Math.min(COUNT_MASK, (current & COUNT_MASK) + 1L);
            } else if (currentId < windowId) {
                next = (windowId << 24) | 1L;
            } else {
                return;
            }
            if (array.compareAndSet(index, current, next)) {
                return;
            }
        }
    }

    private static void incrementWindowCounterUnbounded(AtomicLong counter, long windowId) {
        while (true) {
            long current = counter.get();
            long currentId = current < 0 ? -1L : (current >>> 24);
            long next;
            if (currentId == windowId) {
                next = (windowId << 24) | Math.min(COUNT_MASK, (current & COUNT_MASK) + 1L);
            } else if (currentId < windowId) {
                next = (windowId << 24) | 1L;
            } else {
                return;
            }
            if (counter.compareAndSet(current, next)) {
                return;
            }
        }
    }

    private void advancePacerToAtLeast(long targetNanos) {
        while (true) {
            long current = nextPacedNanos.get();
            if (current >= targetNanos || nextPacedNanos.compareAndSet(current, targetNanos)) {
                return;
            }
        }
    }

    private void advancePacerByInterval(long relNanos) {
        while (true) {
            long current = nextPacedNanos.get();
            long cap = relNanos + ONE_SECOND_NANOS;
            long updated = Math.min(cap, Math.max(relNanos, current) + intervalNanos);
            if (updated <= current || nextPacedNanos.compareAndSet(current, updated)) {
                return;
            }
        }
    }

    /**
     * Hashes {@code (method, normalizedPath)} into {@code [0, SLOTS)} without allocating strings or arrays. Numeric,
     * UUID/hex, and digit-bearing ID segments collapse to one placeholder hash so parameterized routes such as
     * {@code /owners/1} and {@code /owners/9999} share a single slot, while API version segments ({@code v1}..{@code v99})
     * remain distinct.
     */
    static int routeSlot(String method, String path) {
        long hash = 0xcbf29ce484222325L;
        if (method != null) {
            for (int i = 0; i < method.length(); i++) {
                char c = Character.toUpperCase(method.charAt(i));
                hash = (hash ^ c) * 0x100000001b3L;
            }
        }
        hash = (hash ^ ' ') * 0x100000001b3L;
        if (path != null) {
            int end = path.length();
            for (int i = 0; i < end; i++) {
                char c = path.charAt(i);
                if (c == '?' || c == '#') {
                    end = i;
                    break;
                }
            }
            int segments = 0;
            int idx = 0;
            while (idx < end && segments < MAX_SEGMENTS) {
                while (idx < end && path.charAt(idx) == '/') {
                    idx++;
                }
                if (idx >= end) {
                    break;
                }
                int segStart = idx;
                while (idx < end && path.charAt(idx) != '/') {
                    idx++;
                }
                int segEnd = idx;
                hash = (hash ^ '/') * 0x100000001b3L;
                if (looksLikeParameterSegment(path, segStart, segEnd)) {
                    hash = (hash ^ PARAM_SENTINEL) * 0x100000001b3L;
                } else {
                    for (int k = segStart; k < segEnd; k++) {
                        hash = (hash ^ path.charAt(k)) * 0x100000001b3L;
                    }
                }
                segments++;
            }
        }
        hash = (hash ^ (hash >>> 30)) * 0xbf58476d1ce4e5b9L;
        hash = (hash ^ (hash >>> 27)) * 0x94d049bb133111ebL;
        hash = hash ^ (hash >>> 31);
        return (int) (hash & SLOT_MASK);
    }

    static boolean looksLikeParameterSegment(String path, int start, int end) {
        int len = end - start;
        if (len <= 0) {
            return false;
        }
        // Preserve short API version segments such as v1, v2, v10.
        char first = path.charAt(start);
        if ((first == 'v' || first == 'V') && len >= 2 && len <= 3) {
            boolean allDigitsAfterV = true;
            for (int i = start + 1; i < end; i++) {
                char c = path.charAt(i);
                if (c < '0' || c > '9') {
                    allDigitsAfterV = false;
                    break;
                }
            }
            if (allDigitsAfterV) {
                return false;
            }
        }
        boolean hasDigit = false;
        boolean allHexOrDash = true;
        for (int i = start; i < end; i++) {
            char c = path.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
            } else if (!((c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F') || c == '-')) {
                allHexOrDash = false;
            }
        }
        if (hasDigit) {
            return true;
        }
        // Pure hex/UUID without decimal digits (rare 8+ char hex hash such as deadbeef-cafe).
        return len >= 8 && allHexOrDash;
    }
}
