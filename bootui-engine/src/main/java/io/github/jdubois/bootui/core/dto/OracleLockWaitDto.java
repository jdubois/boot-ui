package io.github.jdubois.bootui.core.dto;

/** Contending enqueue observation from V$LOCK without self-joins or row payloads. */
public record OracleLockWaitDto(
        String sid,
        String lockType,
        String heldMode,
        String requestedMode,
        String blockState,
        Long secondsInMode,
        String objectOwner,
        String objectName,
        String id1,
        String id2) {}
