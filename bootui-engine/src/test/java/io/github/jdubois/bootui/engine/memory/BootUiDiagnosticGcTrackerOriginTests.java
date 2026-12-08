package io.github.jdubois.bootui.engine.memory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.memory.BootUiDiagnosticGcTracker.CollectionOrigin;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BootUiDiagnosticGcTrackerOriginTests {

    @Test
    void classifiesActiveCompletedTruncatedAndResetDiagnosticCollections() {
        AtomicLong uptime = new AtomicLong(100L);
        AtomicLong oldGenCount = new AtomicLong(5L);
        AtomicReference<MemoryContext.GcEvent> latestEvent =
                new AtomicReference<>(new MemoryContext.GcEvent(5L, 90L, 10L, "G1 Old Generation", "G1 Evacuation"));

        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(
                () -> new MemoryContext.GcSample(
                        uptime.get(),
                        oldGenCount.get() * 10L,
                        oldGenCount.get(),
                        Map.of("G1 Old Generation", oldGenCount.get())),
                latestEvent::get,
                true,
                uptime::get);

        assertThat(tracker.classifyCollection("G1 Old Generation", 5L)).isEqualTo(CollectionOrigin.ORGANIC);

        tracker.run(() -> {
            uptime.set(120L);
            oldGenCount.set(6L);
            latestEvent.set(new MemoryContext.GcEvent(6L, 120L, 25L, "G1 Old Generation", "System.gc()"));
            // While the diagnostic window is still active, id 6 (> 5) is DIAGNOSTIC and id 5 remains ORGANIC.
            assertThat(tracker.classifyCollection("G1 Old Generation", 6L)).isEqualTo(CollectionOrigin.DIAGNOSTIC);
            assertThat(tracker.classifyCollection("G1 Old Generation", 5L)).isEqualTo(CollectionOrigin.ORGANIC);
            assertThat(tracker.isDiagnosticCollection("G1 Old Generation", 6L)).isTrue();
        });

        // After the window closes, id 6 stays DIAGNOSTIC and id 7 (afterwards) is ORGANIC.
        assertThat(tracker.classifyCollection("G1 Old Generation", 6L)).isEqualTo(CollectionOrigin.DIAGNOSTIC);
        assertThat(tracker.classifyCollection("G1 Old Generation", 7L)).isEqualTo(CollectionOrigin.ORGANIC);

        // Overflowing 128 windows marks history truncated, so evicted/unmatched IDs report UNKNOWN while retained IDs
        // stay DIAGNOSTIC.
        for (int i = 0; i < 130; i++) {
            long nextId = oldGenCount.incrementAndGet();
            long t = uptime.addAndGet(10L);
            tracker.run(() ->
                    latestEvent.set(new MemoryContext.GcEvent(nextId, t, 5L, "G1 Old Generation", "System.gc()")));
        }
        assertThat(tracker.classifyCollection("G1 Old Generation", 6L)).isEqualTo(CollectionOrigin.UNKNOWN);
        assertThat(tracker.classifyCollection("G1 Old Generation", oldGenCount.get()))
                .isEqualTo(CollectionOrigin.DIAGNOSTIC);

        // Reset advances epoch and clears retained windows -> UNKNOWN.
        tracker.reset();
        assertThat(tracker.classifyCollection("G1 Old Generation", oldGenCount.get()))
                .isEqualTo(CollectionOrigin.UNKNOWN);
        assertThat(tracker.classifyCollection(null, 1L)).isEqualTo(CollectionOrigin.UNKNOWN);
    }
}
