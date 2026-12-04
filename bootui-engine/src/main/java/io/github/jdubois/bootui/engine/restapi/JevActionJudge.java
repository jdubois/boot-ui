package io.github.jdubois.bootui.engine.restapi;

import io.github.jdubois.bootui.engine.support.BootUiHttpClients;
import io.github.jdubois.bootui.engine.web.BoundedBodyReader;
import io.github.jdubois.bootui.spi.agent.AgentJson;
import io.github.jdubois.bootui.spi.agent.AgentJsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The opt-in TypeSafe Jev judge for REST path segments.
 *
 * <p>Each scan sends at most one HTTPS request to the fixed TypeSafe endpoint. The request holds only the HTTP method,
 * the normalized route template, and the segment of each question; the response is read with a bounded body handler
 * and parsed through the adapter-supplied {@link AgentJsonParser}. Redirects are not followed and nothing is
 * retried. Failure messages never include the API key.</p>
 */
public final class JevActionJudge implements RestApiRemoteActionJudge {

    static final URI ENDPOINT = URI.create("https://api.typesafe.ai/v1/systemone");
    static final String MODEL = "jev-1.14.0";
    static final int MAX_REQUEST_BYTES = 2 * 1024 * 1024;
    static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final String STATE = "REST API routes from web services, one HTTP method and path per question.";
    private static final String CRITERION_TRUE = "The segment names an operation the request performs, like `approve`"
            + " in POST /invoices/{id}/approve or `generateToken` in POST /generateToken.";
    private static final String CRITERION_FALSE = "The segment names a thing or collection the API exposes, like"
            + " `invoices` in GET /invoices or `profile` in GET /users/{id}/profile.";

    private final Supplier<String> apiKey;
    private final AgentJsonParser parser;
    private final URI endpoint;
    private final Duration timeout;
    private volatile HttpClient client;

    public JevActionJudge(Supplier<String> apiKey, AgentJsonParser parser) {
        this(apiKey, parser, ENDPOINT, TIMEOUT);
    }

    JevActionJudge(Supplier<String> apiKey, AgentJsonParser parser, URI endpoint, Duration timeout) {
        this.apiKey = Objects.requireNonNull(apiKey, "apiKey");
        this.parser = Objects.requireNonNull(parser, "parser");
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    @Override
    public String name() {
        return "TypeSafe Jev";
    }

    @Override
    public Map<String, Double> judge(List<Question> questions) throws RestApiRemoteJudgmentException {
        if (questions.isEmpty()) {
            return Map.of();
        }
        String key = apiKey.get();
        if (key == null || key.isBlank()) {
            throw new RestApiRemoteJudgmentException("no API key is configured");
        }
        byte[] body = requestJson(questions).getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_REQUEST_BYTES) {
            throw new RestApiRemoteJudgmentException(
                    "the request would exceed " + (MAX_REQUEST_BYTES / (1024 * 1024)) + " MiB");
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + key.strip())
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<String> response;
        try {
            response = client().send(request, BoundedBodyReader.strictBodyHandler(MAX_RESPONSE_BYTES));
        } catch (HttpTimeoutException e) {
            throw new RestApiRemoteJudgmentException("the request timed out");
        } catch (IOException e) {
            throw new RestApiRemoteJudgmentException(
                    "the request failed (" + e.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RestApiRemoteJudgmentException("the request was interrupted");
        }
        if (response.statusCode() != 200) {
            throw new RestApiRemoteJudgmentException("the service answered HTTP " + response.statusCode());
        }
        return answers(response.body());
    }

    private HttpClient client() {
        HttpClient current = client;
        if (current == null) {
            current = BootUiHttpClients.newBuilder()
                    .connectTimeout(timeout)
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            client = current;
        }
        return current;
    }

    Map<String, Double> answers(String json) throws RestApiRemoteJudgmentException {
        AgentJson root;
        try {
            root = parser.parseLine(json);
        } catch (RuntimeException e) {
            throw new RestApiRemoteJudgmentException("the response was not valid JSON");
        }
        AgentJson answers = root == null || !root.isObject() ? null : root.get("answers");
        if (answers == null || !answers.isObject()) {
            throw new RestApiRemoteJudgmentException("the response held no answers");
        }
        Map<String, Double> result = new HashMap<>();
        for (Map.Entry<String, AgentJson> entry : answers.properties()) {
            AgentJson answer = entry.getValue();
            AgentJson probability = answer == null || !answer.isObject() ? null : answer.get("noul");
            if (probability == null || probability.isNull() || probability.isObject() || probability.isArray()) {
                continue;
            }
            try {
                double value = Double.parseDouble(probability.asString());
                if (value >= 0.0 && value <= 1.0) {
                    result.put(entry.getKey(), value);
                }
            } catch (RuntimeException ignored) {
                // A malformed answer is judged locally.
            }
        }
        return result;
    }

    static String requestJson(List<Question> questions) {
        StringBuilder json = new StringBuilder(256 + questions.size() * 600);
        json.append("{\"model\":");
        string(json, MODEL);
        json.append(",\"state\":");
        string(json, STATE);
        json.append(",\"questions\":{");
        boolean first = true;
        for (Question question : questions) {
            if (!first) {
                json.append(',');
            }
            first = false;
            string(json, question.id());
            json.append(":{\"type\":\"noul\",\"instructions\":");
            string(
                    json,
                    "In the REST route `" + question.method() + " " + question.route() + "`, does the path segment `"
                            + question.segment() + "` name an action rather than a resource?");
            json.append(",\"criteria\":{\"true\":");
            string(json, CRITERION_TRUE);
            json.append(",\"false\":");
            string(json, CRITERION_FALSE);
            json.append("}}");
        }
        json.append("}}");
        return json.toString();
    }

    private static void string(StringBuilder json, String value) {
        json.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (ch < 0x20 || ch == 0x2028 || ch == 0x2029) {
                        json.append(String.format("\\u%04x", (int) ch));
                    } else {
                        json.append(ch);
                    }
                }
            }
        }
        json.append('"');
    }
}
