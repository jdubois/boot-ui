package io.github.jdubois.bootui.core.dto;

/**
 * Before-and-after metric delta between the previous application run and the current run for JVM tuning evaluation.
 */
public record JvmRunMetricDeltaDto(
        String metric, String label, String previousValue, String currentValue, String delta, String assessment) {}
