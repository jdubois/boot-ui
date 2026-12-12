package io.github.jdubois.bootui.engine.hypersistence;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.ActivityEntryDto;
import io.github.jdubois.bootui.core.dto.LiveActivityReport;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerCapture.Occurrence;
import io.github.jdubois.bootui.engine.journal.JournalActivityFeed;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OptimizerActivityEntriesTests {

    private static final Occurrence TIMEOUT = new Occurrence(
            7,
            2_000,
            "primary",
            new OptimizerEvent("QueryTimeoutEvent", "RUNTIME", "CRITICAL", 12L, "No timeout.", null));

    private static LiveActivityReport journal() {
        return new LiveActivityReport(true, List.of(), Map.of("SQL", 3), null, List.of("Runtime journal"), List.of());
    }

    @Test
    void mapsAnOccurrenceToATopLevelRowWithTheActivitySeverity() {
        ActivityEntryDto entry = OptimizerActivityEntries.toEntry(TIMEOUT);

        assertThat(entry.id()).isEqualTo("optimizer-7");
        assertThat(entry.type()).isEqualTo(OptimizerActivityEntries.TYPE);
        assertThat(entry.severity()).isEqualTo("ERROR");
        assertThat(entry.durationMs()).isEqualTo(12L);
        assertThat(entry.detail()).isEqualTo("CRITICAL · primary — No timeout.");
        assertThat(entry.parentId()).isNull();
    }

    @Test
    void joinsTheNoRequestFilterButNotRequestCorrelatedFilters() {
        JournalActivityFeed.Filter noRequest = new JournalActivityFeed.Filter(null, null, 0, null, null, null, true);
        JournalActivityFeed.Filter byRoute =
                new JournalActivityFeed.Filter(null, null, 0, "/owners", null, null, false);

        LiveActivityReport merged =
                OptimizerActivityEntries.mergeIntoJournal(journal(), List.of(TIMEOUT), noRequest, 10);
        assertThat(merged.entries()).extracting(ActivityEntryDto::id).containsExactly("optimizer-7");
        assertThat(merged.typeCounts())
                .containsEntry(OptimizerActivityEntries.TYPE, 1)
                .containsEntry("SQL", 3);
        assertThat(merged.sources()).contains(OptimizerActivityEntries.SOURCE);

        assertThat(OptimizerActivityEntries.mergeIntoJournal(journal(), List.of(TIMEOUT), byRoute, 10)
                        .entries())
                .isEmpty();
    }

    @Test
    void appliesTheFeedFiltersToOptimizerRows() {
        JournalActivityFeed.Filter warnings = new JournalActivityFeed.Filter(null, "WARN", 0, null, null, null, false);
        JournalActivityFeed.Filter later = new JournalActivityFeed.Filter(null, null, 2_000, null, null, null, false);

        assertThat(OptimizerActivityEntries.mergeIntoJournal(journal(), List.of(TIMEOUT), warnings, 10)
                        .entries())
                .isEmpty();
        assertThat(OptimizerActivityEntries.mergeIntoJournal(journal(), List.of(TIMEOUT), later, 10)
                        .entries())
                .isEmpty();
    }

    @Test
    void addsThePersistenceNoticeOnce() {
        LiveActivityReport noticed = OptimizerActivityEntries.withPersistenceNotice(
                OptimizerActivityEntries.withPersistenceNotice(journal()));

        assertThat(noticed.warnings()).containsExactly(OptimizerActivityEntries.NOT_PERSISTED);
        assertThat(noticed.typeCounts()).isEqualTo(journal().typeCounts());
    }
}
