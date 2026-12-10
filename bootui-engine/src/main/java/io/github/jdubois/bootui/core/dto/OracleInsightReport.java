package io.github.jdubois.bootui.core.dto;

import java.util.List;

/** A cached, sanitized observation, never an atomic snapshot or a database health verdict. */
public record OracleInsightReport(
        boolean localOnly,
        String disclaimer,
        String status,
        String message,
        Long readStartedAt,
        Long readAt,
        int dataSourcesRead,
        List<OracleDataSourceDto> dataSources,
        List<OracleDiagnosticDto> diagnostics,
        List<String> limitations,
        boolean truncated) {

    public OracleInsightReport {
        dataSources = DtoCollections.immutableCopy(dataSources);
        diagnostics = DtoCollections.immutableCopy(diagnostics);
        limitations = DtoCollections.immutableCopy(limitations);
    }
}
