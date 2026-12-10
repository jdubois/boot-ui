package io.github.jdubois.bootui.engine.javaagent;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The adapters' and recorders' hooks into the BootUI agent's request value holder ({@code docs/PLAN-v2.md} §5.16,
 * M5-6b): where an adapter pushes the current request's query, path, and form parameter values ({@link #begin}) and
 * removes them where the response really completes ({@link #end}), and where an engine-side sink (an SQL statement, a
 * REST client URL) checks its text against them on the thread that issued it ({@link #match}).
 *
 * <p>Opt-in (D37): nothing is parsed or pushed unless {@code bootui.agent.security-sinks.request-values} is on
 * ({@link #configure}) and the bridge reports the {@code security-sinks} sensor installed and enabled for an armed
 * claim ({@link #active()}). The values go to the bridge and nowhere else: this class keeps none, logs none, and
 * returns none; {@link #match} answers with parameter indices, names, and span offsets only, and its callers redact
 * the matched spans before building anything. Each call is one method handle bound once to the bridge on the bootstrap
 * class path; without the agent, or with one predating the holder, every call does nothing. Never throws.
 */
public final class AgentRequestValues {

    /** The bridge's holder. */
    static final String REQUEST_VALUES_CLASS = "io.github.jdubois.bootui.agent.bridge.RequestValues";

    /** Sink kinds ({@code RequestValues.SINK_*}). */
    public static final int SINK_SQL = 1;

    public static final int SINK_COMMAND = 2;
    public static final int SINK_FILE = 3;
    public static final int SINK_URL = 4;
    public static final int SINK_EXPRESSION = 12;
    public static final int SINK_TEMPLATE = 13;
    public static final int SINK_JNDI = 14;

    /** {@link #match}'s {@code spans} layout ({@code RequestValues.S_*}). */
    public static final int S_COUNT = 0;

    public static final int S_FLAGS = 1;
    public static final int S_FIRST = 2;
    public static final int MAX_SPANS = 8;
    public static final int SPANS_LENGTH = S_FIRST + 3 * MAX_SPANS;
    public static final int MAX_VALUES = 32;

    /** {@link #match}'s flags ({@code RequestValues.F_*}). */
    public static final int F_PARTIAL = 1;

    public static final int F_OVERFLOW = 2;
    public static final int F_STOPPED = 4;
    public static final int F_REPEATED = 8;
    public static final int F_BUSY = 16;
    public static final int F_SEEN = 32;
    public static final int F_ASSESSMENT = 64;

    /** Name-value pairs an adapter passes per request at most: the bridge keeps at most 32 and counts the rest. */
    public static final int MAX_PAIRS = 64;

    /**
     * The header an external DAST tool or BootUI's active pentest supervisor tags its requests with
     * ({@code docs/features/java-agent.md}): such a request's values are held from one character, so its short probes
     * are checked too. Only whether it is present and not blank is read; its value is never kept.
     */
    public static final String ASSESSMENT_HEADER = "X-BootUI-Assessment-Id";

    /** The raw query string characters an adapter parses at most. */
    public static final int MAX_QUERY = 8 * 1024;

    private static final java.util.concurrent.atomic.LongAdder ADAPTER_SKIPPED =
            new java.util.concurrent.atomic.LongAdder();

    /** Adapter-side input truncations (> {@value #MAX_QUERY} chars or > {@value #MAX_PAIRS} pairs) since JVM start. */
    public static long adapterSkipped() {
        return ADAPTER_SKIPPED.sum();
    }

    /** Counts an inbound request skipped by adaptive sampling while {@link #active()} was on. */
    public static void recordUnsampledRequest() {
        if (active()) {
            ADAPTER_SKIPPED.increment();
        }
    }

    private static volatile boolean enabled;
    private static volatile Handles handles = Handles.locate();

    private AgentRequestValues() {}

    /** Sets {@code bootui.agent.security-sinks.request-values}. */
    public static void configure(boolean on) {
        enabled = on;
    }

    /** Whether {@code bootui.agent.security-sinks.request-values} is on: a static read. */
    public static boolean enabled() {
        return enabled;
    }

    /**
     * Whether an adapter should parse and push the current request's values: the setting is on, and the bridge's holder
     * is active (the {@code security-sinks} sensor installed and enabled for an armed claim). Two volatile reads and one
     * method handle call. Never throws.
     */
    public static boolean active() {
        if (!enabled) {
            return false;
        }
        MethodHandle active = handles.active;
        if (active == null) {
            return false;
        }
        try {
            return (boolean) active.invokeExact();
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Pushes {@code values}' pairs for the request {@code requestId}; see {@link #begin(String, Values, Map, String[])}. */
    public static boolean begin(String requestId, Values values) {
        return begin(requestId, values, null, null);
    }

    /**
     * Pushes {@code values}' pairs for the request {@code requestId}, and {@code late}, a map whose values under
     * {@code lateKeys} that are maps of names to values the bridge reads at the request's first check (WebFlux's path
     * variables, set after this push). Does nothing unless {@link #active()}. Returns whether the holder now holds an
     * entry for the request, which {@link #end} must then remove. Never throws.
     */
    public static boolean begin(String requestId, Values values, Map<?, ?> late, String[] lateKeys) {
        MethodHandle begin = handles.begin;
        if (begin == null || requestId == null || values == null || !active()) {
            return false;
        }
        try {
            int held = (int)
                    begin.invokeExact(requestId, values.names(), values.values(), late, lateKeys, values.assessment);
            return held >= 0;
        } catch (Throwable ex) {
            // The agent never fails a request.
            return false;
        }
    }

    /** The request {@code requestId} completed: the bridge forgets its values. Cheap when it holds none. Never throws. */
    public static void end(String requestId) {
        MethodHandle end = handles.end;
        if (end == null || requestId == null) {
            return;
        }
        try {
            end.invokeExact(requestId);
        } catch (Throwable ex) {
            // The agent never fails a request.
        }
    }

    /**
     * Checks {@code text}, a sink of kind {@code kind}, against the calling thread's request's values: the matched
     * indices' bitmask, the spans and flags in {@code spans} ({@link #SPANS_LENGTH} long), and the matched indices' names
     * in {@code names} ({@link #MAX_VALUES} long). 0 without the agent, when the setting is off, or when nothing matched.
     * Never a value. Never throws.
     */
    public static int match(String text, int kind, int[] spans, String[] names) {
        if (!enabled) {
            return 0;
        }
        MethodHandle match = handles.match;
        if (match == null || text == null) {
            return 0;
        }
        try {
            return (int) match.invokeExact(text, kind, spans, names);
        } catch (Throwable ex) {
            return 0;
        }
    }

    /** Record flags of a match ({@code RequestValues.POSITION_*}, {@code FLAG_NUMERIC}). */
    public static final int POSITION_IN_LITERAL = 1;

    public static final int POSITION_OUTSIDE_LITERAL = 2;
    public static final int POSITION_UNKNOWN = 3;
    public static final int FLAG_NUMERIC = 4;

    /** The value crossed a literal's or a comment's bounds, as a quote it closed: shown from one request. */
    public static final int FLAG_CROSSES_LITERAL = 8;

    /** The value sat inside an unquoted literal (a number, true, or false): never a fact on its own. */
    public static final int FLAG_BARE_LITERAL = 16;

    /** The value came from an assessment request, a scanner's probe: never a fact on its own. */
    public static final int FLAG_ASSESSMENT = 32;

    /**
     * Publishes an engine-side sink's match of the calling thread's request's value named {@code name}: the sink's
     * {@code kind}, its {@code target} already redacted and normalized ({@code null} to keep none), {@code flags},
     * {@code rawHash} and {@code redactedHash}, keyed hashes of the raw text and of the redacted text before any masking
     * or normalization, and the code-paths {@code stamp}. Never a value. Never throws.
     */
    public static void publish(
            int kind, String name, int flags, String target, long rawHash, long redactedHash, long stamp) {
        MethodHandle publish = handles.publish;
        if (publish == null || name == null) {
            return;
        }
        try {
            publish.invokeExact(kind, name, flags, target, rawHash, redactedHash, stamp);
        } catch (Throwable ex) {
            // The agent never fails a request.
        }
    }

    /** The holder's counters, never a value or a name; empty without the agent. Never throws. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> status() {
        MethodHandle status = handles.status;
        if (status == null) {
            return Map.of();
        }
        try {
            Object value = status.invoke();
            return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
        } catch (Throwable ex) {
            return Map.of();
        }
    }

    /** Whether the hooks reach a bridge carrying the holder. */
    public static boolean bound() {
        return handles.begin != null;
    }

    /** Tests only: binds the hooks to {@code requestValues}, a {@code RequestValues} class, or unbinds them. */
    static void bind(Class<?> requestValues) {
        handles = requestValues == null ? Handles.NONE : Handles.bind(requestValues);
    }

    /** Tests only: binds the hooks to the bootstrap class path's bridge again. */
    static void rebind() {
        handles = Handles.locate();
    }

    /**
     * One request's parameter names and values, as an adapter collects them, at most {@value #MAX_PAIRS} pairs. Held only
     * on the adapter's stack until {@link #begin} hands them to the bridge; no {@code toString}, by design.
     */
    public static final class Values {

        private final List<String> names = new ArrayList<>();
        private final List<String> values = new ArrayList<>();
        private boolean assessment;

        private static final java.util.Set<String> IGNORED_HEADERS = java.util.Set.of(
                "accept",
                "accept-charset",
                "accept-encoding",
                "accept-language",
                "cache-control",
                "connection",
                "content-encoding",
                "content-length",
                "content-type",
                "date",
                "dnt",
                "expect",
                "forwarded",
                "host",
                "if-match",
                "if-modified-since",
                "if-none-match",
                "if-range",
                "if-unmodified-since",
                "origin",
                "pragma",
                "priority",
                "range",
                "referer",
                "te",
                "trailer",
                "transfer-encoding",
                "upgrade",
                "upgrade-insecure-requests",
                "user-agent",
                "via",
                "x-forwarded-for",
                "x-forwarded-host",
                "x-forwarded-port",
                "x-forwarded-prefix",
                "x-forwarded-proto",
                "x-real-ip",
                "x-request-id",
                "b3",
                "traceparent",
                "tracestate");

        /**
         * Adds a value under {@code name}, which may be {@code null}; ignores entries past {@value #MAX_PAIRS} pairs.
         * Exact credential names are filtered in {@code RequestValues}; broader {@code SensitiveNames} filtering applies
         * at header and structured-body ingestion boundaries so query/path names like {@code keyword}, {@code author},
         * or {@code sortKey} remain eligible for sink matching.
         */
        public Values add(String name, String value) {
            if (value == null || isExactCredentialName(name)) {
                return this;
            }
            if (values.size() >= MAX_PAIRS) {
                ADAPTER_SKIPPED.increment();
                return this;
            }
            names.add(name);
            values.add(value);
            return this;
        }

        private static boolean isExactCredentialName(String name) {
            if (name == null || name.isEmpty()) {
                return false;
            }
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            return lower.equals("password")
                    || lower.equals("passwd")
                    || lower.equals("secret")
                    || lower.equals("token")
                    || lower.equals("apikey")
                    || lower.equals("api-key")
                    || lower.equals("api_key")
                    || lower.equals("authorization")
                    || lower.equals("proxy-authorization")
                    || lower.equals("cookie");
        }

        /**
         * Adds non-sensitive custom request headers (as {@code header:<name>}), excluding standard HTTP/browser/proxy/
         * tracing headers, BootUI internal headers, and any header flagged by {@code SensitiveNames}.
         */
        public Values addSafeCustomHeaders(Map<String, ? extends List<String>> headers) {
            if (headers == null) {
                return this;
            }
            for (Map.Entry<String, ? extends List<String>> entry : headers.entrySet()) {
                String headerName = entry.getKey();
                if (!isSafeCustomHeader(headerName)) {
                    continue;
                }
                List<String> list = entry.getValue();
                if (list != null) {
                    for (String val : list) {
                        add("header:" + headerName, val);
                    }
                }
            }
            return this;
        }

        public static boolean isSafeCustomHeader(String headerName) {
            if (headerName == null || headerName.isBlank() || headerName.length() > 48) {
                return false;
            }
            String lower = headerName.toLowerCase(java.util.Locale.ROOT);
            if (IGNORED_HEADERS.contains(lower)
                    || lower.startsWith("sec-")
                    || lower.startsWith("x-bootui-")
                    || lower.startsWith("mcp-")
                    || io.github.jdubois.bootui.engine.support.SensitiveNames.isSensitive(headerName)) {
                return false;
            }
            return true;
        }

        /**
         * Extracts string leaves from an already-bound structured body ({@code String} JSON, {@code Map}, {@code
         * Iterable}, or Java {@code Record}) up to depth 3 without consuming any request stream.
         */
        public Values addStructuredObject(String prefix, Object body) {
            return addStructuredObject(prefix, body, 0);
        }

        private Values addStructuredObject(String prefix, Object body, int depth) {
            if (body == null) {
                return this;
            }
            if (depth > 3 || values.size() >= MAX_PAIRS) {
                ADAPTER_SKIPPED.increment();
                return this;
            }
            if (body instanceof String text) {
                String trimmed = text.trim();
                if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    return addJsonBody(trimmed);
                }
                return add(prefix == null ? "body" : prefix, text);
            }
            if (body instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (values.size() >= MAX_PAIRS) {
                        ADAPTER_SKIPPED.increment();
                        break;
                    }
                    if (entry.getKey() instanceof String key && !key.isBlank()) {
                        if (io.github.jdubois.bootui.engine.support.SensitiveNames.isSensitive(key)) {
                            continue;
                        }
                        String nextPrefix = prefix == null ? "json:" + key : prefix + "." + key;
                        addStructuredObject(nextPrefix, entry.getValue(), depth + 1);
                    }
                }
                return this;
            }
            if (body instanceof Iterable<?> iterable) {
                int idx = 0;
                for (Object item : iterable) {
                    if (idx >= 8 || values.size() >= MAX_PAIRS) {
                        ADAPTER_SKIPPED.increment();
                        break;
                    }
                    addStructuredObject((prefix == null ? "json" : prefix) + "[" + idx + "]", item, depth + 1);
                    idx++;
                }
                return this;
            }
            Class<?> type = body.getClass();
            if (type.isRecord()) {
                for (java.lang.reflect.RecordComponent component : type.getRecordComponents()) {
                    if (values.size() >= MAX_PAIRS) {
                        ADAPTER_SKIPPED.increment();
                        break;
                    }
                    String field = component.getName();
                    if (io.github.jdubois.bootui.engine.support.SensitiveNames.isSensitive(field)) {
                        continue;
                    }
                    try {
                        java.lang.reflect.Method accessor = component.getAccessor();
                        if (java.lang.reflect.Modifier.isPublic(type.getModifiers())) {
                            Object fieldVal = accessor.invoke(body);
                            String nextPrefix = prefix == null ? "json:" + field : prefix + "." + field;
                            addStructuredObject(nextPrefix, fieldVal, depth + 1);
                        }
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Best-effort read of public record components only.
                    }
                }
            }
            return this;
        }

        /**
         * Bounded, dependency-free scan of `"key": "value"` pairs in a JSON string (at most {@value #MAX_QUERY}
         * characters), skipping sensitive keys.
         */
        public Values addJsonBody(String rawJson) {
            if (rawJson == null || rawJson.isEmpty()) {
                return this;
            }
            if (rawJson.length() > MAX_QUERY) {
                ADAPTER_SKIPPED.increment();
            }
            String json = rawJson.length() > MAX_QUERY ? rawJson.substring(0, MAX_QUERY) : rawJson;
            int i = 0;
            int n = json.length();
            while (i < n && values.size() < MAX_PAIRS) {
                int q1 = nextUnescapedQuote(json, i);
                if (q1 < 0) {
                    break;
                }
                int q2 = nextUnescapedQuote(json, q1 + 1);
                if (q2 < 0) {
                    break;
                }
                String token = unescapeJson(json.substring(q1 + 1, q2));
                int cursor = skipJsonWhitespace(json, q2 + 1);
                if (cursor < n && json.charAt(cursor) == ':') {
                    int valStart = skipJsonWhitespace(json, cursor + 1);
                    boolean sensitiveKey = token == null
                            || token.isEmpty()
                            || io.github.jdubois.bootui.engine.support.SensitiveNames.isSensitive(token);
                    if (valStart < n && json.charAt(valStart) == '"') {
                        int valEnd = nextUnescapedQuote(json, valStart + 1);
                        if (valEnd < 0) {
                            break;
                        }
                        if (!sensitiveKey) {
                            String strVal = unescapeJson(json.substring(valStart + 1, valEnd));
                            add("json:" + token, strVal);
                        }
                        i = valEnd + 1;
                        continue;
                    }
                    if (sensitiveKey
                            && valStart < n
                            && (json.charAt(valStart) == '{' || json.charAt(valStart) == '[')) {
                        int subtreeEnd = skipBalancedJsonContainer(json, valStart);
                        if (subtreeEnd < 0) {
                            break;
                        }
                        i = subtreeEnd;
                        continue;
                    }
                }
                i = q2 + 1;
            }
            return this;
        }

        private static int skipBalancedJsonContainer(String s, int openIdx) {
            int depth = 0;
            for (int i = openIdx; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"') {
                    int endQuote = nextUnescapedQuote(s, i + 1);
                    if (endQuote < 0) {
                        return -1;
                    }
                    i = endQuote;
                } else if (c == '{' || c == '[') {
                    depth++;
                } else if (c == '}' || c == ']') {
                    depth--;
                    if (depth == 0) {
                        return i + 1;
                    }
                }
            }
            return -1;
        }

        private static int skipJsonWhitespace(String s, int idx) {
            while (idx < s.length()) {
                char c = s.charAt(idx);
                if (c != ' ' && c != '\t' && c != '\r' && c != '\n') {
                    break;
                }
                idx++;
            }
            return idx;
        }

        private static int nextUnescapedQuote(String s, int from) {
            for (int i = from; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    return i;
                }
            }
            return -1;
        }

        private static String unescapeJson(String s) {
            if (s.indexOf('\\') < 0) {
                return s;
            }
            StringBuilder out = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    char next = s.charAt(++i);
                    switch (next) {
                        case '"', '\\', '/' -> out.append(next);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (i + 4 < s.length()) {
                                int hex = parseHex4(s, i + 1);
                                if (hex >= 0) {
                                    out.append((char) hex);
                                    i += 4;
                                    break;
                                }
                            }
                            out.append("\\u");
                        }
                        default -> out.append(next);
                    }
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }

        private static int parseHex4(String s, int offset) {
            int value = 0;
            for (int k = 0; k < 4; k++) {
                int digit = Character.digit(s.charAt(offset + k), 16);
                if (digit < 0) {
                    return -1;
                }
                value = (value << 4) | digit;
            }
            return value;
        }

        /** Adds every value of a multi-valued map's entries. */
        public Values addAll(Map<String, ? extends List<String>> parameters) {
            if (parameters != null) {
                for (Map.Entry<String, ? extends List<String>> entry : parameters.entrySet()) {
                    List<String> list = entry.getValue();
                    if (list != null) {
                        for (String value : list) {
                            add(entry.getKey(), value);
                        }
                    }
                }
            }
            return this;
        }

        /** Adds every value of a single-valued map's entries, such as path variables. */
        public Values addSingle(Map<?, ?> parameters) {
            if (parameters != null) {
                for (Map.Entry<?, ?> entry : parameters.entrySet()) {
                    if (entry.getKey() instanceof String name && entry.getValue() instanceof String value) {
                        add(name, value);
                    }
                }
            }
            return this;
        }

        /**
         * Adds the values of a raw query string, decoded as {@code application/x-www-form-urlencoded} in UTF-8, BootUI's
         * own parse, which never touches the request's body: at most {@value #MAX_QUERY} characters are read, and a pair
         * that does not decode is skipped.
         */
        public Values addQuery(String rawQuery) {
            if (rawQuery == null || rawQuery.isEmpty()) {
                return this;
            }
            if (rawQuery.length() > MAX_QUERY) {
                ADAPTER_SKIPPED.increment();
            }
            String query = rawQuery.length() > MAX_QUERY ? rawQuery.substring(0, MAX_QUERY) : rawQuery;
            int start = 0;
            while (start <= query.length() && values.size() < MAX_PAIRS) {
                int amp = query.indexOf('&', start);
                int stop = amp < 0 ? query.length() : amp;
                if (stop > start) {
                    int equals = query.indexOf('=', start);
                    if (equals >= start && equals < stop) {
                        String name = decode(query.substring(start, equals));
                        String value = decode(query.substring(equals + 1, stop));
                        if (value != null) {
                            add(name, value);
                        }
                    }
                }
                if (amp < 0) {
                    break;
                }
                start = amp + 1;
            }
            return this;
        }

        /** Adds every non-sensitive value of a servlet request's parameter map, whose form values a body carried. */
        public Values addForm(Map<String, String[]> parameters) {
            if (parameters != null) {
                for (Map.Entry<String, String[]> entry : parameters.entrySet()) {
                    String key = entry.getKey();
                    if (key != null && io.github.jdubois.bootui.engine.support.SensitiveNames.isSensitive(key)) {
                        continue;
                    }
                    String[] array = entry.getValue();
                    if (array != null) {
                        for (String value : array) {
                            add(key, value);
                        }
                    }
                }
            }
            return this;
        }

        /**
         * Marks the request an assessment request when {@code header}, its {@link #ASSESSMENT_HEADER} value, is present
         * and not blank. The header's value is never kept.
         */
        public Values assessment(String header) {
            assessment |= header != null && !header.isBlank();
            return this;
        }

        /** Whether this request was tagged with a non-blank {@link #ASSESSMENT_HEADER}. */
        public boolean isAssessment() {
            return assessment;
        }

        /** Whether no value was added. */
        public boolean isEmpty() {
            return values.isEmpty();
        }

        /** How many values were added. */
        public int size() {
            return values.size();
        }

        String[] names() {
            return names.toArray(new String[0]);
        }

        String[] values() {
            return values.toArray(new String[0]);
        }

        private static String decode(String text) {
            try {
                return URLDecoder.decode(text, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
    }

    private record Handles(
            MethodHandle active,
            MethodHandle begin,
            MethodHandle end,
            MethodHandle match,
            MethodHandle status,
            MethodHandle publish) {

        static final Handles NONE = new Handles(null, null, null, null, null, null);

        static Handles locate() {
            try {
                AgentBridgeAccess access = AgentBridgeAccess.locate();
                if (!access.present() || !access.compatible()) {
                    return NONE;
                }
                return bind(Class.forName(REQUEST_VALUES_CLASS, false, null));
            } catch (Throwable ex) {
                return NONE;
            }
        }

        static Handles bind(Class<?> requestValues) {
            try {
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                return new Handles(
                        lookup.findStatic(requestValues, "active", MethodType.methodType(boolean.class)),
                        lookup.findStatic(
                                requestValues,
                                "begin",
                                MethodType.methodType(
                                        int.class,
                                        String.class,
                                        String[].class,
                                        String[].class,
                                        Map.class,
                                        String[].class,
                                        boolean.class)),
                        lookup.findStatic(requestValues, "end", MethodType.methodType(void.class, String.class)),
                        lookup.findStatic(
                                requestValues,
                                "match",
                                MethodType.methodType(int.class, String.class, int.class, int[].class, String[].class)),
                        lookup.findStatic(requestValues, "status", MethodType.methodType(Map.class)),
                        lookup.findStatic(
                                requestValues,
                                "sinkMatched",
                                MethodType.methodType(
                                        void.class,
                                        int.class,
                                        String.class,
                                        int.class,
                                        String.class,
                                        long.class,
                                        long.class,
                                        long.class)));
            } catch (Throwable ex) {
                return NONE;
            }
        }
    }
}
