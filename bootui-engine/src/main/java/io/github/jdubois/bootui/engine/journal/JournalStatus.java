package io.github.jdubois.bootui.engine.journal;

import java.util.Map;

/**
 * The journal's state at one instant, for its status block ({@code docs/PLAN-v2.md} §5.2).
 *
 * @param enabled whether the journal records anything
 * @param instanceId the BootUI instance
 * @param runId the application run the journal records
 * @param lastSequence the sequence number of the newest accepted event, or {@code 0}
 * @param retainedEvents the events retained as evidence
 * @param retainedBytes the bytes those events are estimated to retain
 * @param dictionaryEntries the strings the run's dictionary interned
 * @param dictionaryBytes the bytes the dictionary retains, counted against {@code maxBytes}
 * @param maxEvents the count bound
 * @param maxBytes the byte bound
 * @param reserved failed and slow events held in the reserved share
 * @param reservedCapacity the reserved share of {@code maxEvents}
 * @param evictedByCount events evicted because the count bound was reached
 * @param evictedByBytes events evicted because the byte bound was reached
 * @param bindingBound the bound that forced the latest eviction, {@code COUNT} or {@code BYTES}, or {@code null}
 * @param oldestRetainedEpochMillis when the oldest retained event happened, or {@code null} when none is retained
 * @param queueDepth the events waiting for the dispatcher
 * @param queueCapacity the queue's capacity
 * @param accepted the events accepted since startup, per source
 * @param dropped the events dropped since startup because the queue was full, per source
 * @param listenerFailures the batches a listener failed to process
 * @param clears how many times the retained events were cleared since startup; a clear is not an eviction
 * @param offloadedEvents events removed from memory after durable acknowledgement
 * @param durableOffloadedThrough greatest original sequence acknowledged as durably offloaded
 * @param adaptiveSamplingActive whether rate-adaptive request sampling shed routine capture in this run or is active
 * @param samplingThresholdPerSecond inbound requests/s threshold above which adaptive sampling activates, or {@code 0}
 *     when adaptive sampling is disabled
 * @param sampledRequests total inbound requests whose routine child capture was sampled
 * @param unsampledRequests total inbound routine requests whose child capture was skipped above threshold
 */
public record JournalStatus(
        boolean enabled,
        String instanceId,
        String runId,
        long lastSequence,
        int retainedEvents,
        long retainedBytes,
        int dictionaryEntries,
        long dictionaryBytes,
        int maxEvents,
        long maxBytes,
        int reserved,
        int reservedCapacity,
        long evictedByCount,
        long evictedByBytes,
        String bindingBound,
        Long oldestRetainedEpochMillis,
        int queueDepth,
        int queueCapacity,
        Map<JournalSource, Long> accepted,
        Map<JournalSource, Long> dropped,
        long listenerFailures,
        long clears,
        long offloadedEvents,
        long durableOffloadedThrough,
        boolean adaptiveSamplingActive,
        int samplingThresholdPerSecond,
        long sampledRequests,
        long unsampledRequests) {

    public JournalStatus {
        accepted = accepted == null ? Map.of() : Map.copyOf(accepted);
        dropped = dropped == null ? Map.of() : Map.copyOf(dropped);
    }

    /** Compatibility constructor for callers that do not report adaptive request sampling. */
    public JournalStatus(
            boolean enabled,
            String instanceId,
            String runId,
            long lastSequence,
            int retainedEvents,
            long retainedBytes,
            int dictionaryEntries,
            long dictionaryBytes,
            int maxEvents,
            long maxBytes,
            int reserved,
            int reservedCapacity,
            long evictedByCount,
            long evictedByBytes,
            String bindingBound,
            Long oldestRetainedEpochMillis,
            int queueDepth,
            int queueCapacity,
            Map<JournalSource, Long> accepted,
            Map<JournalSource, Long> dropped,
            long listenerFailures,
            long clears,
            long offloadedEvents,
            long durableOffloadedThrough) {
        this(
                enabled,
                instanceId,
                runId,
                lastSequence,
                retainedEvents,
                retainedBytes,
                dictionaryEntries,
                dictionaryBytes,
                maxEvents,
                maxBytes,
                reserved,
                reservedCapacity,
                evictedByCount,
                evictedByBytes,
                bindingBound,
                oldestRetainedEpochMillis,
                queueDepth,
                queueCapacity,
                accepted,
                dropped,
                listenerFailures,
                clears,
                offloadedEvents,
                durableOffloadedThrough,
                false,
                enabled ? RequestSamplingSettings.DEFAULT_THRESHOLD_PER_SECOND : 0,
                0,
                0);
    }

    /** Compatibility constructor for callers that do not report durable compaction. */
    public JournalStatus(
            boolean enabled,
            String instanceId,
            String runId,
            long lastSequence,
            int retainedEvents,
            long retainedBytes,
            int dictionaryEntries,
            long dictionaryBytes,
            int maxEvents,
            long maxBytes,
            int reserved,
            int reservedCapacity,
            long evictedByCount,
            long evictedByBytes,
            String bindingBound,
            Long oldestRetainedEpochMillis,
            int queueDepth,
            int queueCapacity,
            Map<JournalSource, Long> accepted,
            Map<JournalSource, Long> dropped,
            long listenerFailures,
            long clears) {
        this(
                enabled,
                instanceId,
                runId,
                lastSequence,
                retainedEvents,
                retainedBytes,
                dictionaryEntries,
                dictionaryBytes,
                maxEvents,
                maxBytes,
                reserved,
                reservedCapacity,
                evictedByCount,
                evictedByBytes,
                bindingBound,
                oldestRetainedEpochMillis,
                queueDepth,
                queueCapacity,
                accepted,
                dropped,
                listenerFailures,
                clears,
                0,
                0,
                false,
                enabled ? RequestSamplingSettings.DEFAULT_THRESHOLD_PER_SECOND : 0,
                0,
                0);
    }

    /** Events dropped from every source. */
    public long droppedTotal() {
        return dropped.values().stream().mapToLong(Long::longValue).sum();
    }
}
