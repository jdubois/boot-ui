package io.github.jdubois.bootui.core.dto;

import java.util.List;

/** One existing JDBC datasource; all counters, signatures, and byte quantities use exact decimal strings. */
public record OracleDataSourceDto(
        String name,
        String schemaName,
        String sessionUser,
        String containerName,
        String containerId,
        String instanceName,
        String instanceNumber,
        String databaseName,
        String databaseRole,
        String serviceName,
        String serverVersion,
        String serverBanner,
        String statisticsLevel,
        boolean racCluster,
        String probeSid,
        String status,
        String message,
        Long readStartedAt,
        Long readAt,
        List<OracleCapabilityDto> capabilities,
        List<OracleSectionDto> sections,
        List<OracleMetricDto> vitalSigns,
        List<OracleMetricDto> timeModel,
        List<OracleSessionDto> sessions,
        List<OracleLockWaitDto> lockWaits,
        List<OracleStatementDto> statements,
        List<OracleWaitEventDto> waitEvents,
        List<OracleTableDto> tables,
        List<OracleIndexDto> indexes,
        List<OracleTablespaceDto> tablespaces,
        List<OracleUndoIntervalDto> undoIntervals,
        List<OracleSettingDto> settings,
        List<OracleChangeDto> changes,
        boolean truncated) {

    public OracleDataSourceDto {
        capabilities = DtoCollections.immutableCopy(capabilities);
        sections = DtoCollections.immutableCopy(sections);
        vitalSigns = DtoCollections.immutableCopy(vitalSigns);
        timeModel = DtoCollections.immutableCopy(timeModel);
        sessions = DtoCollections.immutableCopy(sessions);
        lockWaits = DtoCollections.immutableCopy(lockWaits);
        statements = DtoCollections.immutableCopy(statements);
        waitEvents = DtoCollections.immutableCopy(waitEvents);
        tables = DtoCollections.immutableCopy(tables);
        indexes = DtoCollections.immutableCopy(indexes);
        tablespaces = DtoCollections.immutableCopy(tablespaces);
        undoIntervals = DtoCollections.immutableCopy(undoIntervals);
        settings = DtoCollections.immutableCopy(settings);
        changes = DtoCollections.immutableCopy(changes);
    }
}
