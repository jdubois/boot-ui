package io.github.jdubois.bootui.engine.cli;

import java.util.Map;

/**
 * The one hand-written thing about the command tree: which command path each MCP tool is reached by.
 *
 * <p>Everything else — the arguments, the panel, whether a command mutates, which stacks have it — is read
 * from {@code McpToolCatalog}. Only the naming is a judgement call, because {@code get_spring_data_repositories}
 * has to become {@code bootui repositories} somehow, and no rule derives that.
 *
 * <p>It lives here, in the engine, rather than in {@code bootui-cli}, because two things need it and only one
 * of them is the CLI. The build-time generator writes the checked-in manifest from it, and {@code CliService}
 * reports it through {@code GET /bootui/api/cli}, so a running application can say what to <em>type</em> rather
 * than only which tool exists. That makes the server authoritative for command naming: a CLI built against an
 * older BootUI still gets the current spelling, and the Command Line panel can list real commands.
 *
 * <p>The mapping is the one published in issue #886, with a single deviation: {@code get_ai_overview} is
 * {@code bootui ai overview} rather than {@code bootui overview --ai}. A flag is not a command, and the whole
 * value of this table is that it stays a mechanical one-to-one projection.
 */
public final class CliCommandPaths {

    /** Command path by MCP tool name, without the {@code bootui} executable prefix. */
    public static final Map<String, String> BY_TOOL = Map.ofEntries(
            Map.entry("capture_thread_snapshot", "thread-analysis capture"),
            Map.entry("get_thread_snapshots", "thread-analysis list"),
            Map.entry("get_thread_analysis", "thread-analysis show"),
            Map.entry("get_thread_detail", "thread-analysis thread"),
            Map.entry("clear_thread_snapshots", "thread-analysis clear"),
            Map.entry("start_thread_observation", "thread-analysis observe"),
            Map.entry("get_thread_observation", "thread-analysis observation"),
            Map.entry("cancel_thread_observation", "thread-analysis cancel"),
            Map.entry("analyze_heap_dump", "memory heap analyze"),
            Map.entry("architecture_scan", "architecture scan"),
            Map.entry("build_advisor_scan", "build-advisor scan"),
            Map.entry("get_agent_status", "agent status"),
            Map.entry("enable_agent_sensor", "agent sensor enable"),
            Map.entry("disable_agent_sensor", "agent sensor disable"),
            Map.entry("get_code_inventory", "code inventory"),
            Map.entry("get_code_paths", "code paths"),
            Map.entry("compare_code_paths", "code compare"),
            Map.entry("pin_code_paths_baseline", "code baseline pin"),
            Map.entry("clear_code_paths_baseline", "code baseline clear"),
            Map.entry("start_method_probe", "probe start"),
            Map.entry("get_method_probe", "probe show"),
            Map.entry("get_side_effects", "side-effects"),
            Map.entry("clear_exceptions", "exceptions clear"),
            Map.entry("clear_rest_client_traces", "rest-client clear"),
            Map.entry("clear_sql_traces", "sql clear"),
            Map.entry("clear_traces", "traces clear"),
            Map.entry("clear_transactions", "tx clear"),
            Map.entry("crac_scan", "crac scan"),
            Map.entry("database_advisor_scan", "db scan"),
            Map.entry("postgresql_read", "db postgres read"),
            Map.entry("mysql_read", "db mysql read"),
            Map.entry("oracle_read", "db oracle read"),
            Map.entry("get_ai_overview", "ai overview"),
            Map.entry("get_architecture_report", "architecture report"),
            Map.entry("get_architecture_rule_violations", "architecture violations"),
            Map.entry("get_beans", "beans"),
            Map.entry("get_build_report", "build report"),
            Map.entry("get_build_advisor_report", "build-advisor report"),
            Map.entry("get_build_advisor_rule_violations", "build-advisor violations"),
            Map.entry("get_cache_stats", "cache"),
            Map.entry("get_conditions", "conditions"),
            Map.entry("get_config", "config"),
            Map.entry("get_crac_report", "crac report"),
            Map.entry("get_database_advisor_report", "db report"),
            Map.entry("get_database_advisor_rule_violations", "db violations"),
            Map.entry("get_postgresql_report", "db postgres report"),
            Map.entry("get_mysql_report", "db mysql report"),
            Map.entry("get_oracle_report", "db oracle report"),
            Map.entry("get_database_connection_pools", "db pools"),
            Map.entry("get_database_connection_pool_sizing", "db pool-sizing"),
            Map.entry("get_dev_services", "dev-services"),
            Map.entry("get_devtools_status", "devtools status"),
            Map.entry("get_emails", "mail"),
            Map.entry("get_exception_detail", "exceptions show"),
            Map.entry("get_exceptions", "exceptions list"),
            Map.entry("get_fault_tolerance", "fault-tolerance"),
            Map.entry("get_flyway_migrations", "db flyway"),
            Map.entry("get_graalvm_report", "graalvm report"),
            Map.entry("get_health", "health"),
            Map.entry("get_heap_dump_report", "memory heap report"),
            Map.entry("get_hibernate_report", "hibernate report"),
            Map.entry("get_hibernate_rule_violations", "hibernate violations"),
            Map.entry("get_hibernate_statistics", "hibernate statistics"),
            Map.entry("get_http_exchanges", "http exchanges"),
            Map.entry("get_http_routes", "http routes"),
            Map.entry("get_http_sessions", "http sessions"),
            Map.entry("get_jms_activity", "jms"),
            Map.entry("get_jvm_tuning", "jvm tuning"),
            Map.entry("get_jvm_tuning_advisor", "jvm advisor"),
            Map.entry("get_startup_check", "jvm startup"),
            Map.entry("get_kafka_activity", "kafka"),
            Map.entry("get_liquibase_changesets", "db liquibase"),
            Map.entry("get_live_activity", "activity"),
            Map.entry("get_live_memory", "memory live"),
            Map.entry("get_low_footprint", "low-footprint status"),
            Map.entry("enable_low_footprint", "low-footprint enable"),
            Map.entry("disable_low_footprint", "low-footprint disable"),
            Map.entry("get_log_tail", "logs tail"),
            Map.entry("get_loggers", "loggers"),
            Map.entry("get_mappings", "mappings"),
            Map.entry("get_memory_report", "memory report"),
            Map.entry("get_memory_rule_violations", "memory violations"),
            Map.entry("get_metrics", "metrics"),
            Map.entry("get_overview", "overview"),
            Map.entry("get_pentest_findings", "pentest findings"),
            Map.entry("get_pentest_personas", "pentest personas"),
            Map.entry("get_pentest_report", "pentest report"),
            Map.entry("get_pentest_status", "pentest status"),
            Map.entry("get_pentest_surface", "pentest surface"),
            Map.entry("get_pentest_targets", "pentest targets status"),
            Map.entry("start_pentest_targets", "pentest targets start"),
            Map.entry("stop_pentest_targets", "pentest targets stop"),
            Map.entry("clear_pentest_targets", "pentest targets clear"),
            Map.entry("get_profile_diff", "profile diff"),
            Map.entry("get_rabbitmq_activity", "rabbitmq"),
            Map.entry("get_request_profile", "request-profile"),
            Map.entry("get_runtime_impact", "insights impact"),
            Map.entry("get_runtime_insight", "insights show"),
            Map.entry("get_runtime_insights", "insights list"),
            Map.entry("get_runtime_run_comparison", "insights compare"),
            Map.entry("get_resource_profile", "resource-profile status"),
            Map.entry("start_resource_profile", "resource-profile start"),
            Map.entry("stop_resource_profile", "resource-profile stop"),
            Map.entry("pin_resource_profile_baseline", "resource-profile baseline pin"),
            Map.entry("clear_resource_profile_baseline", "resource-profile baseline clear"),
            Map.entry("get_rest_api_report", "rest-api report"),
            Map.entry("get_rest_api_rule_violations", "rest-api violations"),
            Map.entry("get_rest_client_traces", "rest-client traces"),
            Map.entry("get_scheduled_tasks", "scheduled"),
            Map.entry("get_security_logs", "security logs"),
            Map.entry("get_security_report", "security report"),
            Map.entry("get_security_rule_violations", "security violations"),
            Map.entry("get_spring_data_repositories", "repositories"),
            Map.entry("get_spring_report", "spring report"),
            Map.entry("get_spring_rule_violations", "spring violations"),
            Map.entry("get_spring_security", "security config"),
            Map.entry("get_sql_traces", "sql traces"),
            Map.entry("get_startup_timeline", "startup"),
            Map.entry("get_threads", "threads"),
            Map.entry("get_traces", "traces list"),
            Map.entry("get_transactions", "tx list"),
            Map.entry("get_vulnerabilities_report", "vulnerabilities report"),
            Map.entry("get_websockets", "websockets"),
            Map.entry("graalvm_scan", "graalvm scan"),
            Map.entry("hibernate_scan", "hibernate scan"),
            Map.entry("memory_scan", "memory scan"),
            Map.entry("pause_rest_client_recording", "rest-client pause"),
            Map.entry("pause_sql_trace_recording", "sql pause"),
            Map.entry("pause_transaction_recording", "tx pause"),
            Map.entry("pentest_abort", "pentest abort"),
            Map.entry("pentest_bola_scan", "pentest bola"),
            Map.entry("pentest_probe", "pentest probe"),
            Map.entry("pentest_retest", "pentest retest"),
            Map.entry("pentest_scan", "pentest scan"),
            Map.entry("rest_api_scan", "rest-api scan"),
            Map.entry("resume_rest_client_recording", "rest-client resume"),
            Map.entry("resume_sql_trace_recording", "sql resume"),
            Map.entry("resume_transaction_recording", "tx resume"),
            Map.entry("security_scan", "security scan"),
            Map.entry("spring_scan", "spring scan"),
            Map.entry("vulnerabilities_scan", "vulnerabilities scan"));

    /**
     * The command path for a tool, or {@code null} when the tool has no command. Every tool in
     * {@code McpToolCatalog} has one — a build-time test pins the mapping total and injective — so a
     * {@code null} here means a tool registered outside the catalog.
     */
    public static String commandFor(String toolName) {
        return BY_TOOL.get(toolName);
    }

    /**
     * The {@code bootui} command line that calls {@code toolName} with these MCP arguments, quoted for a POSIX shell:
     * the {@code id} positional first, then {@code --query}, {@code --limit}, {@code --scan-id}, and {@code --offset},
     * the spelling the published CLI binds each schema argument to. A placeholder such as {@code <id>} is left bare.
     *
     * @throws IllegalArgumentException when the tool has no command or an argument has no command-line spelling
     */
    public static String command(String toolName, Map<String, ?> arguments) {
        String path = BY_TOOL.get(toolName);
        if (path == null) {
            throw new IllegalArgumentException("No command for MCP tool " + toolName);
        }
        StringBuilder line = new StringBuilder("bootui ").append(path);
        Object id = arguments.get("id");
        boolean dashedId = id != null && String.valueOf(id).startsWith("-");
        if (id != null && !dashedId) {
            line.append(' ').append(quote(String.valueOf(id)));
        }
        for (Map.Entry<String, ?> argument : arguments.entrySet()) {
            String flag =
                    switch (argument.getKey()) {
                        case "id" -> null;
                        case "query" -> "--query";
                        case "limit" -> "--limit";
                        case "scanId" -> "--scan-id";
                        case "offset" -> "--offset";
                        default ->
                            throw new IllegalArgumentException(
                                    "No command-line spelling for argument " + argument.getKey());
                    };
            if (flag != null) {
                line.append(' ').append(flag).append(' ').append(quote(String.valueOf(argument.getValue())));
            }
        }
        if (dashedId) {
            // After "--", picocli reads a value that starts with a dash as the positional, not as an option.
            line.append(" -- ").append(quote(String.valueOf(id)));
        }
        return line.toString();
    }

    /**
     * {@code value} as one shell word. Only characters no common shell treats specially stay bare: zsh's extended glob
     * reads {@code #}, a leading {@code =} expands, and PowerShell splits on {@code ,} and splats on {@code @}.
     */
    static String quote(String value) {
        if (value.matches("<[A-Za-z]+>") || value.matches("[A-Za-z0-9._/:-]+")) {
            return value;
        }
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private CliCommandPaths() {}
}
