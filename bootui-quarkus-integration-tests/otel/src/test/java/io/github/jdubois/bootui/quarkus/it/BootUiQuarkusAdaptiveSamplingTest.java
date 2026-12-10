package io.github.jdubois.bootui.quarkus.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalAggregates.RouteStats;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.telemetry.TelemetryStore;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(BootUiQuarkusAdaptiveSamplingTest.LowThresholdProfile.class)
class BootUiQuarkusAdaptiveSamplingTest {

    public static class LowThresholdProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "bootui.runtime-journal.sampling.enabled", "true",
                    "bootui.runtime-journal.sampling.threshold-per-second", "5",
                    "bootui.runtime-journal.sampling.target-per-second", "2",
                    "bootui.runtime-journal.sampling.per-route-floor-per-second", "1");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Inject
    RuntimeJournal journal;

    @Inject
    JournalAggregates aggregates;

    @Inject
    TelemetryStore telemetryStore;

    @Test
    void shedsRoutineQuarkusCaptureAboveThresholdWhileKeepingRouteTotalsOtelAlignmentAndErrorRescue() throws Exception {
        HttpClient client =
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        int totalSqlRequests = 30;
        for (int i = 0; i < totalSqlRequests; i++) {
            HttpResponse<String> res = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl.toExternalForm() + "it/sql"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isEqualTo(200);
        }
        // Trigger /it/boom during active sampling: 500 must be tail-rescued!
        HttpResponse<String> boom = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl.toExternalForm() + "it/boom"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(boom.statusCode()).isGreaterThanOrEqualTo(500);

        assertThat(journal.awaitDrained(Duration.ofSeconds(10))).isTrue();

        HttpResponse<String> statusHttp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl.toExternalForm() + "bootui/api/activity/journal"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(statusHttp.statusCode()).isEqualTo(200);
        assertThat(statusHttp.body()).contains("\"adaptiveSamplingActive\":true");

        var status = journal.status();
        assertThat(status.adaptiveSamplingActive()).isTrue();
        assertThat(status.unsampledRequests()).isGreaterThan(15);
        assertThat(status.sampledRequests() + status.unsampledRequests()).isEqualTo(totalSqlRequests + 1);

        RouteStats sqlRoute = aggregates.snapshot().routes().stream()
                .filter(r -> r.route().equals("GET /it/sql"))
                .findFirst()
                .orElseThrow();
        assertThat(sqlRoute.requests()).isEqualTo(totalSqlRequests);
        assertThat(sqlRoute.sampledRequests()).isLessThan(totalSqlRequests);

        boolean boomRescued = journal.entries().stream()
                .anyMatch(e -> e.event().source() == JournalSource.HTTP
                        && e.event().payload() instanceof HttpPayload http
                        && "/it/boom".equals(http.path())
                        && http.status() >= 500);
        assertThat(boomRescued).isTrue();
        assertThat(telemetryStore.retainedTraceCount()).isBetween(1, (int) status.sampledRequests() + 3);
    }
}
