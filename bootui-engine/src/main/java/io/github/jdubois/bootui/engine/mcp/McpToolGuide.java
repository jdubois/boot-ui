package io.github.jdubois.bootui.engine.mcp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a caller needs to call a tool right the first time ({@code docs/PLAN-v2.md} M4-21): one example of its
 * arguments, where an {@code id} comes from, and the words a {@code query} understands. Agents in the benchmark spent
 * almost half their calls on {@code --help}, mostly to learn these three things, so they are written once here and
 * projected into the CLI's help, the MCP descriptions, and the missing-argument errors.
 *
 * <p>Values in angle brackets, such as {@code <id>}, are placeholders for an opaque value another tool returns; every
 * other value is one a caller would plausibly type.
 */
public final class McpToolGuide {

    /**
     * Where a tool's {@code id} comes from.
     *
     * @param noun what the id is, such as {@code an observation id}
     * @param fromTools the tools whose answers carry it, empty when the caller names it
     */
    public record IdSource(String noun, List<String> fromTools) {

        public IdSource {
            fromTools = List.copyOf(fromTools);
        }

        /** The id described for an MCP client: {@code an observation id from get_runtime_insights}. */
        public String describe() {
            return fromTools.isEmpty() ? noun : noun + " from " + String.join(" or ", fromTools);
        }
    }

    private static final Map<String, Map<String, Object>> EXAMPLES = Map.ofEntries(
            Map.entry("get_live_activity", args("query", "SQL", "limit", 20)),
            Map.entry("get_sql_traces", args("query", "orders")),
            Map.entry("get_rest_client_traces", args("query", "503")),
            Map.entry("get_startup_timeline", args("limit", 10)),
            Map.entry("get_log_tail", args("query", "WARN")),
            Map.entry("get_vulnerabilities_report", args("query", "org.slf4j:slf4j-api")),
            Map.entry("get_agent_status", args("query", "executors")),
            Map.entry("enable_agent_sensor", args("id", "security-sinks")),
            Map.entry("disable_agent_sensor", args("id", "security-sinks")),
            Map.entry("get_security_logs", args("limit", 20)),
            Map.entry("get_traces", args("limit", 20)),
            Map.entry("get_http_exchanges", args("limit", 20)),
            Map.entry("get_http_routes", args("limit", 5)),
            Map.entry("get_runtime_insights", args("query", "security")),
            Map.entry("get_config", args("query", "java.version")),
            Map.entry("get_beans", args("query", "dataSource")),
            Map.entry("get_mappings", args("query", "/api")),
            Map.entry("get_loggers", args("query", "org.hibernate.SQL")),
            Map.entry("get_conditions", args("query", "DataSource")),
            Map.entry("get_metrics", args("query", "jvm.memory")),
            Map.entry("get_threads", args("query", "http", "limit", 10)),
            Map.entry("get_thread_snapshots", args("limit", 5)),
            Map.entry("get_thread_analysis", args("id", "<id>")),
            Map.entry("get_thread_detail", args("id", "<id>")),
            Map.entry("get_thread_observation", args("id", "<id>")),
            Map.entry("cancel_thread_observation", args("id", "<id>")),
            Map.entry(
                    "get_jvm_tuning_advisor",
                    args("query", "jdk:25 vendor:temurin cores:4 memory:2048 objective:latency slo:25")),
            Map.entry("get_code_inventory", args("query", "changed")),
            Map.entry("get_code_paths", args("query", "GET /orders")),
            Map.entry("compare_code_paths", args("query", "GET /orders")),
            Map.entry("get_resource_profile", args("query", "GET /orders")),
            Map.entry("get_side_effects", args("query", "processes", "limit", 20)),
            Map.entry("get_request_profile", args("id", "<id>")),
            Map.entry("get_runtime_insight", args("id", "<id>")),
            Map.entry("get_runtime_impact", args("id", "OrderService#total")),
            Map.entry("get_runtime_run_comparison", args("id", "previous")),
            Map.entry("get_exception_detail", args("id", "<id>")),
            Map.entry("start_method_probe", args("id", "com.example.OrderService#total")),
            Map.entry("get_method_probe", args("id", "<id>")),
            Map.entry("pentest_retest", args("id", "<id>")),
            Map.entry("get_pentest_surface", args("query", "/api", "limit", 20)),
            Map.entry("pentest_bola_scan", args("limit", 25)),
            Map.entry("pentest_probe", args("limit", 25)),
            Map.entry("get_architecture_rule_violations", ruleViolations()),
            Map.entry("get_spring_rule_violations", ruleViolations()),
            Map.entry("get_hibernate_rule_violations", ruleViolations()),
            Map.entry("get_memory_rule_violations", ruleViolations()),
            Map.entry("get_build_advisor_rule_violations", ruleViolations()),
            Map.entry("get_rest_api_rule_violations", ruleViolations()),
            Map.entry("get_security_rule_violations", ruleViolations()),
            Map.entry("get_database_advisor_rule_violations", ruleViolations()));

    private static final Map<String, IdSource> ID_SOURCES = Map.ofEntries(
            Map.entry(
                    "get_thread_analysis",
                    new IdSource(
                            "a retained capture id (omit for latest)",
                            List.of("capture_thread_snapshot", "get_thread_snapshots"))),
            Map.entry(
                    "get_thread_detail",
                    new IdSource(
                            "a root observationId, blockedObservationIds entry, cycle participantId, or unresolved waiterId/ownerId",
                            List.of("get_thread_analysis"))),
            Map.entry(
                    "get_thread_observation",
                    new IdSource("a finite observation id (omit for latest)", List.of("start_thread_observation"))),
            Map.entry(
                    "cancel_thread_observation",
                    new IdSource("a finite observation id", List.of("start_thread_observation"))),
            Map.entry(
                    "get_request_profile",
                    new IdSource(
                            "a profileable request or execution id (an entry id or an observation's exemplarRequestId)",
                            List.of("get_live_activity", "get_runtime_insights"))),
            Map.entry("get_runtime_insight", new IdSource("an observation id", List.of("get_runtime_insights"))),
            Map.entry(
                    "get_runtime_impact",
                    new IdSource(
                            "a route, bean, class, Class#method or a bare method name, repository, table, cache, host, or"
                                    + " event type",
                            List.of())),
            Map.entry(
                    "get_runtime_run_comparison",
                    new IdSource("previous (the default), or a run id from the runs it answers with", List.of())),
            Map.entry(
                    "get_exception_detail",
                    new IdSource("an exception group id", List.of("get_exceptions", "get_live_activity"))),
            Map.entry(
                    "start_method_probe",
                    new IdSource("an application method (binary.Class#name)", List.of("get_code_paths"))),
            Map.entry("get_method_probe", new IdSource("a probe id", List.of("start_method_probe"))),
            Map.entry(
                    "pentest_retest",
                    new IdSource(
                            "a verified finding id (omit to retest all retained findings)",
                            List.of("get_pentest_findings", "pentest_probe"))),
            Map.entry(
                    "enable_agent_sensor",
                    new IdSource(
                            "a switchable Java agent sensor id (threads, files, environment, thread-activity, "
                                    + "thread-locals, or security-sinks)",
                            List.of())),
            Map.entry(
                    "disable_agent_sensor",
                    new IdSource(
                            "a switchable Java agent sensor id (threads, files, environment, thread-activity, "
                                    + "thread-locals, or security-sinks)",
                            List.of())),
            Map.entry("get_architecture_rule_violations", ruleSource("get_architecture_report")),
            Map.entry("get_spring_rule_violations", ruleSource("get_spring_report")),
            Map.entry("get_hibernate_rule_violations", ruleSource("get_hibernate_report")),
            Map.entry("get_memory_rule_violations", ruleSource("get_memory_report")),
            Map.entry("get_build_advisor_rule_violations", ruleSource("get_build_advisor_report")),
            Map.entry("get_rest_api_rule_violations", ruleSource("get_rest_api_report")),
            Map.entry("get_security_rule_violations", ruleSource("get_security_report")),
            Map.entry("get_database_advisor_rule_violations", ruleSource("get_database_advisor_report")));

    private static final Map<String, String> QUERY_WORDS = Map.ofEntries(
            Map.entry(
                    "get_live_activity",
                    "an entry type (SQL, EXCEPTION, REST_CLIENT, ...), a severity (SLOW, WARN, ERROR), or text in the"
                            + " summary, detail, path, or method, optionally combined with namespace:<value>,"
                            + " application:<value>, run:<value>, instance:<value>, or route:<value>"),
            Map.entry("get_agent_status", "a sensor id, such as executors, for available hooks and self-test steps"),
            Map.entry(
                    "get_sql_traces",
                    "text in the SQL, category, call site, or error, or a request, trace, or execution id"),
            Map.entry(
                    "get_rest_client_traces",
                    "a method, URI, host, path, status, client type, call site, or error, or a request, trace, or"
                            + " execution id"),
            Map.entry("get_startup_timeline", "a step name or tag value, such as a bean name"),
            Map.entry("get_log_tail", "a level, logger, thread, or text in the message"),
            Map.entry(
                    "get_vulnerabilities_report",
                    "group:artifact coordinates, or a licence value, SPDX ID or category where available. For reports"
                            + " with advisories, filter by severity, advisory id or alias such as a CVE; an exact"
                            + " group:artifact lists all its advisories, an exact advisory id or alias returns it whole"),
            Map.entry(
                    "get_runtime_insights",
                    "empty (the default list), all (every observation), new, security, diff, latency, an observation"
                            + " kind such as repeated-selects, or a route, table, bean, or class"),
            Map.entry(
                    "get_code_inventory",
                    "changed (the default), never-executed, not-tracked, executed, dependencies, or a package,"
                            + " class, or method name"),
            Map.entry("get_code_paths", "empty (the slowest routes), or a route or method name"),
            Map.entry(
                    "compare_code_paths",
                    "empty (changed routes first), slower, faster, new, not-exercised, unchanged, or a route or"
                            + " method name"),
            Map.entry(
                    "get_resource_profile",
                    "empty (top sampled and most-changed routes), grew, shrank, new, gone, unchanged, or part of a"
                            + " route or hot frame"),
            Map.entry(
                    "get_jvm_tuning_advisor",
                    "optional whitespace-separated key:value qualifiers: jdk:<version>, vendor:<temurin|redhat|corretto|"
                            + "zulu|liberica|microsoft|oracle|semeru|native-image>, cores:<count>, memory:<mib>,"
                            + " objective:<latency|throughput|footprint|balanced|development>, and slo:<ms>; omit query to evaluate"
                            + " observed defaults without inventing target constraints"),
            Map.entry(
                    "get_side_effects",
                    "a sensor id such as processes, network, files, environment, blocking, thread-activity,"
                            + " thread-locals, or resources, which also lists its hooks, not captured (outbound calls no panel"
                            + " captured), or part of a route, target, client, or call site"),
            Map.entry(
                    "pentest_bola_scan",
                    "empty or both (recorded GET URLs where captured + Attack Surface fallback), surface (Attack"
                            + " Surface GET routes with synthetic /1 parameters only), recorded (recorded GET URLs"
                            + " only), surface:<filter>, recorded:<filter>, =<pattern>, or a route/handler filter"));

    private McpToolGuide() {}

    /** One example of the tool's arguments, in the order a command line passes them; empty when it takes none. */
    public static Map<String, Object> example(String tool) {
        return EXAMPLES.getOrDefault(tool, Map.of());
    }

    /** Where the tool's {@code id} comes from, or {@code null} when it takes no {@code id}. */
    public static IdSource idSource(String tool) {
        return ID_SOURCES.get(tool);
    }

    /** The words the tool's {@code query} understands beyond a plain substring, or {@code null}. */
    public static String queryWords(String tool) {
        return QUERY_WORDS.get(tool);
    }

    /** Every tool that has an example. */
    public static Set<String> toolsWithExamples() {
        return EXAMPLES.keySet();
    }

    /** Every tool that has an id source. */
    public static Set<String> toolsWithIdSources() {
        return ID_SOURCES.keySet();
    }

    /** Every tool that has query words. */
    public static Set<String> toolsWithQueryWords() {
        return QUERY_WORDS.keySet();
    }

    private static IdSource ruleSource(String report) {
        return new IdSource("a rule id and the violationDetails.scanId", List.of(report));
    }

    private static Map<String, Object> ruleViolations() {
        return args("id", "<ruleId>", "scanId", "<scanId>", "limit", 100);
    }

    private static Map<String, Object> args(Object... pairs) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            arguments.put((String) pairs[i], pairs[i + 1]);
        }
        return Collections.unmodifiableMap(arguments);
    }
}
