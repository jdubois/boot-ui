package io.github.jdubois.bootui.core.dto;

/** Exact nonnegative decimal value, UNLIMITED, or null for unknown; unit and provenance are explicit. */
public record OracleMetricDto(String id, String label, String value, String unit, String scope, String source) {}
