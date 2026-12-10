// Explicit projection of the Oracle DTOs. Never enumerate arbitrary response properties:
// raw SQL literals, bind captures, filesystem paths, and host addresses are excluded.
const text = (key, label, extra = {}) => ({key, label, ...extra})
const counter = (key, label, extra = {}) => ({key, label, type: 'counter', ...extra})
const duration = (key, label, type = 'ms') => ({key, label, type})

export const oracleColumns = {
  sessions: [
    counter('sid', 'SID'),
    counter('serialNumber', 'Serial#'),
    text('bootUiProbe', 'Probe'),
    text('status', 'Status'),
    text('waitClass', 'Wait class'),
    text('event', 'Wait event', {wrap: true}),
    duration('waitTimeMs', 'Wait time'),
    counter('openCursors', 'Open cursors'),
    text('transactionStatus', 'Transaction'),
    duration('transactionAgeSeconds', 'Tx age', 's'),
    text('blockingStatus', 'Blocker state'),
    counter('blockingSid', 'Blocking SID'),
    text('sqlId', 'SQL ID'),
    text('username', 'User')
  ],
  lockWaits: [
    counter('sid', 'SID'),
    text('lockType', 'Enqueue'),
    text('heldMode', 'Held mode'),
    text('requestedMode', 'Requested mode'),
    text('blockState', 'Blocking scope'),
    duration('secondsInMode', 'Time in mode', 's'),
    text('objectOwner', 'Object owner'),
    text('objectName', 'Object'),
    counter('id1', 'ID1'),
    counter('id2', 'ID2')
  ],
  statements: [
    text('sqlText', 'Literal-redacted SQL', {wrap: true, emptyText: 'Withheld by policy'}),
    counter('executions', 'Executions'),
    counter('parseCalls', 'Parses'),
    text('rowsPerFetch', 'Rows/fetch'),
    counter('literalVariantCount', 'Variants'),
    duration('totalElapsedMs', 'Total time'),
    duration('averageElapsedMs', 'Average'),
    duration('userIoWaitMs', 'User I/O'),
    counter('bufferGets', 'Buffer gets'),
    counter('planHashValue', 'Plan hash'),
    counter('forceMatchingSignature', 'Force sig'),
    text('sqlId', 'SQL ID')
  ],
  waits: [
    text('waitClass', 'Wait class'),
    text('event', 'Wait event', {wrap: true}),
    counter('totalWaits', 'Total waits'),
    counter('totalTimeouts', 'Timeouts'),
    duration('timeWaitedMs', 'Total waited'),
    duration('averageWaitMs', 'Average wait'),
    counter('deltaWaits', 'Delta waits'),
    duration('deltaTimeWaitedMs', 'Delta waited'),
    text('scope', 'Scope')
  ],
  tables: [
    text('schemaName', 'Schema'),
    text('tableName', 'Table'),
    counter('estimatedRows', 'Estimated rows'),
    counter('segmentBytes', 'Table bytes'),
    counter('lobBytes', 'LOB bytes'),
    text('lastAnalyzed', 'Last analyzed'),
    counter('insertsSinceAnalyze', 'Inserts'),
    counter('updatesSinceAnalyze', 'Updates'),
    counter('deletesSinceAnalyze', 'Deletes'),
    counter('logicalReads', 'Logical reads'),
    counter('rowLockWaits', 'Row-lock waits')
  ],
  indexes: [
    text('schemaName', 'Schema'),
    text('tableName', 'Table'),
    text('indexName', 'Index'),
    text('uniqueness', 'Uniqueness'),
    text('status', 'Status'),
    text('visibility', 'Visibility'),
    text('supportsForeignKey', 'FK'),
    counter('blevel', 'B-level'),
    counter('clusteringFactor', 'Clustering factor'),
    counter('segmentBytes', 'Bytes'),
    counter('totalAccessCount', 'Sampled accesses'),
    text('lastUsed', 'Last used')
  ],
  storage: [
    text('tablespaceName', 'Tablespace'),
    text('contents', 'Contents'),
    text('scope', 'Scope'),
    text('status', 'Status'),
    counter('usedBytes', 'Used (bytes)'),
    counter('allocatedBytes', 'Allocated (bytes)'),
    counter('maxBytes', 'Max / quota (bytes)', {emptyText: '—'}),
    text('usedPercentOfMax', 'Used %'),
    text('unlimitedQuota', 'Unlimited quota'),
    text('autoextensible', 'Autoextensible'),
    counter('blockSizeBytes', 'Block size')
  ],
  undoIntervals: [
    text('beginTime', 'Window start'),
    text('endTime', 'Window end'),
    counter('snapshotTooOldCount', 'ORA-01555 count'),
    counter('noSpaceErrorCount', 'No-space errors'),
    duration('maxQuerySeconds', 'Longest query', 's'),
    text('maxQuerySqlId', 'Longest SQL ID'),
    duration('tunedUndoRetentionSeconds', 'Tuned retention', 's'),
    counter('undoBlocks', 'Undo blocks'),
    counter('txCount', 'Transactions')
  ],
  settings: [
    text('name', 'Setting / NLS parameter'),
    text('value', 'Session / active value', {wrap: true}),
    text('databaseValue', 'Database default (NLS)'),
    text('modified', 'Modified / differs'),
    text('scope', 'Scope'),
    text('source', 'Source', {wrap: true})
  ],
  capabilities: [
    text('source', 'Source', {wrap: true}),
    text('scope', 'Scope'),
    text('readability', 'Readability'),
    text('collection', 'Collection'),
    text('reason', 'Qualification', {wrap: true})
  ]
}
