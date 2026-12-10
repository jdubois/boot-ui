package io.github.jdubois.bootui.core.dto;

/** One 10-minute V$UNDOSTAT interval showing undo volume, longest query, and ORA-01555 / space errors. */
public record OracleUndoIntervalDto(
        String beginTime,
        String endTime,
        String undoBlocks,
        String txCount,
        Long maxQuerySeconds,
        String maxQuerySqlId,
        String snapshotTooOldCount,
        String noSpaceErrorCount,
        Long tunedUndoRetentionSeconds) {}
