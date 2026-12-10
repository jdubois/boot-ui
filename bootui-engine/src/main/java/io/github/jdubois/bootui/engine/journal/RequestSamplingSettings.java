package io.github.jdubois.bootui.engine.journal;

/**
 * Rate-adaptive whole-request sampling settings from {@code bootui.runtime-journal.sampling.*} ({@code #1876}).
 *
 * <p>When {@link #enabled()} is {@code true} and inbound request arrival stays at or below
 * {@link #thresholdPerSecond()}, 100 % of requests are sampled with zero behavioral change. Above
 * {@link #thresholdPerSecond()}, routine request capture is paced to {@link #targetPerSecond()} while reserving at
 * least {@link #perRouteFloorPerSecond()} sampled requests per second for each normalized route slot so low-traffic
 * routes are never starved by a single flooded endpoint.</p>
 *
 * @param enabled whether rate-adaptive sampling above {@code thresholdPerSecond} is active
 * @param thresholdPerSecond inbound requests/s at or below which 100 % of requests are sampled
 * @param targetPerSecond target sampled routine requests/s once arrival exceeds {@code thresholdPerSecond}
 * @param perRouteFloorPerSecond minimum sampled requests/s guaranteed per normalized route slot under load
 */
public record RequestSamplingSettings(
        boolean enabled, int thresholdPerSecond, int targetPerSecond, int perRouteFloorPerSecond) {

    public static final int DEFAULT_THRESHOLD_PER_SECOND = 100;

    public static final int DEFAULT_TARGET_PER_SECOND = 50;

    public static final int DEFAULT_PER_ROUTE_FLOOR_PER_SECOND = 5;

    public RequestSamplingSettings {
        thresholdPerSecond = Math.max(1, thresholdPerSecond);
        targetPerSecond = Math.max(1, Math.min(targetPerSecond, thresholdPerSecond));
        perRouteFloorPerSecond = Math.max(0, Math.min(perRouteFloorPerSecond, targetPerSecond));
    }

    /** Default settings: enabled, 100 req/s threshold, 50 req/s target, 5 req/s per-route floor. */
    public static RequestSamplingSettings defaults() {
        return new RequestSamplingSettings(
                true, DEFAULT_THRESHOLD_PER_SECOND, DEFAULT_TARGET_PER_SECOND, DEFAULT_PER_ROUTE_FLOOR_PER_SECOND);
    }

    /** Disabled adaptive sampling: 100 % of requests are sampled regardless of arrival rate. */
    public static RequestSamplingSettings disabled() {
        return new RequestSamplingSettings(
                false, DEFAULT_THRESHOLD_PER_SECOND, DEFAULT_TARGET_PER_SECOND, DEFAULT_PER_ROUTE_FLOOR_PER_SECOND);
    }
}
