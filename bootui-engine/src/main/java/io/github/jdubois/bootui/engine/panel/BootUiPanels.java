package io.github.jdubois.bootui.engine.panel;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Framework-neutral backend catalog for the panels exposed by BootUI.
 *
 * <p>This catalog owns backend metadata and manifest order. The Vue route list remains the source of
 * truth for sidebar groups and navigation order; cross-module consistency tests keep the two surfaces
 * aligned without making the engine depend on the UI.</p>
 */
public final class BootUiPanels {

    public static final String OVERVIEW = "overview";
    public static final String HEALTH = "health";
    public static final String HTTP_SESSIONS = "http-sessions";
    public static final String METRICS = "metrics";
    public static final String LIVE_MEMORY = "live-memory";
    public static final String JVM_TUNING = "jvm-tuning";
    public static final String HEAP_DUMP = "heap-dump";
    public static final String THREADS = "threads";
    public static final String MEMORY = "memory";
    public static final String BUILD = "build";
    public static final String BUILD_ADVISOR = "build-advisor";
    public static final String STARTUP = "startup";
    public static final String GRAALVM = "graalvm";
    public static final String SCHEDULED = "scheduled";
    public static final String CONFIG = "config";
    public static final String PROFILE_DIFF = "profile-diff";
    public static final String LOGGERS = "loggers";
    public static final String BEANS = "beans";
    public static final String CONDITIONS = "conditions";
    public static final String MAPPINGS = "mappings";
    public static final String DATA = "data";
    public static final String FLYWAY = "flyway";
    public static final String LIQUIBASE = "liquibase";
    public static final String DATABASE_CONNECTION_POOLS = "database-connection-pools";
    public static final String HIBERNATE = "hibernate";
    public static final String HIBERNATE_STATISTICS = "hibernate-statistics";
    public static final String DATABASE_ADVISOR = "database-advisor";

    public static final String POSTGRESQL = "postgresql";
    public static final String MYSQL = "mysql";
    public static final String ORACLE = "oracle";
    public static final String CACHE = "cache";
    public static final String SPRING_SECURITY = "spring-security";
    public static final String SECURITY = "security";
    public static final String SECURITY_LOGS = "security-logs";
    public static final String AI = "ai";
    public static final String TRACES = "traces";
    public static final String LOG_TAIL = "log-tail";
    public static final String EXCEPTIONS = "exceptions";
    public static final String HTTP_EXCHANGES = "http-exchanges";
    public static final String HTTP_PROBE = "http-probe";
    public static final String ARCHITECTURE = "architecture";
    public static final String REST_API = "rest-api";
    public static final String PENTESTING = "pentesting";
    public static final String VULNERABILITIES = "vulnerabilities";
    public static final String DEVTOOLS = "devtools";
    public static final String DEV_SERVICES = "dev-services";
    public static final String SPRING = "spring";
    public static final String CRAC = "crac";
    public static final String SQL_TRACE = "sql-trace";
    public static final String TRANSACTIONS = "transactions";
    public static final String REST_CLIENT_TRACE = "rest-client-trace";
    public static final String MCP_SERVER = "mcp-server";
    public static final String CLI = "cli";
    public static final String TAILSCALE_ACCESS = "tailscale-access";
    public static final String JAVA_AGENT = "java-agent";
    public static final String ACTIVITY = "activity";
    public static final String RUNTIME_INSIGHTS = "runtime-insights";
    public static final String CODE_INVENTORY = "code-inventory";
    public static final String CODE_PATHS = "code-paths";
    public static final String SIDE_EFFECTS = "side-effects";
    public static final String EMAIL = "email";
    public static final String KAFKA = "kafka";
    public static final String RABBITMQ = "rabbitmq";
    public static final String JMS = "jms";
    public static final String FAULT_TOLERANCE = "fault-tolerance";
    public static final String WEBSOCKETS = "websockets";

    private static final List<Panel> PANELS = List.of(
            // The Scorecard panel keeps its original `overview` id and registers no API prefix on purpose:
            // GET /bootui/api/overview is the shell's framework-neutral chrome data source (it also primes
            // the CSRF cookie), so it must answer regardless of the Scorecard panel's enabled/read-only
            // toggle. The panel id still gates the MCP get_overview tool and drives the sidebar entry; only
            // PanelAccessFilter's path-based gating is intentionally bypassed.
            new Panel(OVERVIEW, "Scorecard", false, List.of()),
            new Panel(HEALTH, "Health", false, "/health"),
            new Panel(HTTP_SESSIONS, "HTTP Sessions", true, "/http-sessions"),
            new Panel(METRICS, "Metrics", false, "/metrics"),
            new Panel(LIVE_MEMORY, "Live Memory", true, "/live-memory"),
            new Panel(JVM_TUNING, "JVM Tuning", false, "/jvm-tuning"),
            new Panel(HEAP_DUMP, "Heap Dump", true, "/heap-dump"),
            new Panel(THREADS, "Threads", true, "/threads"),
            new Panel(MEMORY, "Memory", true, "/memory"),
            new Panel(BUILD, "Maven Dashboard", false, "/build"),
            new Panel(BUILD_ADVISOR, "Maven Build", true, "/build-advisor"),
            new Panel(STARTUP, "Startup Timeline", false, "/startup"),
            new Panel(GRAALVM, "GraalVM", true, "/graalvm"),
            new Panel(CONFIG, "Configuration", true, "/config"),
            new Panel(PROFILE_DIFF, "Profile Diff", false, "/profile-diff"),
            new Panel(LOGGERS, "Loggers", true, "/loggers"),
            new Panel(BEANS, "Beans", false, "/beans"),
            new Panel(CONDITIONS, "Conditions", false, "/conditions"),
            new Panel(MAPPINGS, "Mappings", false, "/mappings"),
            new Panel(SPRING_SECURITY, "Spring Security", false, "/spring-security"),
            new Panel(SECURITY, "Security", true, "/security"),
            new Panel(SECURITY_LOGS, "Security Logs", false, "/security-logs"),
            new Panel(PENTESTING, "Pentesting", true, "/pentesting"),
            new Panel(SCHEDULED, "Scheduled Tasks", false, "/scheduled"),
            new Panel(DATABASE_CONNECTION_POOLS, "Connection Pools", false, "/database-connection-pools"),
            new Panel(POSTGRESQL, "PostgreSQL", true, "/postgresql"),
            new Panel(MYSQL, "MySQL", true, "/mysql"),
            new Panel(ORACLE, "Oracle", true, "/oracle"),
            new Panel(TRANSACTIONS, "Transactions", true, "/transactions"),
            new Panel(DATA, "Spring Data", false, "/data"),
            new Panel(HIBERNATE, "Hibernate", true, "/hibernate"),
            new Panel(HIBERNATE_STATISTICS, "Hibernate Statistics", true, "/hibernate-statistics"),
            new Panel(DATABASE_ADVISOR, "Database", true, "/database-advisor"),
            new Panel(CACHE, "Cache", true, "/cache"),
            new Panel(TRACES, "Traces", true, "/traces"),
            new Panel(LOG_TAIL, "Log Tail", false, "/log-tail"),
            new Panel(EXCEPTIONS, "Exceptions", true, "/exceptions"),
            new Panel(HTTP_EXCHANGES, "HTTP Exchanges", false, "/http-exchanges"),
            new Panel(HTTP_PROBE, "HTTP Probe", true, "/http-probe"),
            new Panel(ARCHITECTURE, "Architecture", true, "/architecture"),
            new Panel(VULNERABILITIES, "Dependencies", true, "/vulnerabilities"),
            new Panel(DEVTOOLS, "Spring DevTools", true, "/devtools"),
            new Panel(DEV_SERVICES, "Dev Services", true, "/dev-services"),
            new Panel(FLYWAY, "Flyway", true, "/flyway"),
            new Panel(LIQUIBASE, "Liquibase", true, "/liquibase"),
            new Panel(REST_API, "REST API", true, "/rest-api"),
            new Panel(SPRING, "Spring", true, "/spring"),
            new Panel(CRAC, "CRaC", true, "/crac"),
            new Panel(SQL_TRACE, "SQL Trace", true, "/sql-trace"),
            new Panel(REST_CLIENT_TRACE, "REST Client", true, "/rest-client-trace"),
            new Panel(AI, "AI Framework", false, "/ai"),
            new Panel(MCP_SERVER, "MCP Server", true, "/mcp-server"),
            // Like Scorecard, the Command Line panel registers no API prefix on purpose. Its data source,
            // GET /bootui/api/cli, is the command-line client's own transport endpoint, gated by
            // bootui.cli.enabled so the `bootui` CLI keeps a single honest switch. Letting this panel's
            // prefix gate it too would mean turning off a UI panel silently breaks CI jobs, and a read-only
            // toggle here would refuse action tools whose own panel is perfectly writable. The panel id
            // therefore drives only the sidebar entry and its enable/read-only toggles.
            new Panel(CLI, "Command Line", false, List.of()),
            new Panel(TAILSCALE_ACCESS, "Tailscale Access", true, "/tailscale-access"),
            new Panel(JAVA_AGENT, "Java Agent", true, "/java-agent"),
            new Panel(ACTIVITY, "Live Activity", true, "/activity"),
            new Panel(RUNTIME_INSIGHTS, "Runtime Insights", true, "/runtime-insights"),
            new Panel(CODE_INVENTORY, "Code Inventory", false, "/code-inventory"),
            new Panel(CODE_PATHS, "Code Paths", true, "/code-paths"),
            new Panel(SIDE_EFFECTS, "Side Effects", false, "/side-effects"),
            new Panel(EMAIL, "Email", true, "/email"),
            new Panel(KAFKA, "Kafka", true, "/kafka"),
            new Panel(RABBITMQ, "RabbitMQ", true, "/rabbitmq"),
            new Panel(JMS, "JMS", true, "/jms"),
            new Panel(FAULT_TOLERANCE, "Fault Tolerance", false, "/fault-tolerance"),
            new Panel(WEBSOCKETS, "WebSockets", true, "/websockets"));

    private static final Map<String, Panel> BY_ID =
            PANELS.stream().collect(Collectors.toUnmodifiableMap(Panel::id, Function.identity()));
    private static final Set<String> IDS = Set.copyOf(BY_ID.keySet());

    static {
        Set<String> apiPrefixes = new HashSet<>();
        for (Panel panel : PANELS) {
            for (String apiPrefix : panel.apiPrefixes()) {
                if (!apiPrefixes.add(apiPrefix)) {
                    throw new IllegalStateException("Duplicate panel API prefix: " + apiPrefix);
                }
            }
        }
    }

    private BootUiPanels() {}

    public static List<Panel> all() {
        return PANELS;
    }

    public static Set<String> ids() {
        return IDS;
    }

    public static Optional<Panel> byId(String id) {
        return Optional.ofNullable(BY_ID.get(id));
    }

    public static Optional<Panel> byApiPath(String apiRelativePath) {
        return PANELS.stream()
                .filter(panel -> panel.matchesApiPath(apiRelativePath))
                .findFirst();
    }

    public record Panel(String id, String title, boolean actionCapable, List<String> apiPrefixes) {

        public Panel(String id, String title, boolean actionCapable, String apiPrefix) {
            this(id, title, actionCapable, List.of(apiPrefix));
        }

        public Panel {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(apiPrefixes, "apiPrefixes");
            if (id.isBlank()) {
                throw new IllegalArgumentException("Panel id must not be blank");
            }
            if (title.isBlank()) {
                throw new IllegalArgumentException("Panel title must not be blank");
            }
            apiPrefixes = List.copyOf(apiPrefixes);
            if (actionCapable && apiPrefixes.isEmpty()) {
                throw new IllegalArgumentException("Action-capable panel " + id + " must declare an API prefix");
            }
            for (String apiPrefix : apiPrefixes) {
                if (apiPrefix == null || !apiPrefix.startsWith("/") || apiPrefix.endsWith("/")) {
                    throw new IllegalArgumentException("Panel " + id + " has invalid API prefix: " + apiPrefix);
                }
            }
            if (Set.copyOf(apiPrefixes).size() != apiPrefixes.size()) {
                throw new IllegalArgumentException("Panel " + id + " declares duplicate API prefixes");
            }
        }

        public boolean matchesApiPath(String apiRelativePath) {
            for (String apiPrefix : apiPrefixes) {
                if (apiRelativePath.equals(apiPrefix) || apiRelativePath.startsWith(apiPrefix + "/")) {
                    return true;
                }
            }
            return false;
        }
    }
}
