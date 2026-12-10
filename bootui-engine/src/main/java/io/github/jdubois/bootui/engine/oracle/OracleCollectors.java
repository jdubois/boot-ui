package io.github.jdubois.bootui.engine.oracle;

import io.github.jdubois.bootui.core.dto.OracleCapabilityDto;
import io.github.jdubois.bootui.core.dto.OracleDataSourceDto;
import io.github.jdubois.bootui.core.dto.OracleIndexDto;
import io.github.jdubois.bootui.core.dto.OracleLockWaitDto;
import io.github.jdubois.bootui.core.dto.OracleMetricDto;
import io.github.jdubois.bootui.core.dto.OracleSectionDto;
import io.github.jdubois.bootui.core.dto.OracleSessionDto;
import io.github.jdubois.bootui.core.dto.OracleSettingDto;
import io.github.jdubois.bootui.core.dto.OracleStatementDto;
import io.github.jdubois.bootui.core.dto.OracleTableDto;
import io.github.jdubois.bootui.core.dto.OracleTablespaceDto;
import io.github.jdubois.bootui.core.dto.OracleUndoIntervalDto;
import io.github.jdubois.bootui.core.dto.OracleWaitEventDto;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pack-free Oracle collectors with independent per-section privilege resilience.
 *
 * <p>Every section degrades independently when a {@code SYS.V_$*} or {@code SYS.DBA_*} view is ungranted,
 * while {@code USER_*} views are queried only when {@code SESSION_USER.equals(CURRENT_SCHEMA)} so switched-schema
 * connections never report false zeros for the wrong owner.</p>
 */
final class OracleCollectors {

    static final String INSTANCE = "INSTANCE";
    static final String CONTAINER = "CONTAINER";
    static final String SCHEMA = "SELECTED_SCHEMA";
    static final String SCHEMA_QUOTA = "SCHEMA_QUOTA";
    static final String SESSION_SCOPE = "SESSION";

    private static final int MAX_OBJECT_LOOKUPS = 25;
    private static final int MAX_MISSING_BLOCKER_LOOKUPS = 10;

    private final Connection connection;
    private final OracleReadBudget budget;
    private final OracleRowLimits limits;
    private final OracleValues.Policy policy;
    private final Clock clock;
    private final String name;
    private final long started;
    private final Map<String, String> context;
    private final String serverVersion;
    private final String serverBanner;
    private final String readOnlyQualification;

    private final Map<String, Section> sections = new LinkedHashMap<>();
    private final List<OracleCapabilityDto> capabilities = new ArrayList<>();
    private final List<OracleMetricDto> vitalSigns = new ArrayList<>();
    private final List<OracleMetricDto> timeModel = new ArrayList<>();
    private final List<OracleSessionDto> sessions = new ArrayList<>();
    private final List<OracleLockWaitDto> lockWaits = new ArrayList<>();
    private final List<OracleStatementDto> statements = new ArrayList<>();
    private final List<OracleWaitEventDto> waitEvents = new ArrayList<>();
    private final List<OracleTableDto> tables = new ArrayList<>();
    private final List<OracleIndexDto> indexes = new ArrayList<>();
    private final List<OracleTablespaceDto> tablespaces = new ArrayList<>();
    private final List<OracleUndoIntervalDto> undoIntervals = new ArrayList<>();
    private final List<OracleSettingDto> settings = new ArrayList<>();
    private final Map<String, ObjectName> objectCache = new HashMap<>();

    private boolean fatal;
    private String instanceNumber;
    private String instanceName;
    private String startupTimeIso;
    private String pdbOpenTimeIso;
    private boolean racCluster;
    private String statisticsLevel = "UNKNOWN";
    private String openCursorsLimit;
    private OracleCounterSample counterSample;

    OracleCollectors(
            Connection connection,
            OracleReadBudget budget,
            OracleRowLimits limits,
            OracleValues.Policy policy,
            Clock clock,
            String name,
            Map<String, String> context,
            String serverVersion,
            String serverBanner,
            String readOnlyQualification) {
        this.connection = connection;
        this.budget = budget;
        this.limits = limits;
        this.policy = policy;
        this.clock = clock;
        this.name = name;
        this.started = clock.millis();
        this.context = context;
        this.serverVersion = serverVersion;
        this.serverBanner = serverBanner;
        this.readOnlyQualification = readOnlyQualification;
        this.instanceNumber = OracleValues.text(context.get("instance_number"));
        this.instanceName = OracleValues.text(context.get("instance_name"));

        String containerOrInstance = isMultitenantContainer() ? CONTAINER : INSTANCE;
        section("vital-signs", "Vital signs", containerOrInstance);
        section("sessions", "Sessions", CONTAINER);
        section("statements", "Statements", SCHEMA);
        section("waits", "Waits", containerOrInstance);
        section("tables", "Tables", SCHEMA);
        section("indexes", "Indexes", SCHEMA);
        section("storage", "Storage", CONTAINER);
        section("settings", "Settings", SESSION_SCOPE);
    }

    private void section(String id, String title, String scope) {
        sections.put(id, new Section(id, title, scope));
    }

    OracleDataSourceDto collect() {
        collectSettingsAndNls();
        collectVitalSigns();
        collectSessionsAndLocks();
        collectStatements();
        collectWaitEvents();
        collectIndexes();
        collectTables();
        collectStorageAndUndo();

        sections.get("vital-signs").rowCount = vitalSigns.size() + timeModel.size();
        sections.get("sessions").rowCount = sessions.size() + lockWaits.size();
        sections.get("statements").rowCount = statements.size();
        sections.get("waits").rowCount = Math.min(waitEvents.size(), limits.maxWaits());
        sections.get("tables").rowCount = tables.size();
        sections.get("indexes").rowCount = indexes.size();
        sections.get("storage").rowCount = tablespaces.size() + undoIntervals.size();
        sections.get("settings").rowCount = settings.size();

        long finishedAt = clock.millis();
        counterSample = new OracleCounterSample(
                started,
                finishedAt,
                instanceNumber,
                startupTimeIso,
                containerId(),
                containerName(),
                pdbOpenTimeIso,
                vitalSigns,
                timeModel,
                waitEvents);
        return report(null);
    }

    OracleCounterSample counterSample() {
        return counterSample;
    }

    private void collectSettingsAndNls() {
        Section section = sections.get("settings");
        QueryOutcome params = tryQuery("SYS.V_$PARAMETER", OracleSql.PARAMETERS, limits.maxSettings(), INSTANCE);
        if (params.rows != null) {
            if (params.rows.truncated()) {
                section.truncated = true;
            }
            if (params.rows.reason() != null) {
                section.reason(params.rows.reason());
            }
            for (Map<String, String> row : params.rows.values()) {
                String paramName = OracleValues.text(row.get("name"));
                String rawValue = row.get("value");
                if ("statistics_level".equalsIgnoreCase(paramName) && rawValue != null) {
                    statisticsLevel = rawValue.strip().toUpperCase(Locale.ROOT);
                }
                if ("open_cursors".equalsIgnoreCase(paramName)) {
                    openCursorsLimit = OracleValues.counter(rawValue);
                }
                String modified = row.get("ismodified");
                boolean isModified = modified != null && !"FALSE".equalsIgnoreCase(modified.strip());
                settings.add(new OracleSettingDto(
                        paramName,
                        OracleValues.settingValue(paramName, rawValue, policy),
                        null,
                        SESSION_SCOPE,
                        "SYS.V_$PARAMETER",
                        isModified));
            }
        } else if (params.denied) {
            section.reason("SYS.V_$PARAMETER is inaccessible; showing session and database NLS settings only.");
            section.hint(grantHint("SYS.V_$PARAMETER"));
        } else if (params.errorReason != null) {
            section.reason(params.errorReason);
        }

        int remaining = Math.max(1, limits.maxSettings() - settings.size());
        QueryOutcome nls = tryQuery("SYS.NLS_SESSION_PARAMETERS", OracleSql.NLS_PARAMETERS, remaining, SESSION_SCOPE);
        if (nls.rows != null) {
            if (nls.rows.truncated()) {
                section.truncated = true;
            }
            for (Map<String, String> row : nls.rows.values()) {
                String nlsName = OracleValues.text(row.get("name"));
                String sessVal = OracleValues.settingValue(nlsName, row.get("session_value"), policy);
                String dbVal = OracleValues.settingValue(nlsName, row.get("database_value"), policy);
                boolean differs = sessVal != null && dbVal != null && !sessVal.equals(dbVal);
                settings.add(new OracleSettingDto(
                        nlsName, sessVal, dbVal, SESSION_SCOPE, "SYS.NLS_SESSION_PARAMETERS", differs));
            }
        } else if (params.rows == null) {
            section.failed = !params.denied && !nls.denied;
            section.skipped = params.denied || nls.denied;
            if (nls.errorReason != null) {
                section.reason(nls.errorReason);
            }
        }
    }

    private void collectVitalSigns() {
        Section section = sections.get("vital-signs");
        boolean anyVdollarReadable = false;
        List<String> missingViews = new ArrayList<>();

        QueryOutcome inst = tryQuery("SYS.V_$INSTANCE", OracleSql.INSTANCE_INFO, 1, INSTANCE);
        if (inst.rows != null && !inst.rows.values().isEmpty()) {
            anyVdollarReadable = true;
            Map<String, String> row = inst.rows.values().get(0);
            if (row.get("instance_number") != null) {
                instanceNumber = OracleValues.text(row.get("instance_number"));
            }
            if (row.get("instance_name") != null) {
                instanceName = OracleValues.text(row.get("instance_name"));
            }
            startupTimeIso = OracleValues.text(row.get("startup_time_iso"));
            racCluster = "YES".equalsIgnoreCase(row.get("parallel"));
        } else if (inst.denied) {
            missingViews.add("SYS.V_$INSTANCE");
        } else if (inst.errorReason != null) {
            section.reason(inst.errorReason);
        }

        if (isMultitenantContainer()) {
            QueryOutcome pdb = tryQuery("SYS.V_$CONTAINERS", OracleSql.CONTAINER_INFO, 1, CONTAINER);
            if (pdb.rows != null && !pdb.rows.values().isEmpty()) {
                anyVdollarReadable = true;
                Map<String, String> row = pdb.rows.values().get(0);
                pdbOpenTimeIso = OracleValues.text(row.get("open_time_iso"));
                String totalSize = OracleValues.counter(row.get("total_size"));
                if (totalSize != null) {
                    vitalSigns.add(new OracleMetricDto(
                            "container_total_bytes",
                            "Container size",
                            totalSize,
                            "bytes",
                            CONTAINER,
                            "SYS.V_$CONTAINERS"));
                }
            } else if (pdb.denied) {
                missingViews.add("SYS.V_$CONTAINERS");
            }
        }

        Set<String> seenVitalIds = new HashSet<>();
        QueryOutcome resLimits = tryQuery("SYS.V_$RESOURCE_LIMIT", OracleSql.RESOURCE_LIMITS, 10, INSTANCE);
        if (resLimits.rows != null) {
            anyVdollarReadable = true;
            for (Map<String, String> row : resLimits.rows.values()) {
                String resName = OracleValues.text(row.get("resource_name"));
                if (resName == null || !seenVitalIds.add(resName + "_current")) {
                    continue;
                }
                seenVitalIds.add(resName + "_limit");
                vitalSigns.add(new OracleMetricDto(
                        resName + "_current",
                        capitalize(resName) + " (current)",
                        OracleValues.counter(row.get("current_utilization")),
                        "count",
                        INSTANCE,
                        "SYS.V_$RESOURCE_LIMIT"));
                vitalSigns.add(new OracleMetricDto(
                        resName + "_limit",
                        capitalize(resName) + " (limit)",
                        OracleValues.limitOrCounter(row.get("limit_value")),
                        "count",
                        INSTANCE,
                        "SYS.V_$RESOURCE_LIMIT"));
            }
        } else if (resLimits.denied) {
            missingViews.add("SYS.V_$RESOURCE_LIMIT");
        }

        boolean timed = !"BASIC".equalsIgnoreCase(statisticsLevel);
        if (!timed) {
            section.reason("STATISTICS_LEVEL is BASIC; DB time-model and segment timing statistics are disabled.");
        } else {
            QueryOutcome tm = isMultitenantContainer()
                    ? tryQuery("SYS.V_$CON_SYS_TIME_MODEL", OracleSql.TIME_MODEL_CONTAINER, 16, CONTAINER)
                    : tryQuery("SYS.V_$SYS_TIME_MODEL", OracleSql.TIME_MODEL_INSTANCE, 16, INSTANCE);
            String tmSource = isMultitenantContainer() ? "SYS.V_$CON_SYS_TIME_MODEL" : "SYS.V_$SYS_TIME_MODEL";
            String tmScope = isMultitenantContainer() ? CONTAINER : INSTANCE;
            if (tm.rows != null) {
                anyVdollarReadable = true;
                for (Map<String, String> row : tm.rows.values()) {
                    String statName = OracleValues.text(row.get("stat_name"));
                    if (statName != null) {
                        timeModel.add(new OracleMetricDto(
                                statName, statName, OracleValues.counter(row.get("value")), "us", tmScope, tmSource));
                    }
                }
            } else if (tm.denied) {
                missingViews.add(tmSource);
            }
        }

        QueryOutcome sysstat = isMultitenantContainer()
                ? tryQuery("SYS.V_$CON_SYSSTAT", OracleSql.SYSSTAT_CONTAINER, 30, CONTAINER)
                : tryQuery("SYS.V_$SYSSTAT", OracleSql.SYSSTAT_INSTANCE, 30, INSTANCE);
        String sysstatSource = isMultitenantContainer() ? "SYS.V_$CON_SYSSTAT" : "SYS.V_$SYSSTAT";
        String sysstatScope = isMultitenantContainer() ? CONTAINER : INSTANCE;
        if (sysstat.rows != null) {
            anyVdollarReadable = true;
            for (Map<String, String> row : sysstat.rows.values()) {
                String statName = OracleValues.text(row.get("name"));
                if (statName == null) {
                    continue;
                }
                String unit =
                        switch (statName) {
                            case "redo size" -> "bytes";
                            case "session logical reads",
                                    "physical reads",
                                    "db block changes",
                                    "consistent gets",
                                    "db block gets" -> "blocks";
                            default -> "count";
                        };
                vitalSigns.add(new OracleMetricDto(
                        statName, statName, OracleValues.counter(row.get("value")), unit, sysstatScope, sysstatSource));
            }
        } else if (sysstat.denied) {
            missingViews.add(sysstatSource);
        }

        QueryOutcome sga = tryQuery("SYS.V_$SGAINFO", OracleSql.SGA_INFO, 20, INSTANCE);
        if (sga.rows != null) {
            anyVdollarReadable = true;
            for (Map<String, String> row : sga.rows.values()) {
                String sgaName = OracleValues.text(row.get("name"));
                if (sgaName != null && seenVitalIds.add("sga:" + sgaName)) {
                    vitalSigns.add(new OracleMetricDto(
                            "sga:" + sgaName,
                            "SGA " + sgaName,
                            OracleValues.counter(row.get("bytes")),
                            "bytes",
                            INSTANCE,
                            "SYS.V_$SGAINFO"));
                }
            }
        } else if (sga.denied) {
            missingViews.add("SYS.V_$SGAINFO");
        }

        QueryOutcome pga = tryQuery("SYS.V_$PGASTAT", OracleSql.PGA_STAT, 20, INSTANCE);
        if (pga.rows != null) {
            anyVdollarReadable = true;
            for (Map<String, String> row : pga.rows.values()) {
                String pgaName = OracleValues.text(row.get("name"));
                if (pgaName == null || !seenVitalIds.add("pga:" + pgaName)) {
                    continue;
                }
                String rawUnit = row.get("unit");
                String unit = "bytes".equalsIgnoreCase(rawUnit)
                        ? "bytes"
                        : "percent".equalsIgnoreCase(rawUnit) ? "%" : "count";
                vitalSigns.add(new OracleMetricDto(
                        "pga:" + pgaName,
                        "PGA " + pgaName,
                        OracleValues.counter(row.get("value")),
                        unit,
                        INSTANCE,
                        "SYS.V_$PGASTAT"));
            }
        } else if (pga.denied) {
            missingViews.add("SYS.V_$PGASTAT");
        }

        if (currentSchema() != null) {
            QueryOutcome invalid =
                    tryQuery("SYS.ALL_OBJECTS", OracleSql.SCHEMA_INVALID_OBJECTS, 1, SCHEMA, currentSchema());
            if (invalid.rows != null && !invalid.rows.values().isEmpty()) {
                vitalSigns.add(new OracleMetricDto(
                        "schema_invalid_objects",
                        "Invalid schema objects",
                        OracleValues.counter(invalid.rows.values().get(0).get("invalid_count")),
                        "count",
                        SCHEMA,
                        "SYS.ALL_OBJECTS"));
            }
        }

        if (openCursorsLimit != null) {
            vitalSigns.add(new OracleMetricDto(
                    "open_cursors_parameter",
                    "open_cursors (per session limit)",
                    openCursorsLimit,
                    "count",
                    SESSION_SCOPE,
                    "SYS.V_$PARAMETER"));
        }

        if (!missingViews.isEmpty()) {
            section.reason("Server-wide vital signs are incomplete because "
                    + String.join(", ", missingViews)
                    + (missingViews.size() == 1 ? " is" : " are")
                    + " inaccessible; schema-scoped indicators remain visible.");
            section.hint(grantHint(missingViews.toArray(String[]::new)));
            if (!anyVdollarReadable && vitalSigns.isEmpty()) {
                section.skipped = true;
            }
        }
    }

    private void collectSessionsAndLocks() {
        Section section = sections.get("sessions");
        if (fatal) {
            section.skipped = true;
            section.reason("Not queried after connection failure.");
            return;
        }
        QueryOutcome sessOutcome = tryQuery("SYS.V_$SESSION", OracleSql.SESSIONS, limits.maxSessions(), CONTAINER);
        if (sessOutcome.rows == null) {
            section.skipped = sessOutcome.denied;
            section.failed = !sessOutcome.denied;
            section.reason(sessOutcome.errorReason);
            if (sessOutcome.denied) {
                section.hint(grantHint(
                        "SYS.V_$SESSION", "SYS.V_$TRANSACTION", "SYS.V_$STATNAME", "SYS.V_$SESSTAT", "SYS.V_$LOCK"));
            }
            return;
        }
        if (sessOutcome.rows.truncated()) {
            section.truncated = true;
        }
        if (sessOutcome.rows.reason() != null) {
            section.reason(sessOutcome.rows.reason());
        }

        List<Map<String, String>> rawSessions = new ArrayList<>(sessOutcome.rows.values());
        Set<String> presentSids = new HashSet<>();
        for (Map<String, String> row : rawSessions) {
            String sid = OracleValues.counter(row.get("sid"));
            if (sid != null) {
                presentSids.add(sid);
            }
        }

        // Backfill local-instance blockers that fell outside the top-N session window so blockers are never dangling.
        Set<String> missingLocalBlockers = new LinkedHashSet<>();
        for (Map<String, String> row : rawSessions) {
            if ("VALID".equalsIgnoreCase(row.get("blocking_session_status"))) {
                String bInst = OracleValues.counter(row.get("blocking_instance"));
                String bSid = OracleValues.counter(row.get("blocking_session"));
                if (bSid != null && !presentSids.contains(bSid) && (bInst == null || bInst.equals(instanceNumber))) {
                    missingLocalBlockers.add(bSid);
                    if (missingLocalBlockers.size() >= MAX_MISSING_BLOCKER_LOOKUPS) {
                        break;
                    }
                }
            }
        }
        for (String missingSid : missingLocalBlockers) {
            if (budget.exhausted()) {
                break;
            }
            QueryOutcome blockerLookup =
                    tryQuery("SYS.V_$SESSION", OracleSql.SESSION_BY_SID, 1, CONTAINER, Long.parseLong(missingSid));
            if (blockerLookup.rows != null && !blockerLookup.rows.values().isEmpty()) {
                rawSessions.add(blockerLookup.rows.values().get(0));
                presentSids.add(missingSid);
            }
        }

        Map<String, Map<String, String>> txByAddr = new HashMap<>();
        QueryOutcome txOutcome =
                tryQuery("SYS.V_$TRANSACTION", OracleSql.TRANSACTIONS, limits.maxSessions(), CONTAINER);
        if (txOutcome.rows != null) {
            for (Map<String, String> tx : txOutcome.rows.values()) {
                String addr = tx.get("addr");
                if (addr != null) {
                    txByAddr.put(addr, tx);
                }
            }
        } else if (txOutcome.denied) {
            section.reason("SYS.V_$TRANSACTION is inaccessible; open transaction ages and undo blocks are unknown.");
        }

        Map<String, String> cursorsBySid = new HashMap<>();
        QueryOutcome statIdOutcome = tryQuery("SYS.V_$STATNAME", OracleSql.OPEN_CURSORS_STAT_ID, 1, CONTAINER);
        if (statIdOutcome.rows != null && !statIdOutcome.rows.values().isEmpty()) {
            Long statId = OracleValues.nonNegativeLong(
                    statIdOutcome.rows.values().get(0).get("stat_id"));
            if (statId != null) {
                QueryOutcome cursorsOutcome = tryQuery(
                        "SYS.V_$SESSTAT",
                        OracleSql.SESSION_OPEN_CURSORS,
                        Math.max(limits.maxSessions(), 200),
                        CONTAINER,
                        statId);
                if (cursorsOutcome.rows != null) {
                    for (Map<String, String> cRow : cursorsOutcome.rows.values()) {
                        String sid = OracleValues.counter(cRow.get("sid"));
                        String count = OracleValues.counter(cRow.get("open_cursors"));
                        if (sid != null && count != null) {
                            cursorsBySid.put(sid, count);
                        }
                    }
                } else if (cursorsOutcome.denied) {
                    section.reason("SYS.V_$SESSTAT is inaccessible; per-session open cursor counts are unknown.");
                }
            }
        } else if (statIdOutcome.denied) {
            section.reason("SYS.V_$STATNAME is inaccessible; per-session open cursor counts are unknown.");
        }

        String probeSid = OracleValues.counter(context.get("sid"));
        boolean timed = !"BASIC".equalsIgnoreCase(statisticsLevel);
        for (Map<String, String> row : rawSessions) {
            String sid = OracleValues.counter(row.get("sid"));
            boolean isProbe = probeSid != null && probeSid.equals(sid);
            String state = OracleValues.text(row.get("state"));
            boolean currentlyWaiting = "WAITING".equalsIgnoreCase(state);

            String taddr = row.get("taddr");
            Map<String, String> tx = taddr == null ? null : txByAddr.get(taddr);
            String txStatus = tx != null
                    ? OracleValues.text(tx.get("status"))
                    : (taddr != null && !taddr.isBlank() ? "OPEN" : null);

            String blockingStatus = OracleValues.text(row.get("blocking_session_status"));
            boolean hasValidBlocker =
                    "VALID".equalsIgnoreCase(blockingStatus) || "GLOBAL".equalsIgnoreCase(blockingStatus);
            String blockingInst = hasValidBlocker ? OracleValues.counter(row.get("blocking_instance")) : null;
            String blockingSid = hasValidBlocker ? OracleValues.counter(row.get("blocking_session")) : null;
            String finalInst = hasValidBlocker ? OracleValues.counter(row.get("final_blocking_instance")) : null;
            String finalSid = hasValidBlocker ? OracleValues.counter(row.get("final_blocking_session")) : null;

            ObjectName waitedObj = null;
            if (currentlyWaiting) {
                Long objId = OracleValues.nonNegativeLong(row.get("row_wait_obj#"));
                if (objId != null && objId > 0) {
                    waitedObj = resolveObject(objId);
                }
            }

            sessions.add(new OracleSessionDto(
                    sid,
                    OracleValues.counter(row.get("serial#")),
                    isProbe,
                    OracleValues.exposed("oracle.session.user", row.get("username"), policy),
                    OracleValues.exposed("oracle.session.schema", row.get("schemaname"), policy),
                    OracleValues.text(row.get("status")),
                    state,
                    currentlyWaiting ? OracleValues.text(row.get("wait_class")) : "On CPU / idle",
                    currentlyWaiting ? OracleValues.text(row.get("event")) : null,
                    currentlyWaiting ? OracleValues.microsToMillis(row.get("wait_time_micro"), timed) : null,
                    OracleValues.nonNegativeLong(row.get("last_call_et")),
                    OracleValues.text(row.get("sql_id")),
                    OracleValues.optionalExposed("oracle.session.module", row.get("module"), policy),
                    OracleValues.optionalExposed("oracle.session.action", row.get("action"), policy),
                    OracleValues.optionalExposed("oracle.session.client_id", row.get("client_identifier"), policy),
                    OracleValues.exposed("oracle.session.program", row.get("program"), policy),
                    OracleValues.exposed("oracle.session.machine", row.get("machine"), policy),
                    OracleValues.exposed("oracle.session.service", row.get("service_name"), policy),
                    sid == null ? null : cursorsBySid.get(sid),
                    txStatus,
                    tx == null ? null : OracleValues.nonNegativeLong(tx.get("age_seconds")),
                    tx == null ? null : OracleValues.counter(tx.get("used_ublk")),
                    tx == null ? null : OracleValues.counter(tx.get("used_urec")),
                    hasValidBlocker ? blockingStatus : null,
                    blockingInst,
                    blockingSid,
                    finalInst,
                    finalSid,
                    waitedObj == null ? null : waitedObj.owner,
                    waitedObj == null ? null : waitedObj.name));
        }

        QueryOutcome lockOutcome = tryQuery("SYS.V_$LOCK", OracleSql.CONTENDING_LOCKS, limits.maxLocks(), CONTAINER);
        if (lockOutcome.rows != null) {
            if (lockOutcome.rows.truncated()) {
                section.truncated = true;
            }
            for (Map<String, String> lRow : lockOutcome.rows.values()) {
                String lockType = OracleValues.text(lRow.get("lock_type"));
                Long id1Num = OracleValues.nonNegativeLong(lRow.get("id1"));
                ObjectName lockObj =
                        "TM".equalsIgnoreCase(lockType) && id1Num != null && id1Num > 0 ? resolveObject(id1Num) : null;
                lockWaits.add(new OracleLockWaitDto(
                        OracleValues.counter(lRow.get("sid")),
                        lockType,
                        lockModeName(lRow.get("lmode")),
                        lockModeName(lRow.get("request")),
                        blockStateName(lRow.get("block")),
                        OracleValues.nonNegativeLong(lRow.get("ctime")),
                        lockObj == null ? null : lockObj.owner,
                        lockObj == null ? null : lockObj.name,
                        OracleValues.counter(lRow.get("id1")),
                        OracleValues.counter(lRow.get("id2"))));
            }
        } else if (lockOutcome.denied) {
            section.reason("SYS.V_$LOCK is inaccessible; enqueue lock modes (TX/TM) could not be read.");
        }
    }

    private void collectStatements() {
        Section section = sections.get("statements");
        if (fatal) {
            section.skipped = true;
            section.reason("Not queried after connection failure.");
            return;
        }
        String schema = currentSchema();
        OracleQuery.Rows rows = null;
        String statementScope = SCHEMA;

        if (schema != null) {
            QueryOutcome scoped = tryQuery(
                    "SYS.V_$SQLSTATS", OracleSql.STATEMENTS_SCHEMA_SCOPED, limits.maxStatements(), SCHEMA, schema);
            if (scoped.rows != null) {
                rows = scoped.rows;
            } else if (scoped.denied) {
                QueryOutcome sqlArea = tryQuery(
                        "SYS.V_$SQLAREA",
                        OracleSql.STATEMENTS_SQLAREA_FALLBACK,
                        limits.maxStatements(),
                        SCHEMA,
                        schema);
                if (sqlArea.rows != null) {
                    rows = sqlArea.rows;
                } else {
                    QueryOutcome containerWide = tryQuery(
                            "SYS.V_$SQLSTATS",
                            OracleSql.STATEMENTS_CONTAINER_FALLBACK,
                            limits.maxStatements(),
                            CONTAINER);
                    if (containerWide.rows != null) {
                        rows = containerWide.rows;
                        statementScope = CONTAINER;
                        section.scope = CONTAINER;
                        section.reason("SYS.V_$SQL and SYS.V_$SQLAREA are inaccessible, so SYS.V_$SQLSTATS could not"
                                + " be filtered to CURRENT_SCHEMA; showing container-wide statements.");
                        section.hint(grantHint("SYS.V_$SQLSTATS", "SYS.V_$SQL"));
                    } else {
                        section.skipped = containerWide.denied && sqlArea.denied;
                        section.failed = !section.skipped;
                        section.reason(
                                containerWide.errorReason != null ? containerWide.errorReason : scoped.errorReason);
                        if (section.skipped) {
                            section.hint(grantHint("SYS.V_$SQLSTATS", "SYS.V_$SQL"));
                        }
                        return;
                    }
                }
            } else {
                section.failed = true;
                section.reason(scoped.errorReason);
                return;
            }
        } else {
            section.skipped = true;
            section.reason("CURRENT_SCHEMA was not reported; statement ranking was skipped.");
            return;
        }

        if (rows.truncated()) {
            section.truncated = true;
        }
        if (rows.reason() != null) {
            section.reason(rows.reason());
        }

        Map<String, Integer> signatureCounts = new HashMap<>();
        for (Map<String, String> row : rows.values()) {
            String sig = OracleValues.counter(row.get("force_matching_signature"));
            if (sig != null && !"0".equals(sig)) {
                signatureCounts.merge(sig, 1, Integer::sum);
            }
        }

        boolean timed = !"BASIC".equalsIgnoreCase(statisticsLevel);
        for (Map<String, String> row : rows.values()) {
            String executions = OracleValues.counter(row.get("executions"));
            String fetches = OracleValues.counter(row.get("fetches"));
            String rowsProcessed = OracleValues.counter(row.get("rows_processed"));
            Double totalElapsedMs = OracleValues.microsToMillis(row.get("elapsed_time"), timed);
            Double avgElapsedMs = null;
            if (totalElapsedMs != null && executions != null && new BigInteger(executions).signum() > 0) {
                avgElapsedMs = OracleValues.ratio(String.valueOf(Math.round(totalElapsedMs * 1000.0)), executions, 3);
                if (avgElapsedMs != null) {
                    avgElapsedMs = avgElapsedMs / 1000.0;
                }
            }
            Double rowsPerFetch = OracleValues.ratio(rowsProcessed, fetches, 1);
            String sig = OracleValues.counter(row.get("force_matching_signature"));
            Integer literalVariants = sig != null && !"0".equals(sig) ? signatureCounts.get(sig) : null;

            statements.add(new OracleStatementDto(
                    OracleValues.text(row.get("sql_id")),
                    OracleValues.counter(row.get("plan_hash_value")),
                    sig,
                    literalVariants,
                    OracleValues.nonNegativeInt(row.get("version_count")),
                    SCHEMA.equals(statementScope) ? schema : null,
                    statementScope,
                    OracleQueryText.sanitize(row.get("sql_text"), policy),
                    executions,
                    OracleValues.counter(row.get("parse_calls")),
                    fetches,
                    rowsProcessed,
                    rowsPerFetch,
                    totalElapsedMs,
                    avgElapsedMs,
                    OracleValues.microsToMillis(row.get("cpu_time"), timed),
                    OracleValues.microsToMillis(row.get("user_io_wait_time"), timed),
                    OracleValues.microsToMillis(row.get("concurrency_wait_time"), timed),
                    OracleValues.microsToMillis(row.get("application_wait_time"), timed),
                    OracleValues.counter(row.get("buffer_gets")),
                    OracleValues.counter(row.get("disk_reads")),
                    OracleValues.counter(row.get("sorts"))));
        }
    }

    private void collectWaitEvents() {
        Section section = sections.get("waits");
        if (fatal) {
            section.skipped = true;
            section.reason("Not queried after connection failure.");
            return;
        }
        int windowCap = Math.max(limits.maxWaits(), 100);
        String sourceView = isMultitenantContainer() ? "SYS.V_$CON_SYSTEM_EVENT" : "SYS.V_$SYSTEM_EVENT";
        String scope = isMultitenantContainer() ? CONTAINER : INSTANCE;
        QueryOutcome outcome = isMultitenantContainer()
                ? tryQuery(sourceView, OracleSql.WAIT_EVENTS_CONTAINER, windowCap, scope)
                : tryQuery(sourceView, OracleSql.WAIT_EVENTS_INSTANCE, windowCap, scope);
        if (outcome.rows == null) {
            section.skipped = outcome.denied;
            section.failed = !outcome.denied;
            section.reason(outcome.errorReason);
            if (outcome.denied) {
                section.hint(grantHint(sourceView));
            }
            return;
        }
        if (outcome.rows.values().size() > limits.maxWaits() || outcome.rows.truncated()) {
            section.truncated = true;
        }
        if (outcome.rows.reason() != null) {
            section.reason(outcome.rows.reason());
        }

        boolean timed = !"BASIC".equalsIgnoreCase(statisticsLevel);
        for (Map<String, String> row : outcome.rows.values()) {
            String waits = OracleValues.counter(row.get("total_waits"));
            Double waitedMs = OracleValues.microsToMillis(row.get("time_waited_micro"), timed);
            Double avgMs = null;
            if (waitedMs != null && waits != null && new BigInteger(waits).signum() > 0) {
                avgMs = Math.round((waitedMs / new BigInteger(waits).doubleValue()) * 1000.0) / 1000.0;
            }
            waitEvents.add(new OracleWaitEventDto(
                    OracleValues.text(row.get("wait_class")),
                    OracleValues.text(row.get("event")),
                    scope,
                    waits,
                    OracleValues.counter(row.get("total_timeouts")),
                    waitedMs,
                    avgMs,
                    null,
                    null));
        }
    }

    private void collectIndexes() {
        Section section = sections.get("indexes");
        if (fatal) {
            section.skipped = true;
            section.reason("Not queried after connection failure.");
            return;
        }
        String schema = currentSchema();
        if (schema == null) {
            section.skipped = true;
            section.reason("CURRENT_SCHEMA was not reported; index catalog was skipped.");
            return;
        }

        QueryOutcome catalog =
                tryQuery("SYS.ALL_INDEXES", OracleSql.INDEXES_CATALOG, limits.maxIndexes(), SCHEMA, schema);
        if (catalog.rows == null) {
            section.skipped = catalog.denied;
            section.failed = !catalog.denied;
            section.reason(catalog.errorReason);
            return;
        }
        if (catalog.rows.truncated()) {
            section.truncated = true;
        }
        if (catalog.rows.reason() != null) {
            section.reason(catalog.rows.reason());
        }

        Map<String, Integer> unusablePartitionsByIndex = new HashMap<>();
        QueryOutcome partOutcome = tryQuery(
                "SYS.ALL_IND_PARTITIONS",
                OracleSql.UNUSABLE_INDEX_PARTITIONS,
                limits.maxIndexes(),
                SCHEMA,
                schema,
                schema);
        if (partOutcome.rows != null) {
            for (Map<String, String> row : partOutcome.rows.values()) {
                String idx = row.get("index_name");
                Integer count = OracleValues.nonNegativeInt(row.get("unusable_partitions"));
                if (idx != null && count != null) {
                    unusablePartitionsByIndex.put(idx, count);
                }
            }
        }

        Set<String> fkSupportingIndexes = resolveForeignKeySupportingIndexes(schema);

        Map<String, Map<String, String>> usageByIndex = new HashMap<>();
        QueryOutcome usageOutcome = tryQuery(
                "SYS.DBA_INDEX_USAGE", OracleSql.DBA_INDEX_USAGE_BY_OWNER, limits.maxIndexes(), SCHEMA, schema);
        if (usageOutcome.rows != null) {
            for (Map<String, String> row : usageOutcome.rows.values()) {
                String idx = row.get("index_name");
                if (idx != null) {
                    usageByIndex.put(idx, row);
                }
            }
            QueryOutcome infoOutcome = tryQuery("SYS.V_$INDEX_USAGE_INFO", OracleSql.INDEX_USAGE_INFO, 1, CONTAINER);
            if (infoOutcome.rows != null && !infoOutcome.rows.values().isEmpty()) {
                Map<String, String> info = infoOutcome.rows.values().get(0);
                String mode = "0".equals(info.get("index_stats_collection_type")) ? "ALL" : "SAMPLED";
                String lastFlush = OracleValues.text(info.get("last_flush_iso"));
                section.hint("Index usage counters come from SYS.DBA_INDEX_USAGE (" + mode
                        + " collection, flushed periodically"
                        + (lastFlush != null ? "; last flush " + lastFlush : "")
                        + "). Missing or zero access counts never prove an index is safe to drop.");
            }
        } else if (usageOutcome.denied) {
            section.reason("SYS.DBA_INDEX_USAGE is inaccessible; showing Tier-1 catalog structure, partition status,"
                    + " and foreign-key backing without sampled access counters.");
            section.hint(grantHint("SYS.DBA_INDEX_USAGE", "SYS.V_$INDEX_USAGE_INFO"));
        }

        Map<String, BigInteger> indexSegmentBytes = readSegmentBytesByType(schema, section, "INDEX");
        Map<String, Map<String, String>> segStatsByIndex = readSegmentStats(schema, "INDEX");

        int totalUnusable = 0;
        for (Map<String, String> row : catalog.rows.values()) {
            String indexName = OracleValues.text(row.get("index_name"));
            String tableName = OracleValues.text(row.get("table_name"));
            String rawStatus = OracleValues.text(row.get("status"));
            boolean partitioned = "YES".equalsIgnoreCase(row.get("partitioned"));
            int unusableParts = indexName == null ? 0 : unusablePartitionsByIndex.getOrDefault(indexName, 0);
            if ("UNUSABLE".equalsIgnoreCase(rawStatus) || unusableParts > 0) {
                totalUnusable++;
            }
            String effectiveStatus = partitioned && "N/A".equalsIgnoreCase(rawStatus)
                    ? (unusableParts > 0 ? "UNUSABLE_PARTITIONS" : "PARTITIONED_VALID")
                    : rawStatus;

            Map<String, String> usage = indexName == null ? null : usageByIndex.get(indexName);
            Map<String, String> stats = indexName == null ? null : segStatsByIndex.get(indexName);
            BigInteger segBytes =
                    indexName == null || indexSegmentBytes == null ? null : indexSegmentBytes.get(indexName);

            indexes.add(new OracleIndexDto(
                    schema,
                    tableName,
                    indexName,
                    OracleValues.text(row.get("index_type")),
                    OracleValues.text(row.get("uniqueness")),
                    effectiveStatus,
                    OracleValues.text(row.get("visibility")),
                    partitioned,
                    unusableParts,
                    "YES".equalsIgnoreCase(row.get("orphaned_entries")),
                    tableName != null
                            && indexName != null
                            && fkSupportingIndexes.contains(tableName + "\u0000" + indexName),
                    OracleValues.nonNegativeInt(row.get("blevel")),
                    OracleValues.counter(row.get("leaf_blocks")),
                    OracleValues.counter(row.get("distinct_keys")),
                    OracleValues.counter(row.get("clustering_factor")),
                    segBytes == null ? null : segBytes.toString(),
                    usage == null ? null : OracleValues.counter(usage.get("total_access_count")),
                    usage == null ? null : OracleValues.counter(usage.get("total_exec_count")),
                    usage == null ? null : OracleValues.counter(usage.get("total_rows_returned")),
                    usage == null ? null : OracleValues.text(usage.get("last_used_iso")),
                    stats == null ? null : stats.get("logical reads"),
                    stats == null ? null : stats.get("row lock waits")));
        }

        vitalSigns.add(new OracleMetricDto(
                "schema_unusable_indexes",
                "Unusable schema indexes",
                String.valueOf(totalUnusable),
                "count",
                SCHEMA,
                "SYS.ALL_INDEXES"));
    }

    private void collectTables() {
        Section section = sections.get("tables");
        if (fatal) {
            section.skipped = true;
            section.reason("Not queried after connection failure.");
            return;
        }
        String schema = currentSchema();
        if (schema == null) {
            section.skipped = true;
            section.reason("CURRENT_SCHEMA was not reported; table catalog was skipped.");
            return;
        }

        QueryOutcome catalog = tryQuery("SYS.ALL_TABLES", OracleSql.TABLES_CATALOG, limits.maxTables(), SCHEMA, schema);
        if (catalog.rows == null) {
            section.skipped = catalog.denied;
            section.failed = !catalog.denied;
            section.reason(catalog.errorReason);
            return;
        }
        if (catalog.rows.truncated()) {
            section.truncated = true;
        }
        if (catalog.rows.reason() != null) {
            section.reason(catalog.rows.reason());
        }

        Map<String, List<String>> lobSegmentsByTable = new HashMap<>();
        QueryOutcome lobsOutcome =
                tryQuery("SYS.ALL_LOBS", OracleSql.SCHEMA_LOBS, limits.maxTables() * 4, SCHEMA, schema);
        if (lobsOutcome.rows != null) {
            for (Map<String, String> row : lobsOutcome.rows.values()) {
                String tableName = row.get("table_name");
                String segName = row.get("segment_name");
                String lobIdx = row.get("index_name");
                if (tableName != null) {
                    List<String> list = lobSegmentsByTable.computeIfAbsent(tableName, ignored -> new ArrayList<>());
                    if (segName != null) {
                        list.add(segName);
                    }
                    if (lobIdx != null) {
                        list.add(lobIdx);
                    }
                }
            }
        }

        Map<String, BigInteger> tableSegmentBytes = readSegmentBytesByType(schema, section, "TABLE");
        Map<String, BigInteger> lobSegmentBytes = readSegmentBytesByType(schema, null, "LOB");
        Map<String, Map<String, String>> segStatsByTable = readSegmentStats(schema, "TABLE");

        for (Map<String, String> row : catalog.rows.values()) {
            String tableName = OracleValues.text(row.get("table_name"));
            String iotType = OracleValues.text(row.get("iot_type"));
            boolean temporary = "Y".equalsIgnoreCase(row.get("temporary"));
            String organization = temporary ? "TEMPORARY" : (iotType != null ? iotType : "HEAP");

            BigInteger segBytes =
                    tableName == null || tableSegmentBytes == null ? null : tableSegmentBytes.get(tableName);
            BigInteger lobBytes = null;
            if (tableName != null && lobSegmentBytes != null) {
                List<String> lobSegs = lobSegmentsByTable.get(tableName);
                if (lobSegs != null && !lobSegs.isEmpty()) {
                    BigInteger sum = BigInteger.ZERO;
                    boolean anyFound = false;
                    for (String lobSeg : lobSegs) {
                        BigInteger b = lobSegmentBytes.get(lobSeg);
                        if (b != null) {
                            sum = sum.add(b);
                            anyFound = true;
                        }
                    }
                    if (anyFound) {
                        lobBytes = sum;
                    }
                }
            }

            Map<String, String> stats = tableName == null ? null : segStatsByTable.get(tableName);
            tables.add(new OracleTableDto(
                    schema,
                    tableName,
                    organization,
                    "YES".equalsIgnoreCase(row.get("partitioned")),
                    OracleValues.counter(row.get("num_rows")),
                    OracleValues.counter(row.get("blocks")),
                    segBytes == null ? null : segBytes.toString(),
                    lobBytes == null ? null : lobBytes.toString(),
                    OracleValues.text(row.get("last_analyzed_iso")),
                    OracleValues.counter(row.get("inserts")),
                    OracleValues.counter(row.get("updates")),
                    OracleValues.counter(row.get("deletes")),
                    "YES".equalsIgnoreCase(row.get("truncated")),
                    stats == null ? null : stats.get("logical reads"),
                    stats == null ? null : stats.get("physical reads"),
                    stats == null ? null : stats.get("row lock waits")));
        }
    }

    private void collectStorageAndUndo() {
        Section section = sections.get("storage");
        if (fatal) {
            section.skipped = true;
            section.reason("Not queried after connection failure.");
            return;
        }

        QueryOutcome dbaTs = tryQuery(
                "SYS.DBA_TABLESPACE_USAGE_METRICS",
                OracleSql.DBA_TABLESPACES_METRICS,
                limits.maxTablespaces(),
                CONTAINER);
        if (dbaTs.rows != null) {
            if (dbaTs.rows.truncated()) {
                section.truncated = true;
            }
            Map<String, Map<String, String>> dataFilesByTs = new HashMap<>();
            QueryOutcome df =
                    tryQuery("SYS.DBA_DATA_FILES", OracleSql.DBA_DATA_FILES_ROLLUP, limits.maxTablespaces(), CONTAINER);
            if (df.rows != null) {
                for (Map<String, String> r : df.rows.values()) {
                    if (r.get("tablespace_name") != null) {
                        dataFilesByTs.put(r.get("tablespace_name"), r);
                    }
                }
            }
            Map<String, Map<String, String>> tempByTs = new HashMap<>();
            QueryOutcome tf =
                    tryQuery("SYS.DBA_TEMP_FREE_SPACE", OracleSql.DBA_TEMP_SPACE, limits.maxTablespaces(), CONTAINER);
            if (tf.rows != null) {
                for (Map<String, String> r : tf.rows.values()) {
                    if (r.get("tablespace_name") != null) {
                        tempByTs.put(r.get("tablespace_name"), r);
                    }
                }
            }

            for (Map<String, String> row : dbaTs.rows.values()) {
                String tsName = OracleValues.text(row.get("tablespace_name"));
                String contents = OracleValues.text(row.get("contents"));
                String blockSize = OracleValues.counter(row.get("block_size"));
                String usedBytes = OracleValues.multiplyExact(row.get("used_blocks"), blockSize);
                String maxBytes = OracleValues.multiplyExact(row.get("max_blocks"), blockSize);

                Map<String, String> dfRow = tsName == null ? null : dataFilesByTs.get(tsName);
                Map<String, String> tempRow = tsName == null ? null : tempByTs.get(tsName);
                String allocatedBytes = dfRow != null
                        ? OracleValues.counter(dfRow.get("allocated_bytes"))
                        : (tempRow != null ? OracleValues.counter(tempRow.get("allocated_bytes")) : null);
                Boolean autoextensible =
                        dfRow == null ? null : "1".equals(OracleValues.counter(dfRow.get("any_autoextensible")));

                tablespaces.add(new OracleTablespaceDto(
                        tsName,
                        contents,
                        CONTAINER,
                        OracleValues.text(row.get("status")),
                        blockSize,
                        usedBytes,
                        allocatedBytes,
                        maxBytes,
                        OracleValues.number(row.get("used_percent")),
                        null,
                        false,
                        autoextensible));
            }
        } else if (sameUserAndSchema()) {
            section.scope = SCHEMA_QUOTA;
            section.reason("Container-wide SYS.DBA_TABLESPACE_USAGE_METRICS is inaccessible; showing schema"
                    + " tablespace quotas and segment bytes for SESSION_USER.");
            section.hint(grantHint(
                    "SYS.DBA_TABLESPACE_USAGE_METRICS",
                    "SYS.DBA_TABLESPACES",
                    "SYS.DBA_DATA_FILES",
                    "SYS.DBA_TEMP_FREE_SPACE",
                    "SYS.V_$UNDOSTAT"));

            boolean hasUnlimitedPriv = false;
            QueryOutcome unlim = tryQuery("SYS.SESSION_PRIVS", OracleSql.SESSION_UNLIMITED_TS_PRIV, 1, SESSION_SCOPE);
            if (unlim.rows != null && !unlim.rows.values().isEmpty()) {
                hasUnlimitedPriv = true;
            }

            Map<String, String> segBytesByTs = new HashMap<>();
            QueryOutcome userSegs = tryQuery(
                    "SYS.USER_SEGMENTS", OracleSql.USER_SEGMENTS_BY_TABLESPACE, limits.maxTablespaces(), SCHEMA_QUOTA);
            if (userSegs.rows != null) {
                for (Map<String, String> r : userSegs.rows.values()) {
                    if (r.get("tablespace_name") != null) {
                        segBytesByTs.put(r.get("tablespace_name"), OracleValues.counter(r.get("used_bytes")));
                    }
                }
            }

            QueryOutcome userTs = tryQuery(
                    "SYS.USER_TABLESPACES", OracleSql.USER_TABLESPACES_QUOTAS, limits.maxTablespaces(), SCHEMA_QUOTA);
            if (userTs.rows != null) {
                if (userTs.rows.truncated()) {
                    section.truncated = true;
                }
                for (Map<String, String> row : userTs.rows.values()) {
                    String tsName = OracleValues.text(row.get("tablespace_name"));
                    String rawQuotaMax = row.get("quota_max_bytes");
                    boolean quotaMinusOne = rawQuotaMax != null && "-1".equals(rawQuotaMax.strip());
                    boolean unlimited = hasUnlimitedPriv || quotaMinusOne;
                    String quotaMax = unlimited ? null : OracleValues.counter(rawQuotaMax);
                    String usedBytes = OracleValues.counter(row.get("quota_used_bytes"));
                    if (usedBytes == null && tsName != null) {
                        usedBytes = segBytesByTs.get(tsName);
                    }
                    Double usedPct = !unlimited && usedBytes != null && quotaMax != null
                            ? OracleValues.ratio(
                                    new BigInteger(usedBytes)
                                            .multiply(BigInteger.valueOf(100))
                                            .toString(),
                                    quotaMax,
                                    2)
                            : null;
                    tablespaces.add(new OracleTablespaceDto(
                            tsName,
                            OracleValues.text(row.get("contents")),
                            SCHEMA_QUOTA,
                            OracleValues.text(row.get("status")),
                            OracleValues.counter(row.get("block_size")),
                            usedBytes,
                            null,
                            quotaMax,
                            usedPct,
                            quotaMax,
                            unlimited,
                            null));
                }
            } else {
                section.skipped = userTs.denied;
                section.failed = !userTs.denied;
                section.reason(userTs.errorReason);
            }
        } else {
            section.skipped = dbaTs.denied;
            section.failed = !dbaTs.denied;
            section.reason("SYS.DBA_TABLESPACE_USAGE_METRICS is inaccessible, and SESSION_USER differs from"
                    + " CURRENT_SCHEMA so USER_TS_QUOTAS / USER_SEGMENTS were skipped rather than report another"
                    + " user's storage.");
            if (dbaTs.denied) {
                section.hint(grantHint("SYS.DBA_TABLESPACE_USAGE_METRICS", "SYS.DBA_TABLESPACES", "SYS.V_$UNDOSTAT"));
            }
        }

        QueryOutcome undo = tryQuery("SYS.V_$UNDOSTAT", OracleSql.UNDO_INTERVALS, 6, CONTAINER);
        if (undo.rows != null) {
            for (Map<String, String> row : undo.rows.values()) {
                undoIntervals.add(new OracleUndoIntervalDto(
                        OracleValues.text(row.get("begin_time_iso")),
                        OracleValues.text(row.get("end_time_iso")),
                        OracleValues.counter(row.get("undoblks")),
                        OracleValues.counter(row.get("txncount")),
                        OracleValues.nonNegativeLong(row.get("maxquerylen")),
                        OracleValues.text(row.get("maxqueryid")),
                        OracleValues.counter(row.get("ssolderrcnt")),
                        OracleValues.counter(row.get("nospaceerrcnt")),
                        OracleValues.nonNegativeLong(row.get("tuned_undoretention"))));
            }
        } else if (undo.denied && !section.skipped) {
            section.reason("SYS.V_$UNDOSTAT is inaccessible; 10-minute undo & ORA-01555 intervals are unavailable.");
        }
    }

    private Map<String, BigInteger> segCacheTable;
    private Map<String, BigInteger> segCacheIndex;
    private Map<String, BigInteger> segCacheLob;
    private String segUnavailableReason;
    private String segUnavailableHint;
    private boolean segReadAttempted;

    private Map<String, BigInteger> readSegmentBytesByType(String schema, Section ownerSection, String kind) {
        if (!segReadAttempted && !budget.exhausted() && !fatal) {
            segReadAttempted = true;
            OracleQuery.Rows segRows = null;
            QueryOutcome dba = tryQuery("SYS.DBA_SEGMENTS", OracleSql.DBA_SEGMENT_SIZES, 2000, SCHEMA, schema);
            if (dba.rows != null) {
                segRows = dba.rows;
            } else if (sameUserAndSchema()) {
                QueryOutcome user = tryQuery("SYS.USER_SEGMENTS", OracleSql.USER_SEGMENT_SIZES, 2000, SCHEMA);
                if (user.rows != null) {
                    segRows = user.rows;
                }
            } else if (dba.denied) {
                segUnavailableReason = "Segment byte totals are unavailable because SESSION_USER differs from"
                        + " CURRENT_SCHEMA and SYS.DBA_SEGMENTS is inaccessible.";
                segUnavailableHint = grantHint("SYS.DBA_SEGMENTS");
            }
            if (segRows != null) {
                segCacheTable = new HashMap<>();
                segCacheIndex = new HashMap<>();
                segCacheLob = new HashMap<>();
                for (Map<String, String> row : segRows.values()) {
                    String segName = row.get("segment_name");
                    String segType = row.get("segment_type");
                    String bytesStr = OracleValues.counter(row.get("total_bytes"));
                    if (segName == null || segType == null || bytesStr == null) {
                        continue;
                    }
                    BigInteger bytes = new BigInteger(bytesStr);
                    String upper = segType.toUpperCase(Locale.ROOT);
                    if (upper.startsWith("TABLE") || upper.contains("CLUSTER")) {
                        segCacheTable.merge(segName, bytes, BigInteger::add);
                    } else if (upper.startsWith("LOB")) {
                        segCacheLob.merge(segName, bytes, BigInteger::add);
                    } else if (upper.contains("INDEX")) {
                        segCacheIndex.merge(segName, bytes, BigInteger::add);
                        segCacheLob.merge(segName, bytes, BigInteger::add);
                    }
                }
            }
        }
        if (ownerSection != null && segUnavailableReason != null) {
            ownerSection.reason(segUnavailableReason);
            ownerSection.hint(segUnavailableHint);
        }
        return switch (kind) {
            case "TABLE" -> segCacheTable;
            case "INDEX" -> segCacheIndex;
            case "LOB" -> segCacheLob;
            default -> null;
        };
    }

    private Map<String, Map<String, String>> segStatsTable;
    private Map<String, Map<String, String>> segStatsIndex;
    private boolean segStatsAttempted;

    private Map<String, Map<String, String>> readSegmentStats(String schema, String kind) {
        if (!segStatsAttempted && !"BASIC".equalsIgnoreCase(statisticsLevel) && !budget.exhausted() && !fatal) {
            segStatsAttempted = true;
            segStatsTable = new HashMap<>();
            segStatsIndex = new HashMap<>();
            QueryOutcome outcome =
                    tryQuery("SYS.V_$SEGMENT_STATISTICS", OracleSql.SEGMENT_STATISTICS, 2000, SCHEMA, schema);
            if (outcome.rows != null) {
                for (Map<String, String> row : outcome.rows.values()) {
                    String objName = row.get("object_name");
                    String objType = row.get("object_type");
                    String statName = row.get("statistic_name");
                    String val = OracleValues.counter(row.get("stat_value"));
                    if (objName == null || objType == null || statName == null || val == null) {
                        continue;
                    }
                    String key = statName.toLowerCase(Locale.ROOT);
                    String upperType = objType.toUpperCase(Locale.ROOT);
                    Map<String, Map<String, String>> target = upperType.startsWith("INDEX")
                            ? segStatsIndex
                            : upperType.startsWith("TABLE") ? segStatsTable : null;
                    if (target != null) {
                        target.computeIfAbsent(objName, ignored -> new HashMap<>())
                                .merge(
                                        key,
                                        val,
                                        (a, b) -> new BigInteger(a)
                                                .add(new BigInteger(b))
                                                .toString());
                    }
                }
            }
        }
        if ("INDEX".equals(kind)) {
            return segStatsIndex == null ? Map.of() : segStatsIndex;
        }
        return segStatsTable == null ? Map.of() : segStatsTable;
    }

    private Set<String> resolveForeignKeySupportingIndexes(String schema) {
        if (budget.exhausted() || fatal) {
            return Set.of();
        }
        QueryOutcome fkOutcome = tryQuery("SYS.ALL_CONSTRAINTS", OracleSql.FOREIGN_KEY_COLUMNS, 2000, SCHEMA, schema);
        QueryOutcome idxColsOutcome =
                tryQuery("SYS.ALL_IND_COLUMNS", OracleSql.INDEX_LEADING_COLUMNS, 4000, SCHEMA, schema);
        if (fkOutcome.rows == null || idxColsOutcome.rows == null) {
            return Set.of();
        }
        Map<String, Map<String, Set<String>>> fkColsByTable = new HashMap<>();
        for (Map<String, String> row : fkOutcome.rows.values()) {
            String t = row.get("table_name");
            String c = row.get("constraint_name");
            String col = row.get("column_name");
            if (t != null && c != null && col != null) {
                fkColsByTable
                        .computeIfAbsent(t, ignored -> new HashMap<>())
                        .computeIfAbsent(c, ignored -> new HashSet<>())
                        .add(col);
            }
        }
        Map<String, Map<String, List<String>>> idxColsByTable = new HashMap<>();
        for (Map<String, String> row : idxColsOutcome.rows.values()) {
            String t = row.get("table_name");
            String idx = row.get("index_name");
            String col = row.get("column_name");
            if (t != null && idx != null && col != null) {
                idxColsByTable
                        .computeIfAbsent(t, ignored -> new HashMap<>())
                        .computeIfAbsent(idx, ignored -> new ArrayList<>())
                        .add(col);
            }
        }
        Set<String> supporting = new HashSet<>();
        for (var tableEntry : fkColsByTable.entrySet()) {
            String table = tableEntry.getKey();
            Map<String, List<String>> tableIndexes = idxColsByTable.get(table);
            if (tableIndexes == null) {
                continue;
            }
            for (Set<String> fkCols : tableEntry.getValue().values()) {
                int fkSize = fkCols.size();
                for (var idxEntry : tableIndexes.entrySet()) {
                    List<String> idxCols = idxEntry.getValue();
                    if (idxCols.size() >= fkSize && new HashSet<>(idxCols.subList(0, fkSize)).equals(fkCols)) {
                        supporting.add(table + "\u0000" + idxEntry.getKey());
                    }
                }
            }
        }
        return supporting;
    }

    private ObjectName resolveObject(long objectId) {
        String key = String.valueOf(objectId);
        if (objectCache.containsKey(key)) {
            return objectCache.get(key);
        }
        if (objectCache.size() >= MAX_OBJECT_LOOKUPS || budget.exhausted() || fatal) {
            return null;
        }
        QueryOutcome out = tryQuery("SYS.ALL_OBJECTS", OracleSql.OBJECT_BY_ID, 1, SCHEMA, objectId);
        ObjectName resolved = null;
        if (out.rows != null && !out.rows.values().isEmpty()) {
            Map<String, String> r = out.rows.values().get(0);
            String owner = OracleValues.text(r.get("owner"));
            String obj = OracleValues.text(r.get("object_name"));
            String sub = OracleValues.text(r.get("subobject_name"));
            if (obj != null) {
                resolved = new ObjectName(owner, sub != null ? obj + " (" + sub + ")" : obj);
            }
        }
        objectCache.put(key, resolved);
        return resolved;
    }

    private QueryOutcome tryQuery(String sourceObject, String sql, int cap, String scope, Object... arguments) {
        if (fatal) {
            return new QueryOutcome(null, false, "Skipped after connection failure.");
        }
        try {
            OracleQuery.Rows rows = OracleQuery.read(connection, budget, sql, cap, arguments);
            recordCapability(sourceObject, scope, "READABLE", rows.reason());
            return new QueryOutcome(rows, false, null);
        } catch (SQLException ex) {
            if (OracleQuery.fatal(ex)) {
                fatal = true;
            }
            boolean denied = OracleQuery.denied(ex);
            String reason = OracleQuery.reason(ex, sourceObject);
            recordCapability(sourceObject, scope, denied ? "DENIED" : "UNAVAILABLE", reason);
            return new QueryOutcome(null, denied, reason);
        }
    }

    private void recordCapability(String sourceObject, String scope, String readability, String reason) {
        for (int i = 0; i < capabilities.size(); i++) {
            if (capabilities.get(i).source().equals(sourceObject)) {
                return;
            }
        }
        String collection = !"BASIC".equalsIgnoreCase(statisticsLevel) ? "ENABLED" : "DISABLED";
        capabilities.add(new OracleCapabilityDto(
                sourceObject.toLowerCase(Locale.ROOT).replace("sys.", ""),
                sourceObject,
                scope,
                readability,
                collection,
                reason));
    }

    OracleDataSourceDto report(String cleanupFailure) {
        List<OracleSectionDto> builtSections =
                sections.values().stream().map(Section::toDto).toList();
        boolean anyTruncated = builtSections.stream().anyMatch(OracleSectionDto::truncated);
        boolean anyAvailable = builtSections.stream().anyMatch(s -> "AVAILABLE".equals(s.status()));
        boolean allClean = cleanupFailure == null
                && readOnlyQualification == null
                && !fatal
                && builtSections.stream()
                        .allMatch(s -> "AVAILABLE".equals(s.status()) && s.reason() == null && !s.truncated());

        String status;
        if (cleanupFailure != null || (!anyAvailable && fatal)) {
            status = "ERROR";
        } else if (allClean) {
            status = "READ";
        } else if (anyAvailable) {
            status = "PARTIAL";
        } else {
            status = "ERROR";
        }

        String dsMessage = cleanupFailure != null ? cleanupFailure : readOnlyQualification;
        return new OracleDataSourceDto(
                name,
                OracleValues.exposed("oracle.schema", currentSchema(), policy),
                OracleValues.exposed("oracle.account", sessionUser(), policy),
                OracleValues.text(containerName()),
                containerId(),
                instanceName,
                instanceNumber,
                OracleValues.text(context.get("db_name")),
                OracleValues.text(context.get("database_role")),
                OracleValues.exposed("oracle.service", context.get("service_name"), policy),
                serverVersion,
                serverBanner,
                statisticsLevel,
                racCluster,
                OracleValues.counter(context.get("sid")),
                status,
                dsMessage,
                started,
                clock.millis(),
                capabilities,
                builtSections,
                vitalSigns,
                timeModel,
                sessions,
                lockWaits,
                statements,
                waitEvents.size() <= limits.maxWaits() ? waitEvents : waitEvents.subList(0, limits.maxWaits()),
                tables,
                indexes,
                tablespaces,
                undoIntervals,
                settings,
                List.of(),
                anyTruncated);
    }

    private String currentSchema() {
        String s = context.get("current_schema");
        return s == null || s.isBlank() ? null : s;
    }

    private String sessionUser() {
        String u = context.get("session_user");
        return u == null || u.isBlank() ? null : u;
    }

    private boolean sameUserAndSchema() {
        String schema = currentSchema();
        String user = sessionUser();
        return schema != null && schema.equals(user);
    }

    private String containerId() {
        String c = OracleValues.counter(context.get("con_id"));
        return c == null ? "0" : c;
    }

    private String containerName() {
        return context.get("con_name");
    }

    private boolean isMultitenantContainer() {
        String id = containerId();
        return !"0".equals(id);
    }

    private static String grantHint(String... views) {
        String joined = String.join(", ", views);
        String first = views.length > 0 ? views[0].replace("SYS.", "") : "V_$SESSION";
        return "Least-privilege option: ask a DBA for GRANT READ ON "
                + joined
                + " TO <app_user> (on Amazon RDS: EXEC rdsadmin.rdsadmin_util.grant_sys_object('"
                + first
                + "', '<app_user>', 'READ')). SELECT_CATALOG_ROLE is a broader development-only shortcut.";
    }

    private static String lockModeName(String code) {
        String c = OracleValues.counter(code);
        if (c == null) {
            return null;
        }
        return switch (c) {
            case "0" -> "NONE";
            case "1" -> "NULL";
            case "2" -> "ROW_SHARE (SS)";
            case "3" -> "ROW_EXCLUSIVE (SX)";
            case "4" -> "SHARE (S)";
            case "5" -> "SHARE_ROW_EXCLUSIVE (SSX)";
            case "6" -> "EXCLUSIVE (X)";
            default -> c;
        };
    }

    private static String blockStateName(String code) {
        String c = OracleValues.counter(code);
        if (c == null) {
            return null;
        }
        return switch (c) {
            case "0" -> "NOT_BLOCKING";
            case "1" -> "BLOCKING_LOCAL";
            case "2" -> "POTENTIAL_RAC_GLOBAL";
            default -> c;
        };
    }

    private static String capitalize(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private record QueryOutcome(OracleQuery.Rows rows, boolean denied, String errorReason) {}

    private record ObjectName(String owner, String name) {}

    private static final class Section {
        final String id;
        final String title;
        String scope;
        boolean skipped;
        boolean failed;
        boolean truncated;
        int rowCount;
        final List<String> reasons = new ArrayList<>();
        String hint;

        Section(String id, String title, String scope) {
            this.id = id;
            this.title = title;
            this.scope = scope;
        }

        void reason(String message) {
            if (message != null && !message.isBlank() && !reasons.contains(message)) {
                reasons.add(message);
            }
        }

        void hint(String value) {
            if (value != null && !value.isBlank() && this.hint == null) {
                this.hint = value;
            }
        }

        OracleSectionDto toDto() {
            String status = failed ? "FAILED" : skipped ? "SKIPPED" : "AVAILABLE";
            String joined = reasons.isEmpty() ? null : String.join(" ", reasons);
            return new OracleSectionDto(id, title, status, joined, hint, scope, rowCount, truncated);
        }
    }
}
