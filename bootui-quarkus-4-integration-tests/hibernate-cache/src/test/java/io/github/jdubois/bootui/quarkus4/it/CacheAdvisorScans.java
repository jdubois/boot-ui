package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared helpers for the Hibernate Advisor second-level cache scans. */
final class CacheAdvisorScans {

    static final List<String> CACHE_RULES = List.of("HIB-CACHE-001", "HIB-CACHE-002", "HIB-CACHE-003", "HIB-CACHE-004");

    private static final Pattern SKIPPED = Pattern.compile("otherwise skipped (\\d+)\\.");

    private CacheAdvisorScans() {}

    static JsonNode scan(URL baseUrl) {
        Response response = new BootUiHttpProbe(baseUrl.toExternalForm())
                .post("/bootui/api/hibernate/scan", Map.of("Content-Type", "application/json"));
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.isJson()).isTrue();
        JsonNode report = response.json();
        assertThat(report.path("scan").path("status").asText())
                .as(report.toString())
                .isEqualTo("SCANNED");
        assertThat(report.path("scan").path("message").asText()).contains("failed 0, required evidence unavailable 0");
        assertThat(report.path("evidence").path("usable").asBoolean()).isTrue();
        assertThat(report.path("evidence").path("coverageComplete").asBoolean()).isTrue();
        assertThat(report.path("diagnostics").size())
                .as(report.path("diagnostics").toString())
                .isZero();
        assertThat(report.path("entitiesAnalyzed").asInt()).isEqualTo(9);
        return report;
    }

    static List<String> ruleIds(JsonNode report) {
        List<String> ids = new ArrayList<>();
        report.path("results").forEach(result -> ids.add(result.path("id").asText()));
        return ids;
    }

    static JsonNode result(JsonNode report, String ruleId) {
        for (JsonNode result : report.path("results")) {
            if (ruleId.equals(result.path("id").asText())) {
                return result;
            }
        }
        throw new AssertionError(ruleId + " is not reported: " + ruleIds(report));
    }

    static int skippedCount(String scanMessage) {
        Matcher matcher = SKIPPED.matcher(scanMessage);
        assertThat(matcher.find()).as(scanMessage).isTrue();
        return Integer.parseInt(matcher.group(1));
    }
}
