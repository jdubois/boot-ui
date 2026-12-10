package io.github.jdubois.bootui.core.dto;

/** Reset-sensitive, same-container/instance counter delta across this metric's observation interval. */
public record OracleChangeDto(
        String metric,
        String scope,
        String unit,
        String delta,
        long previousReadAt,
        long readAt,
        String qualification) {}
