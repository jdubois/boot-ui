// Deterministic synthetic Oracle observations. No live credentials, raw literal SQL, application rows,
// lock payloads, filesystem paths, or server hostnames belong in this fixture.
const oracleSections = [
  ['vital-signs', 'Vital signs', 'CONTAINER'],
  ['sessions', 'Sessions', 'CONTAINER'],
  ['statements', 'Statements', 'SELECTED_SCHEMA'],
  ['waits', 'Waits', 'CONTAINER'],
  ['tables', 'Tables', 'SELECTED_SCHEMA'],
  ['indexes', 'Indexes', 'SELECTED_SCHEMA'],
  ['storage', 'Storage', 'CONTAINER'],
  ['settings', 'Settings', 'SESSION']
].map(([id, title, scope]) => ({
  id,
  title,
  scope,
  status: 'AVAILABLE',
  reason: null,
  hint: null,
  rowCount: 0,
  truncated: false
}))

export function oracleDataSource(overrides = {}) {
  const source = {
    name: 'orders',
    schemaName: 'BOOTUI_SHOP',
    sessionUser: 'BOOTUI_SHOP',
    containerName: 'FREEPDB1',
    containerId: '3',
    instanceName: 'FREE',
    instanceNumber: '1',
    databaseName: 'FREE',
    databaseRole: 'PRIMARY',
    serviceName: 'freepdb1',
    serverVersion: '23.26.0.0.0',
    serverBanner: 'Oracle AI Database 26ai Free Release 23.26.0.0.0 - Develop, Learn, and Run for Free',
    statisticsLevel: 'TYPICAL',
    racCluster: false,
    probeSid: '142',
    status: 'READ',
    message: null,
    readStartedAt: 1700000000000,
    readAt: 1700000000850,
    sections: structuredClone(oracleSections),
    vitalSigns: [
      ['sessions_current', 'Sessions (current)', '19', 'count', 'INSTANCE', 'SYS.V_$RESOURCE_LIMIT'],
      ['sessions_limit', 'Sessions (limit)', '400', 'count', 'INSTANCE', 'SYS.V_$RESOURCE_LIMIT'],
      ['processes_current', 'Processes (current)', '52', 'count', 'INSTANCE', 'SYS.V_$RESOURCE_LIMIT'],
      ['processes_limit', 'Processes (limit)', '300', 'count', 'INSTANCE', 'SYS.V_$RESOURCE_LIMIT'],
      ['session logical reads', 'session logical reads', '4892104', 'blocks', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['physical reads', 'physical reads', '14280', 'blocks', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['parse count (total)', 'parse count (total)', '98420', 'count', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['parse count (hard)', 'parse count (hard)', '412', 'count', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['session cursor cache hits', 'session cursor cache hits', '91205', 'count', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['user commits', 'user commits', '18420', 'count', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['user rollbacks', 'user rollbacks', '14', 'count', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['redo size', 'redo size', '38492160', 'bytes', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['sorts (disk)', 'sorts (disk)', '0', 'count', 'CONTAINER', 'SYS.V_$CON_SYSSTAT'],
      ['sga:Buffer Cache Size', 'SGA Buffer Cache Size', '671088640', 'bytes', 'INSTANCE', 'SYS.V_$SGAINFO'],
      ['pga:total PGA allocated', 'PGA total PGA allocated', '184549376', 'bytes', 'INSTANCE', 'SYS.V_$PGASTAT'],
      ['schema_invalid_objects', 'Invalid schema objects', '0', 'count', 'SELECTED_SCHEMA', 'SYS.ALL_OBJECTS'],
      ['schema_unusable_indexes', 'Unusable schema indexes', '0', 'count', 'SELECTED_SCHEMA', 'SYS.ALL_INDEXES'],
      ['open_cursors_parameter', 'open_cursors (per session limit)', '300', 'count', 'SESSION', 'SYS.V_$PARAMETER']
    ].map(([id, label, value, unit, scope, metricSource]) => ({
      id,
      label,
      value,
      unit,
      scope,
      source: metricSource
    })),
    timeModel: [
      ['DB time', 'DB time', '18450000', 'us', 'CONTAINER', 'SYS.V_$CON_SYS_TIME_MODEL'],
      [
        'sql execute elapsed time',
        'sql execute elapsed time',
        '16920000',
        'us',
        'CONTAINER',
        'SYS.V_$CON_SYS_TIME_MODEL'
      ],
      ['DB CPU', 'DB CPU', '9410000', 'us', 'CONTAINER', 'SYS.V_$CON_SYS_TIME_MODEL'],
      ['parse time elapsed', 'parse time elapsed', '620000', 'us', 'CONTAINER', 'SYS.V_$CON_SYS_TIME_MODEL'],
      ['hard parse elapsed time', 'hard parse elapsed time', '410000', 'us', 'CONTAINER', 'SYS.V_$CON_SYS_TIME_MODEL'],
      [
        'PL/SQL execution elapsed time',
        'PL/SQL execution elapsed time',
        '185000',
        'us',
        'CONTAINER',
        'SYS.V_$CON_SYS_TIME_MODEL'
      ]
    ].map(([id, label, value, unit, scope, metricSource]) => ({
      id,
      label,
      value,
      unit,
      scope,
      source: metricSource
    })),
    capabilities: [
      ['v_$session', 'SYS.V_$SESSION', 'CONTAINER', 'READABLE', 'ENABLED', null],
      ['v_$sqlstats', 'SYS.V_$SQLSTATS', 'SELECTED_SCHEMA', 'READABLE', 'ENABLED', null],
      ['v_$con_system_event', 'SYS.V_$CON_SYSTEM_EVENT', 'CONTAINER', 'READABLE', 'ENABLED', null],
      ['all_tables', 'SYS.ALL_TABLES', 'SELECTED_SCHEMA', 'READABLE', 'ENABLED', null],
      ['dba_tablespace_usage_metrics', 'SYS.DBA_TABLESPACE_USAGE_METRICS', 'CONTAINER', 'READABLE', 'ENABLED', null]
    ].map(([id, capSource, scope, readability, collection, reason]) => ({
      id,
      source: capSource,
      scope,
      readability,
      collection,
      reason
    })),
    sessions: [
      {
        sid: '142',
        serialNumber: '48102',
        bootUiProbe: true,
        username: 'BOOTUI_SHOP',
        schemaName: 'BOOTUI_SHOP',
        status: 'ACTIVE',
        state: 'WAITED SHORT TIME',
        waitClass: 'On CPU / idle',
        event: null,
        waitTimeMs: null,
        lastCallSeconds: 0,
        sqlId: '4m9v8c2x1p0qr',
        module: 'JDBC Thin Client',
        action: null,
        clientIdentifier: null,
        program: 'JDBC Thin Client',
        machine: '[masked]',
        serviceName: 'freepdb1',
        openCursors: '12',
        transactionStatus: null,
        transactionAgeSeconds: null,
        undoBlocks: null,
        undoRecords: null,
        blockingStatus: null,
        blockingInstance: null,
        blockingSid: null,
        finalBlockingInstance: null,
        finalBlockingSid: null,
        waitedObjectOwner: null,
        waitedObjectName: null
      },
      {
        sid: '158',
        serialNumber: '19204',
        bootUiProbe: false,
        username: 'BOOTUI_SHOP',
        schemaName: 'BOOTUI_SHOP',
        status: 'ACTIVE',
        state: 'WAITING',
        waitClass: 'Application',
        event: 'enq: TX - row lock contention',
        waitTimeMs: 412.5,
        lastCallSeconds: 2,
        sqlId: '9k2p7t4w1x8mn',
        module: 'order-service',
        action: 'checkout',
        clientIdentifier: null,
        program: 'JDBC Thin Client',
        machine: '[masked]',
        serviceName: 'freepdb1',
        openCursors: '48',
        transactionStatus: 'ACTIVE',
        transactionAgeSeconds: 2,
        undoBlocks: '1',
        undoRecords: '2',
        blockingStatus: 'VALID',
        blockingInstance: '1',
        blockingSid: '164',
        finalBlockingInstance: '1',
        finalBlockingSid: '164',
        waitedObjectOwner: 'BOOTUI_SHOP',
        waitedObjectName: 'ORDERS'
      },
      {
        sid: '164',
        serialNumber: '51092',
        bootUiProbe: false,
        username: 'BOOTUI_SHOP',
        schemaName: 'BOOTUI_SHOP',
        status: 'INACTIVE',
        state: 'WAITING',
        waitClass: 'On CPU / idle',
        event: null,
        waitTimeMs: null,
        lastCallSeconds: 9,
        sqlId: null,
        module: 'order-service',
        action: 'reserveInventory',
        clientIdentifier: null,
        program: 'JDBC Thin Client',
        machine: '[masked]',
        serviceName: 'freepdb1',
        openCursors: '64',
        transactionStatus: 'ACTIVE',
        transactionAgeSeconds: 11,
        undoBlocks: '3',
        undoRecords: '8',
        blockingStatus: null,
        blockingInstance: null,
        blockingSid: null,
        finalBlockingInstance: null,
        finalBlockingSid: null,
        waitedObjectOwner: null,
        waitedObjectName: null
      }
    ],
    lockWaits: [
      {
        sid: '158',
        lockType: 'TX',
        heldMode: 'NONE',
        requestedMode: 'EXCLUSIVE (X)',
        blockState: 'NOT_BLOCKING',
        secondsInMode: 2,
        objectOwner: null,
        objectName: null,
        id1: '589827',
        id2: '1842'
      },
      {
        sid: '164',
        lockType: 'TX',
        heldMode: 'EXCLUSIVE (X)',
        requestedMode: 'NONE',
        blockState: 'BLOCKING_LOCAL',
        secondsInMode: 11,
        objectOwner: null,
        objectName: null,
        id1: '589827',
        id2: '1842'
      }
    ],
    statements: [
      {
        sqlId: '7f3q9k1n5b2vx',
        planHashValue: '2894105623',
        forceMatchingSignature: '18446744073709551610',
        literalVariantCount: 1,
        planCount: 1,
        schemaName: 'BOOTUI_SHOP',
        scope: 'SELECTED_SCHEMA',
        sqlText: 'SELECT ID, STATUS, TOTAL_CENTS FROM ORDERS WHERE CUSTOMER_ID = ? ORDER BY CREATED_AT DESC',
        executions: '9420',
        parseCalls: '18',
        fetches: '47100',
        rowsProcessed: '471000',
        rowsPerFetch: 10.0,
        totalElapsedMs: 6840.25,
        averageElapsedMs: 0.726,
        cpuTimeMs: 3910.4,
        userIoWaitMs: 2610.8,
        concurrencyWaitMs: 12.0,
        applicationWaitMs: 0.0,
        bufferGets: '282600',
        diskReads: '4120',
        sorts: '0'
      },
      {
        sqlId: '9k2p7t4w1x8mn',
        planHashValue: '1904827361',
        forceMatchingSignature: '9283746510293847561',
        literalVariantCount: 3,
        planCount: 1,
        schemaName: 'BOOTUI_SHOP',
        scope: 'SELECTED_SCHEMA',
        sqlText: 'UPDATE ORDERS SET STATUS = ? WHERE ID = ?',
        executions: '2180',
        parseCalls: '2180',
        fetches: '0',
        rowsProcessed: '2180',
        rowsPerFetch: null,
        totalElapsedMs: 3420.5,
        averageElapsedMs: 1.569,
        cpuTimeMs: 890.2,
        userIoWaitMs: 140.1,
        concurrencyWaitMs: 45.0,
        applicationWaitMs: 2345.2,
        bufferGets: '19620',
        diskReads: '84',
        sorts: '0'
      }
    ],
    waitEvents: [
      {
        waitClass: 'Commit',
        event: 'log file sync',
        scope: 'CONTAINER',
        totalWaits: '18420',
        totalTimeouts: '0',
        timeWaitedMs: 4210.6,
        averageWaitMs: 0.229,
        deltaWaits: '140',
        deltaTimeWaitedMs: 31.4
      },
      {
        waitClass: 'Application',
        event: 'enq: TX - row lock contention',
        scope: 'CONTAINER',
        totalWaits: '28',
        totalTimeouts: '0',
        timeWaitedMs: 2345.2,
        averageWaitMs: 83.757,
        deltaWaits: '2',
        deltaTimeWaitedMs: 412.5
      },
      {
        waitClass: 'User I/O',
        event: 'db file sequential read',
        scope: 'CONTAINER',
        totalWaits: '14280',
        totalTimeouts: '0',
        timeWaitedMs: 1890.4,
        averageWaitMs: 0.132,
        deltaWaits: '85',
        deltaTimeWaitedMs: 11.2
      }
    ],
    tables: [
      {
        schemaName: 'BOOTUI_SHOP',
        tableName: 'ORDERS',
        organization: 'HEAP',
        partitioned: false,
        estimatedRows: '125400',
        blocks: '2480',
        segmentBytes: '20971520',
        lobBytes: '4194304',
        lastAnalyzed: '2026-12-10T08:15:00',
        insertsSinceAnalyze: '1420',
        updatesSinceAnalyze: '2180',
        deletesSinceAnalyze: '12',
        truncatedSinceAnalyze: false,
        logicalReads: '310400',
        physicalReads: '4200',
        rowLockWaits: '28'
      },
      {
        schemaName: 'BOOTUI_SHOP',
        tableName: 'ORDER_ITEMS',
        organization: 'HEAP',
        partitioned: false,
        estimatedRows: '489200',
        blocks: '6120',
        segmentBytes: '50331648',
        lobBytes: null,
        lastAnalyzed: '2026-12-10T08:15:00',
        insertsSinceAnalyze: '4910',
        updatesSinceAnalyze: '0',
        deletesSinceAnalyze: '24',
        truncatedSinceAnalyze: false,
        logicalReads: '620800',
        physicalReads: '8900',
        rowLockWaits: '0'
      }
    ],
    indexes: [
      {
        schemaName: 'BOOTUI_SHOP',
        tableName: 'ORDERS',
        indexName: 'IX_ORDERS_CUSTOMER_CREATED',
        indexType: 'NORMAL',
        uniqueness: 'NONUNIQUE',
        status: 'VALID',
        visibility: 'VISIBLE',
        partitioned: false,
        unusablePartitions: 0,
        orphanedEntries: false,
        supportsForeignKey: true,
        blevel: 2,
        leafBlocks: '640',
        distinctKeys: '18400',
        clusteringFactor: '42100',
        segmentBytes: '6291456',
        totalAccessCount: '9420',
        totalExecCount: '9420',
        totalRowsReturned: '471000',
        lastUsed: '2026-12-10T10:00:00',
        logicalReads: '184200',
        rowLockWaits: '0'
      },
      {
        schemaName: 'BOOTUI_SHOP',
        tableName: 'ORDERS',
        indexName: 'PK_ORDERS',
        indexType: 'NORMAL',
        uniqueness: 'UNIQUE',
        status: 'VALID',
        visibility: 'VISIBLE',
        partitioned: false,
        unusablePartitions: 0,
        orphanedEntries: false,
        supportsForeignKey: false,
        blevel: 1,
        leafBlocks: '310',
        distinctKeys: '125400',
        clusteringFactor: '3890',
        segmentBytes: '3145728',
        totalAccessCount: '14200',
        totalExecCount: '14200',
        totalRowsReturned: '14200',
        lastUsed: '2026-12-10T10:00:00',
        logicalReads: '98400',
        rowLockWaits: '28'
      }
    ],
    tablespaces: [
      {
        tablespaceName: 'USERS',
        contents: 'PERMANENT',
        scope: 'CONTAINER',
        status: 'ONLINE',
        blockSizeBytes: '8192',
        usedBytes: '142606336',
        allocatedBytes: '268435456',
        maxBytes: '12884901888',
        usedPercentOfMax: 1.11,
        quotaMaxBytes: null,
        unlimitedQuota: false,
        autoextensible: true
      },
      {
        tablespaceName: 'UNDOTBS1',
        contents: 'UNDO',
        scope: 'CONTAINER',
        status: 'ONLINE',
        blockSizeBytes: '8192',
        usedBytes: '67108864',
        allocatedBytes: '209715200',
        maxBytes: '2147483648',
        usedPercentOfMax: 3.13,
        quotaMaxBytes: null,
        unlimitedQuota: false,
        autoextensible: true
      },
      {
        tablespaceName: 'TEMP',
        contents: 'TEMPORARY',
        scope: 'CONTAINER',
        status: 'ONLINE',
        blockSizeBytes: '8192',
        usedBytes: '4194304',
        allocatedBytes: '134217728',
        maxBytes: '2147483648',
        usedPercentOfMax: 0.2,
        quotaMaxBytes: null,
        unlimitedQuota: false,
        autoextensible: true
      }
    ],
    undoIntervals: [
      {
        beginTime: '2026-12-10T09:50:00',
        endTime: '2026-12-10T10:00:00',
        undoBlocks: '184',
        txCount: '612',
        maxQuerySeconds: 4,
        maxQuerySqlId: '7f3q9k1n5b2vx',
        snapshotTooOldCount: '0',
        noSpaceErrorCount: '0',
        tunedUndoRetentionSeconds: 900
      }
    ],
    settings: [
      {
        name: 'control_management_pack_access',
        value: 'DIAGNOSTIC+TUNING',
        databaseValue: null,
        scope: 'SESSION',
        source: 'SYS.V_$PARAMETER',
        modified: false
      },
      {
        name: 'cursor_sharing',
        value: 'EXACT',
        databaseValue: null,
        scope: 'SESSION',
        source: 'SYS.V_$PARAMETER',
        modified: false
      },
      {
        name: 'open_cursors',
        value: '300',
        databaseValue: null,
        scope: 'SESSION',
        source: 'SYS.V_$PARAMETER',
        modified: false
      },
      {
        name: 'session_cached_cursors',
        value: '50',
        databaseValue: null,
        scope: 'SESSION',
        source: 'SYS.V_$PARAMETER',
        modified: false
      },
      {
        name: 'statistics_level',
        value: 'TYPICAL',
        databaseValue: null,
        scope: 'SESSION',
        source: 'SYS.V_$PARAMETER',
        modified: false
      },
      {
        name: 'NLS_COMP',
        value: 'BINARY',
        databaseValue: 'BINARY',
        scope: 'SESSION',
        source: 'SYS.NLS_SESSION_PARAMETERS',
        modified: false
      },
      {
        name: 'NLS_SORT',
        value: 'BINARY',
        databaseValue: 'BINARY',
        scope: 'SESSION',
        source: 'SYS.NLS_SESSION_PARAMETERS',
        modified: false
      }
    ],
    changes: [
      {
        metric: 'session logical reads',
        scope: 'CONTAINER',
        unit: 'blocks',
        delta: '18420',
        previousReadAt: 1699999940000,
        readAt: 1700000000850,
        qualification: 'Same instance, startup time, and container open time with non-decreasing counters.'
      },
      {
        metric: 'DB time',
        scope: 'CONTAINER',
        unit: 'us',
        delta: '420000',
        previousReadAt: 1699999940000,
        readAt: 1700000000850,
        qualification: 'Same instance, startup time, and container open time with non-decreasing counters.'
      }
    ],
    truncated: false,
    ...overrides
  }

  const rowCounts = {
    'vital-signs': (source.vitalSigns?.length || 0) + (source.timeModel?.length || 0),
    sessions: (source.sessions?.length || 0) + (source.lockWaits?.length || 0),
    statements: source.statements?.length || 0,
    waits: source.waitEvents?.length || 0,
    tables: source.tables?.length || 0,
    indexes: source.indexes?.length || 0,
    storage: (source.tablespaces?.length || 0) + (source.undoIntervals?.length || 0),
    settings: source.settings?.length || 0
  }
  source.sections = source.sections.map((section) => ({
    ...section,
    rowCount: section.rowCount || rowCounts[section.id] || 0
  }))
  return source
}

export function oracleReport(overrides = {}) {
  const dataSources = overrides.dataSources ?? [oracleDataSource()]
  return {
    localOnly: true,
    disclaimer:
      'Explicit, bounded READ ONLY observations of pack-free Oracle dynamic performance and dictionary views, never application rows, AWR/ASH, or SQL Monitor.',
    status: 'READ',
    message: null,
    readStartedAt: 1700000000000,
    readAt: 1700000000850,
    dataSourcesRead: dataSources.filter((s) => s.status !== 'ERROR').length,
    dataSources,
    diagnostics: [],
    limitations: [],
    truncated: false,
    ...overrides
  }
}
