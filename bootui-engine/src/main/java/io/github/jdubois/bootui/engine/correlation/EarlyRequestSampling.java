package io.github.jdubois.bootui.engine.correlation;

import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.support.BootUiThreadLocal;

/**
 * Coordinates one inbound HTTP request's adaptive sampling decision when an OpenTelemetry {@code SERVER} span sampler
 * runs on the serving thread immediately before the adapter's request correlation filter ({@code #1876}).
 *
 * <p>On Spring MVC ({@code ServerHttpObservationFilter} at {@code HIGHEST_PRECEDENCE + 1} before
 * {@code RequestCorrelationFilter} at {@code HIGHEST_PRECEDENCE + 100}) and Quarkus (Vert.x HTTP server tracing before
 * route filters), OpenTelemetry asks its root {@code Sampler} before {@link BootUiCorrelation} has opened the request's
 * scope. Recording that decision in a bounded-lifetime {@link BootUiThreadLocal} lets the correlation filter consume
 * the exact same decision microseconds later without calling the rate-adaptive sampler twice.</p>
 */
public final class EarlyRequestSampling {

    // Cold first-request routing/CDI/security initialization or GC/CPU contention on 2-vCPU CI runners can pause a
    // serving thread for several hundred milliseconds between the root OTel Sampler and the correlation filter.
    static final long MAX_AGE_NANOS = 5_000_000_000L;

    private static final ThreadLocal<Decision> PENDING = new BootUiThreadLocal<>();

    private EarlyRequestSampling() {}

    /** Records that the current thread's inbound request targets BootUI's own paths. */
    public static void recordBootUi() {
        PENDING.set(new Decision(null, null, System.nanoTime(), true, true));
    }

    /** Records an early sampling decision made on this thread for {@code (method, path)}. */
    public static void record(String method, String path, boolean sampled) {
        PENDING.set(new Decision(normalizeMethod(method), stripQuery(path), System.nanoTime(), sampled, false));
    }

    /**
     * Reads a fresh early decision on this thread without consuming it, so an OpenTelemetry {@code Sampler} running
     * between an early servlet filter and {@code RequestCorrelationFilter} sees the decision while leaving it for the
     * correlation filter to consume, or {@code null} when none is fresh.
     */
    public static Decision peek() {
        Decision pending = PENDING.get();
        if (pending == null) {
            return null;
        }
        long age = System.nanoTime() - pending.decidedAtNanos();
        if (age < 0 || age > MAX_AGE_NANOS) {
            PENDING.remove();
            return null;
        }
        return pending;
    }

    /**
     * Consumes a fresh matching early decision on this thread if present, otherwise evaluates
     * {@link RuntimeEventSink#sampleRequest(String, String)}. Always clears any thread-held entry so a pooled thread
     * never retains stale state.
     */
    public static boolean consumeOrSample(RuntimeEventSink journal, String method, String path) {
        Decision pending = PENDING.get();
        if (pending != null) {
            PENDING.remove();
            if (!pending.bootUi()) {
                long age = System.nanoTime() - pending.decidedAtNanos();
                if (age >= 0
                        && age <= MAX_AGE_NANOS
                        && sameMethod(pending.method(), method)
                        && samePath(pending.path(), path)) {
                    return pending.sampled();
                }
            }
        }
        return journal == null || journal.sampleRequest(method, path);
    }

    /** Clears any unconsumed decision on the calling thread. */
    public static void clear() {
        PENDING.remove();
    }

    private static boolean sameMethod(String recorded, String actual) {
        if (recorded == null || actual == null) {
            return true;
        }
        return recorded.equalsIgnoreCase(actual.trim());
    }

    private static boolean samePath(String recorded, String actual) {
        if (recorded == null || actual == null) {
            return true;
        }
        String strippedActual = stripQuery(actual);
        return recorded.equals(strippedActual)
                || recorded.endsWith(strippedActual)
                || strippedActual.endsWith(recorded);
    }

    private static String normalizeMethod(String method) {
        return method == null || method.isBlank() ? null : method.trim();
    }

    private static String stripQuery(String path) {
        if (path == null) {
            return null;
        }
        int query = path.indexOf('?');
        int fragment = path.indexOf('#');
        int cut = path.length();
        if (query >= 0) {
            cut = query;
        }
        if (fragment >= 0 && fragment < cut) {
            cut = fragment;
        }
        return path.substring(0, cut);
    }

    public record Decision(String method, String path, long decidedAtNanos, boolean sampled, boolean bootUi) {}
}
