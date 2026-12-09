package io.github.jdubois.bootui.core.dto;

/**
 * A hot application frame's change on a route between the baseline and current JFR <b>Profile resources</b> recordings.
 *
 * @param frame the first application frame of the samples, such as {@code com.example.OrderService.price:42}
 * @param status {@code GREW}, {@code SHRANK}, {@code NEW}, or {@code GONE}
 * @param baselineSamples CPU samples on this frame in the baseline recording
 * @param currentSamples CPU samples on this frame in the current recording
 * @param deltaSamples signed change in CPU samples ({@code current - baseline})
 * @param baselineShare percentage of the route's CPU samples in the baseline recording
 * @param currentShare percentage of the route's CPU samples in the current recording
 * @param deltaShare signed percentage-point change in the route's CPU sample share
 */
public record RuntimeResourceProfileFrameDiffDto(
        String frame,
        String status,
        long baselineSamples,
        long currentSamples,
        long deltaSamples,
        double baselineShare,
        double currentShare,
        double deltaShare) {}
