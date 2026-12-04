package io.github.jdubois.bootui.engine.restapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.jdubois.bootui.engine.restapi.RestApiRemoteActionJudge.Question;
import io.github.jdubois.bootui.engine.restapi.RestApiRemoteActionJudge.RestApiRemoteJudgmentException;
import io.github.jdubois.bootui.spi.agent.AgentJson;
import io.github.jdubois.bootui.spi.agent.AgentJsonParser;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class JevActionJudgeTests {

    private static final List<Question> QUESTIONS =
            List.of(new Question("s0000", "POST", "/invoices/{id}/approve", "approve"));

    private HttpServer server;
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsOneBatchAndReadsProbabilities() throws Exception {
        String response = "{\"answers\":{\"s0000\":{\"type\":\"noul\",\"noul\":0.96},\"s9999\":{\"noul\":0.1}}}";
        URI endpoint = serve(200, response);
        Map<String, Object> answers = new LinkedHashMap<>();
        answers.put("s0000", Map.of("type", "noul", "noul", 0.96));
        answers.put("s9999", Map.of("noul", 1.5));
        JevActionJudge judge = new JevActionJudge(
                () -> " secret-key ", parser(response, Map.of("answers", answers)), endpoint, Duration.ofSeconds(5));

        assertThat(judge.judge(QUESTIONS)).containsExactly(Map.entry("s0000", 0.96));
        assertThat(authorization.get()).isEqualTo("Bearer secret-key");
        assertThat(requestBody.get())
                .isEqualTo(JevActionJudge.requestJson(QUESTIONS))
                .contains("\"model\":\"jev-1.14.0\"")
                .contains("In the REST route `POST /invoices/{id}/approve`, does the path segment `approve`")
                .doesNotContain("secret-key");
    }

    @Test
    void failuresAreSafeAndNeverIncludeTheKey() throws Exception {
        URI endpoint = serve(401, "{\"error\":\"bad key secret-key\"}");
        JevActionJudge judge =
                new JevActionJudge(() -> "secret-key", parser("", Map.of()), endpoint, Duration.ofSeconds(5));

        assertThatThrownBy(() -> judge.judge(QUESTIONS))
                .isInstanceOf(RestApiRemoteJudgmentException.class)
                .hasMessage("the service answered HTTP 401");
        assertThatThrownBy(() -> new JevActionJudge(() -> " ", parser("", Map.of())).judge(QUESTIONS))
                .hasMessage("no API key is configured");
    }

    @Test
    void responseWithoutAnswersIsRejected() throws Exception {
        URI endpoint = serve(200, "{}");
        JevActionJudge judge = new JevActionJudge(() -> "k", parser("{}", Map.of()), endpoint, Duration.ofSeconds(5));

        assertThatThrownBy(() -> judge.judge(QUESTIONS)).hasMessage("the response held no answers");
    }

    @Test
    void requestJsonEscapesControlAndQuoteCharacters() {
        String json = JevActionJudge.requestJson(List.of(new Question("s0", "POST", "/a\"b\\c\n", "a\"b")));

        assertThat(json).contains("/a\\\"b\\\\c\\n").doesNotContain("\n");
    }

    private URI serve(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/systemone", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/systemone");
    }

    /** A parser that returns {@code tree} for exactly {@code expected}, so the test also checks what was read. */
    private static AgentJsonParser parser(String expected, Map<String, Object> tree) {
        return new AgentJsonParser() {
            @Override
            public AgentJson parseTree(Path file) {
                throw new UnsupportedOperationException();
            }

            @Override
            public AgentJson parseLine(String line) {
                assertThat(line).isEqualTo(expected);
                return new Node(tree);
            }
        };
    }

    private record Node(Object value) implements AgentJson {
        @Override
        public AgentJson get(String fieldName) {
            return value instanceof Map<?, ?> map && map.containsKey(fieldName) ? new Node(map.get(fieldName)) : null;
        }

        @Override
        public AgentJson get(int index) {
            return null;
        }

        @Override
        public boolean isNull() {
            return value == null;
        }

        @Override
        public boolean isArray() {
            return false;
        }

        @Override
        public boolean isObject() {
            return value instanceof Map;
        }

        @Override
        public boolean isString() {
            return value instanceof String;
        }

        @Override
        public boolean isBoolean() {
            return value instanceof Boolean;
        }

        @Override
        public int size() {
            return 0;
        }

        @Override
        public boolean canConvertToLong() {
            return false;
        }

        @Override
        public String asString() {
            return value instanceof Map || value == null ? null : String.valueOf(value);
        }

        @Override
        public long asLong() {
            return 0;
        }

        @Override
        public boolean asBoolean() {
            return false;
        }

        @Override
        public List<Map.Entry<String, AgentJson>> properties() {
            List<Map.Entry<String, AgentJson>> entries = new ArrayList<>();
            if (value instanceof Map<?, ?> map) {
                map.forEach((key, child) -> entries.add(Map.entry(String.valueOf(key), new Node(child))));
            }
            return entries;
        }

        @Override
        public String toPrettyString() {
            return String.valueOf(value);
        }
    }
}
