package io.github.jdubois.bootui.core.dto;

/** Non-idle foreground wait event statistics, with optional interval deltas across compatible reads. */
public record OracleWaitEventDto(
        String waitClass,
        String event,
        String scope,
        String totalWaits,
        String totalTimeouts,
        Double timeWaitedMs,
        Double averageWaitMs,
        String deltaWaits,
        Double deltaTimeWaitedMs) {}
