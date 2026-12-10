package io.github.jdubois.bootui.core.dto;

/** Shared-pool SQL statistics with mandatory literal redaction; signatures and counters are exact strings. */
public record OracleStatementDto(
        String sqlId,
        String planHashValue,
        String forceMatchingSignature,
        Integer literalVariantCount,
        Integer planCount,
        String schemaName,
        String scope,
        String sqlText,
        String executions,
        String parseCalls,
        String fetches,
        String rowsProcessed,
        Double rowsPerFetch,
        Double totalElapsedMs,
        Double averageElapsedMs,
        Double cpuTimeMs,
        Double userIoWaitMs,
        Double concurrencyWaitMs,
        Double applicationWaitMs,
        String bufferGets,
        String diskReads,
        String sorts) {}
