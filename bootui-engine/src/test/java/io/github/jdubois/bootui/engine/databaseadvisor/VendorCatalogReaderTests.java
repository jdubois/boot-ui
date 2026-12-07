package io.github.jdubois.bootui.engine.databaseadvisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.core.dto.DatabaseAdvisorRuleResultDto;
import io.github.jdubois.bootui.engine.hibernate.HibernateSchemaBridge.MappedEntityFacts;
import io.github.jdubois.bootui.engine.hibernate.HibernateSchemaBridge.MappedUniqueConstraintFacts;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class VendorCatalogReaderTests {

    @Test
    void postgresPublicationQueryFiltersActionsAndPreservesUnknownIdentityEvidence() throws Exception {
        List<String> queries = new ArrayList<>();
        VendorFindings findings = postgres(
                18,
                queries,
                sql -> sql.contains("pg_publication_tables")
                        ? List.of(Map.of("schema_name", "public", "table_name", "published"))
                        : List.of());
        String publication = queries.stream()
                .filter(sql -> sql.contains("pg_publication_tables"))
                .findFirst()
                .orElseThrow();
        assertThat(publication)
                .contains(
                        "p.pubupdate or p.pubdelete",
                        "p.pubname = pt.pubname",
                        "n.nspname = pt.schemaname",
                        "t.relnamespace = n.oid",
                        "t.relname = pt.tablename",
                        "t.relkind in ('r', 'p')",
                        "limit ?");
        assertThat(findings.available(VendorFindingKinds.POSTGRES_REPLICA_IDENTITY_CANDIDATES))
                .isTrue();
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_REPLICA_IDENTITY_CANDIDATES))
                .containsExactly(new PostgresReplicaIdentityCandidate("public", "published", null, null));
        queries.clear();
        VendorFindings old = postgres(9, queries, sql -> List.of());
        assertThat(queries).noneMatch(sql -> sql.contains("pg_publication_tables"));
        assertThat(old.available(VendorFindingKinds.POSTGRES_REPLICA_IDENTITY_CANDIDATES))
                .isFalse();
    }

    @Test
    void postgresUnloggedTablesAreReadFromOrdinaryRelationsOnly() throws Exception {
        List<String> queries = new ArrayList<>();
        VendorFindings findings = postgres(
                18,
                queries,
                sql -> sql.contains("relpersistence")
                        ? List.of(
                                Map.of("schema_name", "public", "table_name", "cache", "is_partition", false),
                                Map.of("schema_name", "public", "table_name", "events_2026", "is_partition", true))
                        : List.of());
        String unlogged = queries.stream()
                .filter(sql -> sql.contains("relpersistence"))
                .findFirst()
                .orElseThrow();
        assertThat(unlogged)
                .contains("c.relkind = 'r'", "c.relpersistence = 'u'", "c.relispartition", "deptype = 'e'", "limit ?")
                .doesNotContain("'p'");
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_UNLOGGED_TABLES))
                .containsExactly(
                        new PostgresUnloggedTable("public", "cache", false),
                        new PostgresUnloggedTable("public", "events_2026", true));
        queries.clear();
        postgres(9, queries, sql -> List.of());
        assertThat(queries)
                .filteredOn(sql -> sql.contains("relpersistence"))
                .singleElement()
                .satisfies(sql -> assertThat(sql).doesNotContain("relispartition"));
    }

    @Test
    void postgresDistinguishesANeverReadSequenceFromAHiddenCounter() throws Exception {
        List<String> queries = new ArrayList<>();
        VendorFindings findings = postgres(
                18,
                queries,
                sql -> sql.contains("from pg_sequences")
                        ? List.of(Map.of(
                                "schema_name",
                                "public",
                                "sequence_name",
                                "fresh",
                                "min_value",
                                BigDecimal.ONE,
                                "max_value",
                                BigDecimal.valueOf(1000),
                                "start_value",
                                BigDecimal.ONE,
                                "increment_by",
                                1L,
                                "never_used",
                                true))
                        : List.of());
        assertThat(queries.stream()
                        .filter(sql -> sql.contains("from pg_sequences"))
                        .findFirst()
                        .orElseThrow())
                .contains("has_sequence_privilege(seq.oid, 'SELECT, USAGE')", "pg_is_in_recovery()");
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_SEQUENCES))
                .singleElement()
                .satisfies(sequence -> {
                    assertThat(sequence.lastValue()).isNull();
                    assertThat(sequence.neverUsed()).isTrue();
                    assertThat(sequence.percentUsed()).isZero();
                });
    }

    @Test
    void postgresRetainsHiddenCounterAndReadsDefinitionBounds() throws Exception {
        List<String> queries = new ArrayList<>();
        VendorFindings findings = postgres(
                18,
                queries,
                sql -> sql.contains("from pg_sequences")
                        ? List.of(Map.of(
                                "schema_name",
                                "public",
                                "sequence_name",
                                "hidden",
                                "min_value",
                                BigDecimal.ONE,
                                "max_value",
                                BigDecimal.valueOf(1000),
                                "start_value",
                                BigDecimal.TEN,
                                "increment_by",
                                5L,
                                "cache_size",
                                BigDecimal.valueOf(20)))
                        : List.of());
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_SEQUENCES))
                .singleElement()
                .satisfies(sequence -> {
                    assertThat(sequence.lastValue()).isNull();
                    assertThat(sequence.startValue()).isEqualTo(BigInteger.TEN);
                    assertThat(sequence.incrementBy()).isEqualTo(5L);
                    assertThat(sequence.percentUsed()).isEqualTo(-1);
                });
        assertThat(queries.stream()
                        .filter(sql -> sql.contains("from pg_sequences"))
                        .findFirst()
                        .orElseThrow())
                .doesNotContain("s.last_value is not null");
    }

    @Test
    void postgresIndexPartsKeepTrailingExpressionPayloadAndComparisonMetadata() throws Exception {
        Map<String, Object> row = new HashMap<>();
        row.put("schema_name", "Sales");
        row.put("table_name", "Orders");
        row.put("index_name", "idx");
        row.put("key_column_count", 2);
        row.put("key_columns", new String[] {"tenant", null});
        row.put("key_expressions", new String[] {null, "lower(email)"});
        row.put("key_semantics", new String[] {"0:0:1978", "1:100:3126"});
        row.put("included_columns", new String[] {"payload"});
        row.put("is_valid", true);
        row.put("is_ready", true);
        row.put("is_live", true);
        row.put("is_unique", true);
        row.put("is_primary", false);
        row.put("is_partial", false);
        row.put("nulls_not_distinct", false);
        row.put("has_expression", true);
        row.put("method", "btree");
        VendorFindings findings =
                postgres(18, new ArrayList<>(), sql -> sql.contains("as key_columns") ? List.of(row) : List.of());
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_INDEX_DETAILS))
                .singleElement()
                .satisfies(index -> {
                    assertThat(index.definitionComplete()).isTrue();
                    assertThat(index.keyParts()).hasSize(2);
                    assertThat(index.keyParts().get(0).columnName()).isEqualTo("tenant");
                    assertThat(index.keyParts().get(1).expression()).isEqualTo("lower(email)");
                    assertThat(index.keyParts().get(1).ascending()).isFalse();
                    assertThat(index.includedColumns()).containsExactly("payload");
                    assertThat(index.comparisonSemantics()).containsExactly("0:0:1978", "1:100:3126");
                });
        row.remove("is_ready");
        VendorFindings unknownState =
                postgres(18, new ArrayList<>(), sql -> sql.contains("as key_columns") ? List.of(row) : List.of());
        assertThat(unknownState.findings(VendorFindingKinds.POSTGRES_INDEX_DETAILS))
                .singleElement()
                .satisfies(index -> {
                    assertThat(index.definitionComplete()).isFalse();
                    assertThat(index.ready()).isNull();
                    assertThat(index.keyParts().get(0).columnName()).isEqualTo("tenant");
                });
    }

    @Test
    void postgresNoAndDefaultCollationOidsAreNotExplicitCollations() throws Exception {
        List<Map<String, Object>> rows = List.of(
                postgresIndexRow("games", "plain_key", "code", "0:0:1978", false, null, null),
                postgresIndexRow("games", "default_key", "code", "0:100:3126", false, null, null),
                postgresIndexRow("games", "c_key", "code", "0:950:3126", false, null, null),
                postgresIndexRow("games", "pattern_key", "code", "0:100:10053", "false", true, false, null, null));
        Map<String, Object> unreported =
                postgresIndexRow("games", "unreported_key", "code", "0:100:3126", false, null, null);
        unreported.remove("key_default_operator_classes");
        List<Map<String, Object>> allRows = new ArrayList<>(rows);
        allRows.add(unreported);
        VendorFindings findings =
                postgres(18, new ArrayList<>(), sql -> sql.contains("as key_columns") ? allRows : List.of());
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_INDEX_DETAILS))
                .extracting(detail -> detail.keyParts().get(0).collation())
                .containsExactly(null, null, "950", null, null);
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_INDEX_DETAILS))
                .extracting(detail -> detail.keyParts().get(0).defaultOperatorClass())
                .containsExactly(true, true, true, false, false);
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_INDEX_DETAILS))
                .extracting(detail -> detail.comparisonSemantics().get(0))
                .containsExactly("0:0:1978", "0:100:3126", "0:950:3126", "0:100:10053", "0:100:3126");
    }

    @Test
    void postgresCatalogIndexesLetDeclaredUniquenessConclude() throws Exception {
        // Regression for #1087: drive DB-HIB-005 through the PostgreSQL catalog reader and vendor merge rather
        // than IndexModel.of(...), which never carries catalog collation or operator-class facts.
        List<Map<String, Object>> rows = List.of(
                postgresIndexRow("games", "pk_games", "id", "0:0:10065", true, "pk_games", "p"),
                postgresIndexRow("games", "games_code_key", "code", "0:100:3126", false, "games_code_key", "u"),
                postgresIndexRow("games", "games_nick_key", "nick", "0:950:3126", false, null, null),
                postgresIndexRow(
                        "games", "games_handle_key", "handle", "0:100:10053", "false", true, false, null, null),
                postgresIndexRow(
                        "games", "games_room_excl", "room", "0:0:10065", "true", false, false, "games_room_excl", "x"));
        VendorFindings findings =
                postgres(18, new ArrayList<>(), sql -> sql.contains("as key_columns") ? rows : List.of());
        TableModel games = DatabaseAdvisorFixtures.table(
                "games",
                List.of(
                        DatabaseAdvisorFixtures.notNullColumn("id", "uuid", java.sql.Types.OTHER),
                        DatabaseAdvisorFixtures.notNullColumn("code", "varchar", java.sql.Types.VARCHAR),
                        DatabaseAdvisorFixtures.column("slug", "varchar", java.sql.Types.VARCHAR),
                        DatabaseAdvisorFixtures.column("nick", "varchar", java.sql.Types.VARCHAR),
                        DatabaseAdvisorFixtures.column("handle", "varchar", java.sql.Types.VARCHAR),
                        DatabaseAdvisorFixtures.column("room", "int4", java.sql.Types.INTEGER)),
                List.of("id"),
                List.of(),
                List.of(
                        DatabaseAdvisorFixtures.uniqueIndex("pk_games", List.of("id")),
                        DatabaseAdvisorFixtures.uniqueIndex("games_code_key", List.of("code")),
                        DatabaseAdvisorFixtures.uniqueIndex("games_nick_key", List.of("nick")),
                        DatabaseAdvisorFixtures.uniqueIndex("games_handle_key", List.of("handle")),
                        DatabaseAdvisorFixtures.index("games_room_excl", List.of("room"))));
        SchemaSnapshot schema = DatabaseAdvisorFixtures.schema(
                "ds",
                Dialect.POSTGRESQL,
                VendorSchemaMerge.merge(List.of(games), Dialect.POSTGRESQL, findings),
                findings);

        assertThat(uniqueRule(schema, "Game#code", "code").status()).isEqualTo(DatabaseAdvisorRuleSupport.PASS);
        // An explicit collation cannot weaken enforcement.
        assertThat(uniqueRule(schema, "Game#nick", "nick").status()).isEqualTo(DatabaseAdvisorRuleSupport.PASS);
        // Neither the constraint-backed primary key nor the exclusion constraint on another column masks absence.
        DatabaseAdvisorRuleResultDto missing = uniqueRule(schema, "Game#slug", "slug");
        assertThat(missing.status()).isEqualTo(DatabaseAdvisorRuleSupport.VIOLATION);
        assertThat(missing.sampleViolations()).singleElement().asString().contains("Game#slug", "no enforcing key");
        // A non-default operator class may redefine equality, and an exclusion constraint may enforce the key.
        assertThat(uniqueRule(schema, "Game#handle", "handle").status()).isEqualTo(DatabaseAdvisorRuleSupport.SKIPPED);
        assertThat(uniqueRule(schema, "Game#room", "room").status()).isEqualTo(DatabaseAdvisorRuleSupport.SKIPPED);
    }

    private static DatabaseAdvisorRuleResultDto uniqueRule(SchemaSnapshot schema, String description, String column) {
        MappedEntityFacts entity = new MappedEntityFacts(
                description,
                "games",
                null,
                null,
                List.of(),
                List.of(),
                List.of(new MappedUniqueConstraintFacts(description, List.of(column))));
        return new HibernateMissingUniqueIndexRule()
                .evaluate(new DatabaseAdvisorContext(List.of(schema), true, List.of(entity)));
    }

    private static Map<String, Object> postgresIndexRow(
            String table,
            String index,
            String column,
            String semantics,
            boolean primary,
            String constraintName,
            String constraintType) {
        return postgresIndexRow(table, index, column, semantics, "true", true, primary, constraintName, constraintType);
    }

    private static Map<String, Object> postgresIndexRow(
            String table,
            String index,
            String column,
            String semantics,
            String defaultOperatorClass,
            boolean unique,
            boolean primary,
            String constraintName,
            String constraintType) {
        Map<String, Object> row = new HashMap<>();
        row.put("schema_name", "public");
        row.put("table_name", table);
        row.put("index_name", index);
        row.put("key_column_count", 1);
        row.put("key_columns", new String[] {column});
        row.put("key_expressions", new String[] {null});
        row.put("key_semantics", new String[] {semantics});
        row.put("key_default_operator_classes", new String[] {defaultOperatorClass});
        row.put("included_columns", new String[] {});
        row.put("is_valid", true);
        row.put("is_ready", true);
        row.put("is_live", true);
        row.put("is_unique", unique);
        row.put("is_primary", primary);
        row.put("is_partial", false);
        row.put("nulls_not_distinct", false);
        row.put("has_expression", false);
        row.put("method", "btree");
        row.put("constraint_name", constraintName);
        row.put("constraint_type", constraintType);
        return row;
    }

    @Test
    void postgresCatalogColumnsUseServerVersionGates() throws Exception {
        List<String> queries = new ArrayList<>();
        postgres(10, queries, sql -> List.of());
        assertThat(String.join("\n", queries))
                .contains("i.indnatts as key_column_count")
                .doesNotContain(
                        "i.indnkeyatts", "pg_stat_progress_create_index", "i.indnullsnotdistinct", "c.conenforced");
        queries.clear();
        postgres(18, queries, sql -> List.of());
        assertThat(String.join("\n", queries))
                .contains("i.indnkeyatts", "pg_stat_progress_create_index", "i.indnullsnotdistinct", "c.conenforced");
    }

    @Test
    void postgresForeignKeyReadRequiresCompleteNativeTriggerRolesBeforePromotingEnforcement() throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(postgresForeignKeyRow("ordinary"));
        Map<String, Object> disabled = postgresForeignKeyRow("disabled");
        disabled.put("triggers_enabled", false);
        rows.add(disabled);
        Map<String, Object> notValid = postgresForeignKeyRow("not_valid");
        notValid.put("is_validated", false);
        rows.add(notValid);
        for (String column : List.of(
                "declared_enforced",
                "ordinary_relations",
                "native_trigger_shape",
                "trigger_modes_known",
                "triggers_enabled",
                "is_validated")) {
            Map<String, Object> unknown = postgresForeignKeyRow(column);
            unknown.put(column, null);
            rows.add(unknown);
        }
        for (String column : List.of("ordinary_relations", "native_trigger_shape", "trigger_modes_known")) {
            Map<String, Object> unsupported = postgresForeignKeyRow(column + "_false");
            unsupported.put(column, false);
            rows.add(unsupported);
        }
        for (String column : List.of(
                "trigger_count",
                "child_insert_count",
                "child_update_count",
                "parent_delete_count",
                "parent_update_count")) {
            for (int count : List.of(0, 2, 5)) {
                Map<String, Object> wrongShape = postgresForeignKeyRow(column + "_" + count);
                wrongShape.put(column, count);
                rows.add(wrongShape);
            }
        }
        Map<String, Object> notEnforced = new HashMap<>();
        notEnforced.put("constraint_name", "not_enforced");
        notEnforced.put("declared_enforced", false);
        notEnforced.put("is_validated", false);
        rows.add(notEnforced);
        List<String> queries = new ArrayList<>();
        List<PreparedStatement> statements = new ArrayList<>();
        VendorFindings findings =
                postgres(18, queries, statements, sql -> sql.contains("as trigger_count") ? rows : List.of());
        List<PostgresForeignKeyDetail> details = findings.findings(VendorFindingKinds.POSTGRES_FOREIGN_KEY_DETAILS);
        assertThat(details).hasSize(rows.size());
        assertThat(details.get(0).enforced()).isTrue();
        assertThat(details.get(0).deleteActionEnabled()).isTrue();
        assertThat(details.get(0).updateActionEnabled()).isTrue();
        assertThat(details.get(1).enforced()).isFalse();
        assertThat(details.get(1).deleteActionEnabled()).isTrue();
        assertThat(details.get(1).updateActionEnabled()).isTrue();
        assertThat(details.get(1).validated()).isTrue();
        assertThat(details.get(2).enforced()).isTrue();
        assertThat(details.get(2).validated()).isFalse();
        assertThat(details.get(8).enforced()).isTrue();
        assertThat(details.get(8).validated()).isNull();
        assertThat(details.subList(3, details.size() - 1).stream()
                        .filter(detail -> !"is_validated".equals(detail.constraint())))
                .allSatisfy(detail -> assertThat(detail.enforced()).isNull());
        assertThat(details.get(details.size() - 1).enforced()).isFalse();
        assertThat(details.get(details.size() - 1).deleteActionEnabled()).isFalse();
        assertThat(details.get(details.size() - 1).updateActionEnabled()).isFalse();
        String sql = PostgresCatalogReader.foreignKeyDetailsSql(new DatabaseVersion(18, 0, 0, "18"));
        assertThat(sql)
                .contains(
                        "c.conenforced",
                        "g.tgconstraint = c.oid",
                        "g.tgtype = 5",
                        "g.tgtype = 9",
                        "g.tgtype = 17",
                        "RI_FKey_check_ins",
                        "RI_FKey_check_upd",
                        "RI_FKey_noaction_del",
                        "RI_FKey_noaction_upd",
                        "current_setting('session_replication_role')",
                        "('O', 'D', 'R', 'A')");
        PreparedStatement statement = statements.get(queries.indexOf(sql));
        verify(statement).setMaxRows(DatabaseAdvisorLimits.DEFAULTS.maxVendorEnrichmentRows() + 1);
        verify(statement).setInt(1, DatabaseAdvisorLimits.DEFAULTS.maxVendorEnrichmentRows() + 1);
        verify(statement).setQueryTimeout(5);
        verify(statement).close();
    }

    @Test
    void postgresParentActionsKeepTheirOwnActivationWithoutPromotingIncompleteTriggerShapes() throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Boolean delete : new Boolean[] {true, false, null}) {
            for (Boolean update : new Boolean[] {true, false, null}) {
                Map<String, Object> row = postgresForeignKeyRow("fk_" + delete + "_" + update);
                row.put("triggers_enabled", false);
                row.put("parent_delete_enabled", delete);
                row.put("parent_update_enabled", update);
                rows.add(row);
            }
        }
        for (String column : List.of(
                "declared_enforced",
                "ordinary_relations",
                "native_trigger_shape",
                "trigger_modes_known",
                "child_insert_count",
                "child_update_count",
                "parent_delete_count",
                "parent_update_count")) {
            Map<String, Object> row = postgresForeignKeyRow(column);
            row.put(column, null);
            rows.add(row);
        }
        VendorFindings findings =
                postgres(18, new ArrayList<>(), sql -> sql.contains("as trigger_count") ? rows : List.of());
        List<PostgresForeignKeyDetail> details = findings.findings(VendorFindingKinds.POSTGRES_FOREIGN_KEY_DETAILS);
        assertThat(details).hasSize(rows.size());
        for (int i = 0; i < 9; i++) {
            assertThat(details.get(i).enforced()).isFalse();
            assertThat(details.get(i).deleteActionEnabled())
                    .isEqualTo(rows.get(i).get("parent_delete_enabled"));
            assertThat(details.get(i).updateActionEnabled())
                    .isEqualTo(rows.get(i).get("parent_update_enabled"));
        }
        assertThat(details.subList(9, details.size())).allSatisfy(detail -> {
            assertThat(detail.enforced()).isNull();
            assertThat(detail.deleteActionEnabled()).isNull();
            assertThat(detail.updateActionEnabled()).isNull();
        });
    }

    @Test
    void postgresForeignKeyReadKeepsAnUnknownVersionUnknownAndReportsCatalogFailure() throws Exception {
        assertThat(PostgresCatalogReader.foreignKeyDetailsSql(DatabaseVersion.UNKNOWN))
                .contains("null::boolean as declared_enforced")
                .doesNotContain("c.conenforced");
        assertThat(PostgresCatalogReader.foreignKeyDetailsSql(new DatabaseVersion(13, 0, 0, "13")))
                .contains("true as declared_enforced")
                .doesNotContain("c.conenforced");
        Connection connection = mock(Connection.class);
        when(connection.prepareStatement(anyString())).thenThrow(new java.sql.SQLException("permission denied"));
        VendorFindings.Builder findings = VendorFindings.builder();
        DatabaseVersion version = new DatabaseVersion(18, 0, 0, "18");
        PostgresCatalogReader.read(
                connection,
                version,
                DialectCapabilities.of(Dialect.POSTGRESQL, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                findings);
        VendorAugmentation<PostgresForeignKeyDetail> failed =
                findings.build().augmentation(VendorFindingKinds.POSTGRES_FOREIGN_KEY_DETAILS);
        assertThat(failed.failed()).isTrue();
        assertThat(failed.reason()).contains("permission denied");
        assertThat(failed.findings()).isEmpty();
    }

    private static Map<String, Object> postgresForeignKeyRow(String name) {
        Map<String, Object> row = new HashMap<>();
        row.put("schema_name", "public");
        row.put("table_name", "child");
        row.put("constraint_name", name);
        row.put("is_validated", true);
        row.put("declared_enforced", true);
        row.put("ordinary_relations", true);
        row.put("trigger_count", 4);
        row.put("child_insert_count", 1);
        row.put("child_update_count", 1);
        row.put("parent_delete_count", 1);
        row.put("parent_update_count", 1);
        row.put("native_trigger_shape", true);
        row.put("trigger_modes_known", true);
        row.put("triggers_enabled", true);
        row.put("parent_delete_enabled", true);
        row.put("parent_update_enabled", true);
        return row;
    }

    @Test
    void mysqlAndMariaDbKeepDistinctVisibilityAndExpressionGates() throws Exception {
        List<String> mysql = mysql(Dialect.MYSQL, new DatabaseVersion(8, 0, 13, "8.0.13"));
        assertThat(String.join("\n", mysql))
                .contains(
                        "s.is_visible",
                        "s.expression",
                        "c.extra as column_extra",
                        "t.table_type = 'BASE TABLE'",
                        "lower(c.character_set_name) in ('utf8', 'utf8mb3')")
                .doesNotContain("s.ignored");
        List<String> maria = mysql(Dialect.MARIADB, new DatabaseVersion(10, 6, 0, "10.6.0"));
        assertThat(String.join("\n", maria)).contains("s.ignored").doesNotContain("s.is_visible", "s.expression");
        List<String> old = mysql(Dialect.MARIADB, new DatabaseVersion(10, 5, 0, "10.5.0"));
        assertThat(String.join("\n", old)).doesNotContain("s.ignored", "s.is_visible", "s.expression");
    }

    @Test
    void mysqlUnknownUniquenessAndVisibilityStayUnknownAndGeneratedKeysRemainDistinct() throws Exception {
        Map<String, Object> row = Map.of(
                "table_schema",
                "app",
                "table_name",
                "t",
                "index_name",
                "idx",
                "seq_in_index",
                1,
                "column_name",
                "generated_id",
                "column_extra",
                "STORED GENERATED",
                "is_visible",
                "UNRECOGNIZED");
        Connection connection = connection(
                new ArrayList<>(),
                new ArrayList<>(),
                sql -> sql.contains("from information_schema.statistics") ? List.of(row) : List.of());
        DatabaseVersion version = new DatabaseVersion(8, 0, 13, "8.0.13");
        VendorFindings.Builder findings = VendorFindings.builder();
        MySqlCatalogReader.read(
                connection,
                Dialect.MYSQL,
                DialectCapabilities.of(Dialect.MYSQL, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                findings);
        assertThat(findings.build().findings(VendorFindingKinds.MYSQL_INDEX_DETAILS))
                .singleElement()
                .satisfies(index -> {
                    assertThat(index.visible()).isNull();
                    assertThat(index.generatedColumn()).isTrue();
                    assertThat(index.definitionComplete()).isFalse();
                });
    }

    @Test
    void mysqlExpressionDefaultsAreOrdinaryColumnsRatherThanGeneratedKeyExpressions() throws Exception {
        TableModel table = TableModel.of(
                "app",
                null,
                "t",
                List.of(),
                List.of(),
                List.of(),
                List.of(
                        IndexModel.of("first", List.of("created"), false),
                        IndexModel.of("second", List.of("created"), false)));
        for (String extra : List.of(
                "DEFAULT_GENERATED", "DEFAULT_GENERATED on update CURRENT_TIMESTAMP",
                "STORED GENERATED", "VIRTUAL GENERATED")) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (String name : List.of("first", "second")) {
                rows.add(Map.of(
                        "table_schema",
                        "app",
                        "table_name",
                        "t",
                        "index_name",
                        name,
                        "seq_in_index",
                        1,
                        "column_name",
                        "created",
                        "column_extra",
                        extra,
                        "collation",
                        "A",
                        "index_type",
                        "BTREE",
                        "non_unique",
                        1,
                        "is_visible",
                        "YES"));
            }
            VendorFindings findings = mysqlIndexFindings(Dialect.MYSQL, rows, DatabaseAdvisorLimits.DEFAULTS);
            boolean expressionDefault = extra.startsWith("DEFAULT_GENERATED");
            assertThat(findings.findings(VendorFindingKinds.MYSQL_INDEX_DETAILS))
                    .allSatisfy(detail ->
                            assertThat(detail.generatedColumn()).as(extra).isEqualTo(!expressionDefault));
            DatabaseAdvisorContext context = DatabaseAdvisorFixtures.context(DatabaseAdvisorFixtures.schema(
                    "ds", Dialect.MYSQL, VendorSchemaMerge.merge(List.of(table), Dialect.MYSQL, findings), findings));
            assertThat(new DuplicateIndexRule().evaluate(context).status())
                    .as(extra)
                    .isEqualTo(expressionDefault ? "VIOLATION" : "SKIPPED");
        }
    }

    @Test
    void mysqlContradictoryUniquenessWithinAnIndexMakesTheWholeDefinitionUnknown() throws Exception {
        List<Map<String, Object>> rows = List.of(
                Map.of(
                        "table_schema",
                        "app",
                        "table_name",
                        "t",
                        "index_name",
                        "idx",
                        "seq_in_index",
                        1,
                        "column_name",
                        "a",
                        "non_unique",
                        0,
                        "is_visible",
                        "YES",
                        "index_type",
                        "BTREE"),
                Map.of(
                        "table_schema",
                        "app",
                        "table_name",
                        "t",
                        "index_name",
                        "idx",
                        "seq_in_index",
                        2,
                        "column_name",
                        "b",
                        "non_unique",
                        1,
                        "is_visible",
                        "YES",
                        "index_type",
                        "BTREE"));
        Connection connection = connection(
                new ArrayList<>(),
                new ArrayList<>(),
                sql -> sql.contains("from information_schema.statistics") ? rows : List.of());
        DatabaseVersion version = new DatabaseVersion(8, 0, 13, "8.0.13");
        VendorFindings.Builder findings = VendorFindings.builder();
        MySqlCatalogReader.read(
                connection,
                Dialect.MYSQL,
                DialectCapabilities.of(Dialect.MYSQL, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                findings);
        assertThat(findings.build().findings(VendorFindingKinds.MYSQL_INDEX_DETAILS))
                .hasSize(2)
                .allSatisfy(row -> assertThat(row.definitionComplete()).isFalse());
    }

    @Test
    void mysqlAndMariaDbCollectedRowsProveOnlyFullyReportedOrdinaryDuplicates() throws Exception {
        TableModel table = TableModel.of(
                "app",
                null,
                "t",
                List.of(),
                List.of(),
                List.of(),
                List.of(IndexModel.of("first", List.of("a"), false), IndexModel.of("second", List.of("a"), false)));
        for (Dialect dialect : List.of(Dialect.MYSQL, Dialect.MARIADB)) {
            for (String missing : List.of("", "column_extra", "collation", "index_type", "visibility", "non_unique")) {
                List<Map<String, Object>> rows = new ArrayList<>();
                String visibilityColumn = dialect == Dialect.MARIADB ? "index_ignored" : "is_visible";
                for (String name : List.of("first", "second")) {
                    Map<String, Object> row = new HashMap<>(Map.of(
                            "table_schema",
                            "app",
                            "table_name",
                            "t",
                            "index_name",
                            name,
                            "seq_in_index",
                            1,
                            "column_name",
                            "a",
                            "column_extra",
                            "",
                            "collation",
                            "A",
                            "index_type",
                            "BTREE",
                            "non_unique",
                            1,
                            visibilityColumn,
                            dialect == Dialect.MARIADB ? "NO" : "YES"));
                    row.remove(missing.equals("visibility") ? visibilityColumn : missing);
                    rows.add(row);
                }
                VendorFindings findings = mysqlIndexFindings(dialect, rows, DatabaseAdvisorLimits.DEFAULTS);
                List<TableModel> merged = VendorSchemaMerge.merge(List.of(table), dialect, findings);
                DatabaseAdvisorContext context = DatabaseAdvisorFixtures.context(
                        DatabaseAdvisorFixtures.schema("ds", dialect, merged, findings));
                DatabaseAdvisorRuleResultDto result = new DuplicateIndexRule().evaluate(context);
                assertThat(result.status())
                        .as("%s missing %s", dialect, missing)
                        .isEqualTo(missing.isEmpty() ? "VIOLATION" : "SKIPPED");
                if (!missing.isEmpty()) {
                    assertThat(context.evaluationDiagnostics()).hasSize(2);
                }
                if (missing.equals("collation")) {
                    TableModel child = merged.get(0)
                            .withForeignKeys(List.of(
                                    new ForeignKeyModel("fk", List.of("a"), "app", null, "parent", List.of("id"))));
                    DatabaseAdvisorContext accessPaths = DatabaseAdvisorFixtures.context(
                            DatabaseAdvisorFixtures.schema("ds", dialect, List.of(child)));
                    assertThat(new MissingForeignKeyIndexRule()
                                    .evaluate(accessPaths)
                                    .status())
                            .isEqualTo("PASS");
                }
            }
        }
    }

    @Test
    void mysqlTruncatedCatalogTailCannotTurnAnObservedKeyPrefixIntoACompleteIndex() throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String name : List.of("first", "second", "third")) {
            rows.add(Map.of(
                    "table_schema",
                    "app",
                    "table_name",
                    "t",
                    "index_name",
                    name,
                    "seq_in_index",
                    1,
                    "column_name",
                    "a",
                    "column_extra",
                    "",
                    "collation",
                    "A",
                    "index_type",
                    "BTREE",
                    "non_unique",
                    1,
                    "is_visible",
                    "YES"));
        }
        DatabaseAdvisorLimits limits =
                new DatabaseAdvisorLimits(300, 300, 100, 500, 2, Duration.ofSeconds(30), Duration.ofSeconds(5));
        VendorFindings findings = mysqlIndexFindings(Dialect.MYSQL, rows, limits);
        assertThat(findings.augmentation(VendorFindingKinds.MYSQL_INDEX_DETAILS).truncated())
                .isTrue();
        TableModel table = TableModel.of(
                "app",
                null,
                "t",
                List.of(),
                List.of(),
                List.of(),
                List.of(IndexModel.of("first", List.of("a"), false), IndexModel.of("second", List.of("a"), false)));
        List<IndexModel> indexes = VendorSchemaMerge.merge(List.of(table), Dialect.MYSQL, findings)
                .get(0)
                .indexes();
        assertThat(indexes.get(0).comparable()).isTrue();
        assertThat(indexes.get(1).comparable()).isFalse();
    }

    private static VendorFindings mysqlIndexFindings(
            Dialect dialect, List<Map<String, Object>> rows, DatabaseAdvisorLimits limits) throws Exception {
        Connection connection = connection(
                new ArrayList<>(),
                new ArrayList<>(),
                sql -> sql.contains("from information_schema.statistics")
                        ? rows
                        : sql.contains("from information_schema.tables t")
                                ? List.of(Map.of("table_schema", "app", "table_name", "t", "engine", "InnoDB"))
                                : List.of());
        DatabaseVersion version = dialect == Dialect.MARIADB
                ? new DatabaseVersion(11, 4, 0, "11.4.0")
                : new DatabaseVersion(8, 4, 0, "8.4.0");
        VendorFindings.Builder findings = VendorFindings.builder();
        MySqlCatalogReader.read(
                connection, dialect, DialectCapabilities.of(dialect, version), budget(), limits, findings);
        return findings.build();
    }

    @Test
    void postgresSqlNullIndexFlagsAreNotConvertedToExplicitInvalidState() throws Exception {
        VendorFindings findings = postgres(
                18,
                new ArrayList<>(),
                sql -> sql.contains("where (i.indisvalid")
                        ? List.of(Map.of("schema_name", "public", "table_name", "t", "index_name", "idx"))
                        : List.of());
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_INVALID_INDEXES))
                .singleElement()
                .satisfies(index -> assertThat(index.explicitlyInvalid()).isFalse());
    }

    @Test
    void oracleUsesExactUnusableStatesQualifiedBackingAndIdentityPrecision() throws Exception {
        List<String> queries = new ArrayList<>();
        List<PreparedStatement> statements = new ArrayList<>();
        Connection connection = connection(
                queries,
                statements,
                sql -> sql.contains("from all_tab_identity_cols")
                        ? List.of(Map.of(
                                "schema_name",
                                "APP",
                                "table_name",
                                "T",
                                "column_name",
                                "ID",
                                "sequence_name",
                                "S",
                                "data_type",
                                "NUMBER",
                                "data_precision",
                                5,
                                "data_scale",
                                0))
                        : List.of());
        VendorFindings.Builder findings = VendorFindings.builder();
        DatabaseVersion version = new DatabaseVersion(19, 0, 0, "19");
        OracleCatalogReader.read(
                connection,
                "APP",
                version,
                DialectCapabilities.of(Dialect.ORACLE, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                findings);
        String sql = String.join("\n", queries);
        assertThat(sql)
                .contains(
                        "p.status = 'UNUSABLE'",
                        "sp.status = 'UNUSABLE'",
                        "i.index_type <> 'DOMAIN'",
                        "c.index_owner",
                        "c.index_name",
                        "c.generated = 'GENERATED NAME'",
                        "i.table_owner = ?",
                        "c.data_precision",
                        "c.data_scale");
        assertThat(sql).doesNotContain("status <> 'USABLE'", "c.status <> 'ENABLED'", "dba_", "nextval");
        for (int i = 0; i < statements.size(); i++) {
            PreparedStatement statement = statements.get(i);
            verify(statement).setObject(1, "APP");
            int expectedMaxRows = (i == 0 || i == 2)
                    ? DatabaseAdvisorLimits.DEFAULTS.maxVendorEnrichmentRows() + 1
                    : DatabaseAdvisorLimits.DEFAULTS.maxVendorFindings() + 1;
            verify(statement).setMaxRows(expectedMaxRows);
        }
        assertThat(findings.build().findings(VendorFindingKinds.ORACLE_IDENTITY_COLUMNS))
                .singleElement()
                .satisfies(identity -> assertThat(identity.capacity()).isEqualTo(BigInteger.valueOf(99999)));
    }

    @Test
    void postgresServerSettingsAreReadByBoundNamesThroughTheBoundedParameterizedRead() throws Exception {
        List<String> queries = new ArrayList<>();
        List<PreparedStatement> statements = new ArrayList<>();
        Connection connection = connection(
                queries,
                statements,
                sql -> sql.contains("pg_settings")
                        ? List.of(
                                Map.of("name", "idle_session_timeout", "setting", "300000", "unit", "ms"),
                                Map.of("name", "max_connections", "setting", "100"))
                        : List.of());
        VendorAugmentation<ServerSetting> settings =
                PostgresCatalogReader.readServerSettings(connection, budget(), DatabaseAdvisorLimits.DEFAULTS);

        assertThat(settings.available()).isTrue();
        assertThat(settings.findings())
                .containsExactly(
                        new ServerSetting("idle_session_timeout", "300000", "ms"),
                        new ServerSetting("max_connections", "100", null));
        String sql = queries.get(0);
        assertThat(sql)
                .isEqualTo("select name, setting, unit from pg_settings where name in (?, ?, ?, ?, ?, ?, ?, ?)"
                        + " order by name limit ?")
                .doesNotContain("max_connections");
        PreparedStatement statement = statements.get(0);
        for (int index = 0; index < PostgresCatalogReader.SERVER_SETTING_NAMES.size(); index++) {
            verify(statement).setObject(index + 1, PostgresCatalogReader.SERVER_SETTING_NAMES.get(index));
        }
        verify(statement).setInt(9, DatabaseAdvisorLimits.DEFAULTS.maxVendorFindings() + 1);
        verify(statement).setMaxRows(DatabaseAdvisorLimits.DEFAULTS.maxVendorFindings() + 1);
        verify(statement).setQueryTimeout(5);
    }

    @Test
    void postgresServerSettingsAreReadWithTheOtherCatalogsEvenOnAnOldServer() throws Exception {
        List<String> queries = new ArrayList<>();
        VendorFindings findings = postgres(13, queries, sql -> List.of());
        assertThat(findings.available(VendorFindingKinds.POSTGRES_SERVER_SETTINGS))
                .isTrue();
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_SERVER_SETTINGS))
                .isEmpty();
        assertThat(queries.get(0)).contains("pg_settings");
    }

    @Test
    void aFailingPostgresServerSettingsReadIsCapturedAndRedacted() throws Exception {
        Connection connection = mock(Connection.class);
        when(connection.prepareStatement(anyString()))
                .thenThrow(new java.sql.SQLException("refused jdbc:postgresql://h/db?user=app&password=hunter2"));
        VendorAugmentation<ServerSetting> settings =
                PostgresCatalogReader.readServerSettings(connection, budget(), DatabaseAdvisorLimits.DEFAULTS);

        assertThat(settings.failed()).isTrue();
        assertThat(settings.reason()).contains("PostgreSQL server settings could not be read");
        assertThat(settings.reason()).doesNotContain("hunter2");
    }

    @Test
    void postgresServerSettingsRespectTheRowBound() throws Exception {
        DatabaseAdvisorLimits limits =
                new DatabaseAdvisorLimits(10, 10, 10, 1, Duration.ofSeconds(30), Duration.ofSeconds(5));
        Connection connection = connection(
                new ArrayList<>(),
                new ArrayList<>(),
                sql -> List.of(
                        Map.of("name", "idle_session_timeout", "setting", "0", "unit", "ms"),
                        Map.of("name", "max_connections", "setting", "100")));
        VendorAugmentation<ServerSetting> settings =
                PostgresCatalogReader.readServerSettings(connection, budget(), limits);

        assertThat(settings.truncated()).isTrue();
        assertThat(settings.findings()).hasSize(1);
    }

    @Test
    void postgresPgStatStatementsExtensionIsReadByAConstantNameThroughTheBoundedRead() throws Exception {
        List<String> queries = new ArrayList<>();
        List<PreparedStatement> statements = new ArrayList<>();
        VendorFindings findings = postgres(
                16,
                queries,
                statements,
                sql -> sql.contains("pg_extension where extname")
                        ? List.of(Map.of("extname", "pg_stat_statements"))
                        : List.of());

        assertThat(findings.available(VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION))
                .isTrue();
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION))
                .containsExactly(new PostgresInstalledExtension("pg_stat_statements"));
        // Right after the server settings, so the cheap reads precede the larger catalog ones.
        assertThat(queries.get(1))
                .isEqualTo("select extname from pg_extension where extname = 'pg_stat_statements' limit ?");
        PreparedStatement statement = statements.get(1);
        verify(statement).setInt(1, DatabaseAdvisorLimits.DEFAULTS.maxVendorFindings() + 1);
        verify(statement).setMaxRows(DatabaseAdvisorLimits.DEFAULTS.maxVendorFindings() + 1);
        verify(statement).setQueryTimeout(5);
    }

    @Test
    void anAbsentPgStatStatementsExtensionIsAnAvailableEmptyReadNotAFailure() throws Exception {
        VendorFindings findings = postgres(16, new ArrayList<>(), sql -> List.of());

        assertThat(findings.available(VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION))
                .isTrue();
        assertThat(findings.findings(VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION))
                .isEmpty();
    }

    @Test
    void aFailingPgStatStatementsExtensionReadIsCapturedAndLeavesTheSettingsRead() throws Exception {
        Connection connection = mock(Connection.class);
        when(connection.prepareStatement(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            if (sql.contains("pg_extension where extname")) {
                throw new java.sql.SQLException("refused jdbc:postgresql://h/db?user=app&password=hunter2");
            }
            PreparedStatement statement = mock(PreparedStatement.class);
            when(statement.executeQuery()).thenReturn(resultSet(List.of()));
            return statement;
        });
        VendorFindings.Builder findings = VendorFindings.builder();
        DatabaseVersion version = new DatabaseVersion(16, 0, 0, "16");
        PostgresCatalogReader.read(
                connection,
                version,
                DialectCapabilities.of(Dialect.POSTGRESQL, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                findings);
        VendorFindings built = findings.build();

        VendorAugmentation<PostgresInstalledExtension> extension =
                built.augmentation(VendorFindingKinds.POSTGRES_PG_STAT_STATEMENTS_EXTENSION);
        assertThat(extension.failed()).isTrue();
        assertThat(extension.reason()).contains("pg_stat_statements extension could not be read");
        assertThat(extension.reason()).doesNotContain("hunter2");
        assertThat(built.available(VendorFindingKinds.POSTGRES_SERVER_SETTINGS)).isTrue();
    }

    @Test
    void postgresServerSettingsIncludeTheNamesTheServerRulesJudge() {
        assertThat(PostgresCatalogReader.SERVER_SETTING_NAMES)
                .contains(
                        "idle_in_transaction_session_timeout",
                        "autovacuum",
                        "track_io_timing",
                        "shared_preload_libraries")
                .doesNotContain("statement_timeout", "log_min_duration_statement")
                .doesNotContainNull()
                .doesNotHaveDuplicates();
        assertThat(PostgresCatalogReader.serverSettingNames(DatabaseVersion.of(16, 4, "16.4")))
                .doesNotContain("transaction_timeout");
        assertThat(PostgresCatalogReader.serverSettingNames(DatabaseVersion.of(17, 0, "17.0")))
                .contains("idle_in_transaction_session_timeout", "transaction_timeout");
        assertThat(MySqlCatalogReader.SERVER_SETTINGS_SQL).contains("'performance_schema'");
    }

    @Test
    void mysqlAndMariaDbServerSettingsUseOneFixedStatementWithNothingBound() throws Exception {
        for (Dialect dialect : List.of(Dialect.MYSQL, Dialect.MARIADB)) {
            List<String> queries = new ArrayList<>();
            List<PreparedStatement> statements = new ArrayList<>();
            Connection connection = connection(
                    queries,
                    statements,
                    sql -> sql.startsWith("show session variables")
                            ? List.of(
                                    Map.of("Variable_name", "max_connections", "Value", "151"),
                                    Map.of("Variable_name", "wait_timeout", "Value", "28800"))
                            : List.of());
            VendorFindings.Builder findings = VendorFindings.builder();
            DatabaseVersion version = new DatabaseVersion(8, 4, 0, "8.4.0");
            MySqlCatalogReader.read(
                    connection,
                    dialect,
                    DialectCapabilities.of(dialect, version),
                    budget(),
                    DatabaseAdvisorLimits.DEFAULTS,
                    findings);

            assertThat(findings.build().findings(VendorFindingKinds.MYSQL_SERVER_SETTINGS))
                    .containsExactly(
                            new ServerSetting("max_connections", "151", null),
                            new ServerSetting("wait_timeout", "28800", null));
            assertThat(queries.get(0))
                    .isEqualTo("show session variables where Variable_name in"
                            + " ('wait_timeout', 'max_connections', 'performance_schema', 'sql_mode')");
            PreparedStatement statement = statements.get(0);
            verify(statement).setQueryTimeout(5);
            verify(statement).setMaxRows(DatabaseAdvisorLimits.DEFAULTS.maxVendorFindings() + 1);
            org.mockito.Mockito.verify(statement, org.mockito.Mockito.never())
                    .setInt(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
            org.mockito.Mockito.verify(statement, org.mockito.Mockito.never())
                    .setObject(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    void aMysqlServerThatLacksAVariableJustReturnsFewerRows() throws Exception {
        Connection connection = connection(
                new ArrayList<>(),
                new ArrayList<>(),
                sql -> sql.startsWith("show session variables")
                        ? List.of(Map.of("Variable_name", "max_connections", "Value", "151"))
                        : List.of());
        VendorFindings.Builder findings = VendorFindings.builder();
        DatabaseVersion version = new DatabaseVersion(10, 11, 0, "10.11.0-MariaDB");
        MySqlCatalogReader.read(
                connection,
                Dialect.MARIADB,
                DialectCapabilities.of(Dialect.MARIADB, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                findings);

        assertThat(findings.build().findings(VendorFindingKinds.MYSQL_SERVER_SETTINGS))
                .containsExactly(new ServerSetting("max_connections", "151", null));
    }

    @Test
    void enrichmentCatalogQueriesUseTheHigherEnrichmentRowLimit() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(false);

        CatalogQuery.read(
                connection,
                VendorFindingKinds.POSTGRES_INDEX_DETAILS,
                "select 1 limit ?",
                ScanBudget.of(Duration.ofSeconds(30)),
                DatabaseAdvisorLimits.DEFAULTS,
                row -> null);

        verify(statement).setMaxRows(DatabaseAdvisorLimits.DEFAULTS.maxVendorEnrichmentRows() + 1);
        verify(statement).setInt(1, DatabaseAdvisorLimits.DEFAULTS.maxVendorEnrichmentRows() + 1);
    }

    private static VendorFindings postgres(
            int major, List<String> queries, Function<String, List<Map<String, Object>>> rows) throws Exception {
        return postgres(major, queries, new ArrayList<>(), rows);
    }

    private static VendorFindings postgres(
            int major,
            List<String> queries,
            List<PreparedStatement> statements,
            Function<String, List<Map<String, Object>>> rows)
            throws Exception {
        Connection connection = connection(queries, statements, rows);
        DatabaseVersion version = new DatabaseVersion(major, 0, 0, Integer.toString(major));
        VendorFindings.Builder findings = VendorFindings.builder();
        PostgresCatalogReader.read(
                connection,
                version,
                DialectCapabilities.of(Dialect.POSTGRESQL, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                findings);
        return findings.build();
    }

    private static List<String> mysql(Dialect dialect, DatabaseVersion version) throws Exception {
        List<String> queries = new ArrayList<>();
        Connection connection = connection(queries, new ArrayList<>(), sql -> List.of());
        MySqlCatalogReader.read(
                connection,
                dialect,
                DialectCapabilities.of(dialect, version),
                budget(),
                DatabaseAdvisorLimits.DEFAULTS,
                VendorFindings.builder());
        return queries;
    }

    private static ScanBudget budget() {
        return ScanBudget.of(Duration.ofSeconds(30));
    }

    private static Connection connection(
            List<String> queries, List<PreparedStatement> statements, Function<String, List<Map<String, Object>>> rows)
            throws Exception {
        Connection connection = mock(Connection.class);
        when(connection.prepareStatement(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            if (MySqlCatalogReader.SERVER_SETTINGS_SQL.equals(sql)) {
                // The one fixed statement: it must carry no placeholder, because nothing is bound to it.
                assertThat(sql).doesNotContain("?");
            } else {
                assertThat(sql.stripLeading()).startsWith("select ");
                assertThat(sql).contains("?");
            }
            queries.add(sql);
            PreparedStatement statement = mock(PreparedStatement.class);
            statements.add(statement);
            when(statement.executeQuery()).thenReturn(resultSet(rows.apply(sql)));
            return statement;
        });
        return connection;
    }

    private static ResultSet resultSet(List<Map<String, Object>> rows) {
        AtomicInteger position = new AtomicInteger(-1);
        AtomicBoolean wasNull = new AtomicBoolean();
        return mock(ResultSet.class, call -> {
            String method = call.getMethod().getName();
            if ("next".equals(method)) {
                return position.incrementAndGet() < rows.size();
            }
            if ("wasNull".equals(method)) {
                return wasNull.get();
            }
            if (method.startsWith("get") && call.getArguments().length == 1) {
                Object value = rows.get(position.get()).get(call.getArgument(0));
                wasNull.set(value == null);
                return switch (method) {
                    case "getString" -> value == null ? null : value.toString();
                    case "getBoolean" -> Boolean.TRUE.equals(value);
                    case "getInt" -> value == null ? 0 : ((Number) value).intValue();
                    case "getLong" -> value == null ? 0L : ((Number) value).longValue();
                    case "getBigDecimal" -> value;
                    case "getArray" -> {
                        if (value == null) {
                            yield null;
                        }
                        Array array = mock(Array.class);
                        when(array.getArray()).thenReturn(value);
                        yield array;
                    }
                    default -> null;
                };
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(call);
        });
    }
}
