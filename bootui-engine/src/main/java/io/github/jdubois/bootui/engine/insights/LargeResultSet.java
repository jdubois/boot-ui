package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.sqltrace.SqlRowLimits;
import io.github.jdubois.bootui.engine.sqltrace.SqlShapes;
import io.github.jdubois.bootui.engine.web.CorrelationTier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code large-result-set} (#1841): executed {@code SELECT} queries whose exact traversed JDBC row count is large
 * ({@value #MIN_LARGE_ROWS} rows or more, or {@value #MIN_SUMMED_ROWS_IN_REQUEST} rows summed for the same statement in
 * one request), or an unbounded {@code SELECT} scanning {@value #MIN_COMPANION_SCAN_ROWS}+ rows on a table that the
 * same request already paged with a bounded {@code LIMIT} / {@code FETCH} query.
 *
 * <p>Uses only {@link SqlPayload.Provenance#EXECUTION} events with a non-null {@link SqlPayload#rowCount()};
 * preparation-only statements and executions whose exact row count was not observed are counted in the check's reason
 * and never treated as zero rows. Copy explicitly distinguishes JDBC cursor rows from JPA entity and HTTP response-item
 * counts.</p>
 */
public final class LargeResultSet implements Observation {

    public static final String KIND = "large-result-set";
    static final int MIN_REQUESTS = 2;
    static final long MIN_LARGE_ROWS = 500L;
    static final long HIGH_SINGLE_REQUEST_ROWS = 2_000L;
    static final long MIN_SUMMED_ROWS_IN_REQUEST = 1_000L;
    static final long MIN_COMPANION_SCAN_ROWS = 100L;
    static final long MAX_PAGED_COMPANION_ROWS = 100L;
    static final long COMPANION_SCAN_MULTIPLIER = 5L;

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public String title() {
        return "Large SQL result sets";
    }

    @Override
    public CorrelationTier minimumTier() {
        return CorrelationTier.REQUEST_ID;
    }

    @Override
    public Set<JournalSource> reads() {
        return Set.of(JournalSource.SQL);
    }

    @Override
    public Evaluation evaluate(InsightsSnapshot snapshot) {
        Map<String, SqlRowLimits.Analysis> analyses = new HashMap<>();
        List<Finding> findings = new ArrayList<>();
        long eligible = 0;
        long missingRowCount = 0;
        long unverified = 0;
        for (Map.Entry<String, List<ProjectedRequest>> route :
                snapshot.byRoute().entrySet()) {
            long routeEligible = 0;
            Map<String, StatementGroup> groups = new LinkedHashMap<>();
            for (ProjectedRequest request : route.getValue()) {
                List<SelectExec> measuredSelects = new ArrayList<>();
                boolean sawMeasuredSelect = false;
                for (RuntimeEvent event : request.children(JournalSource.SQL)) {
                    if (!(event.payload() instanceof SqlPayload sql) || sql.failed()) {
                        continue;
                    }
                    String fingerprint = SqlShapes.fingerprint(sql.sql());
                    if (!isSelectOrWithPrefix(fingerprint)) {
                        continue;
                    }
                    SqlRowLimits.Analysis analysis = analyses.computeIfAbsent(sql.sql(), SqlRowLimits::analyze);
                    // Writable CTEs (WITH ... UPDATE/DELETE/INSERT) have analysis.select() == false and report affected
                    // write rows rather than traversed ResultSet rows.
                    if (analysis.complete() ? !analysis.select() : !isPlainSelectPrefix(fingerprint)) {
                        continue;
                    }
                    if (!sql.executed()) {
                        unverified++;
                        continue;
                    }
                    if (sql.rowCount() == null) {
                        missingRowCount++;
                        continue;
                    }
                    sawMeasuredSelect = true;
                    measuredSelects.add(new SelectExec(
                            fingerprint,
                            InsightText.statement(sql.sql()),
                            sql.callSite(),
                            sql.rowCount(),
                            Math.max(0L, event.durationNanos()),
                            analysis,
                            SqlShapes.tables(sql.sql())));
                }
                if (!sawMeasuredSelect) {
                    continue;
                }
                routeEligible++;
                inspectRequest(request, measuredSelects, groups);
            }
            eligible += routeEligible;
            long eligibleCount = routeEligible;
            groups.forEach((fingerprint, group) -> {
                if (!group.flaggedRuns.isEmpty()) {
                    findings.add(finding(route.getKey(), fingerprint, group, eligibleCount));
                }
            });
        }
        List<String> reasons = new ArrayList<>();
        if (missingRowCount > 0) {
            reasons.add(InsightText.counted(missingRowCount, "executed SELECT statement")
                    + " had no exact traversed JDBC row count and "
                    + (missingRowCount == 1 ? "is" : "are") + " not judged.");
        }
        if (unverified > 0) {
            reasons.add(InsightText.counted(unverified, "preparation or unknown SQL event")
                    + " does not record result-set row counts.");
        }
        return new Evaluation(eligible, findings, reasons.isEmpty() ? null : String.join(" ", reasons));
    }

    private static void inspectRequest(
            ProjectedRequest request, List<SelectExec> selects, Map<String, StatementGroup> groups) {
        Map<String, Long> minBoundedRowsByTable = new HashMap<>();
        for (SelectExec select : selects) {
            if (select.analysis.complete()
                    && select.analysis.select()
                    && select.analysis.rowLimit()
                    && select.rows <= MAX_PAGED_COMPANION_ROWS) {
                for (String table : select.tables) {
                    minBoundedRowsByTable.merge(table, select.rows, Math::min);
                }
            }
        }
        Map<String, RequestAggregate> byFingerprint = new LinkedHashMap<>();
        for (SelectExec select : selects) {
            byFingerprint
                    .computeIfAbsent(
                            select.fingerprint,
                            fp -> new RequestAggregate(select.statement, select.analysis, select.tables))
                    .add(select);
        }
        for (Map.Entry<String, RequestAggregate> entry : byFingerprint.entrySet()) {
            RequestAggregate agg = entry.getValue();
            StatementGroup group =
                    groups.computeIfAbsent(entry.getKey(), fp -> new StatementGroup(agg.statement, agg.analysis));
            group.observeAllRows(agg.maxRowsInOneExecution);
            boolean largeDirect = agg.maxRowsInOneExecution >= MIN_LARGE_ROWS;
            Long pagedCompanionRows = companionPagedRows(agg, minBoundedRowsByTable);
            if (!largeDirect && pagedCompanionRows == null) {
                continue;
            }
            group.flaggedRuns.add(new FlaggedRun(
                    request.requestId(),
                    agg.executions,
                    agg.maxRowsInOneExecution,
                    agg.totalRows,
                    agg.totalNanos,
                    agg.topCallSite(),
                    pagedCompanionRows));
        }
    }

    private static Long companionPagedRows(RequestAggregate agg, Map<String, Long> minBoundedRowsByTable) {
        if (!agg.analysis.complete()
                || !agg.analysis.select()
                || agg.analysis.rowLimit()
                || agg.analysis.constantOrAggregateProjection()
                || agg.maxRowsInOneExecution < MIN_COMPANION_SCAN_ROWS) {
            return null;
        }
        Long smallestPage = null;
        for (String table : agg.tables) {
            Long pageRows = minBoundedRowsByTable.get(table);
            if (pageRows != null && (smallestPage == null || pageRows < smallestPage)) {
                smallestPage = pageRows;
            }
        }
        if (smallestPage == null) {
            return null;
        }
        long threshold = Math.max(MIN_COMPANION_SCAN_ROWS, COMPANION_SCAN_MULTIPLIER * Math.max(1L, smallestPage));
        return agg.maxRowsInOneExecution >= threshold ? smallestPage : null;
    }

    private static Finding finding(String route, String fingerprint, StatementGroup group, long eligible) {
        group.flaggedRuns.sort(Comparator.comparingLong((FlaggedRun run) -> run.maxRows)
                .thenComparingLong(run -> run.totalRows)
                .reversed());
        FlaggedRun worst = group.flaggedRuns.get(0);
        long overallMaxRows = worst.maxRows;
        boolean sufficient = group.flaggedRuns.size() >= MIN_REQUESTS;
        boolean companionScan = group.flaggedRuns.stream().anyMatch(run -> run.pagedCompanionRows != null);
        boolean unpaginated = group.analysis.complete() && group.analysis.select() && !group.analysis.rowLimit();
        boolean grew = group.grewChronologically();
        String unit = InsightText.unit(route);
        StringBuilder sentence = new StringBuilder(
                "`" + route + "` traversed up to " + overallMaxRows + " JDBC rows from `" + group.statement + "`");
        if (worst.executions > 1) {
            sentence.append(" (")
                    .append(worst.totalRows)
                    .append(" rows across ")
                    .append(worst.executions)
                    .append(" executions)");
        }
        if (companionScan && worst.pagedCompanionRows != null) {
            sentence.append(" alongside a bounded ")
                    .append(worst.pagedCompanionRows)
                    .append("-row page query on the same table");
        } else if (unpaginated) {
            sentence.append(" without a row limit");
        }
        sentence.append(" in ")
                .append(group.flaggedRuns.size())
                .append(" of ")
                .append(InsightText.counted(eligible, unit));
        if (grew) {
            sentence.append(", growing from ")
                    .append(group.firstObservedRows)
                    .append(" to ")
                    .append(group.lastObservedRows)
                    .append(" rows across this run");
        }
        sentence.append(
                sufficient ? "." : " (" + MIN_REQUESTS + " " + unit + "s needed to establish a recurring pattern).");

        List<String> checks = new ArrayList<>();
        if (companionScan) {
            checks.add("This request already fetched a bounded page on the same table: replace the unbounded"
                    + " companion query with a SQL aggregate (`COUNT`, `SUM`) or projection limited to the page.");
        } else if (unpaginated) {
            checks.add("Check whether `" + (worst.callSite != null ? worst.callSite : route)
                    + "` needs every row at once or should paginate with `LIMIT` / `Pageable` and project only"
                    + " required columns.");
        } else {
            checks.add("Check whether a join is multiplying rows on `" + group.statement
                    + "` or whether the page size can be bounded tighter.");
        }
        checks.add("Verify against the response payload: JDBC row counts measure rows read from the `ResultSet`"
                + " cursor, not deduplicated JPA entities or serialized JSON items.");

        List<List<String>> rows = group.flaggedRuns.stream()
                .map(run -> List.of(
                        run.requestId,
                        String.valueOf(run.maxRows),
                        String.valueOf(run.executions),
                        InsightText.millis(run.totalNanos),
                        run.callSite == null ? "" : run.callSite))
                .toList();

        Finding finding = new Finding(
                route + ":" + InsightText.stableHash(fingerprint),
                route,
                sufficient,
                sentence.toString(),
                eligible,
                group.flaggedRuns.size(),
                List.copyOf(checks),
                group.flaggedRuns.stream().limit(3).map(run -> run.requestId).toList(),
                List.of("Request", "Max rows", "Executions", "Time (ms)", "Call site"),
                rows,
                List.of(
                        "Counts exact rows traversed from the JDBC ResultSet cursor; SQL joins can multiply rows"
                                + " relative to JPA entities or HTTP response items.",
                        "Queries that stop reading a ResultSet early or whose driver does not report traversed rows"
                                + " are not counted here."));
        boolean prominent = sufficient || overallMaxRows >= HIGH_SINGLE_REQUEST_ROWS;
        return prominent ? finding : finding.unlisted(ExternalValidation.ON_REQUEST);
    }

    private static boolean isPlainSelectPrefix(String fingerprint) {
        return fingerprint != null && fingerprint.stripLeading().regionMatches(true, 0, "select", 0, 6);
    }

    private static boolean isSelectOrWithPrefix(String fingerprint) {
        if (fingerprint == null) {
            return false;
        }
        String trimmed = fingerprint.stripLeading();
        return trimmed.regionMatches(true, 0, "select", 0, 6) || trimmed.regionMatches(true, 0, "with", 0, 4);
    }

    private record SelectExec(
            String fingerprint,
            String statement,
            String callSite,
            long rows,
            long nanos,
            SqlRowLimits.Analysis analysis,
            Set<String> tables) {}

    private static final class RequestAggregate {
        final String statement;
        final SqlRowLimits.Analysis analysis;
        final Set<String> tables;
        final Map<String, Integer> callSites = new LinkedHashMap<>();
        int executions;
        long maxRowsInOneExecution;
        long totalRows;
        long totalNanos;

        RequestAggregate(String statement, SqlRowLimits.Analysis analysis, Set<String> tables) {
            this.statement = statement;
            this.analysis = analysis;
            this.tables = tables == null ? Collections.emptySet() : new LinkedHashSet<>(tables);
        }

        void add(SelectExec exec) {
            executions++;
            maxRowsInOneExecution = Math.max(maxRowsInOneExecution, exec.rows);
            totalRows += exec.rows;
            totalNanos += exec.nanos;
            if (exec.callSite != null && !exec.callSite.isBlank()) {
                callSites.merge(exec.callSite, 1, Integer::sum);
            }
        }

        String topCallSite() {
            return callSites.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(Map.Entry::getKey)
                    .orElse(null);
        }
    }

    private static final class StatementGroup {
        final String statement;
        final SqlRowLimits.Analysis analysis;
        final List<FlaggedRun> flaggedRuns = new ArrayList<>();
        int observedRequests;
        long firstObservedRows = -1L;
        long lastObservedRows = -1L;
        boolean monotonicNonDecreasing = true;

        StatementGroup(String statement, SqlRowLimits.Analysis analysis) {
            this.statement = statement;
            this.analysis = analysis;
        }

        void observeAllRows(long maxRowsInRequest) {
            if (observedRequests == 0) {
                firstObservedRows = maxRowsInRequest;
            } else if (maxRowsInRequest < lastObservedRows) {
                monotonicNonDecreasing = false;
            }
            observedRequests++;
            lastObservedRows = maxRowsInRequest;
        }

        boolean grewChronologically() {
            return observedRequests >= 3
                    && monotonicNonDecreasing
                    && firstObservedRows >= MIN_COMPANION_SCAN_ROWS
                    && lastObservedRows >= MIN_LARGE_ROWS
                    && lastObservedRows >= 2 * firstObservedRows;
        }
    }

    private record FlaggedRun(
            String requestId,
            int executions,
            long maxRows,
            long totalRows,
            long totalNanos,
            String callSite,
            Long pagedCompanionRows) {}
}
