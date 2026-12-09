package io.github.jdubois.bootui.core.dto;

/**
 * Per-node Baseline vs. Current comparison in a route's call tree.
 *
 * @param status {@code SLOWER}, {@code FASTER}, {@code UNCHANGED}, {@code NEW}, or {@code REMOVED}
 * @param baselineCallsPerRequest calls per warm request in the baseline, or {@code null} when {@code NEW}
 * @param deltaCallsPerRequest signed change in calls per warm request ({@code current - baseline}), or {@code null}
 * @param baselineTotalMillis total time per warm request in the baseline, or {@code null} when {@code NEW}
 * @param deltaTotalMillis signed change in total time ({@code current - baseline}), or {@code null}
 * @param deltaTotalPercent signed percentage change in total time, or {@code null}
 * @param baselineOwnMillis own time per warm request (self time minus stamped I/O calls) in the baseline, or
 *     {@code null} when {@code NEW}
 * @param deltaOwnMillis signed change in own time ({@code current - baseline}), or {@code null}
 * @param deltaOwnPercent signed percentage change in own time, or {@code null}
 * @param baselineSelfMillis self time per warm request in the baseline, or {@code null} when {@code NEW}
 * @param deltaSelfMillis signed change in self time ({@code current - baseline}), or {@code null}
 * @param deltaSelfPercent signed percentage change in self time, or {@code null}
 */
public record CodePathsNodeDiffDto(
        String status,
        Double baselineCallsPerRequest,
        Double deltaCallsPerRequest,
        Double baselineTotalMillis,
        Double deltaTotalMillis,
        Double deltaTotalPercent,
        Double baselineOwnMillis,
        Double deltaOwnMillis,
        Double deltaOwnPercent,
        Double baselineSelfMillis,
        Double deltaSelfMillis,
        Double deltaSelfPercent) {}
