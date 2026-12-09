package io.github.jdubois.bootui.core.dto;

/**
 * Metadata for the baseline snapshot kept by Code Paths, either pinned by the developer ({@code PINNED}) or retained
 * from the previous run in this JVM ({@code PREVIOUS_RUN}).
 *
 * @param source {@code PINNED} or {@code PREVIOUS_RUN}
 * @param capturedAt when the baseline snapshot was captured, in epoch milliseconds
 * @param generation the agent claim generation of the baseline run
 * @param routes how many routes the baseline snapshot holds
 * @param settledTrees how many request trees had settled when the baseline was captured
 * @param postPinWindowActive whether the baseline was pinned in the current run and warm requests recorded after
 *     pinning have settled, so comparison measures post-pin traffic without pre-pin dilution
 * @param postPinWarmRequests warm requests settled after pinning in the current run
 * @param truncated whether the baseline snapshot omitted routes or nodes beyond its retention caps
 */
public record CodePathsBaselineDto(
        String source,
        long capturedAt,
        long generation,
        int routes,
        long settledTrees,
        boolean postPinWindowActive,
        long postPinWarmRequests,
        boolean truncated) {}
