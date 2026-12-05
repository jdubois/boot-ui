package io.github.jdubois.bootui.engine.databaseadvisor;

import io.github.jdubois.bootui.core.dto.SqlTraceEntryDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import io.github.jdubois.bootui.engine.hibernate.HibernateSchemaBridge.MappedEntityFacts;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.JdbcBatching;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.PoolSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Everything a Database Advisor rule needs: the physical schema read from every discovered
 * {@code DataSource}, plus (when available) the host application's mapped Hibernate entities.
 *
 * <p>{@code hibernateAvailable} is {@code false} whenever no {@code EntityManagerFactory}/Hibernate
 * metamodel could be read for the persistence unit(s) sharing these datasources; the Hibernate
 * cross-reference rules must skip (not silently drop) in that case.</p>
 *
 * <p>{@code observedStatements} carries the statements the SQL Trace panel has already retained, so a rule
 * can reason about how the application actually talks to the database rather than only about its schema. It
 * is empty whenever SQL tracing is off or nothing has run yet, and a rule reading it must skip in that case:
 * absence of captured evidence is not evidence of a healthy application.</p>
 *
 * <p>{@code jdbcBatching} is the effective JDBC batching per datasource name, derived from the Hibernate
 * observations. A datasource without an entry has unknown batching, never disabled batching.</p>
 *
 * <p>{@code pools} is the sanitized pool numbers per datasource name (exact match only). It is built from
 * {@link PoolSettings}, never from a pool's JDBC URL or user name, so no rule can echo either. A datasource without
 * an entry has an unknown pool, never an unconfigured one.</p>
 */
record DatabaseAdvisorContext(
        List<SchemaSnapshot> schemas,
        boolean hibernateAvailable,
        List<MappedEntityFacts> hibernateEntities,
        List<SqlTraceEntryDto> observedStatements,
        List<SchemaDiagnostic> evaluationDiagnostics,
        AdvisorViolationCollector violationCollector,
        Map<String, JdbcBatching> jdbcBatching,
        Map<String, PoolSettings> pools,
        Map<String, String> entityDataSources,
        List<String> activeProfiles) {

    private static final int MAX_EVALUATION_DIAGNOSTICS = 100;

    DatabaseAdvisorContext {
        schemas = List.copyOf(schemas);
        hibernateEntities = List.copyOf(hibernateEntities);
        observedStatements = observedStatements == null ? List.of() : List.copyOf(observedStatements);
        evaluationDiagnostics = new ArrayList<>(evaluationDiagnostics);
        jdbcBatching = jdbcBatching == null ? Map.of() : Map.copyOf(jdbcBatching);
        pools = pools == null ? Map.of() : Map.copyOf(pools);
        entityDataSources = entityDataSources == null ? Map.of() : Map.copyOf(entityDataSources);
        activeProfiles = activeProfiles == null ? List.of() : List.copyOf(activeProfiles);
    }

    DatabaseAdvisorContext(
            List<SchemaSnapshot> schemas,
            boolean hibernateAvailable,
            List<MappedEntityFacts> hibernateEntities,
            List<SqlTraceEntryDto> observedStatements,
            List<SchemaDiagnostic> evaluationDiagnostics,
            AdvisorViolationCollector violationCollector,
            Map<String, JdbcBatching> jdbcBatching,
            Map<String, PoolSettings> pools,
            Map<String, String> entityDataSources) {
        this(
                schemas,
                hibernateAvailable,
                hibernateEntities,
                observedStatements,
                evaluationDiagnostics,
                violationCollector,
                jdbcBatching,
                pools,
                entityDataSources,
                List.of());
    }

    DatabaseAdvisorContext(
            List<SchemaSnapshot> schemas,
            boolean hibernateAvailable,
            List<MappedEntityFacts> hibernateEntities,
            List<SqlTraceEntryDto> observedStatements,
            List<SchemaDiagnostic> evaluationDiagnostics,
            AdvisorViolationCollector violationCollector,
            Map<String, JdbcBatching> jdbcBatching,
            Map<String, PoolSettings> pools) {
        this(
                schemas,
                hibernateAvailable,
                hibernateEntities,
                observedStatements,
                evaluationDiagnostics,
                violationCollector,
                jdbcBatching,
                pools,
                Map.of());
    }

    DatabaseAdvisorContext(
            List<SchemaSnapshot> schemas,
            boolean hibernateAvailable,
            List<MappedEntityFacts> hibernateEntities,
            List<SqlTraceEntryDto> observedStatements,
            List<SchemaDiagnostic> evaluationDiagnostics,
            AdvisorViolationCollector violationCollector,
            Map<String, JdbcBatching> jdbcBatching) {
        this(
                schemas,
                hibernateAvailable,
                hibernateEntities,
                observedStatements,
                evaluationDiagnostics,
                violationCollector,
                jdbcBatching,
                Map.of());
    }

    DatabaseAdvisorContext(
            List<SchemaSnapshot> schemas,
            boolean hibernateAvailable,
            List<MappedEntityFacts> hibernateEntities,
            List<SqlTraceEntryDto> observedStatements,
            List<SchemaDiagnostic> evaluationDiagnostics,
            AdvisorViolationCollector violationCollector) {
        this(
                schemas,
                hibernateAvailable,
                hibernateEntities,
                observedStatements,
                evaluationDiagnostics,
                violationCollector,
                Map.of());
    }

    DatabaseAdvisorContext(
            List<SchemaSnapshot> schemas,
            boolean hibernateAvailable,
            List<MappedEntityFacts> hibernateEntities,
            List<SqlTraceEntryDto> observedStatements) {
        this(schemas, hibernateAvailable, hibernateEntities, observedStatements, List.of(), null, Map.of());
    }

    DatabaseAdvisorContext(
            List<SchemaSnapshot> schemas, boolean hibernateAvailable, List<MappedEntityFacts> hibernateEntities) {
        this(schemas, hibernateAvailable, hibernateEntities, List.of());
    }

    @Override
    public List<SchemaDiagnostic> evaluationDiagnostics() {
        return List.copyOf(evaluationDiagnostics);
    }

    /** Retains gaps in rule coverage separately from the confirmed findings. */
    void unknown(String ruleId, String reason) {
        SchemaDiagnostic diagnostic = SchemaDiagnostic.warning(ruleId, reason);
        if (evaluationDiagnostics.contains(diagnostic)) {
            return;
        }
        if (evaluationDiagnostics.size() < MAX_EVALUATION_DIAGNOSTICS) {
            evaluationDiagnostics.add(diagnostic);
        } else if (evaluationDiagnostics.size() == MAX_EVALUATION_DIAGNOSTICS) {
            evaluationDiagnostics.add(SchemaDiagnostic.warning(
                    "Database advisor",
                    "Additional rule-coverage diagnostics omitted after the first " + MAX_EVALUATION_DIAGNOSTICS
                            + " distinct messages."));
        }
    }

    /** The pool settings known for {@code dataSourceName}, or {@code null} when its pool is unknown. */
    PoolSettings poolOf(String dataSourceName) {
        return pools.get(dataSourceName);
    }

    boolean isProductionProfileActive() {
        for (String profile : activeProfiles) {
            if (profile == null) {
                continue;
            }
            String normalized = profile.trim().toLowerCase(Locale.ROOT);
            if (normalized.equals("prod")
                    || normalized.equals("production")
                    || normalized.equals("staging")
                    || normalized.startsWith("prod-")
                    || normalized.endsWith("-prod")
                    || normalized.endsWith("-production")) {
                return true;
            }
        }
        return false;
    }

    /** The provider's batching observation for {@code dataSourceName}, or {@code null} when it has no entry. */
    JdbcBatching jdbcBatchingOf(String dataSourceName) {
        return jdbcBatching.get(dataSourceName);
    }

    /**
     * The attributed datasource name for {@code entityName}, or {@code null} when the entity's persistence unit is not
     * attributed to a single datasource.
     */
    String dataSourceOfEntity(String entityName) {
        return entityName == null ? null : entityDataSources.get(entityName);
    }

    List<SchemaSnapshot> availableSchemas() {
        return schemas.stream().filter(SchemaSnapshot::available).toList();
    }

    /** Every readable schema of one dialect family, for the vendor rules. */
    List<SchemaSnapshot> schemasOf(Dialect dialect) {
        return availableSchemas().stream()
                .filter(schema -> schema.dialect() == dialect)
                .toList();
    }

    /** Every readable MySQL or MariaDB schema; the two share the same {@code information_schema} rules. */
    List<SchemaSnapshot> mySqlFamilySchemas() {
        return availableSchemas().stream()
                .filter(schema -> schema.dialect().isMySqlFamily())
                .toList();
    }

    int tableCount() {
        return availableSchemas().stream()
                .mapToInt(schema -> physicalTables(schema).size())
                .sum();
    }

    /**
     * The tables a schema-hygiene rule should evaluate: PostgreSQL child partitions are excluded because they
     * inherit their structure from the partitioned parent, which is analyzed in their place — otherwise one
     * missing index on a monthly-partitioned table would be reported once per month. Views are inventoried
     * for declared-name resolution, not base-table hygiene.
     */
    static List<TableModel> analyzableTables(SchemaSnapshot schema) {
        return physicalTables(schema).stream()
                .filter(table -> !table.partitionChild())
                .toList();
    }

    static List<TableModel> physicalTables(SchemaSnapshot schema) {
        return schema.tables().stream()
                .filter(table ->
                        !"VIEW".equalsIgnoreCase(table.type()) && !"MATERIALIZED VIEW".equalsIgnoreCase(table.type()))
                .toList();
    }
}
