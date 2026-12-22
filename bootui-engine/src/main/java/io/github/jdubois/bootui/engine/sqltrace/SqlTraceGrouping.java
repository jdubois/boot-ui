package io.github.jdubois.bootui.engine.sqltrace;

import io.github.jdubois.bootui.core.dto.SqlTraceEntryDto;
import io.github.jdubois.bootui.core.dto.SqlTraceGroupDto;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared grouping of already-correlated SQL executions by normalized statement text, with N+1 flagging
 * and bounded call-site aggregation.
 *
 * <p>Factored out of {@link SqlTraceRecorder#topStatements()} so the Live Activity per-request profile
 * (the shared {@code ExecutionProfileAssembler} every adapter serves it through) and the
 * list-level N+1 badge (Spring's {@code LiveActivityService}, Quarkus's {@code LiveActivityAssembler})
 * distinguish a possible N+1 from a standalone loop within one request.
 * {@link SqlTraceRecorder#topStatements()} keeps its own window-wide aggregation
 * over the ring buffer, but references {@link #MAX_CALL_SITES_PER_GROUP} so both paths bound call-site
 * accumulation identically.</p>
 */
public final class SqlTraceGrouping {

    /**
     * Default N+1 threshold used where no configurable {@code bootui.activity.n-plus-one-threshold}
     * exists (Quarkus's per-request profile and list badge; Spring reads its own configured value via
     * {@code BootUiProperties.getActivity().getNPlusOneThreshold()} instead).
     */
    public static final int DEFAULT_N_PLUS_ONE_THRESHOLD = 5;

    /** Maximum distinct call sites retained per group, most-recently-seen first. */
    public static final int MAX_CALL_SITES_PER_GROUP = 5;

    private SqlTraceGrouping() {}

    /**
     * Groups {@code entries} by normalized SQL text, ordered by execution count descending, flagging
     * repeated {@code SELECT}s after a different statement as a potential N+1 and aggregating
     * each group's distinct call sites (bounded by {@link #MAX_CALL_SITES_PER_GROUP}, in the order
     * {@code entries} were supplied; entries with no captured call site contribute none).
     */
    public static List<SqlTraceGroupDto> group(List<SqlTraceEntryDto> entries, int nPlusOneThreshold) {
        return group(entries, nPlusOneThreshold, null);
    }

    public static List<SqlTraceGroupDto> group(
            List<SqlTraceEntryDto> entries, int nPlusOneThreshold, String evictedFirstShape) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        Map<String, Aggregate> byStatement = new LinkedHashMap<>();
        SqlTraceEntryDto first = entries.get(0);
        for (SqlTraceEntryDto entry : entries) {
            if (entry.id() < first.id()) first = entry;
            String key = normalizeSql(entry.sql());
            Aggregate aggregate = byStatement.computeIfAbsent(key, k -> new Aggregate(k, entry));
            aggregate.executions++;
            aggregate.totalDurationMicros += entry.durationMicros();
            aggregate.maxDurationMicros = Math.max(aggregate.maxDurationMicros, entry.durationMicros());
            aggregate.addCallSite(entry.callSite());
        }
        String firstFingerprint =
                evictedFirstShape == null ? SqlStatementNormalizer.fingerprintOf(first.sql()) : evictedFirstShape;
        List<SqlTraceGroupDto> groups = new ArrayList<>();
        for (Aggregate aggregate : byStatement.values()) {
            boolean nPlusOne = "SELECT".equalsIgnoreCase(aggregate.category)
                    && aggregate.executions >= nPlusOneThreshold
                    && !firstFingerprint.isBlank()
                    && !firstFingerprint.equals(aggregate.fingerprint(evictedFirstShape != null));
            groups.add(new SqlTraceGroupDto(
                    aggregate.sql,
                    aggregate.category,
                    aggregate.executions,
                    SqlDurations.millis(aggregate.totalDurationMicros),
                    SqlDurations.millis(aggregate.maxDurationMicros),
                    nPlusOne,
                    aggregate.callSites()));
        }
        groups.sort(Comparator.comparingLong(SqlTraceGroupDto::executions).reversed());
        return groups;
    }

    /** Convenience check for a list-level flag: whether any group in {@code entries} looks like an N+1. */
    public static boolean anySuspectedNPlusOne(List<SqlTraceEntryDto> entries, int nPlusOneThreshold) {
        return anySuspectedNPlusOne(entries, nPlusOneThreshold, null);
    }

    public static boolean anySuspectedNPlusOne(
            List<SqlTraceEntryDto> entries, int nPlusOneThreshold, String evictedFirstShape) {
        return group(entries, nPlusOneThreshold, evictedFirstShape).stream()
                .anyMatch(SqlTraceGroupDto::potentialNPlusOne);
    }

    /**
     * Collapse runs of whitespace into single spaces and trim, returning "" for null.
     *
     * <p>This is deliberately <em>not</em> {@link SqlStatementNormalizer}. The N+1 grouping shown next to the
     * executions table keeps literal values so an operator can see the exact statements that repeated, and
     * changing it to fold literals would silently alter the existing SQL Trace contract and its N+1
     * detection. The rankings and the {@code DB-RUNTIME-001} advisor rule use the literal-free normalizer
     * instead, precisely because they must aggregate equivalent statements without exposing a bound value.
     * The two therefore group differently on purpose, and the panel labels which one it is showing.</p>
     */
    private static String normalizeSql(String sql) {
        return sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
    }

    private static final class Aggregate {
        private final String sql;
        private final SqlTraceEntryDto example;
        private final String category;
        private long executions;
        private long totalDurationMicros;
        private long maxDurationMicros;
        private final Set<String> callSites = new LinkedHashSet<>();

        private Aggregate(String sql, SqlTraceEntryDto example) {
            this.sql = sql;
            this.example = example;
            String category = example.category();
            this.category = category == null || category.isBlank() ? "OTHER" : category;
        }

        private String fingerprint(boolean opaque) {
            String fingerprint = SqlStatementNormalizer.fingerprintOf(example.sql());
            return opaque ? SqlStatementNormalizer.shapeId(fingerprint) : fingerprint;
        }

        private void addCallSite(String callSite) {
            if (callSite != null && callSites.size() < MAX_CALL_SITES_PER_GROUP) {
                callSites.add(callSite);
            }
        }

        private List<String> callSites() {
            return List.copyOf(callSites);
        }
    }
}
