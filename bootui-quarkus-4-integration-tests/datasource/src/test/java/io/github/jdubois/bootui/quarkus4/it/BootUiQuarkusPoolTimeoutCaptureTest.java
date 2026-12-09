package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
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
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(BootUiQuarkusPoolTimeoutCaptureTest.SingleConnectionProfile.class)
class BootUiQuarkusPoolTimeoutCaptureTest {

    public static final class SingleConnectionProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "quarkus.datasource.jdbc.min-size", "0",
                    "quarkus.datasource.jdbc.max-size", "1",
                    "quarkus.datasource.jdbc.acquisition-timeout", "0.150S");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Inject
    DataSource dataSource;

    @Inject
    RuntimeJournal journal;

    @Test
    void recordsAgroalAcquisitionTimeoutOnDefaultDataSourceWithoutLeakingSecrets() throws Exception {
        try (Connection held = dataSource.getConnection()) {
            assertThatThrownBy(() -> dataSource.getConnection()).isInstanceOf(SQLException.class);

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> res = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl.toExternalForm() + "it/sql-trace/77"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isGreaterThanOrEqualTo(500);
        }

        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        List<RuntimeEvent> failureEvents = journal.entries().stream()
                .map(e -> e.event())
                .filter(e -> e.payload() instanceof ConnectionFailurePayload)
                .toList();
        assertThat(failureEvents).hasSizeGreaterThanOrEqualTo(2).allSatisfy(event -> {
            ConnectionFailurePayload failure = (ConnectionFailurePayload) event.payload();
            assertThat(failure.dataSource()).isEqualTo("<default>");
            assertThat(failure.waitNanos()).isGreaterThanOrEqualTo(100_000_000L);
            assertThat(failure.exceptionClass()).contains("SQLException");
        });

        String requestId = failureEvents.stream()
                .map(RuntimeEvent::requestId)
                .filter(id -> id != null && !id.isBlank())
                .findFirst()
                .orElseThrow();

        Response activity = new BootUiHttpProbe(baseUrl.toExternalForm()).get("/bootui/api/activity/journal?limit=20");
        assertThat(activity.status()).isEqualTo(200);
        JsonNode entries = activity.json().path("entries");
        assertThat(entries.toString()).doesNotContain("examplepass").doesNotContain("Sorry, acquisition timeout");

        Response profile = new BootUiHttpProbe(baseUrl.toExternalForm())
                .get("/bootui/api/activity/request/" + requestId + "/journal");
        assertThat(profile.status()).isEqualTo(200);
        assertThat(profile.json().path("timeline").toString())
                .contains("Connection checkout failed from <default>")
                .doesNotContain("examplepass")
                .doesNotContain("Sorry, acquisition timeout");

        Response insights = new BootUiHttpProbe(baseUrl.toExternalForm()).get("/bootui/api/runtime-insights");
        assertThat(insights.status()).isEqualTo(200);
        JsonNode poolDemandRow = null;
        for (JsonNode obs : insights.json().path("observations")) {
            if ("pool-demand".equals(obs.path("kind").asText())) {
                poolDemandRow = obs;
                break;
            }
        }
        assertThat(poolDemandRow)
                .as("pool-demand observation on Quarkus 4 Agroal")
                .isNotNull();
        assertThat(poolDemandRow.path("subject").asText()).isEqualTo("default");
        assertThat(poolDemandRow.path("status").asText()).isEqualTo("OBSERVED");
        assertThat(poolDemandRow.path("sentence").asText()).contains("timed out");

        Response sizing =
                new BootUiHttpProbe(baseUrl.toExternalForm()).get("/bootui/api/database-connection-pools/sizing");
        assertThat(sizing.status()).isEqualTo(200);
        JsonNode sizingJson = sizing.json();
        assertThat(sizingJson.path("poolLibraryPresent").asBoolean()).isTrue();
        assertThat(sizingJson.path("framework").asText()).isEqualTo("quarkus");
        JsonNode defaultSizing = sizingJson.path("pools").get(0);
        assertThat(defaultSizing.path("status").asText()).isEqualTo("CANDIDATE_EXPERIMENT");
        assertThat(defaultSizing.path("currentMaximumPoolSize").asInt()).isEqualTo(1);
        int candidate = defaultSizing.path("candidateMaximumPoolSize").asInt();
        assertThat(candidate).isGreaterThanOrEqualTo(2);
        assertThat(defaultSizing.path("runtimeInsightsObservationId").asText())
                .isEqualTo(poolDemandRow.path("id").asText());
        assertThat(defaultSizing.path("observed").has("outboundCallHoldPercent"))
                .isTrue();
        assertThat(defaultSizing
                        .path("simulated")
                        .path("estimatedConnectionsForTarget")
                        .asInt())
                .isEqualTo(candidate);
        assertThat(defaultSizing.path("simulated").path("targetMet").asBoolean())
                .isTrue();
        assertThat(defaultSizing.path("configuration").path("mappingVerified").asBoolean())
                .isTrue();
        assertThat(defaultSizing.path("configuration").path("snippet").asText())
                .isEqualTo("# Quarkus: default JDBC datasource\nquarkus.datasource.jdbc.max-size=" + candidate);
    }
}
