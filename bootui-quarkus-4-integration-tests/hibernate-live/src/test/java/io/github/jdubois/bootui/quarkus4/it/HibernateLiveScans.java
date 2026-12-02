package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource;
import io.github.jdubois.bootui.engine.hibernate.HibernateFactorySettings;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.acme.hiblive.Document;
import org.acme.hiblive.DocumentStore;

/** Shared, database-neutral checks; each live test adds the assertions its real dialect makes true. */
final class HibernateLiveScans {

    static final String POSTGRES_LOB = "HIB-MAP-024";
    static final String ORACLE_FETCH_SIZE = "HIB-CONFIG-020";

    private HibernateLiveScans() {}

    /** Runs the explicit scan over the real HTTP API and requires usable, complete evidence for the one unit. */
    static JsonNode scan(URL baseUrl) {
        var response = new BootUiHttpProbe(baseUrl.toExternalForm())
                .post("/bootui/api/hibernate/scan", Map.of("Content-Type", "application/json"));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JsonNode report = response.json();
        assertThat(report.path("scan").path("status").asText())
                .as(report.toString())
                .isEqualTo("SCANNED");
        assertThat(report.path("entitiesAnalyzed").asInt()).isEqualTo(1);
        assertThat(report.path("rulesEvaluated").asInt()).isPositive();
        assertThat(report.path("evidence").path("usable").asBoolean()).isTrue();
        assertThat(report.path("evidence").path("coverageComplete").asBoolean(false))
                .as("the dialect family is observed, never an evidence gap: %s", report.path("diagnostics"))
                .isTrue();
        assertThat(report.path("diagnostics")).isEmpty();
        return report;
    }

    static List<String> ruleIds(JsonNode report) {
        List<String> ids = new ArrayList<>();
        report.path("results").forEach(result -> ids.add(result.path("id").asText()));
        return ids;
    }

    static JsonNode result(JsonNode report, String ruleId) {
        for (JsonNode result : report.path("results")) {
            if (ruleId.equals(result.path("id").asText())) return result;
        }
        return MissingNode.getInstance();
    }

    static List<String> members(JsonNode result) {
        List<String> members = new ArrayList<>();
        result.path("sampleLocations").forEach(location -> {
            assertThat(location.path("className").asText()).isEqualTo(Document.class.getName());
            members.add(location.path("memberName").asText());
        });
        return members;
    }

    static HibernateFactorySettings settings(HibernateAdvisorObservationSource source) {
        var observation = source.observe();
        assertThat(observation.diagnostics()).isEmpty();
        assertThat(observation.units()).hasSize(1);
        return observation.units().get(0).settings();
    }

    /** Persists a row in one transaction and reads it back in another, proving a working database round trip. */
    static void roundTrip(DocumentStore store) {
        String body = "large body ".repeat(1_000);
        byte[] payload = {0, 1, 2, (byte) 0xFF};
        long id = store.save("live", body, payload, "notes");
        Document document = store.find(id);
        assertThat(document).isNotNull();
        assertThat(document.getTitle()).isEqualTo("live");
        assertThat(document.getBody()).isEqualTo(body);
        assertThat(document.getPayload()).containsExactly(payload);
        assertThat(document.getNotes()).isEqualTo("notes");
    }
}
