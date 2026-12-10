package io.github.jdubois.bootui.core.dto;

/**
 * Counterfactual discrete-event FIFO arrival replay result for one datasource, kept distinct from directly observed
 * ({@link PoolSizingObservedDto}) quantities.
 *
 * @param model the simulation model description
 * @param targetQueueWaitP99Ms the 99th-percentile queueing-wait target in milliseconds
 * @param estimatedConnectionsForTarget the smallest simulated pool size meeting {@code targetQueueWaitP99Ms} when
 *     {@code targetMet} is {@code true}, or the search ceiling tested when {@code targetMet} is {@code false}
 * @param targetMet {@code true} when simulated 99th-percentile queueing wait at {@code estimatedConnectionsForTarget}
 *     was within {@code targetQueueWaitP99Ms}
 * @param lowerBound {@code true} when timed-out or still-open checkouts make recorded demand a lower bound
 */
public record PoolSizingSimulatedDto(
        String model,
        long targetQueueWaitP99Ms,
        int estimatedConnectionsForTarget,
        boolean targetMet,
        boolean lowerBound) {}
