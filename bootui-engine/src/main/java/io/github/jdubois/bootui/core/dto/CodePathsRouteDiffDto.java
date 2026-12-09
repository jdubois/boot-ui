package io.github.jdubois.bootui.core.dto;

/**
 * Per-route Baseline vs. Current comparison in Code Paths.
 *
 * @param status {@code SLOWER}, {@code FASTER}, {@code UNCHANGED}, {@code NEW}, or {@code REMOVED}
 * @param baselineWarmRequests warm requests in the baseline, or {@code null} when {@code NEW}
 * @param baselineP50Millis warm median in the baseline, or {@code null} when {@code NEW}
 * @param deltaP50Millis signed change in warm median ({@code current - baseline}), or {@code null}
 * @param deltaP50Percent signed percentage change in warm median, or {@code null}
 * @param baselineMeanMillis mean own time in the baseline, or {@code null} when {@code NEW}
 * @param deltaMeanMillis signed change in mean own time ({@code current - baseline}), or {@code null}
 * @param deltaMeanPercent signed percentage change in mean own time, or {@code null}
 * @param baselineP95Millis warm 95th percentile in the baseline, or {@code null} when {@code NEW}
 * @param deltaP95Millis signed change in warm 95th percentile ({@code current - baseline}), or {@code null}
 */
public record CodePathsRouteDiffDto(
        String status,
        Long baselineWarmRequests,
        Double baselineP50Millis,
        Double deltaP50Millis,
        Double deltaP50Percent,
        Double baselineMeanMillis,
        Double deltaMeanMillis,
        Double deltaMeanPercent,
        Double baselineP95Millis,
        Double deltaP95Millis) {}
