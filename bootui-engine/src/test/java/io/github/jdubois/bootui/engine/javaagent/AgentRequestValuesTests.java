package io.github.jdubois.bootui.engine.javaagent;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.agent.bridge.AgentBridge;
import io.github.jdubois.bootui.agent.bridge.RequestValues;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The engine's hooks into the request value holder ({@code docs/PLAN-v2.md} §5.16, M5-6b), against the real bridge:
 * the opt-in setting and the bridge's gate, BootUI's own query decoding, and the holder's answers through the hooks.
 */
class AgentRequestValuesTests {

    private static final String REQUEST = "00000000000000ab";

    private final List<Object> keep = new ArrayList<>();

    @BeforeEach
    void install() {
        Bridges.reset();
        Bridges.StubAgent.install();
        AgentRequestValues.bind(RequestValues.class);
    }

    @AfterEach
    void reset() {
        AgentRequestValues.configure(false);
        AgentRequestValues.rebind();
        Bridges.reset();
    }

    @Test
    void withoutTheAgentOrTheSettingNothingIsPushedOrMatched() {
        AgentRequestValues.bind(null);
        AgentRequestValues.configure(true);
        assertThat(AgentRequestValues.active()).isFalse();
        AgentRequestValues.begin(REQUEST, new AgentRequestValues.Values().add("name", "alice"));
        assertThat(AgentRequestValues.match("alice", AgentRequestValues.SINK_SQL, null, null))
                .isZero();
        assertThat(AgentRequestValues.status()).isEmpty();

        AgentRequestValues.bind(RequestValues.class);
        claim();
        sensor(true);
        AgentRequestValues.configure(false);
        assertThat(AgentRequestValues.active()).as("the setting is off").isFalse();
        AgentRequestValues.begin(REQUEST, new AgentRequestValues.Values().add("name", "alice"));
        assertThat(AgentRequestValues.status().get("live")).isEqualTo(0);
    }

    @Test
    void theHolderAnswersThroughTheHooksWithNamesAndSpansOnly() {
        claim();
        sensor(true);
        AgentRequestValues.configure(true);
        assertThat(AgentRequestValues.active()).isTrue();

        AgentRequestValues.begin(REQUEST, new AgentRequestValues.Values().addQuery("name=al%69ce&x=1"));
        int[] spans = new int[AgentRequestValues.SPANS_LENGTH];
        String[] names = new String[AgentRequestValues.MAX_VALUES];
        assertThat(AgentRequestValues.match("where name = 'alice'", AgentRequestValues.SINK_SQL, spans, names))
                .isEqualTo(1);
        assertThat(names[0]).isEqualTo("name");
        assertThat(spans[AgentRequestValues.S_COUNT]).isEqualTo(1);
        assertThat(AgentRequestValues.status().get("valuesTooShort")).isEqualTo(1L);

        AgentRequestValues.end(REQUEST);
        assertThat(AgentRequestValues.status().get("live")).isEqualTo(0);
    }

    @Test
    void anAssessmentRequestPushesItsShortProbesAndAnUntaggedRequestDoesNot() {
        claim();
        sensor(true);
        AgentRequestValues.configure(true);
        int[] spans = new int[AgentRequestValues.SPANS_LENGTH];
        String[] names = new String[AgentRequestValues.MAX_VALUES];

        AgentRequestValues.begin(
                REQUEST, new AgentRequestValues.Values().assessment(" ").add("q", "bar"));
        assertThat(AgentRequestValues.match("where q = 'bar'", AgentRequestValues.SINK_SQL, spans, names))
                .as("a blank header is no assessment")
                .isZero();
        AgentRequestValues.end(REQUEST);

        AgentRequestValues.begin(
                REQUEST, new AgentRequestValues.Values().assessment("zap-1").add("q", "bar"));
        assertThat(AgentRequestValues.match("where q = 'bar'", AgentRequestValues.SINK_SQL, spans, names))
                .isEqualTo(1);
        assertThat(AgentRequestValues.status().get("assessmentRequests")).isEqualTo(1L);
        AgentRequestValues.end(REQUEST);
    }

    @Test
    void aServletParameterMapIsFlattened() {
        java.util.Map<String, String[]> form = new java.util.LinkedHashMap<>();
        form.put("q", new String[] {"bar'", null, "baz"});
        form.put("empty", null);
        AgentRequestValues.Values values =
                new AgentRequestValues.Values().addForm(form).addForm(null);

        assertThat(List.of(values.names())).containsExactly("q", "q");
        assertThat(List.of(values.values())).containsExactly("bar'", "baz");
    }

    @Test
    void queryStringsAreDecodedAsFormsAndBadPairsSkipped() {
        AgentRequestValues.Values values =
                new AgentRequestValues.Values().addQuery("a=hello+world&b=%E2%82%AC100&bad=%zz&flag&=anon&c=x%26y&&d=");

        assertThat(List.of(values.names())).containsExactly("a", "b", "", "c", "d");
        assertThat(List.of(values.values())).containsExactly("hello world", "€100", "anon", "x&y", "");
    }

    @Test
    void anAdapterPassesAtMostSixtyFourPairsAndReadsABoundedQuery() {
        StringBuilder query = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            query.append("p").append(i).append("=value").append(i).append('&');
        }
        assertThat(new AgentRequestValues.Values().addQuery(query.toString()).size())
                .isEqualTo(AgentRequestValues.MAX_PAIRS);
        String longQuery = "q=" + "x".repeat(AgentRequestValues.MAX_QUERY) + "&after=value";
        assertThat(List.of(new AgentRequestValues.Values().addQuery(longQuery).names()))
                .containsExactly("q");
    }

    @Test
    void mapsOfParametersAreFlattened() {
        Map<String, List<String>> query = new LinkedHashMap<>();
        query.put("tag", List.of("red", "blue"));
        Map<Object, Object> path = new LinkedHashMap<>();
        path.put("id", "1234");
        path.put(7, "ignored");
        AgentRequestValues.Values values = new AgentRequestValues.Values()
                .addAll(query)
                .addSingle(path)
                .addAll(null)
                .addSingle(null);

        assertThat(List.of(values.names())).containsExactly("tag", "tag", "id");
        assertThat(List.of(values.values())).containsExactly("red", "blue", "1234");
    }

    public record SearchPayload(String filter, String apiSecret) {}

    @Test
    void structuredBodiesCustomHeadersAndCrossPlatformFilePathsPreserveRedactionAndFilterSecrets() {
        AgentRequestValues.Values values = new AgentRequestValues.Values()
                .add("password", "hunter2-secret")
                .addSafeCustomHeaders(Map.of(
                        "Authorization", List.of("Bearer secret-jwt"),
                        "Cookie", List.of("JSESSIONID=secret"),
                        "X-BootUI-Attack-Auth-Token", List.of("ticket-1234"),
                        "Host", List.of("localhost:8080"),
                        "X-Tenant-Filter", List.of("acme-corp")))
                .addStructuredObject(null, new SearchPayload("orders/../../etc/passwd", "top-secret-token"))
                .addJsonBody("{\"expression\":\"T(Runtime).getRuntime()\",\"clientSecret\":\"dont-keep\"}");

        assertThat(List.of(values.names()))
                .containsExactly("header:X-Tenant-Filter", "json:filter", "json:expression")
                .doesNotContain("password", "header:Authorization", "json:apiSecret", "json:clientSecret");
        assertThat(List.of(values.values())).doesNotContain("hunter2-secret", "Bearer secret-jwt", "top-secret-token");

        claim();
        sensor(true);
        AgentRequestValues.configure(true);
        AgentRequestValues.begin(REQUEST, values);

        int[] spans = new int[AgentRequestValues.SPANS_LENGTH];
        String[] names = new String[AgentRequestValues.MAX_VALUES];
        // Cross-platform separator normalization matches '/' against '\\' in SINK_FILE with identical span length.
        int fileMask = AgentRequestValues.match(
                "C:\\var\\data\\orders\\..\\..\\etc\\passwd", AgentRequestValues.SINK_FILE, spans, names);
        assertThat(fileMask).isPositive();
        assertThat(names[1]).isEqualTo("json:filter");
        assertThat(RequestInputSinks.redact("C:\\var\\data\\orders\\..\\..\\etc\\passwd", spans, names))
                .isEqualTo("C:\\var\\data\\{json:filter}");

        int exprMask = AgentRequestValues.match(
                "eval: T(Runtime).getRuntime()", AgentRequestValues.SINK_EXPRESSION, spans, names);
        assertThat(exprMask).isPositive();
        assertThat(names[2]).isEqualTo("json:expression");
        AgentRequestValues.end(REQUEST);
    }

    private void claim() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("application", "shop");
        request.put("mode", "dev");
        request.put("packages", List.of("com.example"));
        request.put("sensors", List.of("executors"));
        Supplier<Object> capture = () -> new Object[] {REQUEST, null};
        Function<Object, AutoCloseable> reopen = snapshot -> null;
        keep.add(capture);
        keep.add(reopen);
        assertThat(AgentBridge.claim(request, capture, reopen).get("status")).isEqualTo("armed");
    }

    private static void sensor(boolean on) {
        try {
            Method sensor = RequestValues.class.getDeclaredMethod("sensor", boolean.class, long.class);
            sensor.setAccessible(true);
            Object claim = AgentBridge.status().get("claim");
            sensor.invoke(null, on, (Long) ((Map<?, ?>) claim).get("generation"));
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
