package io.github.jdubois.bootui.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RouteStats;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.telemetry.TelemetryStore;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "spring.datasource.url=jdbc:h2:mem:bootui_adaptive_mvc;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=false",
            "bootui.show-banner=false",
            "bootui.runtime-journal.sampling.enabled=true",
            "bootui.runtime-journal.sampling.threshold-per-second=5",
            "bootui.runtime-journal.sampling.target-per-second=2",
            "bootui.runtime-journal.sampling.per-route-floor-per-second=1"
        })
class SpringAdaptiveSamplingIntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    RuntimeJournal journal;

    @Autowired
    JournalAggregates aggregates;

    @Autowired
    TelemetryStore telemetryStore;

    @Test
    void shedsRoutineCaptureAboveThresholdWhileKeepingRouteTotalsOtelAlignmentAndErrorRescue() throws Exception {
        BootUiHttpProbe probe = new BootUiHttpProbe("http://localhost:" + port);
        int totalSearchRequests = 30;
        for (int i = 0; i < totalSearchRequests; i++) {
            assertThat(probe.get("/api/sample/product-search?term=console").status())
                    .isEqualTo(200);
        }
        // Low-traffic /api/sample/hello still gets sampled by per-route floor during the flood!
        assertThat(probe.get("/api/sample/hello").status()).isEqualTo(200);
        // Trigger a 500 error during active sampling: must be tail-rescued into both journal and HTTP Exchanges!
        assertThat(probe.get("/api/sample/boom").status()).isGreaterThanOrEqualTo(500);

        assertThat(journal.awaitDrained(Duration.ofSeconds(10))).isTrue();

        var statusJson = probe.get("/bootui/api/activity/journal").json();
        assertThat(statusJson.path("adaptiveSamplingActive").asBoolean()).isTrue();
        assertThat(statusJson.path("samplingThresholdPerSecond").asInt()).isEqualTo(5);
        long unsampled = statusJson.path("unsampledRequests").asLong();
        long sampled = statusJson.path("sampledRequests").asLong();
        assertThat(unsampled).isGreaterThan(15);
        assertThat(sampled + unsampled).isEqualTo(totalSearchRequests + 2);

        RouteStats searchRoute = aggregates.snapshot().routes().stream()
                .filter(r -> r.route().equals("GET /api/sample/product-search"))
                .findFirst()
                .orElseThrow();
        assertThat(searchRoute.requests()).isEqualTo(totalSearchRequests);
        assertThat(searchRoute.sampledRequests()).isLessThan(totalSearchRequests);

        // 500 failure was tail-rescued even under saturation!
        boolean boomRescued = journal.entries().stream()
                .anyMatch(e -> e.event().source() == JournalSource.HTTP
                        && e.event().payload() instanceof HttpPayload http
                        && "/api/sample/boom".equals(http.path())
                        && http.status() >= 500);
        assertThat(boomRescued).isTrue();
        assertThat(probe.get("/bootui/api/http-exchanges?query=/api/sample/boom")
                        .body())
                .contains("/api/sample/boom");

        // OTel server spans were dropped for unsampled routine requests rather than recording all 32 requests.
        assertThat(telemetryStore.retainedTraceCount()).isLessThanOrEqualTo((int) sampled + 3);

        var insightsJson = probe.get("/bootui/api/runtime-insights").json();
        assertThat(insightsJson.path("window").path("unsampledRequests").asLong())
                .isEqualTo(unsampled);
        assertThat(insightsJson.path("limitations").toString()).contains("Adaptive sampling kept ");
    }
}
