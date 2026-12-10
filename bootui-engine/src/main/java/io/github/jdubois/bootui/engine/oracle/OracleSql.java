package io.github.jdubois.bootui.engine.oracle;

/**
 * Single centralized catalog of Oracle SQL statements issued by the Oracle panel.
 *
 * <p>Every statement starts with {@link #MARKER}, qualifies Oracle dictionary and {@code V_$} views with
 * {@code SYS.} so user schemas and private synonyms cannot shadow them, binds every filter and row cap with
 * {@code ?} (no runtime string concatenation), and strictly excludes all Diagnostics Pack, Tuning Pack,
 * {@code GV$}, {@code DBA_FREE_SPACE}, {@code V$OPEN_CURSOR}, bind-capture, and {@code CLOB} columns.</p>
 */
final class OracleSql {

    static final String MARKER = "/* bootui:oracle */ ";

    static final String SET_READ_ONLY_TRANSACTION = MARKER + "SET TRANSACTION READ ONLY";

    static final String SESSION_CONTEXT = MARKER
            + "SELECT"
            + " SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA') AS current_schema,"
            + " SYS_CONTEXT('USERENV', 'SESSION_USER') AS session_user,"
            + " SYS_CONTEXT('USERENV', 'CON_NAME') AS con_name,"
            + " SYS_CONTEXT('USERENV', 'CON_ID') AS con_id,"
            + " SYS_CONTEXT('USERENV', 'INSTANCE') AS instance_number,"
            + " SYS_CONTEXT('USERENV', 'INSTANCE_NAME') AS instance_name,"
            + " SYS_CONTEXT('USERENV', 'DB_NAME') AS db_name,"
            + " SYS_CONTEXT('USERENV', 'SERVICE_NAME') AS service_name,"
            + " SYS_CONTEXT('USERENV', 'DATABASE_ROLE') AS database_role,"
            + " SYS_CONTEXT('USERENV', 'SID') AS sid,"
            + " SYS_CONTEXT('USERENV', 'ISDBA') AS is_dba"
            + " FROM SYS.DUAL"
            + " FETCH FIRST ? ROWS ONLY";

    static final String VERSION_V_DOLLAR = MARKER + "SELECT banner FROM SYS.V_$VERSION FETCH FIRST ? ROWS ONLY";

    static final String VERSION_PRODUCT_COMPONENT =
            MARKER + "SELECT product, version, version_full FROM SYS.PRODUCT_COMPONENT_VERSION FETCH FIRST ? ROWS ONLY";

    static final String VERSION_PRODUCT_COMPONENT_LEGACY =
            MARKER + "SELECT product, version FROM SYS.PRODUCT_COMPONENT_VERSION FETCH FIRST ? ROWS ONLY";

    static final String INSTANCE_INFO = MARKER
            + "SELECT instance_number, instance_name, version,"
            + " TO_CHAR(startup_time, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS startup_time_iso,"
            + " status, parallel, database_status, edition"
            + " FROM SYS.V_$INSTANCE"
            + " FETCH FIRST ? ROWS ONLY";

    static final String CONTAINER_INFO = MARKER
            + "SELECT con_id, name, open_mode, restricted,"
            + " TO_CHAR(open_time, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS open_time_iso, total_size"
            + " FROM SYS.V_$CONTAINERS"
            + " WHERE con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID'))"
            + " FETCH FIRST ? ROWS ONLY";

    static final String RESOURCE_LIMITS = MARKER
            + "SELECT resource_name, current_utilization, max_utilization, initial_allocation, limit_value, con_id"
            + " FROM SYS.V_$RESOURCE_LIMIT"
            + " WHERE resource_name IN ('processes', 'sessions')"
            + " AND (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY resource_name, con_id ASC"
            + " FETCH FIRST ? ROWS ONLY";

    static final String TIME_MODEL_CONTAINER = MARKER
            + "SELECT stat_name, value"
            + " FROM SYS.V_$CON_SYS_TIME_MODEL"
            + " WHERE con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID'))"
            + " AND stat_name IN ("
            + "'DB time', 'DB CPU', 'sql execute elapsed time', 'parse time elapsed',"
            + " 'hard parse elapsed time', 'PL/SQL execution elapsed time',"
            + " 'connection management call elapsed time', 'failed parse elapsed time'"
            + ")"
            + " ORDER BY value DESC, stat_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String TIME_MODEL_INSTANCE = MARKER
            + "SELECT stat_name, value"
            + " FROM SYS.V_$SYS_TIME_MODEL"
            + " WHERE stat_name IN ("
            + "'DB time', 'DB CPU', 'sql execute elapsed time', 'parse time elapsed',"
            + " 'hard parse elapsed time', 'PL/SQL execution elapsed time',"
            + " 'connection management call elapsed time', 'failed parse elapsed time'"
            + ")"
            + " ORDER BY value DESC, stat_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SYSSTAT_CONTAINER = MARKER
            + "SELECT name, value"
            + " FROM SYS.V_$CON_SYSSTAT"
            + " WHERE con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID'))"
            + " AND name IN ("
            + "'session logical reads', 'physical reads', 'db block changes', 'consistent gets',"
            + " 'db block gets', 'parse count (total)', 'parse count (hard)', 'parse count (failures)',"
            + " 'execute count', 'session cursor cache hits', 'user commits', 'user rollbacks',"
            + " 'redo size', 'sorts (memory)', 'sorts (disk)', 'logons cumulative',"
            + " 'enqueue waits', 'enqueue timeouts', 'enqueue deadlocks'"
            + ")"
            + " ORDER BY name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SYSSTAT_INSTANCE = MARKER
            + "SELECT name, value"
            + " FROM SYS.V_$SYSSTAT"
            + " WHERE name IN ("
            + "'session logical reads', 'physical reads', 'db block changes', 'consistent gets',"
            + " 'db block gets', 'parse count (total)', 'parse count (hard)', 'parse count (failures)',"
            + " 'execute count', 'session cursor cache hits', 'user commits', 'user rollbacks',"
            + " 'redo size', 'sorts (memory)', 'sorts (disk)', 'logons cumulative',"
            + " 'enqueue waits', 'enqueue timeouts', 'enqueue deadlocks'"
            + ")"
            + " ORDER BY name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SGA_INFO = MARKER
            + "SELECT name, bytes, resizeable, con_id"
            + " FROM SYS.V_$SGAINFO"
            + " WHERE name IN ("
            + "'Buffer Cache Size', 'Shared Pool Size', 'Large Pool Size',"
            + " 'Java Pool Size', 'Free SGA Memory Available', 'Maximum SGA Size'"
            + ")"
            + " AND (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY name, con_id ASC"
            + " FETCH FIRST ? ROWS ONLY";

    static final String PGA_STAT = MARKER
            + "SELECT name, value, unit, con_id"
            + " FROM SYS.V_$PGASTAT"
            + " WHERE name IN ("
            + "'aggregate PGA target parameter', 'aggregate PGA auto target', 'total PGA inuse',"
            + " 'total PGA allocated', 'maximum PGA allocated', 'over allocation count', 'cache hit percentage'"
            + ")"
            + " AND (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY name, con_id ASC"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SCHEMA_INVALID_OBJECTS = MARKER
            + "SELECT COUNT(*) AS invalid_count"
            + " FROM SYS.ALL_OBJECTS"
            + " WHERE owner = ?"
            + " AND status = 'INVALID'"
            + " AND object_name NOT LIKE 'BIN$%'"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SESSIONS = MARKER
            + "SELECT sid, serial#, username, schemaname, status, state, wait_class, event,"
            + " wait_time_micro, last_call_et, sql_id, taddr,"
            + " module, action, client_identifier, program, machine, service_name,"
            + " blocking_session_status, blocking_instance, blocking_session,"
            + " final_blocking_instance, final_blocking_session, row_wait_obj#"
            + " FROM SYS.V_$SESSION"
            + " WHERE type = 'USER'"
            + " AND (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY DECODE(status, 'ACTIVE', 0, 1), DECODE(taddr, NULL, 1, 0), last_call_et DESC, sid"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SESSION_BY_SID = MARKER
            + "SELECT sid, serial#, username, schemaname, status, state, wait_class, event,"
            + " wait_time_micro, last_call_et, sql_id, taddr,"
            + " module, action, client_identifier, program, machine, service_name,"
            + " blocking_session_status, blocking_instance, blocking_session,"
            + " final_blocking_instance, final_blocking_session, row_wait_obj#"
            + " FROM SYS.V_$SESSION"
            + " WHERE sid = ?"
            + " AND (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " FETCH FIRST ? ROWS ONLY";

    static final String TRANSACTIONS = MARKER
            + "SELECT addr, status, ROUND((SYSDATE - start_date) * 86400) AS age_seconds,"
            + " used_ublk, used_urec"
            + " FROM SYS.V_$TRANSACTION"
            + " WHERE (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY start_date ASC"
            + " FETCH FIRST ? ROWS ONLY";

    static final String OPEN_CURSORS_STAT_ID = MARKER
            + "SELECT statistic# AS stat_id"
            + " FROM SYS.V_$STATNAME"
            + " WHERE name = 'opened cursors current'"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SESSION_OPEN_CURSORS = MARKER
            + "SELECT sid, value AS open_cursors"
            + " FROM SYS.V_$SESSTAT"
            + " WHERE statistic# = ?"
            + " AND value > 0"
            + " AND (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY value DESC, sid"
            + " FETCH FIRST ? ROWS ONLY";

    static final String CONTENDING_LOCKS = MARKER
            + "SELECT sid, type AS lock_type, id1, id2, lmode, request, block, ctime"
            + " FROM SYS.V_$LOCK"
            + " WHERE (request > 0 OR block > 0)"
            + " AND (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY ctime DESC, sid"
            + " FETCH FIRST ? ROWS ONLY";

    static final String OBJECT_BY_ID = MARKER
            + "SELECT object_id, owner, object_name, subobject_name, object_type"
            + " FROM SYS.ALL_OBJECTS"
            + " WHERE object_id = ?"
            + " FETCH FIRST ? ROWS ONLY";

    static final String STATEMENTS_SCHEMA_SCOPED = MARKER
            + "SELECT s.sql_id, s.plan_hash_value, s.force_matching_signature, s.version_count,"
            + " s.sql_text, s.executions, s.parse_calls, s.fetches, s.rows_processed,"
            + " s.elapsed_time, s.cpu_time, s.user_io_wait_time, s.concurrency_wait_time,"
            + " s.application_wait_time, s.buffer_gets, s.disk_reads, s.sorts"
            + " FROM SYS.V_$SQLSTATS s"
            + " WHERE (s.con_id = 0 OR s.con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " AND s.sql_text NOT LIKE '/* bootui:%'"
            + " AND EXISTS ("
            + "SELECT 1 FROM SYS.V_$SQL c"
            + " WHERE c.sql_id = s.sql_id"
            + " AND c.con_id = s.con_id"
            + " AND c.parsing_schema_name = ?"
            + " AND c.command_type IN (2, 3, 6, 7, 47, 189)"
            + ")"
            + " ORDER BY s.elapsed_time DESC, s.sql_id"
            + " FETCH FIRST ? ROWS ONLY";

    static final String STATEMENTS_SQLAREA_FALLBACK = MARKER
            + "SELECT sql_id, plan_hash_value, force_matching_signature, version_count,"
            + " sql_text, executions, parse_calls, fetches, rows_processed,"
            + " elapsed_time, cpu_time, user_io_wait_time, concurrency_wait_time,"
            + " application_wait_time, buffer_gets, disk_reads, sorts"
            + " FROM SYS.V_$SQLAREA"
            + " WHERE (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " AND parsing_schema_name = ?"
            + " AND command_type IN (2, 3, 6, 7, 47, 189)"
            + " AND sql_text NOT LIKE '/* bootui:%'"
            + " ORDER BY elapsed_time DESC, sql_id"
            + " FETCH FIRST ? ROWS ONLY";

    static final String STATEMENTS_CONTAINER_FALLBACK = MARKER
            + "SELECT sql_id, plan_hash_value, force_matching_signature, version_count,"
            + " sql_text, executions, parse_calls, fetches, rows_processed,"
            + " elapsed_time, cpu_time, user_io_wait_time, concurrency_wait_time,"
            + " application_wait_time, buffer_gets, disk_reads, sorts"
            + " FROM SYS.V_$SQLSTATS"
            + " WHERE (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " AND sql_text NOT LIKE '/* bootui:%'"
            + " ORDER BY elapsed_time DESC, sql_id"
            + " FETCH FIRST ? ROWS ONLY";

    static final String WAIT_EVENTS_CONTAINER = MARKER
            + "SELECT wait_class, event,"
            + " total_waits_fg AS total_waits,"
            + " total_timeouts_fg AS total_timeouts,"
            + " time_waited_micro_fg AS time_waited_micro"
            + " FROM SYS.V_$CON_SYSTEM_EVENT"
            + " WHERE con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID'))"
            + " AND UPPER(wait_class) <> 'IDLE'"
            + " AND total_waits_fg > 0"
            + " ORDER BY time_waited_micro_fg DESC, event"
            + " FETCH FIRST ? ROWS ONLY";

    static final String WAIT_EVENTS_INSTANCE = MARKER
            + "SELECT wait_class, event,"
            + " total_waits_fg AS total_waits,"
            + " total_timeouts_fg AS total_timeouts,"
            + " time_waited_micro_fg AS time_waited_micro"
            + " FROM SYS.V_$SYSTEM_EVENT"
            + " WHERE UPPER(wait_class) <> 'IDLE'"
            + " AND total_waits_fg > 0"
            + " ORDER BY time_waited_micro_fg DESC, event"
            + " FETCH FIRST ? ROWS ONLY";

    static final String TABLES_CATALOG = MARKER
            + "SELECT t.owner AS schema_name, t.table_name, t.iot_type, t.temporary, t.partitioned,"
            + " t.num_rows, t.blocks,"
            + " TO_CHAR(t.last_analyzed, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS last_analyzed_iso,"
            + " m.inserts, m.updates, m.deletes, m.truncated"
            + " FROM SYS.ALL_TABLES t"
            + " LEFT JOIN SYS.ALL_TAB_MODIFICATIONS m"
            + " ON m.table_owner = t.owner"
            + " AND m.table_name = t.table_name"
            + " AND m.partition_name IS NULL"
            + " AND m.subpartition_name IS NULL"
            + " WHERE t.owner = ?"
            + " AND t.table_name NOT LIKE 'BIN$%'"
            + " ORDER BY NVL(t.blocks, -1) DESC, NVL(t.num_rows, -1) DESC, t.table_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SCHEMA_LOBS = MARKER
            + "SELECT table_name, segment_name, index_name"
            + " FROM SYS.ALL_LOBS"
            + " WHERE owner = ?"
            + " AND table_name NOT LIKE 'BIN$%'"
            + " FETCH FIRST ? ROWS ONLY";

    static final String USER_SEGMENT_SIZES = MARKER
            + "SELECT segment_name, segment_type, SUM(bytes) AS total_bytes"
            + " FROM SYS.USER_SEGMENTS"
            + " WHERE segment_name NOT LIKE 'BIN$%'"
            + " GROUP BY segment_name, segment_type"
            + " FETCH FIRST ? ROWS ONLY";

    static final String DBA_SEGMENT_SIZES = MARKER
            + "SELECT segment_name, segment_type, SUM(bytes) AS total_bytes"
            + " FROM SYS.DBA_SEGMENTS"
            + " WHERE owner = ?"
            + " AND segment_name NOT LIKE 'BIN$%'"
            + " GROUP BY segment_name, segment_type"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SEGMENT_STATISTICS = MARKER
            + "SELECT object_name, object_type, statistic_name, SUM(value) AS stat_value"
            + " FROM SYS.V_$SEGMENT_STATISTICS"
            + " WHERE owner = ?"
            + " AND statistic_name IN ('logical reads', 'physical reads', 'row lock waits')"
            + " AND object_name NOT LIKE 'BIN$%'"
            + " GROUP BY object_name, object_type, statistic_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String INDEXES_CATALOG = MARKER
            + "SELECT owner AS schema_name, table_name, index_name, index_type, uniqueness,"
            + " status, visibility, partitioned, orphaned_entries,"
            + " blevel, leaf_blocks, distinct_keys, clustering_factor,"
            + " TO_CHAR(last_analyzed, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS last_analyzed_iso"
            + " FROM SYS.ALL_INDEXES"
            + " WHERE table_owner = ?"
            + " AND table_name NOT LIKE 'BIN$%'"
            + " AND index_name NOT LIKE 'BIN$%'"
            + " ORDER BY NVL(leaf_blocks, -1) DESC, table_name, index_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String UNUSABLE_INDEX_PARTITIONS = MARKER
            + "SELECT index_name, SUM(unusable_count) AS unusable_partitions"
            + " FROM ("
            + "SELECT i.index_name, COUNT(*) AS unusable_count"
            + " FROM SYS.ALL_IND_PARTITIONS p"
            + " JOIN SYS.ALL_INDEXES i ON i.owner = p.index_owner AND i.index_name = p.index_name"
            + " WHERE i.table_owner = ? AND p.status = 'UNUSABLE' AND i.index_type <> 'DOMAIN'"
            + " GROUP BY i.index_name"
            + " UNION ALL "
            + "SELECT i.index_name, COUNT(*) AS unusable_count"
            + " FROM SYS.ALL_IND_SUBPARTITIONS sp"
            + " JOIN SYS.ALL_INDEXES i ON i.owner = sp.index_owner AND i.index_name = sp.index_name"
            + " WHERE i.table_owner = ? AND sp.status = 'UNUSABLE' AND i.index_type <> 'DOMAIN'"
            + " GROUP BY i.index_name"
            + ")"
            + " GROUP BY index_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String FOREIGN_KEY_COLUMNS = MARKER
            + "SELECT c.table_name, c.constraint_name, cc.column_name, cc.position"
            + " FROM SYS.ALL_CONSTRAINTS c"
            + " JOIN SYS.ALL_CONS_COLUMNS cc ON cc.owner = c.owner AND cc.constraint_name = c.constraint_name"
            + " WHERE c.owner = ?"
            + " AND c.constraint_type = 'R'"
            + " AND c.table_name NOT LIKE 'BIN$%'"
            + " ORDER BY c.table_name, c.constraint_name, cc.position"
            + " FETCH FIRST ? ROWS ONLY";

    static final String INDEX_LEADING_COLUMNS = MARKER
            + "SELECT table_name, index_name, column_name, column_position"
            + " FROM SYS.ALL_IND_COLUMNS"
            + " WHERE table_owner = ?"
            + " AND table_name NOT LIKE 'BIN$%'"
            + " ORDER BY table_name, index_name, column_position"
            + " FETCH FIRST ? ROWS ONLY";

    static final String DBA_INDEX_USAGE_BY_OWNER = MARKER
            + "SELECT name AS index_name, total_access_count, total_exec_count, total_rows_returned,"
            + " TO_CHAR(last_used, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS last_used_iso"
            + " FROM SYS.DBA_INDEX_USAGE"
            + " WHERE owner = ?"
            + " FETCH FIRST ? ROWS ONLY";

    static final String INDEX_USAGE_INFO = MARKER
            + "SELECT index_stats_enabled, index_stats_collection_type,"
            + " TO_CHAR(last_flush_time, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS last_flush_iso"
            + " FROM SYS.V_$INDEX_USAGE_INFO"
            + " FETCH FIRST ? ROWS ONLY";

    static final String DBA_TABLESPACES_METRICS = MARKER
            + "SELECT t.tablespace_name, t.contents, t.status, t.block_size,"
            + " m.used_space AS used_blocks, m.tablespace_size AS max_blocks, m.used_percent"
            + " FROM SYS.DBA_TABLESPACES t"
            + " LEFT JOIN SYS.DBA_TABLESPACE_USAGE_METRICS m ON m.tablespace_name = t.tablespace_name"
            + " ORDER BY NVL(m.used_percent, -1) DESC, t.tablespace_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String DBA_DATA_FILES_ROLLUP = MARKER
            + "SELECT tablespace_name, SUM(bytes) AS allocated_bytes,"
            + " SUM(CASE WHEN autoextensible = 'YES' THEN GREATEST(bytes, maxbytes) ELSE bytes END) AS max_bytes,"
            + " MAX(CASE WHEN autoextensible = 'YES' THEN 1 ELSE 0 END) AS any_autoextensible"
            + " FROM SYS.DBA_DATA_FILES"
            + " GROUP BY tablespace_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String DBA_TEMP_SPACE = MARKER
            + "SELECT tablespace_name, tablespace_size AS allocated_bytes, allocated_space, free_space"
            + " FROM SYS.DBA_TEMP_FREE_SPACE"
            + " FETCH FIRST ? ROWS ONLY";

    static final String USER_TABLESPACES_QUOTAS = MARKER
            + "SELECT t.tablespace_name, t.contents, t.status, t.block_size,"
            + " q.bytes AS quota_used_bytes, q.max_bytes AS quota_max_bytes"
            + " FROM SYS.USER_TABLESPACES t"
            + " LEFT JOIN SYS.USER_TS_QUOTAS q ON q.tablespace_name = t.tablespace_name"
            + " ORDER BY t.tablespace_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String USER_SEGMENTS_BY_TABLESPACE = MARKER
            + "SELECT tablespace_name, SUM(bytes) AS used_bytes"
            + " FROM SYS.USER_SEGMENTS"
            + " WHERE segment_name NOT LIKE 'BIN$%'"
            + " GROUP BY tablespace_name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String SESSION_UNLIMITED_TS_PRIV = MARKER
            + "SELECT privilege"
            + " FROM SYS.SESSION_PRIVS"
            + " WHERE privilege = 'UNLIMITED TABLESPACE'"
            + " FETCH FIRST ? ROWS ONLY";

    static final String UNDO_INTERVALS = MARKER
            + "SELECT TO_CHAR(begin_time, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS begin_time_iso,"
            + " TO_CHAR(end_time, 'YYYY-MM-DD\"T\"HH24:MI:SS') AS end_time_iso,"
            + " undoblks, txncount, maxquerylen, maxqueryid,"
            + " ssolderrcnt, nospaceerrcnt, tuned_undoretention"
            + " FROM SYS.V_$UNDOSTAT"
            + " WHERE (con_id = 0 OR con_id = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))"
            + " ORDER BY begin_time DESC"
            + " FETCH FIRST ? ROWS ONLY";

    static final String PARAMETERS = MARKER
            + "SELECT name, value, isdefault, ismodified, ispdb_modifiable"
            + " FROM SYS.V_$PARAMETER"
            + " WHERE name IN ("
            + "'processes', 'sessions', 'open_cursors', 'session_cached_cursors', 'cursor_sharing',"
            + " 'sga_target', 'sga_max_size', 'memory_target', 'pga_aggregate_target', 'pga_aggregate_limit',"
            + " 'db_block_size', 'undo_tablespace', 'undo_retention', 'statistics_level', 'timed_statistics',"
            + " 'control_management_pack_access', 'commit_write', 'commit_logging', 'commit_wait',"
            + " 'ddl_lock_timeout', 'max_idle_time', 'max_idle_blocker_time', 'optimizer_mode',"
            + " 'optimizer_index_cost_adj', 'optimizer_use_invisible_indexes', 'parallel_max_servers',"
            + " 'resource_limit'"
            + ")"
            + " ORDER BY name"
            + " FETCH FIRST ? ROWS ONLY";

    static final String NLS_PARAMETERS = MARKER
            + "SELECT s.parameter AS name, s.value AS session_value, d.value AS database_value"
            + " FROM SYS.NLS_SESSION_PARAMETERS s"
            + " LEFT JOIN SYS.NLS_DATABASE_PARAMETERS d ON d.parameter = s.parameter"
            + " WHERE s.parameter IN ("
            + "'NLS_COMP', 'NLS_SORT', 'NLS_CHARACTERSET', 'NLS_NCHAR_CHARACTERSET',"
            + " 'NLS_LENGTH_SEMANTICS', 'NLS_DATE_FORMAT', 'NLS_TIMESTAMP_FORMAT', 'NLS_TIMESTAMP_TZ_FORMAT'"
            + ")"
            + " ORDER BY s.parameter"
            + " FETCH FIRST ? ROWS ONLY";

    private OracleSql() {}
}
