package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.sqltrace.SqlShapes;
import io.github.jdubois.bootui.engine.sqltrace.SqlStatementNormalizer;
import io.github.jdubois.bootui.engine.sqltrace.SqlTables;
import io.github.jdubois.bootui.engine.web.CorrelationTier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code split-transaction-writes} ({@code docs/PLAN-v2.md} §5.5): executed writes across named data sources or
 * recorded transaction boundaries. Temporal placement does not establish resource ownership or atomicity.
 */
public final class SplitTransactionWrites implements Observation {

    public static final String KIND = "split-transaction-writes";

    static final String AUTOCOMMIT = "autocommit";

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public String title() {
        return "Write atomicity to verify";
    }

    @Override
    public CorrelationTier minimumTier() {
        return CorrelationTier.REQUEST_ID;
    }

    @Override
    public Set<JournalSource> reads() {
        return Set.of(JournalSource.SQL, JournalSource.TRANSACTION);
    }

    @Override
    public String notApplicable(InsightsSnapshot snapshot) {
        return snapshot.stack() == InsightsStack.QUARKUS
                ? "Quarkus transactions are not recorded, so writes cannot be placed in them."
                : null;
    }

    @Override
    public Evaluation evaluate(InsightsSnapshot snapshot) {
        List<Finding> findings = new ArrayList<>();
        long eligible = 0;
        long uncounted = 0;
        for (Map.Entry<String, List<ProjectedRequest>> route :
                snapshot.byRoute().entrySet()) {
            long routeEligible = 0;
            long unplaced = 0;
            List<List<String>> rows = new ArrayList<>();
            Map<String, List<List<String>>> readThenWriteByTable = new LinkedHashMap<>();
            Map<String, Boolean> visibleTableName = new LinkedHashMap<>();
            for (ProjectedRequest request : route.getValue()) {
                List<RuntimeEvent> writes = request.children(JournalSource.SQL).stream()
                        .filter(SplitTransactionWrites::committedWrite)
                        .toList();
                if (writes.isEmpty()) {
                    continue;
                }
                TransactionWindows windows = new TransactionWindows(request);
                boolean placed = writes.stream().allMatch(windows::canPlace);
                boolean multipleNamedSources = writes.stream()
                                .map(write -> dataSource((SqlPayload) write.payload()))
                                .filter(name -> name != null)
                                .distinct()
                                .count()
                        >= 2;
                Map<GroupKey, Unit> units = new LinkedHashMap<>();
                Set<Object> splitCandidates = new LinkedHashSet<>();
                List<TransactionWindows.Window> boundaries = windows.windows();
                boolean boundaryPlacementKnown = placed;
                for (RuntimeEvent write : writes) {
                    TransactionWindows.Window boundary = placed ? boundary(windows, write) : null;
                    if (boundary != null && !boundary.transaction().independent()) {
                        boundaryPlacementKnown = false;
                    }
                    boolean rolledBack =
                            boundary != null && boundary.transaction().rolledBack();
                    if (rolledBack && !multipleNamedSources) {
                        continue;
                    }
                    Object position = boundary != null ? boundary : placed ? write : null;
                    if (placed
                            && !rolledBack
                            && (boundary == null || boundary.transaction().independent())) {
                        splitCandidates.add(position);
                    }
                    GroupKey key = new GroupKey(dataSource((SqlPayload) write.payload()), position);
                    units.computeIfAbsent(
                                    key,
                                    k -> new Unit(
                                            k.dataSource(),
                                            boundary,
                                            boundary == null ? 0 : boundaries.indexOf(boundary) + 1,
                                            placed))
                            .add(write);
                }
                boolean split = multipleNamedSources || splitCandidates.size() >= 2;
                if (!boundaryPlacementKnown && !split) {
                    unplaced++;
                    continue;
                }
                routeEligible++;
                if (split) {
                    rows.add(List.of(
                            request.requestId(),
                            String.valueOf(units.size()),
                            String.join(
                                    "; ",
                                    units.values().stream().map(Unit::describe).toList())));
                } else if (placed) {
                    DetachedMerge merge = detachedReadThenWrite(request, writes, windows, boundaries);
                    if (merge != null) {
                        visibleTableName.merge(merge.table(), merge.tableVisibleInShape(), Boolean::logicalAnd);
                        readThenWriteByTable
                                .computeIfAbsent(merge.table(), t -> new ArrayList<>())
                                .add(List.of(request.requestId(), "2", merge.describe()));
                    }
                }
            }
            eligible += routeEligible;
            uncounted += unplaced;
            if (!rows.isEmpty()) {
                findings.add(finding(route.getKey(), rows, routeEligible, unplaced, snapshot));
            }
            long finalRouteEligible = routeEligible;
            long finalUnplaced = unplaced;
            readThenWriteByTable.forEach((table, mergeRows) -> findings.add(readThenWriteFinding(
                    route.getKey(),
                    Boolean.TRUE.equals(visibleTableName.get(table)) ? table : null,
                    table,
                    mergeRows,
                    finalRouteEligible,
                    finalUnplaced,
                    snapshot)));
        }
        return new Evaluation(
                eligible,
                findings,
                uncounted == 0
                        ? null
                        : InsightText.counted(uncounted, "request")
                                + " had writes whose transaction timing or boundary ownership could not be established"
                                + " and are not counted. Captured multi-data-source and known split-boundary facts"
                                + " remain included.");
    }

    private static String dataSource(SqlPayload sql) {
        return sql.dataSource() == null || sql.dataSource().isBlank() ? null : sql.dataSource();
    }

    private static TransactionWindows.Window boundary(TransactionWindows windows, RuntimeEvent write) {
        TransactionWindows.Window inner = windows.innermost(write);
        if (inner != null && !inner.transaction().boundaryKnown()) {
            return inner;
        }
        TransactionWindows.Window committing = windows.committing(write);
        return committing == null ? inner : committing;
    }

    static boolean committedWrite(RuntimeEvent event) {
        return event.payload() instanceof SqlPayload sql
                && sql.executed()
                && !sql.failed()
                && !SqlShapes.writes(sql.sql()).isEmpty();
    }

    private Finding finding(
            String route, List<List<String>> rows, long eligible, long unplaced, InsightsSnapshot snapshot) {
        int most = rows.stream()
                .mapToInt(row -> Integer.parseInt(row.get(1)))
                .max()
                .orElse(2);
        String sentence = "`" + route + "` recorded writes in " + (most == 2 ? "2" : "up to " + most)
                + " groups across data sources or recorded transaction boundaries in " + rows.size() + " of "
                + InsightText.counted(eligible, InsightText.unit(route))
                + " that wrote; their required atomicity needs verification.";
        List<String> limitations = new ArrayList<>();
        limitations.add("Groups use captured data-source names and recorded boundaries matched by monotonic time and"
                + " thread name, not proven physical-resource or transaction-manager ownership. Shared resources"
                + " and JTA/XA coordination are not established or excluded.");
        limitations.add("A write outside recorded transactions is an autocommit candidate, not proof; manual JDBC"
                + " transactions and uncaptured boundaries are not recognized. A recorded commit or rollback does"
                + " not establish the outcome of every resource's writes.");
        if (unplaced > 0) {
            limitations.add(InsightText.counted(unplaced, "request")
                    + " could not be judged from transaction timing or boundary ownership and "
                    + (unplaced == 1 ? "is" : "are") + " not counted.");
        }
        if (snapshot.stack() == InsightsStack.SPRING_WEBFLUX) {
            limitations.add("A reactive transaction belongs to a request only when its pipeline carried the request's"
                    + " context to the thread it began on.");
        }
        return new Finding(
                route,
                route,
                true,
                sentence,
                eligible,
                rows.size(),
                List.of(
                        "If these writes must succeed together, verify which resources and transaction managers own"
                                + " them and whether one transaction or coordinated JTA/XA work covers them.",
                        "If one is meant to commit alone, such as an audit or outbox write, check that a failure"
                                + " after it leaves consistent data."),
                rows.stream().limit(3).map(row -> row.get(0)).toList(),
                List.of("Request", "Recorded groups", "Boundaries"),
                rows,
                limitations);
    }

    private record GroupKey(String dataSource, Object boundary) {}

    private static final class Unit {

        private final String dataSource;
        private final TransactionWindows.Window transaction;
        private final int boundaryNumber;
        private final boolean placed;
        private final List<String> statements = new ArrayList<>();

        Unit(String dataSource, TransactionWindows.Window transaction, int boundaryNumber, boolean placed) {
            this.dataSource = dataSource;
            this.transaction = transaction;
            this.boundaryNumber = boundaryNumber;
            this.placed = placed;
        }

        void add(RuntimeEvent write) {
            statements.add(InsightText.statement(((SqlPayload) write.payload()).sql()));
        }

        String describe() {
            String position;
            if (!placed) {
                position = "transaction placement unavailable";
            } else if (transaction == null) {
                position = "outside recorded transactions (" + AUTOCOMMIT + " candidate)";
            } else {
                position = "recorded "
                        + (transaction.transaction().independent()
                                ? "physical boundary "
                                : transaction.transaction().savepoint() ? "savepoint " : "boundary ")
                        + boundaryNumber
                        + (transaction.transaction().rolledBack() ? " (rollback recorded)" : " (no rollback reported)");
            }
            return (dataSource == null ? "unknown data source" : "`" + dataSource + "`") + ", " + position + ": "
                    + InsightText.counted(statements.size(), "write") + ", first `" + statements.get(0) + "`";
        }
    }

    static final int MIN_READ_THEN_WRITE = 3;

    private record DetachedMerge(
            String table,
            boolean tableVisibleInShape,
            int readBoundaryNumber,
            int writeBoundaryNumber,
            String readStatement,
            String writeStatement,
            boolean reselectedOnMerge) {

        String describe() {
            return "boundary " + readBoundaryNumber + " read `" + readStatement + "`"
                    + "; boundary " + writeBoundaryNumber
                    + (reselectedOnMerge ? " re-selected and wrote `" : " wrote `")
                    + writeStatement + "`";
        }
    }

    private static DetachedMerge detachedReadThenWrite(
            ProjectedRequest request,
            List<RuntimeEvent> writes,
            TransactionWindows windows,
            List<TransactionWindows.Window> boundaries) {
        if (!request.children(JournalSource.REST_CLIENT).isEmpty()
                || !request.children(JournalSource.AI).isEmpty()) {
            return null;
        }
        TransactionWindows.Window writeBoundary = null;
        Map<String, RuntimeEvent> writeByTargetTable = new LinkedHashMap<>();
        String writeSource = null;
        for (RuntimeEvent write : writes) {
            TransactionWindows.Window boundary = boundary(windows, write);
            if (boundary == null
                    || !boundary.transaction().independent()
                    || boundary.transaction().rolledBack()) {
                return null;
            }
            if (writeBoundary == null) {
                writeBoundary = boundary;
            } else if (writeBoundary != boundary) {
                return null;
            }
            SqlPayload sql = (SqlPayload) write.payload();
            String fp = SqlShapes.fingerprint(sql.sql());
            if (fp != null) {
                String trimmed = fp.stripLeading();
                if (trimmed.regionMatches(true, 0, "update", 0, 6)
                        || trimmed.regionMatches(true, 0, "delete", 0, 6)
                        || trimmed.regionMatches(true, 0, "merge", 0, 5)) {
                    String target = SqlTables.writeTarget(sql.sql());
                    if (target != null && !target.isBlank()) {
                        if (writeByTargetTable.isEmpty()) {
                            writeSource = dataSource(sql);
                        }
                        writeByTargetTable.putIfAbsent(target, write);
                    }
                }
            }
        }
        if (writeByTargetTable.isEmpty()) {
            return null;
        }
        Set<String> mergeSelectFingerprints = new LinkedHashSet<>();
        for (RuntimeEvent event : request.children(JournalSource.SQL)) {
            if (!(event.payload() instanceof SqlPayload sql) || !sql.executed() || sql.failed()) {
                continue;
            }
            String fp = SqlShapes.fingerprint(sql.sql());
            if (!SqlStatementNormalizer.isSelectFingerprint(fp) || !windows.canPlace(event)) {
                continue;
            }
            if (boundary(windows, event) == writeBoundary) {
                mergeSelectFingerprints.add(fp);
            }
        }
        for (RuntimeEvent event : request.children(JournalSource.SQL)) {
            if (!(event.payload() instanceof SqlPayload sql) || !sql.executed() || sql.failed()) {
                continue;
            }
            String fp = SqlShapes.fingerprint(sql.sql());
            if (!SqlStatementNormalizer.isSelectFingerprint(fp) || !windows.canPlace(event)) {
                continue;
            }
            TransactionWindows.Window readBoundary = boundary(windows, event);
            if (readBoundary == null
                    || readBoundary == writeBoundary
                    || !readBoundary.transaction().independent()
                    || readBoundary.transaction().rolledBack()
                    || readBoundary.endNanos() > writeBoundary.startNanos()) {
                continue;
            }
            String readSource = dataSource(sql);
            if (writeSource != null && readSource != null && !writeSource.equals(readSource)) {
                continue;
            }
            for (String table : SqlShapes.tables(sql.sql())) {
                RuntimeEvent matchingWrite = writeByTargetTable.get(table);
                if (matchingWrite != null) {
                    String readShape = InsightText.statement(sql.sql());
                    String writeShape = InsightText.statement(((SqlPayload) matchingWrite.payload()).sql());
                    boolean visible = readShape
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .contains(table)
                            && writeShape.toLowerCase(java.util.Locale.ROOT).contains(table);
                    return new DetachedMerge(
                            table,
                            visible,
                            boundaries.indexOf(readBoundary) + 1,
                            boundaries.indexOf(writeBoundary) + 1,
                            readShape,
                            writeShape,
                            mergeSelectFingerprints.contains(fp));
                }
            }
        }
        return null;
    }

    private Finding readThenWriteFinding(
            String route,
            String displayTable,
            String keyTable,
            List<List<String>> rows,
            long eligible,
            long unplaced,
            InsightsSnapshot snapshot) {
        boolean sufficient = rows.size() >= MIN_READ_THEN_WRITE;
        String unit = InsightText.unit(route);
        String targetPhrase = displayTable != null ? "`" + displayTable + "`" : "the same table";
        String sentence = "`" + route + "` read " + targetPhrase
                + " in one transaction and updated it in a second transaction in " + rows.size() + " of "
                + InsightText.counted(eligible, unit) + " that wrote"
                + (sufficient
                        ? "; concurrent work can overwrite changes between the two transactions."
                        : " (" + MIN_READ_THEN_WRITE + " " + unit + "s needed to establish a pattern).");
        boolean outboundComplete = snapshot.available(JournalSource.REST_CLIENT)
                && snapshot.dropped(JournalSource.REST_CLIENT) == 0
                && (!snapshot.records(JournalSource.AI)
                        || (snapshot.available(JournalSource.AI) && snapshot.dropped(JournalSource.AI) == 0));
        List<String> limitations = new ArrayList<>();
        limitations.add("Boundaries are matched by monotonic time and thread name; optimistic `@Version` columns are"
                + " not inspected here.");
        if (!outboundComplete) {
            limitations.add("Outbound HTTP or AI call capture is disabled or incomplete, so an external call between"
                    + " the two transactions could not be ruled out.");
        }
        if (unplaced > 0) {
            limitations.add(InsightText.counted(unplaced, unit)
                    + " could not be placed against transaction boundaries and "
                    + (unplaced == 1 ? "is" : "are") + " not counted.");
        }
        if (snapshot.stack() == InsightsStack.SPRING_WEBFLUX) {
            limitations.add("A reactive transaction belongs to a request only when its pipeline carried the request's"
                    + " context to the thread it began on.");
        }
        List<String> checks = List.of(
                "To prevent concurrent lost updates, guard the write with an `@Version` optimistic lock,"
                        + " `SELECT ... FOR UPDATE`, or an atomic conditional `UPDATE`.",
                outboundComplete
                        ? "If no external call separates the read and update, wrap both in one `@Transactional`"
                                + " method so JPA modifies the managed entity without detaching and re-selecting it"
                                + " on `save`."
                        : "Verify no outbound HTTP or AI call runs between the two transactions before combining"
                                + " them into one `@Transactional` method.");
        Finding finding = new Finding(
                route + ":read-then-write:" + InsightText.stableHash(keyTable),
                route,
                sufficient,
                sentence,
                eligible,
                rows.size(),
                checks,
                rows.stream().limit(3).map(row -> row.get(0)).toList(),
                List.of("Request", "Recorded groups", "Boundaries"),
                rows,
                limitations);
        return sufficient ? finding : finding.unlisted(ExternalValidation.ON_REQUEST);
    }
}
