package io.github.jdubois.bootui.engine.journal;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Snapshot of currently borrowed, not-yet-released JDBC connections observed by the SQL Trace proxy at read time, so
 * live pool-occupancy analysis does not miss the active leases pinning an exhausted pool before {@code close()} runs.
 */
public record OpenConnectionLease(
        String dataSource, long epochMillis, long obtainedNanos, long waitNanos, String requestId, String executionId) {

    public OpenConnectionLease {
        waitNanos = Math.max(0L, waitNanos);
    }

    /**
     * Bounded snapshot of open leases at a monotonic instant {@code snapshotNanos}, plus the count of unclosed leases
     * whose proxy was garbage-collected without {@code close()} (potential connection leaks).
     */
    public record Snapshot(
            List<OpenConnectionLease> leases,
            long snapshotNanos,
            boolean overflowed,
            long collectedUnclosed,
            Map<String, Long> collectedUnclosedByDataSource) {

        public static final Snapshot EMPTY = new Snapshot(List.of(), -1L, false, 0L, Map.of());

        public Snapshot(List<OpenConnectionLease> leases, long snapshotNanos, boolean overflowed) {
            this(leases, snapshotNanos, overflowed, 0L, Map.of());
        }

        public Snapshot(
                List<OpenConnectionLease> leases, long snapshotNanos, boolean overflowed, long collectedUnclosed) {
            this(leases, snapshotNanos, overflowed, collectedUnclosed, Map.of());
        }

        public Snapshot {
            leases = List.copyOf(Objects.requireNonNull(leases, "leases"));
            collectedUnclosed = Math.max(0L, collectedUnclosed);
            collectedUnclosedByDataSource =
                    collectedUnclosedByDataSource == null ? Map.of() : Map.copyOf(collectedUnclosedByDataSource);
        }
    }
}
