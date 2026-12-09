package io.github.jdubois.bootui.core.dto;

/**
 * Directly measured JDBC checkout, hold-time, and failure quantities for one datasource within the retained post-loss
 * runtime journal window. Kept separate from simulated ({@link PoolSizingSimulatedDto}) and fitted
 * ({@link PoolSizingFittedDto}) quantities.
 */
public record PoolSizingObservedDto(
        boolean captureActive,
        boolean staleOrIncomplete,
        long completedCheckouts,
        int inFlightCheckouts,
        int poolTimeoutFailures,
        int connectionErrors,
        int unclassifiedFailures,
        int peakActiveConnections,
        int p99ActiveConnections,
        double meanActiveConnections,
        int peakQueuedWaiters,
        long p99QueueWaitMs,
        Long maxTimeoutWaitMs,
        Integer nonSqlHoldPercent,
        Integer outboundCallHoldPercent,
        int maxConcurrentConnectionsPerRequest) {}
