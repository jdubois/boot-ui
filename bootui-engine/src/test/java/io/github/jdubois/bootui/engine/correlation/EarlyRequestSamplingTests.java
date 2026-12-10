package io.github.jdubois.bootui.engine.correlation;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class EarlyRequestSamplingTests {

    @AfterEach
    void tearDown() {
        EarlyRequestSampling.clear();
    }

    @Test
    void consumeOrSampleReusesDecisionAcrossColdFirstRequestPauseWithoutDoubleSampling() throws InterruptedException {
        AtomicInteger calls = new AtomicInteger();
        RuntimeEventSink sink = new CountingSink(calls, true);

        EarlyRequestSampling.record("GET", "/it/sql?x=1", false);
        // Simulate >50 ms cold routing/CDI/CPU contention between OTel root sampling and correlation filter.
        Thread.sleep(80);

        boolean sampled = EarlyRequestSampling.consumeOrSample(sink, "GET", "/it/sql");
        assertThat(sampled).isFalse();
        assertThat(calls.get()).isZero();

        // Consuming clears the thread-local, so the next request samples fresh.
        assertThat(EarlyRequestSampling.consumeOrSample(sink, "GET", "/it/sql")).isTrue();
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void mismatchedRouteOrBootUiDecisionFallsBackToJournalAndClearsThreadLocal() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeEventSink sink = new CountingSink(calls, true);

        EarlyRequestSampling.record("GET", "/other", false);
        assertThat(EarlyRequestSampling.consumeOrSample(sink, "GET", "/it/sql")).isTrue();
        assertThat(calls.get()).isEqualTo(1);

        EarlyRequestSampling.recordBootUi();
        assertThat(EarlyRequestSampling.peek()).isNotNull();
        assertThat(EarlyRequestSampling.peek().bootUi()).isTrue();
        assertThat(EarlyRequestSampling.consumeOrSample(sink, "GET", "/it/sql")).isTrue();
        assertThat(calls.get()).isEqualTo(2);
    }

    private record CountingSink(AtomicInteger sampleCalls, boolean decision) implements RuntimeEventSink {
        @Override
        public boolean offer(RuntimeEvent event) {
            return true;
        }

        @Override
        public boolean sampleRequest(String method, String path) {
            sampleCalls.incrementAndGet();
            return decision;
        }
    }
}
