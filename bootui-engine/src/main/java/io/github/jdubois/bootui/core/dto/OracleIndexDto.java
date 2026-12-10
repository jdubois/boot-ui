package io.github.jdubois.bootui.core.dto;

/** Schema index metadata, partition usability, FK support, and optional sampled DBA_INDEX_USAGE counts. */
public record OracleIndexDto(
        String schemaName,
        String tableName,
        String indexName,
        String indexType,
        String uniqueness,
        String status,
        String visibility,
        boolean partitioned,
        int unusablePartitions,
        boolean orphanedEntries,
        boolean supportsForeignKey,
        Integer blevel,
        String leafBlocks,
        String distinctKeys,
        String clusteringFactor,
        String segmentBytes,
        String totalAccessCount,
        String totalExecCount,
        String totalRowsReturned,
        String lastUsed,
        String logicalReads,
        String rowLockWaits) {}
