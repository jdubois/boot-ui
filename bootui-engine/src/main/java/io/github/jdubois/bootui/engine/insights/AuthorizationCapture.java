package io.github.jdubois.bootui.engine.insights;

import java.util.function.Supplier;

/**
 * Whether this application's request and method authorization decisions can be recorded at all, which the
 * {@code authorization} source of the runtime journal depends on: without an active security integration (such as
 * Spring Security's authorization observations), {@code anonymous-data-reach} and
 * {@code anonymous-success-on-restricted-route} cannot tell anonymous callers from authenticated ones and must report
 * {@code UNAVAILABLE} rather than an unexplained empty or eviction-only result.
 *
 * @param recorded whether authorization decisions can be recorded
 * @param reason why they cannot, when not recorded, otherwise {@code null}
 */
public record AuthorizationCapture(boolean recorded, String reason) {

    /** Why authorization decisions are not recorded when no security integration is active. */
    public static final String NOT_ACTIVE = "Spring Security authorization observations are not active in this"
            + " application, so anonymous and authenticated callers cannot be distinguished.";

    /** Why authorization decisions are not recorded when Micrometer's {@code ObservationRegistry} is absent. */
    public static final String NO_OBSERVATION_REGISTRY = "No Micrometer ObservationRegistry bean is active in this"
            + " application, so Spring Security authorization decisions are not recorded.";

    /** Authorization decisions are recorded. */
    public static AuthorizationCapture capturing() {
        return new AuthorizationCapture(true, null);
    }

    /** Authorization decisions are not recorded, for {@code reason}. */
    public static AuthorizationCapture notRecorded(String reason) {
        return new AuthorizationCapture(false, reason == null || reason.isBlank() ? NOT_ACTIVE : reason);
    }

    /**
     * What {@code supplier} answers, never throwing: without a supplier, or with one answering {@code null},
     * authorization decisions are assumed recorded, and a supplier that fails reads as not recorded, naming the
     * failure.
     */
    public static AuthorizationCapture read(Supplier<AuthorizationCapture> supplier) {
        if (supplier == null) {
            return capturing();
        }
        try {
            AuthorizationCapture capture = supplier.get();
            return capture == null ? capturing() : capture;
        } catch (RuntimeException ex) {
            return notRecorded("Whether this application's authorization decisions are recorded could not be read ("
                    + ex.getClass().getSimpleName() + "), so none is counted.");
        }
    }
}
