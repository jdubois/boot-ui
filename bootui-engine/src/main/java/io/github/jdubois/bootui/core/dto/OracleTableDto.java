package io.github.jdubois.bootui.core.dto;

/** Catalog row/segment estimates and DML drift since last analyze; no application rows or COUNT(*) run. */
public record OracleTableDto(
        String schemaName,
        String tableName,
        String organization,
        boolean partitioned,
        String estimatedRows,
        String blocks,
        String segmentBytes,
        String lobBytes,
        String lastAnalyzed,
        String insertsSinceAnalyze,
        String updatesSinceAnalyze,
        String deletesSinceAnalyze,
        boolean truncatedSinceAnalyze,
        String logicalReads,
        String physicalReads,
        String rowLockWaits) {}
