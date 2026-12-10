package io.github.jdubois.bootui.quarkus.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.agroal.api.AgroalDataSource;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.OracleReportContract;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.net.URL;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Real augmented named Agroal + Oracle JDBC HTTP/MCP/CLI proof alongside the default H2 pool. */
@QuarkusTest
@TestProfile(BootUiQuarkusOraclePanelLiveTest.LiveProfile.class)
@QuarkusTestResource(value = OraclePanelLiveResource.class, restrictToAnnotatedClass = true)
class BootUiQuarkusOraclePanelLiveTest {

    private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");
    private static final String API = "/host/internal/bootui-api";

    public static final class LiveProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "quarkus.datasource.oracle.db-kind",
                    "oracle",
                    "quarkus.datasource.oracle.devservices.enabled",
                    "false",
                    "quarkus.http.root-path",
                    "/host",
                    "bootui.path",
                    "/dev-console",
                    "bootui.api-path",
                    "/internal/bootui-api");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Inject
    @io.quarkus.agroal.DataSource("oracle")
    AgroalDataSource oracle;

    @Test
    void explicitReadPublishesNamedOracleEvidenceAcrossRestMcpAndCliAndRestoresPoolState() throws Exception {
        String origin = baseUrl.getProtocol() + "://" + baseUrl.getAuthority();
        BootUiHttpProbe probe = new BootUiHttpProbe(origin);
        long acquisitions = oracle.getMetrics().acquireCount();

        var initial = probe.get(API + "/oracle");
        assertThat(initial.status()).isEqualTo(200);
        assertThat(initial.json().path("status").asText()).isEqualTo("NOT_READ");
        assertThat(oracle.getMetrics().acquireCount())
                .as("cached GET must not borrow a connection")
                .isEqualTo(acquisitions);

        for (String alias : List.of("/bootui/api/oracle", "/host/bootui/api/oracle")) {
            assertThat(probe.get(alias).status()).isEqualTo(404);
        }

        OracleReportContract.verify(probe, origin, API);

        JsonNode report = probe.get(API + "/oracle").json();
        JsonNode source = null;
        for (JsonNode candidate : report.path("dataSources")) {
            if ("oracle".equals(candidate.path("name").asText())) {
                source = candidate;
            }
        }
        assertThat(source).isNotNull();
        assertThat(source.path("schemaName").asText()).isEqualTo("BOOTUI_ORACLE");
        assertThat(source.path("tables").toString()).contains("FIXTURE_PRODUCTS");
        assertThat(report.toString()).doesNotContain("DisposableFixture123", "jdbc:oracle:");

        try (var conn = oracle.getConnection()) {
            assertThat(conn.getAutoCommit()).isTrue();
        }

        String previous = System.getProperty("bootui.panels.oracle.read-only");
        try {
            System.setProperty("bootui.panels.oracle.read-only", "true");
            assertThat(probe.get(API + "/oracle").status()).isEqualTo(200);
            assertThat(probe.post(API + "/oracle/read", JSON).status()).isEqualTo(403);
        } finally {
            if (previous == null) {
                System.clearProperty("bootui.panels.oracle.read-only");
            } else {
                System.setProperty("bootui.panels.oracle.read-only", previous);
            }
        }
    }
}
