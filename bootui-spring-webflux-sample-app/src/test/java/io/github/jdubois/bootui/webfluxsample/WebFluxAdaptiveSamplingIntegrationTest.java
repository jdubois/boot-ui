package io.github.jdubois.bootui.webfluxsample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RouteStats;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.telemetry.TelemetryStore;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
        classes = BootUiWebfluxSampleApplication.class,
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "bootui.show-banner=false",
            "bootui.runtime-journal.sampling.enabled=true",
            "bootui.runtime-journal.sampling.threshold-per-second=5",
            "bootui.runtime-journal.sampling.target-per-second=2",
            "bootui.runtime-journal.sampling.per-route-floor-per-second=1"
        })
class WebFluxAdaptiveSamplingIntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    RuntimeJournal journal;

    @Autowired
    JournalAggregates aggregates;

    @Autowired
    TelemetryStore telemetryStore;

    @Test
    void shedsRoutineReactiveCaptureAboveThresholdWhileKeepingExactRouteTotals() throws Exception {
        BootUiHttpProbe probe = new BootUiHttpProbe("http://localhost:" + port);
        int totalRequests = 30;
        for (int i = 0; i < totalRequests; i++) {
            assertThat(probe.get("/api/notes/1").status()).isEqualTo(200);
        }

        assertThat(journal.awaitDrained(Duration.ofSeconds(10))).isTrue();

        var statusJson = probe.get("/bootui/api/activity/journal").json();
        assertThat(statusJson.path("adaptiveSamplingActive").asBoolean()).isTrue();
        long unsampled = statusJson.path("unsampledRequests").asLong();
        long sampled = statusJson.path("sampledRequests").asLong();
        assertThat(unsampled).isGreaterThan(15);
        assertThat(sampled + unsampled).isEqualTo(totalRequests);

        RouteStats notesRoute = aggregates.snapshot().routes().stream()
                .filter(r -> r.route().equals("GET /api/notes/{id}"))
                .findFirst()
                .orElseThrow();
        assertThat(notesRoute.requests()).isEqualTo(totalRequests);
        assertThat(notesRoute.sampledRequests()).isLessThan(totalRequests);

        assertThat(telemetryStore.retainedTraceCount()).isLessThanOrEqualTo((int) sampled + 3);
    }
}
