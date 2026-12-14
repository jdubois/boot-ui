package io.github.jdubois.bootui.engine.hypersistence;

import io.github.jdubois.bootui.core.dto.ActivityEntryDto;
import io.github.jdubois.bootui.core.dto.LiveActivityReport;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerCapture.Occurrence;
import io.github.jdubois.bootui.engine.journal.JournalActivityFeed;
import io.github.jdubois.bootui.engine.journal.JournalActivityReports;
import io.github.jdubois.bootui.engine.support.BlankStrings;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Converts newly observed runtime events to safe, memory-only Live Activity rows. */
public final class OptimizerActivityEntries {
    /** Memory-only rows, never stored in the runtime journal, so the type has no journal read policy. */
    public static final String TYPE = "HYPERSISTENCE_OPTIMIZER";

    public static final String SOURCE = "Hypersistence Optimizer";

    private OptimizerActivityEntries() {}

    /**
     * Shown instead of the rows while durable Live Activity persistence is on: the rows are memory-only, so a persisted
     * page must not mix in rows a later read could not return.
     */
    public static final String NOT_PERSISTED = "Hypersistence Optimizer runtime events are kept in memory only, so they"
            + " are not shown while Live Activity persistence is enabled. Their retained findings remain in the"
            + " Hibernate panel.";

    /**
     * Merges memory-only Optimizer rows into a journal-served feed. The journal already applied the filter and its
     * limit, so the Optimizer rows are filtered the same way and the merged page is cut back to that limit. A route,
     * run, or request filter selects request-correlated rows, which Optimizer rows never are; they do match the
     * no-request filter, since they belong to no request.
     */
    public static LiveActivityReport mergeIntoJournal(
            LiveActivityReport report, List<Occurrence> occurrences, JournalActivityFeed.Filter filter, int limit) {
        if (occurrences.isEmpty()
                || !report.available()
                || filter.route() != null
                || filter.runId() != null
                || filter.requestId() != null) {
            return report;
        }
        int cap = limit <= 0 ? JournalActivityReports.DEFAULT_LIMIT : Math.min(limit, JournalActivityReports.MAX_LIMIT);
        return merge(report, occurrences, filter.type(), filter.severity(), filter.since(), cap);
    }

    /** {@code report} with {@link #NOT_PERSISTED} added once to its warnings. */
    public static LiveActivityReport withPersistenceNotice(LiveActivityReport report) {
        if (report.warnings().contains(NOT_PERSISTED)) {
            return report;
        }
        List<String> warnings = new ArrayList<>(report.warnings());
        warnings.add(NOT_PERSISTED);
        return new LiveActivityReport(
                report.available(),
                report.entries(),
                report.typeCounts(),
                report.kpis(),
                report.sources(),
                warnings,
                report.pageInfo(),
                report.persistenceOption(),
                report.origins());
    }

    /**
     * Adds Optimizer rows to an already-assembled feed, keeping it reverse-chronological. The report's type counts
     * cover its sources before truncation, so the Optimizer count is added rather than the page recounted.
     */
    public static LiveActivityReport merge(
            LiveActivityReport report,
            List<Occurrence> occurrences,
            String type,
            String severity,
            long since,
            int limit) {
        if (occurrences.isEmpty() && type == null && severity == null && since == 0) {
            return report;
        }
        List<ActivityEntryDto> all = report.entries();
        Map<String, Integer> counts = new LinkedHashMap<>(report.typeCounts());
        List<String> sources = new ArrayList<>(report.sources());
        if (!occurrences.isEmpty()) {
            all = new ArrayList<>(all);
            occurrences.stream().map(OptimizerActivityEntries::toEntry).forEach(all::add);
            all.sort(Comparator.comparingLong(ActivityEntryDto::timestamp).reversed());
            counts.merge(TYPE, occurrences.size(), Integer::sum);
            sources.add(SOURCE);
        }
        String normalizedType = BlankStrings.blankToNullTrimmed(type);
        String normalizedSeverity = BlankStrings.blankToNullTrimmed(severity);
        List<ActivityEntryDto> visible = new ArrayList<>();
        for (ActivityEntryDto entry : all) {
            if (entry.timestamp() <= since
                    || (normalizedType != null && !entry.type().equalsIgnoreCase(normalizedType))
                    || (normalizedSeverity != null && !entry.severity().equalsIgnoreCase(normalizedSeverity))) {
                continue;
            }
            visible.add(entry);
            if (limit > 0 && visible.size() >= limit) {
                break;
            }
        }
        return new LiveActivityReport(
                report.available() || !occurrences.isEmpty(),
                visible,
                counts,
                report.kpis(),
                sources,
                report.warnings(),
                report.pageInfo(),
                report.persistenceOption(),
                report.origins());
    }

    /** A Live Activity row for an occurrence already passed through {@link Occurrence#exposed}. */
    public static ActivityEntryDto toEntry(Occurrence occurrence) {
        OptimizerEvent event = occurrence.event();
        String severity =
                switch (event.priority()) {
                    case "BLOCKER", "CRITICAL" -> "ERROR";
                    default -> "WARN";
                };
        return new ActivityEntryDto(
                "optimizer-" + occurrence.id(),
                TYPE,
                occurrence.timestamp(),
                severity,
                "Hypersistence Optimizer: " + event.type(),
                event.priority() + " · " + occurrence.unit()
                        + (event.description() == null ? "" : " — " + event.description()),
                event.durationMs(),
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                false,
                List.of(),
                null);
    }
}
