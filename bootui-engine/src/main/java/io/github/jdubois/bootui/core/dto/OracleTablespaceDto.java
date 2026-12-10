package io.github.jdubois.bootui.core.dto;

/** Container tablespace metrics or schema quota observations, without scanning DBA_FREE_SPACE extents. */
public record OracleTablespaceDto(
        String tablespaceName,
        String contents,
        String scope,
        String status,
        String blockSizeBytes,
        String usedBytes,
        String allocatedBytes,
        String maxBytes,
        Double usedPercentOfMax,
        String quotaMaxBytes,
        boolean unlimitedQuota,
        Boolean autoextensible) {}
