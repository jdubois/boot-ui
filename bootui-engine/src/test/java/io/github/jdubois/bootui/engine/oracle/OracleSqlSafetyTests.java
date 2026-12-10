package io.github.jdubois.bootui.engine.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Enforces the Oracle panel's pack-free, privacy-safe, and static-SQL invariants across every statement in
 * {@link OracleSql} and every source file in {@code io.github.jdubois.bootui.engine.oracle}.
 */
class OracleSqlSafetyTests {

    private static final Set<String> ALLOWED_OBJECTS = Set.of(
            "SYS.DUAL",
            "SYS.V_$VERSION",
            "SYS.PRODUCT_COMPONENT_VERSION",
            "SYS.V_$INSTANCE",
            "SYS.V_$CONTAINERS",
            "SYS.V_$RESOURCE_LIMIT",
            "SYS.V_$CON_SYS_TIME_MODEL",
            "SYS.V_$SYS_TIME_MODEL",
            "SYS.V_$CON_SYSSTAT",
            "SYS.V_$SYSSTAT",
            "SYS.V_$SGAINFO",
            "SYS.V_$PGASTAT",
            "SYS.ALL_OBJECTS",
            "SYS.V_$SESSION",
            "SYS.V_$TRANSACTION",
            "SYS.V_$STATNAME",
            "SYS.V_$SESSTAT",
            "SYS.V_$LOCK",
            "SYS.V_$SQLSTATS",
            "SYS.V_$SQL",
            "SYS.V_$SQLAREA",
            "SYS.V_$CON_SYSTEM_EVENT",
            "SYS.V_$SYSTEM_EVENT",
            "SYS.ALL_TABLES",
            "SYS.ALL_TAB_MODIFICATIONS",
            "SYS.ALL_LOBS",
            "SYS.USER_SEGMENTS",
            "SYS.DBA_SEGMENTS",
            "SYS.V_$SEGMENT_STATISTICS",
            "SYS.ALL_INDEXES",
            "SYS.ALL_IND_PARTITIONS",
            "SYS.ALL_IND_SUBPARTITIONS",
            "SYS.ALL_CONSTRAINTS",
            "SYS.ALL_CONS_COLUMNS",
            "SYS.ALL_IND_COLUMNS",
            "SYS.DBA_INDEX_USAGE",
            "SYS.V_$INDEX_USAGE_INFO",
            "SYS.DBA_TABLESPACES",
            "SYS.DBA_TABLESPACE_USAGE_METRICS",
            "SYS.DBA_DATA_FILES",
            "SYS.DBA_TEMP_FREE_SPACE",
            "SYS.USER_TABLESPACES",
            "SYS.USER_TS_QUOTAS",
            "SYS.SESSION_PRIVS",
            "SYS.V_$UNDOSTAT",
            "SYS.V_$PARAMETER",
            "SYS.NLS_SESSION_PARAMETERS",
            "SYS.NLS_DATABASE_PARAMETERS");

    private static final List<Pattern> FORBIDDEN_PATTERNS = Stream.of(
                    // Paid Oracle Diagnostics Pack / AWR / ASH / ADDM objects
                    "\\b(?:SYS\\.)?V_?\\$ACTIVE_SESSION_HISTORY\\b",
                    "\\b(?:SYS\\.)?GV_?\\$ACTIVE_SESSION_HISTORY\\b",
                    "\\bX\\$ASH\\b",
                    "\\b(?:SYS\\.)?DBA_HIST_[A-Z0-9_$]+\\b",
                    "\\b(?:SYS\\.)?CDB_HIST_[A-Z0-9_$]+\\b",
                    "\\b(?:SYS\\.)?AWR_(?:ROOT|PDB|CDB)_[A-Z0-9_$]+\\b",
                    "\\b(?:SYS\\.)?WR[HMI]\\$_[A-Z0-9_$]+\\b",
                    "\\b(?:SYS\\.)?DBA_ADDM_[A-Z0-9_$]+\\b",
                    "\\b(?:SYS\\.)?DBA_ADVISOR_[A-Z0-9_$]+\\b",
                    "\\b(?:SYS\\.)?DBA_STREAMS_TP_[A-Z0-9_$]+\\b",
                    "\\bDBMS_WORKLOAD_REPOSITORY\\b",
                    "\\bDBMS_ADDM\\b",
                    "\\bDBMS_PERF\\b",
                    "\\bDBMS_UMF\\b",
                    "\\bDBMS_AWRHUB\\b",
                    "\\bDBMS_ADVISOR\\b",
                    "\\bDELTA_[A-Z0-9_]+\\b",
                    // Paid Oracle Tuning Pack / SQL Monitor / SQL Tuning Sets
                    "\\b(?:SYS\\.)?V_?\\$SQL_MONITOR(?:_[A-Z0-9_]+)?\\b",
                    "\\b(?:SYS\\.)?V_?\\$SQL_PLAN_MONITOR\\b",
                    "\\b(?:SYS\\.)?DBA_SQLSET(?:_[A-Z0-9_]+)?\\b",
                    "\\bDBMS_SQLTUNE\\b",
                    "\\bDBMS_AUTO_SQLTUNE\\b",
                    "\\bDBMS_SQL_MONITOR\\b",
                    "\\bDBMS_SQLPA\\b",
                    "\\bDBMS_SQLDIAG\\b",
                    "\\bDBMS_XPLAN\\b",
                    // Metric history views with ambiguous Enterprise Manager pack lineage
                    "\\b(?:SYS\\.)?V_?\\$(?:CON_)?SYSMETRIC(?:_[A-Z0-9_]+)?\\b",
                    "\\b(?:SYS\\.)?V_?\\$WAITCLASSMETRIC(?:_[A-Z0-9_]+)?\\b",
                    "\\b(?:SYS\\.)?V_?\\$EVENTMETRIC(?:_[A-Z0-9_]+)?\\b",
                    "\\b(?:SYS\\.)?V_?\\$FILEMETRIC(?:_[A-Z0-9_]+)?\\b",
                    "\\b(?:SYS\\.)?V_?\\$SERVICEMETRIC(?:_[A-Z0-9_]+)?\\b",
                    "\\b(?:SYS\\.)?V_?\\$SESSMETRIC\\b",
                    "\\b(?:SYS\\.)?V_?\\$IOFUNCMETRIC(?:_[A-Z0-9_]+)?\\b",
                    // Operational / cluster / dictionary performance hazards
                    "\\b(?:SYS\\.)?GV_?\\$[A-Z0-9_$]+\\b",
                    "\\bCONTAINERS\\s*\\(",
                    "\\b(?:SYS\\.)?CDB_[A-Z0-9_$]+\\b",
                    "\\b(?:SYS\\.)?(?:DBA|USER)_FREE_SPACE\\b",
                    "\\b(?:SYS\\.)?V_?\\$OPEN_CURSOR\\b",
                    // Privacy / secret / CLOB hazards
                    "\\b(?:SYS\\.)?V_?\\$SQL_BIND_(?:CAPTURE|DATA)\\b",
                    "\\bOTHER_XML\\b",
                    "\\bSQL_FULLTEXT\\b",
                    "\\bFILE_NAME\\b",
                    "\\bHOST_NAME\\b",
                    "\\bSERVER_HOST\\b")
            .map(regex -> Pattern.compile(regex, Pattern.CASE_INSENSITIVE))
            .toList();

    private static final Pattern FROM_OR_JOIN_TARGET =
            Pattern.compile("\\b(?:FROM|JOIN)\\s+([A-Z0-9_$.]+)", Pattern.CASE_INSENSITIVE);

    @Test
    void everyOracleSqlConstantIsPrefixedBoundedAllowListedAndPackFree() throws IllegalAccessException {
        List<Field> sqlFields = new ArrayList<>();
        for (Field field : OracleSql.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())
                    && field.getType() == String.class
                    && !"MARKER".equals(field.getName())) {
                field.setAccessible(true);
                sqlFields.add(field);
            }
        }
        assertThat(sqlFields).isNotEmpty();

        Set<String> referencedObjects = new LinkedHashSet<>();
        for (Field field : sqlFields) {
            String name = field.getName();
            String sql = (String) field.get(null);

            assertThat(sql).as(name).startsWith(OracleSql.MARKER);
            if (!"SET_READ_ONLY_TRANSACTION".equals(name)) {
                assertThat(sql).as(name).startsWith(OracleSql.MARKER + "SELECT ");
                assertThat(sql).as(name).endsWith(" FETCH FIRST ? ROWS ONLY");
            }

            for (Pattern forbidden : FORBIDDEN_PATTERNS) {
                assertThat(forbidden.matcher(sql).find())
                        .as("Statement %s must not match forbidden pattern %s: %s", name, forbidden.pattern(), sql)
                        .isFalse();
            }

            String withoutMarker = sql.substring(OracleSql.MARKER.length());
            Matcher matcher = FROM_OR_JOIN_TARGET.matcher(withoutMarker);
            while (matcher.find()) {
                String token = matcher.group(1).toUpperCase(Locale.ROOT);
                // Ignore subquery openings "(" which do not match [A-Z0-9_$.]+.
                assertThat(token)
                        .as("Every table/view in %s must be SYS.-qualified: %s", name, token)
                        .startsWith("SYS.");
                assertThat(ALLOWED_OBJECTS)
                        .as("Object %s in %s must be explicitly allow-listed", token, name)
                        .contains(token);
                referencedObjects.add(token);
            }

            if (withoutMarker.contains("SYS.V_$CON_")) {
                assertThat(withoutMarker)
                        .as("Per-container view query %s must filter con_id via USERENV('CON_ID')", name)
                        .contains("SYS_CONTEXT('USERENV', 'CON_ID')");
            }
        }
        assertThat(referencedObjects)
                .contains("SYS.V_$SESSION", "SYS.V_$SQLSTATS", "SYS.ALL_TABLES", "SYS.ALL_INDEXES");
    }

    @Test
    void noOtherOracleEngineClassConstructsRawSqlSelectStatements() throws IOException {
        Path packageDir = Path.of("src/main/java/io/github/jdubois/bootui/engine/oracle");
        assertThat(Files.isDirectory(packageDir)).isTrue();

        try (Stream<Path> files = Files.list(packageDir)) {
            List<Path> javaFiles = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("OracleSql.java"))
                    .toList();
            assertThat(javaFiles).isNotEmpty();

            Pattern inlineSelect =
                    Pattern.compile("\"\\s*(?:/\\*.*?\\*/\\s*)?SELECT\\s+[A-Z0-9_*]", Pattern.CASE_INSENSITIVE);
            for (Path file : javaFiles) {
                String content = Files.readString(file);
                assertThat(inlineSelect.matcher(content).find())
                        .as("All SQL SELECT statements must reside in OracleSql.java, not %s", file.getFileName())
                        .isFalse();
            }
        }
    }
}
