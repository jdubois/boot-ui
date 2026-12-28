package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A sensitive value an application logs is named by its property in Runtime Insights, and shown by none of its answers,
 * however the message was formatted. See {@code docs/features/diagnostics.md#log-message-exposure} for log messages.
 */
@QuarkusTest
class BootUiQuarkusSecretInLogTest {

    /** The property whose invented value is logged. */
    private static final String PROPERTY = "bootui.it.config.api-token";

    private static final String LOGGER = "com.example.quarkus.SecretInLogProbe";
    private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");

    @TestHTTPResource
    URL baseUrl;

    @Inject
    RuntimeJournal journal;

    @Inject
    ExposurePolicy policy;

    @AfterEach
    void restore() {
        System.clearProperty("bootui.expose-values");
        System.clearProperty("bootui.mask-secrets");
        toggleMcp(false);
    }

    @Test
    void aParametersValueIsNamedByItsPropertyAndShownByNoAnswerForEveryExposure() throws Exception {
        String planted = ConfigProvider.getConfig().getValue(PROPERTY, String.class);
        Logger.getLogger(LOGGER).warnv("Payment refused for {0}", planted);
        LogRecord record = new LogRecord(Level.WARNING, "Payment refused twice for {0}");
        record.setLoggerName(LOGGER);
        record.setParameters(new Object[] {planted});
        java.util.logging.Logger.getLogger(LOGGER).log(record);
        toggleMcp(true);
        assertThat(journal.awaitDrained(Duration.ofSeconds(10))).isTrue();

        for (String exposure : List.of("full", "masked", "metadata_only")) {
            for (String mask : List.of("true", "false")) {
                System.setProperty("bootui.expose-values", exposure);
                System.setProperty("bootui.mask-secrets", mask);
                assertThat(policy.valueExposure()).isEqualTo(ValueExposure.valueOf(exposure.toUpperCase(Locale.ROOT)));
                assertThat(policy.maskSecrets()).isEqualTo(Boolean.parseBoolean(mask));
                JsonNode row = row(probe().get("/bootui/api/runtime-insights").json());
                String id = row.path("id").asText();

                assertThat(row.path("sentence").asText()).contains(PROPERTY).contains("2 events");
                for (String answer : List.of(
                        get("/bootui/api/runtime-insights"),
                        get("/bootui/api/runtime-insights/insights/" + id),
                        get("/bootui/api/activity?limit=200"),
                        tool("get_runtime_insights", "{\"query\":\"all\",\"limit\":50}"),
                        tool("get_runtime_insight", "{\"id\":\"" + id + "\"}"),
                        tool("get_live_activity", "{\"limit\":25}"))) {
                    assertThat(answer)
                            .as("%s, mask-secrets=%s", exposure, mask)
                            .isNotBlank()
                            .doesNotContain(planted);
                }
            }
        }

        Logger.getLogger(LOGGER).warnf("Payment refused three times for %s", planted);
        assertThat(journal.awaitDrained(Duration.ofSeconds(10))).isTrue();
        JsonNode row = row(probe().get("/bootui/api/runtime-insights").json());
        assertThat(row.path("sentence").asText()).contains(PROPERTY).contains("3 events");
        String id = row.path("id").asText();
        assertThat(row + get("/bootui/api/runtime-insights/insights/" + id)).doesNotContain(planted);
    }

    private static JsonNode row(JsonNode report) {
        for (JsonNode check : report.path("checks")) {
            if ("secret-in-log".equals(check.path("kind").asText())) {
                assertThat(check.path("reason").asText())
                        .as("the capture's counts reach the check")
                        .doesNotContain("could not be read");
            }
        }
        for (JsonNode observation : report.path("observations")) {
            if ("secret-in-log".equals(observation.path("kind").asText())
                    && observation.path("sentence").asText().contains("SecretInLogProbe")) {
                return observation;
            }
        }
        throw new AssertionError("No secret-in-log row in " + report.path("checks"));
    }

    private String get(String path) {
        Response response = probe().get(path);
        assertThat(response.status()).as(path).isEqualTo(200);
        return response.body();
    }

    private String tool(String name, String arguments) {
        Response response = probe().request(
                        "POST",
                        "/bootui/api/mcp",
                        JSON,
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + name
                                + "\",\"arguments\":" + arguments + "}}");
        assertThat(response.json().path("result").path("isError").asBoolean(true))
                .as(name + ": " + response.body())
                .isFalse();
        return response.body();
    }

    private void toggleMcp(boolean enabled) {
        assertThat(probe().request("POST", "/bootui/api/mcp-server/toggle", JSON, "{\"enabled\":" + enabled + "}")
                        .status())
                .isEqualTo(200);
    }

    private BootUiHttpProbe probe() {
        return new BootUiHttpProbe(baseUrl.toExternalForm());
    }
}
