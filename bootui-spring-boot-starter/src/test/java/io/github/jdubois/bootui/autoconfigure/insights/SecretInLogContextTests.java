package io.github.jdubois.bootui.autoconfigure.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.autoconfigure.config.BootUiExposure;
import io.github.jdubois.bootui.autoconfigure.config.ConfigOverrideService;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A sensitive value an application logs is named by its property, and shown by no answer, on Spring MVC and WebFlux. */
class SecretInLogContextTests {

    private static final String PROPERTY = "payment.api-secret";
    private static final String KIND = "secret-in-log";

    /** Invented values, joined at run time. */
    private static final String PLANTED = String.join("-", "made", "up", "value", "0001");

    private static final String OVERRIDE = String.join("-", "made", "up", "override", "0002");

    private static volatile String logged = PLANTED;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();
    private int port;

    @TempDir
    Path directory;

    @ParameterizedTest
    @EnumSource(
            value = WebApplicationType.class,
            names = {"SERVLET", "REACTIVE"})
    void aLoggedValueIsNamedByItsPropertyAndShownByNoAnswerForEveryExposure(WebApplicationType stack) throws Exception {
        logged = PLANTED;
        try (ConfigurableApplicationContext context = start(stack)) {
            Map<String, Object> live = new LinkedHashMap<>();
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("live", live));
            BootUiExposure policy = context.getBean(BootUiExposure.class);
            get("/leak");
            JsonNode row = row(2);
            String id = row.path("id").asString();
            String request = row.path("exemplarRequestIds").get(0).asString();
            assertThat(row.path("subject").asString()).isEqualTo(PROPERTY);

            for (ValueExposure exposure : ValueExposure.values()) {
                for (boolean mask : new boolean[] {true, false}) {
                    live.put("bootui.expose-values", exposure.name());
                    live.put("bootui.mask-secrets", mask);
                    assertThat(policy.valueExposure()).isEqualTo(exposure);
                    assertThat(policy.maskSecrets()).isEqualTo(mask);
                    for (String answer : List.of(
                            get("/bootui/api/runtime-insights"),
                            get("/bootui/api/runtime-insights/insights/" + id),
                            get("/bootui/api/activity?limit=200"),
                            json.writeValueAsString(
                                    context.getBean(RuntimeJournal.class).entries()),
                            tool("get_runtime_insights", Map.of("query", "all", "limit", 50)),
                            tool("get_runtime_insight", Map.of("id", id)),
                            tool("get_live_activity", Map.of("limit", 25)),
                            tool("get_request_profile", Map.of("id", request)))) {
                        assertThat(answer)
                                .as("%s, mask-secrets=%s", exposure, mask)
                                .isNotBlank()
                                .doesNotContain(PLANTED);
                    }
                }
            }

            context.getBean(ConfigOverrideService.class).put(PROPERTY, OVERRIDE);
            logged = OVERRIDE;
            get("/leak");
            get("/preformatted");

            assertThat(row(5) + get("/bootui/api/runtime-insights/insights/" + id))
                    .as("the overriding value is compared from the next event on")
                    .doesNotContain(OVERRIDE);
        }
    }

    private ConfigurableApplicationContext start(WebApplicationType stack) {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(TestApplication.class)
                .web(stack)
                .properties(Map.of(
                        "server.port",
                        "0",
                        "bootui.enabled",
                        "ON",
                        "bootui.mcp.enabled",
                        "ON",
                        "spring.security.user.name",
                        "dev",
                        "spring.security.user.password",
                        "dev",
                        "bootui.overrides-file",
                        directory.resolve(stack + ".properties").toString(),
                        PROPERTY,
                        "${payment.source}",
                        "payment.source",
                        PLANTED))
                .run();
        port = context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        return context;
    }

    /** The observation once it counts {@code events}, which the journal records after the response is sent. */
    private JsonNode row(int events) throws Exception {
        JsonNode checks = null;
        for (int i = 0; i < 100; i++) {
            JsonNode report = json.readTree(get("/bootui/api/runtime-insights"));
            checks = report.path("checks");
            for (JsonNode observation : report.path("observations")) {
                if (KIND.equals(observation.path("kind").asString())
                        && observation.path("affected").asInt() == events
                        && !observation.path("exemplarRequestIds").isEmpty()) {
                    for (JsonNode check : checks) {
                        if (KIND.equals(check.path("kind").asString())) {
                            assertThat(check.path("reason").asString(""))
                                    .as("the capture's counts reach the check")
                                    .contains("not looked for");
                        }
                    }
                    return observation;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("No " + KIND + " row of " + events + " events; checks: " + checks);
    }

    private String get(String path) throws Exception {
        return send(HttpRequest.newBuilder(uri(path)).build());
    }

    private String tool(String name, Map<String, Object> arguments) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "jsonrpc",
                "2.0",
                "id",
                1,
                "method",
                "tools/call",
                "params",
                Map.of("name", name, "arguments", arguments)));
        String answer = send(HttpRequest.newBuilder(uri("/bootui/api/mcp"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build());
        assertThat(json.readTree(answer).path("result").path("isError").asBoolean(true))
                .as(name + ": " + answer)
                .isFalse();
        return answer;
    }

    private String send(HttpRequest request) throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(request, (name, value) -> true)
                        .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("dev:dev".getBytes()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(request.uri().getPath()).isEqualTo(200);
        return response.body();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @RestController
    static class TestApplication {

        @GetMapping("/leak")
        String leak() {
            LoggerFactory.getLogger("com.example.PaymentClient").warn("Payment refused for {}", logged);
            LoggerFactory.getLogger("com.example.PaymentClient").warn("Payment refused twice for {}", logged);
            return "ok";
        }

        @GetMapping("/preformatted")
        String preformatted() {
            LoggerFactory.getLogger("com.example.PaymentClient").warn("Payment refused for " + logged);
            return "ok";
        }
    }
}
