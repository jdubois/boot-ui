package io.github.jdubois.bootui.autoconfigure.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.github.jdubois.bootui.core.dto.OracleDataSourceDto;
import io.github.jdubois.bootui.core.dto.OracleInsightReport;
import io.github.jdubois.bootui.core.dto.OracleSectionDto;
import java.sql.Connection;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

/**
 * Live Oracle Database Free verification across least-privilege Tier-2 grants, strict Tier-1 accounts,
 * switched-schema runtime accounts ({@code ALTER SESSION SET CURRENT_SCHEMA}), and {@code CDB$ROOT}
 * container isolation.
 */
@Tag("oracle-live")
@Testcontainers(disabledWithoutDocker = true)
class OracleCollectorsLiveTests {

    @Container
    static final OracleContainer ORACLE = OracleLiveFixture.container();

    @BeforeAll
    static void setUp() throws Exception {
        OracleLiveFixture.initialize(ORACLE);
    }

    @Test
    void tier2LeastPrivilegeReaderCollectsAllSectionsRedactsLiteralsComputesDeltasAndRestoresPoolState()
            throws Exception {
        // Generate real cursor activity under BOOTUI_OWNER first so V$SQLSTATS has literal-carrying SQL.
        try (HikariDataSource owner = OracleLiveFixture.pool(ORACLE.getJdbcUrl(), "bootui_owner", null);
                Connection conn = owner.getConnection();
                Statement st = conn.createStatement()) {
            st.executeQuery("SELECT status, notes FROM orders WHERE status = 'NEW' AND notes LIKE q'[O'Brien%]'")
                    .close();
        }

        try (HikariDataSource reader = OracleLiveFixture.pool(
                ORACLE.getJdbcUrl(), "bootui_reader", "ALTER SESSION SET CURRENT_SCHEMA = BOOTUI_OWNER")) {
            var service = OracleLiveFixture.service("oracle-primary", reader);

            OracleInsightReport first = service.read();
            assertThat(first.status()).as(() -> first.toString()).isIn("READ", "PARTIAL");
            assertThat(first.dataSources()).hasSize(1);

            OracleDataSourceDto source = first.dataSources().get(0);
            assertThat(source.schemaName()).isEqualTo("BOOTUI_OWNER");
            assertThat(source.sessionUser()).isEqualTo("BOOTUI_READER");
            assertThat(source.containerName()).isEqualToIgnoringCase("FREEPDB1");
            assertThat(source.databaseRole()).isEqualTo("PRIMARY");

            Map<String, OracleSectionDto> byId = sectionsById(source);
            for (String sectionId : new String[] {
                "vital-signs", "sessions", "statements", "waits", "tables", "indexes", "storage", "settings"
            }) {
                assertThat(byId.get(sectionId).status())
                        .as(
                                "section %s reason=%s",
                                sectionId, byId.get(sectionId).reason())
                        .isEqualTo("AVAILABLE");
            }

            assertThat(source.vitalSigns()).isNotEmpty();
            assertThat(source.timeModel()).isNotEmpty();
            assertThat(source.sessions()).isNotEmpty();
            assertThat(source.sessions()).anyMatch(s -> s.bootUiProbe() && s.openCursors() != null);
            assertThat(source.statements()).isNotEmpty();
            assertThat(source.statements())
                    .allSatisfy(s -> assertThat(s.sqlText()).doesNotContain("O'Brien", "NEW"));
            assertThat(source.tables()).anySatisfy(t -> {
                assertThat(t.tableName()).isEqualTo("ORDERS");
                assertThat(t.segmentBytes()).isNotNull();
                assertThat(t.lobBytes()).isNotNull();
                assertThat(t.insertsSinceAnalyze()).isEqualTo("1");
            });
            assertThat(source.indexes())
                    .anySatisfy(idx -> {
                        assertThat(idx.indexName()).isEqualTo("IX_ORDERS_CUSTOMER");
                        assertThat(idx.supportsForeignKey()).isTrue();
                    })
                    .anySatisfy(idx -> {
                        assertThat(idx.indexName()).isEqualTo("IX_ORDERS_UNUSABLE");
                        assertThat(idx.status()).isEqualTo("UNUSABLE");
                    });
            assertThat(source.tablespaces())
                    .anySatisfy(ts -> assertThat(ts.tablespaceName()).isEqualTo("USERS"));
            assertThat(source.settings()).anySatisfy(s -> assertThat(s.name()).isEqualTo("open_cursors"));

            // Second read after workload produces positive counter deltas.
            try (Connection c = reader.getConnection();
                    Statement st = c.createStatement()) {
                st.executeQuery("SELECT id FROM orders WHERE id = 10").close();
            }
            Thread.sleep(20L);
            OracleInsightReport second = service.read();
            assertThat(second.dataSources().get(0).changes()).isNotEmpty();

            // Pooled connection returned to HikariCP must remain auto-commit and writable (not stuck READ ONLY!).
            try (Connection check = reader.getConnection()) {
                assertThat(check.getAutoCommit()).isTrue();
            }
        }
    }

    @Test
    void strictTier1AndSplitSchemaAccountsDegradeCleanlyWithoutFalseZeros() {
        try (HikariDataSource tier1 = OracleLiveFixture.pool(ORACLE.getJdbcUrl(), "bootui_tier1", null)) {
            OracleInsightReport report =
                    OracleLiveFixture.service("tier1", tier1).read();
            assertThat(report.status()).isEqualTo("PARTIAL");
            OracleDataSourceDto source = report.dataSources().get(0);
            Map<String, OracleSectionDto> byId = sectionsById(source);

            assertThat(byId.get("sessions").status()).isEqualTo("SKIPPED");
            assertThat(byId.get("sessions").hint()).contains("GRANT READ ON SYS.V_$SESSION");
            assertThat(byId.get("statements").status()).isEqualTo("SKIPPED");
            assertThat(byId.get("waits").status()).isEqualTo("SKIPPED");
            assertThat(byId.get("tables").status()).isEqualTo("AVAILABLE");
            assertThat(source.tables()).anySatisfy(t -> {
                assertThat(t.tableName()).isEqualTo("TIER1_ITEMS");
                assertThat(t.segmentBytes()).isNotNull();
            });
            assertThat(byId.get("storage").status()).isEqualTo("AVAILABLE");
            assertThat(byId.get("storage").scope()).isEqualTo("SCHEMA_QUOTA");
            assertThat(source.tablespaces()).anySatisfy(ts -> {
                assertThat(ts.tablespaceName()).isEqualTo("USERS");
                assertThat(ts.quotaMaxBytes()).isEqualTo(String.valueOf(10L * 1024L * 1024L));
            });
        }

        try (HikariDataSource split = OracleLiveFixture.pool(
                ORACLE.getJdbcUrl(), "bootui_split", "ALTER SESSION SET CURRENT_SCHEMA = BOOTUI_OWNER")) {
            OracleInsightReport report =
                    OracleLiveFixture.service("split", split).read();
            OracleDataSourceDto source = report.dataSources().get(0);
            Map<String, OracleSectionDto> byId = sectionsById(source);

            assertThat(source.sessionUser()).isEqualTo("BOOTUI_SPLIT");
            assertThat(source.schemaName()).isEqualTo("BOOTUI_OWNER");
            assertThat(byId.get("tables").status()).isEqualTo("AVAILABLE");
            assertThat(byId.get("tables").reason()).contains("SESSION_USER differs from CURRENT_SCHEMA");
            assertThat(byId.get("storage").status()).isEqualTo("SKIPPED");
            assertThat(byId.get("storage").reason()).contains("SESSION_USER differs from CURRENT_SCHEMA");
        }
    }

    @Test
    void rootContainerConnectionScopesConIdWithoutDuplicatingMetrics() {
        try (HikariDataSource root = OracleLiveFixture.pool(
                OracleLiveFixture.rootJdbcUrl(ORACLE), "system", ORACLE.getPassword(), null, true)) {
            OracleInsightReport report =
                    OracleLiveFixture.service("cdb-root", root).read();
            assertThat(report.status()).isIn("READ", "PARTIAL");
            OracleDataSourceDto source = report.dataSources().get(0);
            assertThat(source.containerId()).isEqualTo("1");
            assertThat(source.containerName()).isEqualToIgnoringCase("CDB$ROOT");
            long distinctIds =
                    source.vitalSigns().stream().map(m -> m.id()).distinct().count();
            assertThat(distinctIds).isEqualTo(source.vitalSigns().size());
        }
    }

    private static Map<String, OracleSectionDto> sectionsById(OracleDataSourceDto source) {
        Map<String, OracleSectionDto> byId = new LinkedHashMap<>();
        source.sections().forEach(s -> byId.put(s.id(), s));
        return byId;
    }
}
