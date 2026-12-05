package io.github.jdubois.bootui.sample;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "spring.docker.compose.enabled=false",
            "bootui.show-banner=false",
            "bootui.vulnerabilities.epss-enabled=false",
            "bootui.overrides-file=target/vulnerabilities-it/application-bootui.properties"
        })
class SpringVulnerabilitiesIntegrationTest {

    private static final String ADVISORY_ID = "GHSA-spring-it-0001";
    private static final Path DISMISSALS_FILE = Path.of("target/vulnerabilities-it/boot-ui.yml");
    private static final AtomicInteger QUERY_CALLS = new AtomicInteger();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static HttpServer osv;

    @LocalServerPort
    int port;

    private BootUiHttpProbe probe;

    @DynamicPropertySource
    static void vulnerabilityProperties(DynamicPropertyRegistry registry) {
        startOsvStub();
        registry.add(
                "bootui.vulnerabilities.osv-base-uri",
                () -> "http://127.0.0.1:" + osv.getAddress().getPort());
    }

    @BeforeAll
    static void clearDismissals() throws IOException {
        Files.deleteIfExists(DISMISSALS_FILE);
    }

    @AfterAll
    static void stopOsvStub() throws IOException {
        Files.deleteIfExists(DISMISSALS_FILE);
        if (osv != null) {
            osv.stop(0);
        }
    }

    @Test
    void supportsLocalInventoryExplicitScanCacheAndDismissalLifecycle() {
        JsonNode inventory = get("/bootui/api/vulnerabilities").json();

        assertThat(inventory.path("scan").path("status").asText()).isEqualTo("NOT_SCANNED");
        assertThat(inventory.path("dependencies").size()).isGreaterThan(0);
        assertThat(QUERY_CALLS).hasValue(0);
        JsonNode hikari = findDependency(inventory, "com.zaxxer:HikariCP");
        List<String> hikariLicenses = new ArrayList<>();
        hikari.path("license")
                .path("entries")
                .forEach(entry -> hikariLicenses.add(entry.path("spdxId").asText()));
        assertThat(hikariLicenses)
                .as("licence metadata from a runtime JAR reaches the REST inventory")
                .contains("Apache-2.0");
        for (String packageName : List.of(
                "org.springframework:spring-core",
                "org.springframework.boot:spring-boot",
                "io.opentelemetry:opentelemetry-api")) {
            List<String> sources = new ArrayList<>();
            findDependency(inventory, packageName)
                    .path("license")
                    .path("entries")
                    .forEach(entry -> {
                        if ("Apache-2.0".equals(entry.path("spdxId").asText())) {
                            sources.add(entry.path("source").asText());
                        }
                    });
            assertThat(sources)
                    .as("Apache licence for %s comes from its local matching POM", packageName)
                    .contains("Adjacent Maven POM");
        }
        assertLicense(inventory, "jakarta.annotation:jakarta.annotation-api", "EPL 2.0", "EPL-2.0", "WEAK_COPYLEFT");
        assertLicense(inventory, "jakarta.annotation:jakarta.annotation-api", "GPL2 w/ CPE", null, "WEAK_COPYLEFT");
        assertLicense(inventory, "org.slf4j:slf4j-api", "https://opensource.org/license/mit", "MIT", "PERMISSIVE");
        assertLicense(inventory, "org.reactivestreams:reactive-streams", "MIT-0", "MIT-0", "PERMISSIVE");

        JsonNode scanned = write("POST", "/bootui/api/vulnerabilities/scan").json();

        assertThat(scanned.path("scan").path("status").asText()).isIn("SCANNED", "PARTIAL");
        assertThat(scanned.path("scan").path("vulnerabilitiesFound").asInt()).isEqualTo(1);
        assertThat(scanned.path("vulnerable").asInt()).isEqualTo(1);
        assertThat(firstVulnerableDependency(scanned)
                        .path("vulnerabilities")
                        .get(0)
                        .path("id")
                        .asText())
                .isEqualTo(ADVISORY_ID);
        assertThat(QUERY_CALLS).hasValue(1);

        JsonNode cached = get("/bootui/api/vulnerabilities").json();

        assertThat(cached.path("scan").path("status").asText()).isIn("SCANNED", "PARTIAL");
        assertThat(cached.path("scan").path("vulnerabilitiesFound").asInt()).isEqualTo(1);
        assertThat(QUERY_CALLS).hasValue(1);

        JsonNode dependency = firstVulnerableDependency(cached);
        String packageName = dependency.path("packageName").asText();
        assertThat(dependency.path("license"))
                .isEqualTo(findDependency(inventory, packageName).path("license"));
        String dismissalKey = ADVISORY_ID + "::" + packageName;

        assertThat(write("POST", "/bootui/api/dismissed-rules/" + dismissalKey).status())
                .isEqualTo(200);
        JsonNode dismissed = get("/bootui/api/vulnerabilities").json();
        assertThat(findDependency(dismissed, packageName).path("license")).isEqualTo(dependency.path("license"));
        assertThat(findDependency(dismissed, packageName)
                        .path("vulnerabilityCount")
                        .asInt())
                .isZero();
        assertThat(findDependency(dismissed, packageName)
                        .path("vulnerabilities")
                        .get(0)
                        .path("dismissed")
                        .asBoolean())
                .isTrue();
        assertThat(dismissed.path("vulnerable").asInt()).isZero();

        assertThat(write("DELETE", "/bootui/api/dismissed-rules/" + dismissalKey)
                        .status())
                .isEqualTo(200);
        JsonNode restored = get("/bootui/api/vulnerabilities").json();
        assertThat(findDependency(restored, packageName)
                        .path("vulnerabilityCount")
                        .asInt())
                .isEqualTo(1);
        assertThat(restored.path("vulnerable").asInt()).isEqualTo(1);
    }

    private Response get(String path) {
        Response response = probe().get(path);
        assertThat(response.status()).isEqualTo(200);
        return response;
    }

    private Response write(String method, String path) {
        probe().get("/bootui/api/overview");
        String token = probe().cookie("XSRF-TOKEN").orElseThrow();
        return probe().request(method, path, Map.of("X-XSRF-TOKEN", token), "");
    }

    private BootUiHttpProbe probe() {
        if (probe == null) {
            probe = new BootUiHttpProbe("http://localhost:" + port);
        }
        return probe;
    }

    private static JsonNode firstVulnerableDependency(JsonNode body) {
        for (JsonNode dependency : body.path("dependencies")) {
            if (!dependency.path("vulnerabilities").isEmpty()) {
                return dependency;
            }
        }
        throw new AssertionError("No vulnerable dependency found");
    }

    private static JsonNode findDependency(JsonNode body, String packageName) {
        for (JsonNode dependency : body.path("dependencies")) {
            if (packageName.equals(dependency.path("packageName").asText())) {
                return dependency;
            }
        }
        throw new AssertionError("Dependency not found: " + packageName);
    }

    private static void assertLicense(
            JsonNode inventory, String packageName, String value, String id, String category) {
        for (JsonNode entry :
                findDependency(inventory, packageName).path("license").path("entries")) {
            if (value.equals(entry.path("value").asText())) {
                assertThat(entry.path("category").asText())
                        .as(packageName + " " + value)
                        .isEqualTo(category);
                if (id == null) {
                    assertThat(entry.path("spdxId").isNull())
                            .as(packageName + " " + value)
                            .isTrue();
                } else {
                    assertThat(entry.path("spdxId").asText())
                            .as(packageName + " " + value)
                            .isEqualTo(id);
                }
                return;
            }
        }
        throw new AssertionError("Licence not found for " + packageName + ": " + value);
    }

    private static void startOsvStub() {
        try {
            osv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            osv.createContext("/v1/querybatch", exchange -> {
                QUERY_CALLS.incrementAndGet();
                respond(exchange, queryBatchResponse(exchange.getRequestBody().readAllBytes()));
            });
            osv.createContext(
                    "/v1/vulns/",
                    exchange -> respond(
                            exchange,
                            "{\"id\":\"" + ADVISORY_ID + "\",\"summary\":\"Spring integration advisory\","
                                    + "\"severity\":[{\"type\":\"CVSS_V3\",\"score\":"
                                    + "\"CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:H/A:H\"}]}"));
            osv.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Could not start the OSV stub", ex);
        }
    }

    private static String queryBatchResponse(byte[] requestBody) throws IOException {
        int queryCount = OBJECT_MAPPER.readTree(requestBody).path("queries").size();
        StringBuilder response = new StringBuilder("{\"results\":[");
        for (int i = 0; i < queryCount; i++) {
            if (i > 0) {
                response.append(',');
            }
            response.append(i == 0 ? "{\"vulns\":[{\"id\":\"" + ADVISORY_ID + "\"}]}" : "{}");
        }
        return response.append("]}").toString();
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
