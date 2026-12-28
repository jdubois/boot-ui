package io.github.jdubois.bootui.autoconfigure;

import io.github.jdubois.bootui.core.BootUiPathNormalizer;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.engine.insights.AiUsageByRoute;
import io.github.jdubois.bootui.engine.inventory.CodeInventorySettings;
import io.github.jdubois.bootui.engine.javaagent.AgentHandoffs;
import io.github.jdubois.bootui.engine.javaagent.AgentSensorSettings;
import io.github.jdubois.bootui.engine.journal.ActivityFeedSource;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.engine.mysql.MySqlRowLimits;
import io.github.jdubois.bootui.engine.oracle.OracleRowLimits;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.postgres.PostgresRowLimits;
import io.github.jdubois.bootui.engine.resources.ResourceSettings;
import io.github.jdubois.bootui.engine.restapi.RestApiActionVocabulary;
import io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.util.unit.DataSize;

/**
 * Configuration properties bound under the {@code bootui.*} prefix.
 *
 * <p>BootUI activates only in local development by default. See
 * {@link BootUiActivationCondition} for the activation rules.</p>
 */
@ConfigurationProperties(prefix = "bootui")
public class BootUiProperties implements InitializingBean {

    private BootUiRun launch;
    private String runServletPrefix = "";

    @Autowired
    void applyLaunchPolicy(Environment environment) {
        launch = BootUiRun.from(environment);
        runServletPrefix = BootUiShellGuardMounts.pathPrefix(environment.getProperty("spring.mvc.servlet.path"));
    }

    @Override
    public void afterPropertiesSet() {
        // @PropertySource and other late configuration can change settings after the early agent decision.
        if (launch != null) {
            BootUiRun.requireLocal(
                    allowNonLocalhost, trustedProxies != null && trustedProxies.length != 0, trustContainerGateway);
        }
    }

    boolean remoteAccessConfigured() {
        return ApiTokenAuthenticator.remoteAccessConfigured(
                allowNonLocalhost,
                trustedProxies != null && trustedProxies.length > 0,
                trustContainerGateway != Mode.OFF);
    }

    private boolean mcpLocked(String id) {
        return launch != null && launch.mcpVetoed() && BootUiPanels.MCP_SERVER.equals(id);
    }

    /** DispatcherServlet prefix for filter registrations and the shell, not part of MVC mappings. */
    public String runServletPrefix() {
        return runServletPrefix;
    }

    /**
     * Enable BootUI. AUTO activates only in dev/local contexts.
     */
    private Mode enabled = Mode.AUTO;
    /**
     * UI base path. Must be an absolute path (starting with {@code /}), not {@code /}, and must not
     * contain path-traversal, query, or fragment components. Trailing slashes are stripped. The API
     * path is automatically derived as {@code path + "/api"} unless {@code bootui.api-path} is also set.
     */
    private String path = "/bootui";
    /**
     * Internal API base path. Defaults to {@code bootui.path + "/api"}. Override only when the API
     * must be served at a different sub-path from the UI (rare).
     */
    private String apiPath = null;
    /**
     * Allow non-loopback requests (explicit opt-out of safety).
     */
    private boolean allowNonLocalhost = false;
    /**
     * Additional Host header values accepted by the loopback safety filter, beyond the built-in
     * loopback names (localhost, 127.0.0.1, ::1). Used to defend against DNS-rebinding attacks while
     * still allowing custom local hostnames.
     */
    private String[] allowedHosts = {};

    private final Tailscale tailscale = new Tailscale();
    /**
     * Source IP ranges (CIDR notation, e.g. {@code 172.16.0.0/12}) that are trusted in addition to
     * loopback by the safety filter. Lets local Docker-bridge callers reach BootUI without disabling
     * the Host allow-list (DNS-rebinding defense) or the cross-site write protection (CSRF defense),
     * unlike the all-or-nothing {@code bootui.allow-non-localhost}. Empty by default.
     */
    private String[] trustedProxies = {};
    /**
     * Whether to trust the auto-detected container gateway as a single {@code /32}, so BootUI can be
     * reached inside a container with a published port (where host&#8594;container traffic is SNAT'd to
     * the gateway) without configuring a broad {@code bootui.trusted-proxies} CIDR. Detection covers
     * both the Linux Docker Engine bridge gateway (from {@code /proc/net/route}) and the Docker Desktop
     * {@code gateway.docker.internal} address. Defaults to {@code OFF} (fail closed); {@code AUTO} and
     * {@code ON} are explicit opt-ins. {@code OFF} never trusts it; {@code AUTO} auto-detects and trusts
     * the gateway {@code /32} only when running inside a container; {@code ON} trusts a detected gateway
     * {@code /32} even if container heuristics are inconclusive. Like {@code bootui.trusted-proxies} this
     * relaxes only the source-address check — the Host allow-list (DNS-rebinding defense) and cross-site
     * write protection (CSRF defense) stay in force.
     */
    private Mode trustContainerGateway = Mode.OFF;
    /**
     * Authentication settings for non-loopback API callers.
     */
    private Authentication authentication = new Authentication();
    /**
     * Mask secret-like configuration values.
     */
    private boolean maskSecrets = true;
    /**
     * How configuration values are exposed in the Config panel.
     */
    private ValueExposure exposeValues = ValueExposure.MASKED;
    /**
     * Print the BootUI URL on application startup.
     */
    private boolean showBanner = true;

    private final DeveloperPages developerPages = new DeveloperPages();
    /**
     * Disable every browser-triggered action while keeping read-only panel data visible.
     */
    private boolean readOnly = false;
    /**
     * Profiles that trigger auto-activation.
     */
    private String[] enabledProfiles = BootUiDefaults.ENABLED_PROFILES.toArray(new String[0]);
    /**
     * Profiles that force BootUI off, even when enabled by other rules.
     */
    private String[] disabledProfiles = BootUiDefaults.DISABLED_PROFILES.toArray(new String[0]);
    /**
     * Where local runtime overrides are persisted.
     */
    private String overridesFile = ".bootui/application-bootui.properties";
    /**
     * Per-panel visibility and action settings keyed by panel id.
     */
    private Map<String, Panel> panels = new LinkedHashMap<>();
    /** Per-scan bounds for retained advisor finding details. */
    private Advisors advisors = new Advisors();
    /**
     * REST API Advisor settings.
     */
    private RestApi restApi = new RestApi();
    /**
     * Monitoring screen filtering settings.
     */
    private Monitoring monitoring = new Monitoring();
    /**
     * Dev Services panel settings.
     */
    private DevServices devServices = new DevServices();
    /**
     * Cache panel settings.
     */
    private Cache cache = new Cache();
    /**
     * Security Logs panel settings.
     */
    private SecurityLogs securityLogs = new SecurityLogs();
    /**
     * Exceptions panel settings.
     */
    private Exceptions exceptions = new Exceptions();
    /**
     * Dependency inventory and vulnerability scanning settings.
     */
    private Vulnerabilities vulnerabilities = new Vulnerabilities();
    /**
     * HTTP Exchanges panel settings.
     */
    private HttpExchanges httpExchanges = new HttpExchanges();
    /**
     * Log Tail panel settings.
     */
    private LogTail logTail = new LogTail();
    /**
     * SQL Trace panel settings.
     */
    private SqlTrace sqlTrace = new SqlTrace();
    /** Per-datasource row limits for the PostgreSQL panel. */
    private Postgresql postgresql = new Postgresql();
    /** Per-datasource row limits for on-demand MySQL diagnostics. */
    private Mysql mysql = new Mysql();
    /** Per-datasource row limits for on-demand Oracle diagnostics. */
    private Oracle oracle = new Oracle();
    /**
     * Transactions panel settings.
     */
    private Transactions transactions = new Transactions();
    /**
     * REST Client panel settings.
     */
    private RestClientTrace restClientTrace = new RestClientTrace();
    /**
     * Kafka message capture settings, feeding the Live Activity stream's {@code MESSAGING} entries.
     */
    private Kafka kafka = new Kafka();
    /** JMS message capture settings for its independent Live Activity {@code MESSAGING} buffer. */
    private Jms jms = new Jms();

    private FaultTolerance faultTolerance = new FaultTolerance();
    /** Hypersistence Optimizer integration settings for the Hibernate panel and Live Activity. */
    private HypersistenceOptimizer hypersistenceOptimizer = new HypersistenceOptimizer();
    /**
     * RabbitMQ (AMQP) message capture settings, feeding the Live Activity stream's
     * {@code MESSAGING} entries.
     */
    private Rabbitmq rabbitmq = new Rabbitmq();
    /** WebSockets panel capture settings and independent buffer caps. */
    private WebSockets websockets = new WebSockets();
    /**
     * HTTP Sessions panel settings.
     */
    private HttpSessions httpSessions = new HttpSessions();
    /**
     * Heap Dump panel settings.
     */
    private HeapDump heapDump = new HeapDump();

    private Memory memory = new Memory();
    /** Bounded thread capture and finite-observation settings. */
    private Threads threads = new Threads();
    /**
     * OTLP-based telemetry receiver and trace store settings.
     */
    private Telemetry telemetry = new Telemetry();
    /**
     * AI Framework panel settings.
     */
    private Ai ai = new Ai();
    /**
     * GraalVM readiness panel settings.
     */
    private Graalvm graalvm = new Graalvm();
    /**
     * Local MCP (Model Context Protocol) server settings.
     */
    private Mcp mcp = new Mcp();
    /**
     * Command-line client endpoint settings ({@code /bootui/api/cli}).
     */
    private Cli cli = new Cli();
    /**
     * Live Activity panel settings (merged activity stream and per-request profiler).
     */
    private Activity activity = new Activity();
    /**
     * Runtime journal settings: the bounded in-memory record of every runtime event.
     */
    private RuntimeJournal runtimeJournal = new RuntimeJournal();
    /**
     * Runtime Insights settings: the observations projected from the runtime journal.
     */
    private RuntimeInsights runtimeInsights = new RuntimeInsights();
    /**
     * Code Inventory settings: the scan of the application's class files that the agent's executed methods join.
     */
    private CodeInventory codeInventory = new CodeInventory();
    /**
     * Resource correlation settings: the CPU ledger and resource track.
     */
    private Resources resources = new Resources();
    /**
     * BootUI Java agent settings: whether and how this application claims the agent when it is attached.
     */
    private Agent agent = new Agent();
    /**
     * Email Viewer panel settings (captured outgoing mail).
     */
    private Email email = new Email();
    /**
     * Free-on-idle memory reclamation settings.
     */
    private FreeOnIdle freeOnIdle = new FreeOnIdle();
    /**
     * Glass-Box active pentesting supervisor settings (dormant by default).
     */
    private Pentesting pentesting = new Pentesting();

    public Mode getEnabled() {
        return enabled;
    }

    public void setEnabled(Mode enabled) {
        this.enabled = enabled;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = BootUiPathNormalizer.normalize(path);
    }

    public String getApiPath() {
        return apiPath != null ? apiPath : (path + "/api");
    }

    public void setApiPath(String apiPath) {
        this.apiPath = BootUiPathNormalizer.normalizeApiPath(apiPath);
    }

    public boolean isAllowNonLocalhost() {
        return allowNonLocalhost;
    }

    public void setAllowNonLocalhost(boolean allowNonLocalhost) {
        this.allowNonLocalhost = allowNonLocalhost;
    }

    public String[] getAllowedHosts() {
        return allowedHosts;
    }

    public Tailscale getTailscale() {
        return tailscale;
    }

    public static class Tailscale {
        /** Require an allowed identity on marked proxy requests. AUTO behaves as OFF. */
        private Mode enabled = Mode.OFF;

        /** Exact Tailscale login names. An empty list admits no proxied requests when ON. */
        private String[] allowedUsers = {};

        /** Require direct loopback or an approved Serve identity for application requests too. */
        private boolean protectApplication;

        /** Additional logins for the application, never the console. */
        private String[] applicationOnlyUsers = {};

        public boolean isProtectApplication() {
            return protectApplication;
        }

        public void setProtectApplication(boolean protectApplication) {
            this.protectApplication = protectApplication;
        }

        public String[] getApplicationOnlyUsers() {
            return applicationOnlyUsers;
        }

        public void setApplicationOnlyUsers(String[] applicationOnlyUsers) {
            this.applicationOnlyUsers = applicationOnlyUsers;
        }

        public Mode getEnabled() {
            return enabled;
        }

        public void setEnabled(Mode enabled) {
            this.enabled = java.util.Objects.requireNonNull(enabled, "bootui.tailscale.enabled");
        }

        public String[] getAllowedUsers() {
            return allowedUsers;
        }

        public void setAllowedUsers(String[] allowedUsers) {
            this.allowedUsers = allowedUsers;
        }

        public TailscaleAccessState createState() {
            return new TailscaleAccessState(
                    enabled.name(),
                    List.of(allowedUsers),
                    null,
                    List.of(),
                    () -> ValueExposure.MASKED,
                    protectApplication,
                    List.of(applicationOnlyUsers));
        }
    }

    public void setAllowedHosts(String[] allowedHosts) {
        this.allowedHosts = allowedHosts;
    }

    public String[] getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(String[] trustedProxies) {
        this.trustedProxies = trustedProxies;
    }

    public Mode getTrustContainerGateway() {
        return trustContainerGateway;
    }

    public void setTrustContainerGateway(Mode trustContainerGateway) {
        this.trustContainerGateway = trustContainerGateway;
    }

    public Authentication getAuthentication() {
        return authentication;
    }

    public void setAuthentication(Authentication authentication) {
        this.authentication = authentication == null ? new Authentication() : authentication;
    }

    public boolean isMaskSecrets() {
        return maskSecrets;
    }

    public void setMaskSecrets(boolean maskSecrets) {
        this.maskSecrets = maskSecrets;
    }

    public ValueExposure getExposeValues() {
        return exposeValues;
    }

    public void setExposeValues(ValueExposure exposeValues) {
        this.exposeValues = exposeValues;
    }

    public boolean isShowBanner() {
        return showBanner;
    }

    public void setShowBanner(boolean showBanner) {
        this.showBanner = showBanner;
    }

    public DeveloperPages getDeveloperPages() {
        return developerPages;
    }

    public static class DeveloperPages {
        private boolean enabled = true;
        private boolean notFound = true;
        private boolean serverError = true;
        private boolean welcome = true;
        private boolean overrideApplicationPages;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isNotFound() {
            return notFound;
        }

        public void setNotFound(boolean notFound) {
            this.notFound = notFound;
        }

        public boolean isServerError() {
            return serverError;
        }

        public void setServerError(boolean serverError) {
            this.serverError = serverError;
        }

        public boolean isWelcome() {
            return welcome;
        }

        public void setWelcome(boolean welcome) {
            this.welcome = welcome;
        }

        public boolean isOverrideApplicationPages() {
            return overrideApplicationPages;
        }

        public void setOverrideApplicationPages(boolean overrideApplicationPages) {
            this.overrideApplicationPages = overrideApplicationPages;
        }
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    public String[] getEnabledProfiles() {
        return enabledProfiles;
    }

    public void setEnabledProfiles(String[] enabledProfiles) {
        this.enabledProfiles = enabledProfiles;
    }

    public String[] getDisabledProfiles() {
        return disabledProfiles;
    }

    public void setDisabledProfiles(String[] disabledProfiles) {
        this.disabledProfiles = disabledProfiles;
    }

    public String getOverridesFile() {
        return overridesFile;
    }

    public void setOverridesFile(String overridesFile) {
        this.overridesFile = overridesFile;
    }

    public Map<String, Panel> getPanels() {
        return panels;
    }

    public void setPanels(Map<String, Panel> panels) {
        this.panels = panels == null ? new LinkedHashMap<>() : new LinkedHashMap<>(panels);
    }

    public Advisors getAdvisors() {
        return advisors;
    }

    public void setAdvisors(Advisors advisors) {
        this.advisors = java.util.Objects.requireNonNull(advisors);
    }

    public RestApi getRestApi() {
        return restApi;
    }

    public void setRestApi(RestApi restApi) {
        this.restApi = java.util.Objects.requireNonNull(restApi);
    }

    public Monitoring getMonitoring() {
        return monitoring;
    }

    public void setMonitoring(Monitoring monitoring) {
        this.monitoring = monitoring == null ? new Monitoring() : monitoring;
    }

    public Panel panel(String id) {
        return panels.computeIfAbsent(id, ignored -> new Panel());
    }

    public boolean isPanelEnabled(String id) {
        Panel panel = panels.get(id);
        return panel == null || panel.isEnabled();
    }

    public boolean isPanelReadOnly(String id) {
        Panel panel = panels.get(id);
        return readOnly || mcpLocked(id) || (panel != null && panel.isReadOnly());
    }

    public String panelDisabledReason(String id) {
        return "Panel is disabled via bootui.panels." + id + ".enabled=false";
    }

    public String panelReadOnlyReason(String id) {
        if (mcpLocked(id)) {
            return "MCP is disabled for this launch by bootui run --no-mcp.";
        }
        if (readOnly) {
            return "BootUI is read-only via bootui.read-only=true";
        }
        return "Panel is read-only via bootui.panels." + id + ".read-only=true";
    }

    public DevServices getDevServices() {
        return devServices;
    }

    public void setDevServices(DevServices devServices) {
        this.devServices = devServices;
    }

    public Cache getCache() {
        return cache;
    }

    public void setCache(Cache cache) {
        this.cache = cache == null ? new Cache() : cache;
    }

    public SecurityLogs getSecurityLogs() {
        return securityLogs;
    }

    public void setSecurityLogs(SecurityLogs securityLogs) {
        this.securityLogs = securityLogs == null ? new SecurityLogs() : securityLogs;
    }

    public Exceptions getExceptions() {
        return exceptions;
    }

    public void setExceptions(Exceptions exceptions) {
        this.exceptions = exceptions == null ? new Exceptions() : exceptions;
    }

    public Vulnerabilities getVulnerabilities() {
        return vulnerabilities;
    }

    public void setVulnerabilities(Vulnerabilities vulnerabilities) {
        this.vulnerabilities = vulnerabilities;
    }

    public HttpExchanges getHttpExchanges() {
        return httpExchanges;
    }

    public void setHttpExchanges(HttpExchanges httpExchanges) {
        this.httpExchanges = httpExchanges == null ? new HttpExchanges() : httpExchanges;
    }

    public LogTail getLogTail() {
        return logTail;
    }

    public void setLogTail(LogTail logTail) {
        this.logTail = logTail == null ? new LogTail() : logTail;
    }

    public SqlTrace getSqlTrace() {
        return sqlTrace;
    }

    public void setSqlTrace(SqlTrace sqlTrace) {
        this.sqlTrace = sqlTrace == null ? new SqlTrace() : sqlTrace;
    }

    public Postgresql getPostgresql() {
        return postgresql;
    }

    public void setPostgresql(Postgresql postgresql) {
        this.postgresql = postgresql == null ? new Postgresql() : postgresql;
    }

    public Mysql getMysql() {
        return mysql;
    }

    public void setMysql(Mysql mysql) {
        this.mysql = mysql == null ? new Mysql() : mysql;
    }

    public Oracle getOracle() {
        return oracle;
    }

    public void setOracle(Oracle oracle) {
        this.oracle = oracle == null ? new Oracle() : oracle;
    }

    public Transactions getTransactions() {
        return transactions;
    }

    public void setTransactions(Transactions transactions) {
        this.transactions = transactions == null ? new Transactions() : transactions;
    }

    public RestClientTrace getRestClientTrace() {
        return restClientTrace;
    }

    public void setRestClientTrace(RestClientTrace restClientTrace) {
        this.restClientTrace = restClientTrace == null ? new RestClientTrace() : restClientTrace;
    }

    public Kafka getKafka() {
        return kafka;
    }

    public void setKafka(Kafka kafka) {
        this.kafka = kafka == null ? new Kafka() : kafka;
    }

    public Jms getJms() {
        return jms;
    }

    public WebSockets getWebsockets() {
        return websockets;
    }

    public void setWebsockets(WebSockets websockets) {
        this.websockets = websockets == null ? new WebSockets() : websockets;
    }

    public FaultTolerance getFaultTolerance() {
        return faultTolerance;
    }

    public void setFaultTolerance(FaultTolerance faultTolerance) {
        this.faultTolerance = faultTolerance == null ? new FaultTolerance() : faultTolerance;
    }

    public HypersistenceOptimizer getHypersistenceOptimizer() {
        return hypersistenceOptimizer;
    }

    public void setHypersistenceOptimizer(HypersistenceOptimizer hypersistenceOptimizer) {
        this.hypersistenceOptimizer =
                hypersistenceOptimizer == null ? new HypersistenceOptimizer() : hypersistenceOptimizer;
    }

    public void setJms(Jms jms) {
        this.jms = jms == null ? new Jms() : jms;
    }

    public Rabbitmq getRabbitmq() {
        return rabbitmq;
    }

    public void setRabbitmq(Rabbitmq rabbitmq) {
        this.rabbitmq = rabbitmq == null ? new Rabbitmq() : rabbitmq;
    }

    public HttpSessions getHttpSessions() {
        return httpSessions;
    }

    public void setHttpSessions(HttpSessions httpSessions) {
        this.httpSessions = httpSessions == null ? new HttpSessions() : httpSessions;
    }

    public HeapDump getHeapDump() {
        return heapDump;
    }

    public void setHeapDump(HeapDump heapDump) {
        this.heapDump = heapDump == null ? new HeapDump() : heapDump;
    }

    public Memory getMemory() {
        return memory;
    }

    public void setMemory(Memory memory) {
        this.memory = memory == null ? new Memory() : memory;
    }

    public Threads getThreads() {
        return threads;
    }

    public void setThreads(Threads threads) {
        this.threads = threads == null ? new Threads() : threads;
    }

    public Telemetry getTelemetry() {
        return telemetry;
    }

    public void setTelemetry(Telemetry telemetry) {
        this.telemetry = telemetry;
    }

    public Ai getAi() {
        return ai;
    }

    public void setAi(Ai ai) {
        this.ai = ai;
    }

    public Graalvm getGraalvm() {
        return graalvm;
    }

    public void setGraalvm(Graalvm graalvm) {
        this.graalvm = graalvm == null ? new Graalvm() : graalvm;
    }

    public Mcp getMcp() {
        return mcp;
    }

    public void setMcp(Mcp mcp) {
        this.mcp = mcp == null ? new Mcp() : mcp;
    }

    public Cli getCli() {
        return cli;
    }

    public void setCli(Cli cli) {
        this.cli = cli == null ? new Cli() : cli;
    }

    public Activity getActivity() {
        return activity;
    }

    public RuntimeJournal getRuntimeJournal() {
        return runtimeJournal;
    }

    public void setRuntimeJournal(RuntimeJournal runtimeJournal) {
        this.runtimeJournal = runtimeJournal == null ? new RuntimeJournal() : runtimeJournal;
    }

    public RuntimeInsights getRuntimeInsights() {
        return runtimeInsights;
    }

    public void setRuntimeInsights(RuntimeInsights runtimeInsights) {
        this.runtimeInsights = runtimeInsights == null ? new RuntimeInsights() : runtimeInsights;
    }

    public CodeInventory getCodeInventory() {
        return codeInventory;
    }

    public void setCodeInventory(CodeInventory codeInventory) {
        this.codeInventory = codeInventory == null ? new CodeInventory() : codeInventory;
    }

    public Resources getResources() {
        return resources;
    }

    public void setResources(Resources resources) {
        this.resources = resources == null ? new Resources() : resources;
    }

    public Pentesting getPentesting() {
        return pentesting;
    }

    public void setPentesting(Pentesting pentesting) {
        this.pentesting = pentesting == null ? new Pentesting() : pentesting;
    }

    public Agent getAgent() {
        return agent;
    }

    public void setAgent(Agent agent) {
        this.agent = agent == null ? new Agent() : agent;
    }

    public void setActivity(Activity activity) {
        this.activity = activity == null ? new Activity() : activity;
    }

    public Email getEmail() {
        return email;
    }

    public void setEmail(Email email) {
        this.email = email == null ? new Email() : email;
    }

    public FreeOnIdle getFreeOnIdle() {
        return freeOnIdle;
    }

    public void setFreeOnIdle(FreeOnIdle freeOnIdle) {
        this.freeOnIdle = freeOnIdle == null ? new FreeOnIdle() : freeOnIdle;
    }

    /**
     * Mode selector: AUTO (dev detection), ON (force enable), OFF (force disable).
     */
    public enum Mode {
        AUTO,
        ON,
        OFF
    }

    public static class Panel {

        /**
         * Enable the panel and allow its API endpoints to respond.
         */
        private boolean enabled = true;

        /**
         * Disable browser-triggered actions for this panel while keeping read endpoints visible.
         */
        private boolean readOnly = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isReadOnly() {
            return readOnly;
        }

        public void setReadOnly(boolean readOnly) {
            this.readOnly = readOnly;
        }
    }

    public static class DevServices {

        /**
         * Allow BootUI to restart Testcontainers-backed services.
         */
        private boolean restartEnabled = false;

        /**
         * Maximum bytes returned by a single Dev Services log request.
         */
        private int logTailBytes = 64 * 1024;

        public boolean isRestartEnabled() {
            return restartEnabled;
        }

        public void setRestartEnabled(boolean restartEnabled) {
            this.restartEnabled = restartEnabled;
        }

        public int getLogTailBytes() {
            return logTailBytes;
        }

        public void setLogTailBytes(int logTailBytes) {
            this.logTailBytes = logTailBytes;
        }
    }

    public static class Cache {

        /**
         * Allow BootUI to clear application caches from the Cache panel.
         */
        private boolean clearEnabled = true;

        /**
         * Whether BootUI wraps {@code CacheManager} beans to capture hit/miss/put/evict/clear accesses
         * into the Live Activity panel's {@code CACHE} event type. Cache keys are always hashed, never
         * recorded raw, regardless of value exposure. When {@code false}, no {@code CacheManager} is
         * wrapped and cache accesses never appear in Live Activity.
         */
        private boolean activityCaptureEnabled = true;

        /**
         * Maximum number of recent cache accesses retained in the in-memory ring buffer feeding Live
         * Activity.
         */
        private int activityMaxEvents = 500;

        public boolean isClearEnabled() {
            return clearEnabled;
        }

        public void setClearEnabled(boolean clearEnabled) {
            this.clearEnabled = clearEnabled;
        }

        public boolean isActivityCaptureEnabled() {
            return activityCaptureEnabled;
        }

        public void setActivityCaptureEnabled(boolean activityCaptureEnabled) {
            this.activityCaptureEnabled = activityCaptureEnabled;
        }

        public int getActivityMaxEvents() {
            return activityMaxEvents;
        }

        public void setActivityMaxEvents(int activityMaxEvents) {
            this.activityMaxEvents = activityMaxEvents;
        }
    }

    public static class SecurityLogs {

        /**
         * Maximum number of recent audit events retained in a single Security Logs response.
         */
        private int maxLogs = 500;

        public int getMaxLogs() {
            return maxLogs;
        }

        public void setMaxLogs(int maxLogs) {
            this.maxLogs = maxLogs;
        }
    }

    public static class Exceptions {

        /**
         * Maximum number of distinct exception groups retained by the Exceptions panel. When the
         * limit is reached the group with the oldest most-recent occurrence is evicted.
         */
        private int maxGroups = 100;

        /**
         * Maximum number of recent occurrences retained per exception group.
         */
        private int maxOccurrencesPerGroup = 25;

        /**
         * Maximum number of stack-trace frames retained per exception (and per cause).
         */
        private int maxStackFrames = 50;

        public int getMaxGroups() {
            return maxGroups;
        }

        public void setMaxGroups(int maxGroups) {
            this.maxGroups = maxGroups;
        }

        public int getMaxOccurrencesPerGroup() {
            return maxOccurrencesPerGroup;
        }

        public void setMaxOccurrencesPerGroup(int maxOccurrencesPerGroup) {
            this.maxOccurrencesPerGroup = maxOccurrencesPerGroup;
        }

        public int getMaxStackFrames() {
            return maxStackFrames;
        }

        public void setMaxStackFrames(int maxStackFrames) {
            this.maxStackFrames = maxStackFrames;
        }
    }

    public static class Vulnerabilities {

        /**
         * Built-in vulnerability scanning provider ({@code osv} by default). Ignored when the application
         * registers a custom {@link io.github.jdubois.bootui.spi.VulnerabilityProvider} bean.
         */
        private String provider = "osv";

        /**
         * Provider-neutral gate allowing on-demand vulnerability scans.
         */
        private boolean enabled = true;

        /**
         * Allow on-demand vulnerability scans against OSV.dev (retained for compatibility when
         * {@code provider=osv}).
         */
        private boolean osvEnabled = true;

        /**
         * Timeout applied to each OSV request.
         */
        private Duration requestTimeout = Duration.ofSeconds(10);

        /**
         * Whole-scan deadline budget applied across OSV batch queries, advisory-detail fetches, and EPSS
         * enrichment; when exceeded, the scan degrades to {@code PARTIAL} while retaining advisories
         * fetched so far.
         */
        private Duration scanTimeout = Duration.ofSeconds(60);

        /**
         * Maximum number of dependency packages included in one OSV batch query. Packages beyond this bound
         * are reported as {@code scan.packagesSkipped} rather than silently dropped. The default is sized to
         * cover a typical Spring Boot application's full JAR set, which commonly exceeds 300 dependencies.
         */
        private int maxPackages = 500;

        /**
         * Maximum number of advisory details fetched after the package query.
         */
        private int maxAdvisories = 200;

        /**
         * Base URI of the OSV.dev API queried during a scan. Configurable mainly so tests can point at a
         * local stub; defaults to the public OSV endpoint, preserving the panel's existing network
         * behaviour, and matches the Quarkus adapter's {@code bootui.vulnerabilities.osv-base-uri} key.
         */
        private String osvBaseUri = "https://api.osv.dev";

        /**
         * Allow enriching CVE-aliased advisories with FIRST.org EPSS (exploit-probability) scores during a
         * scan. Defaults to {@code true} for {@code osv} and {@code false} for non-{@code osv} providers
         * unless explicitly configured, so private enterprise scans do not send matched CVE ids to a public
         * service unprompted.
         */
        private Boolean epssEnabled;

        /**
         * Base URI of the FIRST.org EPSS API queried during a scan. Configurable mainly so tests can point
         * at a local stub; defaults to the public EPSS endpoint, and matches the Quarkus adapter's
         * {@code bootui.vulnerabilities.epss-base-uri} key.
         */
        private String epssBaseUri = "https://api.first.org";

        /**
         * CycloneDX VEX JSON file holding vulnerability triage decisions, resolved against the working directory.
         * It is meant to be committed with the project so the team and VEX-aware tools share the decisions.
         */
        private String vexFile = "bootui-vex.cdx.json";

        private NexusIq nexusIq = new NexusIq();

        private DependencyTrack dependencyTrack = new DependencyTrack();

        private Snyk snyk = new Snyk();

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider == null || provider.isBlank() ? "osv" : provider.trim();
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isScanningEnabled() {
            return enabled
                    && (!io.github.jdubois.bootui.engine.vulnerabilities.VulnerabilityProviders.isOsv(provider)
                            || osvEnabled);
        }

        public String disabledScanMessage(String scannerDisplayName) {
            if (!enabled) {
                return scannerDisplayName
                        + " scanning is disabled. Set bootui.vulnerabilities.enabled=true to allow on-demand scans.";
            }
            return "OSV scanning is disabled. Set bootui.vulnerabilities.osv-enabled=true to allow on-demand scans.";
        }

        public boolean isOsvEnabled() {
            return osvEnabled;
        }

        public void setOsvEnabled(boolean osvEnabled) {
            this.osvEnabled = osvEnabled;
        }

        public Duration getRequestTimeout() {
            return requestTimeout;
        }

        public void setRequestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
        }

        public Duration getScanTimeout() {
            return scanTimeout;
        }

        public void setScanTimeout(Duration scanTimeout) {
            this.scanTimeout = scanTimeout == null || scanTimeout.isNegative() || scanTimeout.isZero()
                    ? Duration.ofSeconds(60)
                    : scanTimeout;
        }

        public int getMaxPackages() {
            return maxPackages;
        }

        public void setMaxPackages(int maxPackages) {
            this.maxPackages = maxPackages;
        }

        public int getMaxAdvisories() {
            return maxAdvisories;
        }

        public void setMaxAdvisories(int maxAdvisories) {
            this.maxAdvisories = maxAdvisories;
        }

        public String getOsvBaseUri() {
            return osvBaseUri;
        }

        public void setOsvBaseUri(String osvBaseUri) {
            this.osvBaseUri = osvBaseUri;
        }

        public boolean isEpssEnabled() {
            return epssEnabled != null
                    ? epssEnabled
                    : io.github.jdubois.bootui.engine.vulnerabilities.VulnerabilityProviders.isOsv(provider);
        }

        public Boolean epssEnabledOverride() {
            return epssEnabled;
        }

        public void setEpssEnabled(boolean epssEnabled) {
            this.epssEnabled = epssEnabled;
        }

        public String getEpssBaseUri() {
            return epssBaseUri;
        }

        public void setEpssBaseUri(String epssBaseUri) {
            this.epssBaseUri = epssBaseUri;
        }

        public String getVexFile() {
            return vexFile;
        }

        public void setVexFile(String vexFile) {
            this.vexFile = vexFile;
        }

        public NexusIq getNexusIq() {
            return nexusIq;
        }

        public void setNexusIq(NexusIq nexusIq) {
            this.nexusIq = nexusIq == null ? new NexusIq() : nexusIq;
        }

        public DependencyTrack getDependencyTrack() {
            return dependencyTrack;
        }

        public void setDependencyTrack(DependencyTrack dependencyTrack) {
            this.dependencyTrack = dependencyTrack == null ? new DependencyTrack() : dependencyTrack;
        }

        public Snyk getSnyk() {
            return snyk;
        }

        public void setSnyk(Snyk snyk) {
            this.snyk = snyk == null ? new Snyk() : snyk;
        }
    }

    public static class NexusIq {

        private String baseUri;
        private String username;
        private String token;
        private String applicationId;
        private String stageId;

        public String getBaseUri() {
            return baseUri;
        }

        public void setBaseUri(String baseUri) {
            this.baseUri = baseUri;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }

        public String getApplicationId() {
            return applicationId;
        }

        public void setApplicationId(String applicationId) {
            this.applicationId = applicationId;
        }

        public String getStageId() {
            return stageId;
        }

        public void setStageId(String stageId) {
            this.stageId = stageId;
        }
    }

    public static class DependencyTrack {

        private String baseUri;
        private String apiKey;
        private String projectUuid;
        private String projectName;
        private String projectVersion;
        private boolean uploadBom;
        private boolean autoCreate;
        private boolean includeSuppressed;

        public String getBaseUri() {
            return baseUri;
        }

        public void setBaseUri(String baseUri) {
            this.baseUri = baseUri;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getProjectUuid() {
            return projectUuid;
        }

        public void setProjectUuid(String projectUuid) {
            this.projectUuid = projectUuid;
        }

        public String getProjectName() {
            return projectName;
        }

        public void setProjectName(String projectName) {
            this.projectName = projectName;
        }

        public String getProjectVersion() {
            return projectVersion;
        }

        public void setProjectVersion(String projectVersion) {
            this.projectVersion = projectVersion;
        }

        public boolean isUploadBom() {
            return uploadBom;
        }

        public void setUploadBom(boolean uploadBom) {
            this.uploadBom = uploadBom;
        }

        public boolean isAutoCreate() {
            return autoCreate;
        }

        public void setAutoCreate(boolean autoCreate) {
            this.autoCreate = autoCreate;
        }

        public boolean isIncludeSuppressed() {
            return includeSuppressed;
        }

        public void setIncludeSuppressed(boolean includeSuppressed) {
            this.includeSuppressed = includeSuppressed;
        }
    }

    public static class Snyk {

        private String baseUri = "https://api.snyk.io/rest";
        private String token;
        private String orgId;
        private String apiVersion = "2026-09-09";

        public String getBaseUri() {
            return baseUri;
        }

        public void setBaseUri(String baseUri) {
            this.baseUri = baseUri;
        }

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }

        public String getOrgId() {
            return orgId;
        }

        public void setOrgId(String orgId) {
            this.orgId = orgId;
        }

        public String getApiVersion() {
            return apiVersion;
        }

        public void setApiVersion(String apiVersion) {
            this.apiVersion = apiVersion;
        }
    }

    public static class Graalvm {

        /**
         * Allow the GraalVM dependency survey to look up Oracle's GraalVM reachability metadata
         * repository for per-version coverage of classpath dependencies. The lookup is the panel's
         * only outbound network call and is performed only during a user-initiated dependency scan.
         */
        private boolean repositoryLookupEnabled = true;

        /**
         * Timeout applied to each reachability metadata repository request.
         */
        private Duration repositoryLookupTimeout = Duration.ofSeconds(2);

        /**
         * Maximum number of distinct dependency coordinates looked up against the reachability
         * metadata repository in a single scan.
         */
        private int maxRepositoryLookups = 500;

        public boolean isRepositoryLookupEnabled() {
            return repositoryLookupEnabled;
        }

        public void setRepositoryLookupEnabled(boolean repositoryLookupEnabled) {
            this.repositoryLookupEnabled = repositoryLookupEnabled;
        }

        public Duration getRepositoryLookupTimeout() {
            return repositoryLookupTimeout;
        }

        public void setRepositoryLookupTimeout(Duration repositoryLookupTimeout) {
            this.repositoryLookupTimeout = repositoryLookupTimeout;
        }

        public int getMaxRepositoryLookups() {
            return maxRepositoryLookups;
        }

        public void setMaxRepositoryLookups(int maxRepositoryLookups) {
            this.maxRepositoryLookups = maxRepositoryLookups;
        }
    }

    public static class HttpExchanges {

        /**
         * Maximum number of HTTP exchanges retained in the in-memory repository.
         */
        private int maxExchanges = 200;

        /**
         * Percentage of the retained exchanges reserved for the most recent 5xx and slow exchanges
         * (at or above {@code bootui.activity.request-slow-threshold-ms}), so routine traffic is
         * evicted first. Taken out of {@code max-exchanges}, never added to it. Set to {@code 0} to
         * evict strictly oldest first. Applies only when BootUI owns the repository.
         */
        private int reservedSharePercent = 25;

        /**
         * Emit the {@code X-BootUI-Request-Id} response header on loopback and trusted-peer
         * application responses while the HTTP Exchanges panel is enabled, so browser DevTools and
         * automated browser agents can open the request's profile directly by id.
         */
        private boolean exposeRequestIdHeader = true;

        public int getMaxExchanges() {
            return maxExchanges;
        }

        public void setMaxExchanges(int maxExchanges) {
            this.maxExchanges = maxExchanges;
        }

        public int getReservedSharePercent() {
            return reservedSharePercent;
        }

        public void setReservedSharePercent(int reservedSharePercent) {
            this.reservedSharePercent = reservedSharePercent;
        }

        public boolean isExposeRequestIdHeader() {
            return exposeRequestIdHeader;
        }

        public void setExposeRequestIdHeader(boolean exposeRequestIdHeader) {
            this.exposeRequestIdHeader = exposeRequestIdHeader;
        }
    }

    public static class LogTail {

        /**
         * Approximate retained-byte budget for the in-memory Log Tail ring buffer, bounding it alongside
         * its fixed line cap (oldest evicted first when either bound trips). {@code 0} (the default) means
         * unbounded — preserving the Spring adapter's historical behaviour — and matches the Quarkus
         * adapter's {@code bootui.log-tail.max-bytes} default, so the same key sizes the buffer identically
         * on both frameworks.
         */
        private long maxBytes = 0;

        public long getMaxBytes() {
            return maxBytes;
        }

        public void setMaxBytes(long maxBytes) {
            this.maxBytes = maxBytes;
        }
    }

    public static class Postgresql {

        /** Maximum session rows per datasource. Must be between 1 and 2147483646; requires restart. */
        private int maxSessions = 100;
        /** Maximum statements ranked by total execution time. Must be between 1 and 2147483646; requires restart. */
        private int maxStatements = 100;
        /** Maximum index rows per datasource. Must be between 1 and 2147483646; requires restart. */
        private int maxIndexes = 500;
        /** Maximum table rows per datasource. Must be between 1 and 2147483646; requires restart. */
        private int maxTables = 200;
        /** Maximum autovacuum table rows per datasource. Must be between 1 and 2147483646; requires restart. */
        private int maxVacuumTables = 200;
        /** Maximum replica rows per datasource. Must be between 1 and 2147483646; requires restart. */
        private int maxReplicas = 10;
        /** Maximum curated setting rows per datasource. Must be between 1 and 2147483646; requires restart. */
        private int maxSettings = 40;

        public int getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(int maxSessions) {
            this.maxSessions = PostgresRowLimits.requireValid("bootui.postgresql.max-sessions", maxSessions);
        }

        public int getMaxStatements() {
            return maxStatements;
        }

        public void setMaxStatements(int maxStatements) {
            this.maxStatements = PostgresRowLimits.requireValid("bootui.postgresql.max-statements", maxStatements);
        }

        public int getMaxIndexes() {
            return maxIndexes;
        }

        public void setMaxIndexes(int maxIndexes) {
            this.maxIndexes = PostgresRowLimits.requireValid("bootui.postgresql.max-indexes", maxIndexes);
        }

        public int getMaxTables() {
            return maxTables;
        }

        public void setMaxTables(int maxTables) {
            this.maxTables = PostgresRowLimits.requireValid("bootui.postgresql.max-tables", maxTables);
        }

        public int getMaxVacuumTables() {
            return maxVacuumTables;
        }

        public void setMaxVacuumTables(int maxVacuumTables) {
            this.maxVacuumTables =
                    PostgresRowLimits.requireValid("bootui.postgresql.max-vacuum-tables", maxVacuumTables);
        }

        public int getMaxReplicas() {
            return maxReplicas;
        }

        public void setMaxReplicas(int maxReplicas) {
            this.maxReplicas = PostgresRowLimits.requireValid("bootui.postgresql.max-replicas", maxReplicas);
        }

        public int getMaxSettings() {
            return maxSettings;
        }

        public void setMaxSettings(int maxSettings) {
            this.maxSettings = PostgresRowLimits.requireValid("bootui.postgresql.max-settings", maxSettings);
        }
    }

    public static class Mysql {

        /** Maximum session rows per datasource; positive and below 2147483647. Requires restart. */
        private int maxSessions = 100;
        /** Maximum normalized statements ranked by total execution time. Requires restart. */
        private int maxStatements = 100;
        /** Maximum index activity rows per datasource. Requires restart. */
        private int maxIndexes = 500;
        /** Maximum table rows per datasource. Requires restart. */
        private int maxTables = 200;
        /** Maximum lock-wait observations per datasource. Requires restart. */
        private int maxLockWaits = 100;
        /** Maximum local replication channels per datasource. Requires restart. */
        private int maxReplicationChannels = 10;
        /** Maximum displayed settings from the fixed allow-list. Requires restart. */
        private int maxSettings = 40;

        public int getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(int value) {
            maxSessions = MySqlRowLimits.requireValid("bootui.mysql.max-sessions", value);
        }

        public int getMaxStatements() {
            return maxStatements;
        }

        public void setMaxStatements(int value) {
            maxStatements = MySqlRowLimits.requireValid("bootui.mysql.max-statements", value);
        }

        public int getMaxIndexes() {
            return maxIndexes;
        }

        public void setMaxIndexes(int value) {
            maxIndexes = MySqlRowLimits.requireValid("bootui.mysql.max-indexes", value);
        }

        public int getMaxTables() {
            return maxTables;
        }

        public void setMaxTables(int value) {
            maxTables = MySqlRowLimits.requireValid("bootui.mysql.max-tables", value);
        }

        public int getMaxLockWaits() {
            return maxLockWaits;
        }

        public void setMaxLockWaits(int value) {
            maxLockWaits = MySqlRowLimits.requireValid("bootui.mysql.max-lock-waits", value);
        }

        public int getMaxReplicationChannels() {
            return maxReplicationChannels;
        }

        public void setMaxReplicationChannels(int value) {
            maxReplicationChannels = MySqlRowLimits.requireValid("bootui.mysql.max-replication-channels", value);
        }

        public int getMaxSettings() {
            return maxSettings;
        }

        public void setMaxSettings(int value) {
            maxSettings = MySqlRowLimits.requireValid("bootui.mysql.max-settings", value);
        }
    }

    public static class Oracle {

        /** Maximum session rows per datasource; positive and below 2147483647. Requires restart. */
        private int maxSessions = 100;
        /** Maximum statements ranked by total elapsed time per datasource. Requires restart. */
        private int maxStatements = 100;
        /** Maximum foreground non-idle wait events per datasource. Requires restart. */
        private int maxWaits = 50;
        /** Maximum index rows per datasource. Requires restart. */
        private int maxIndexes = 500;
        /** Maximum table rows per datasource. Requires restart. */
        private int maxTables = 200;
        /** Maximum tablespace rows per datasource. Requires restart. */
        private int maxTablespaces = 50;
        /** Maximum contending enqueue lock rows per datasource. Requires restart. */
        private int maxLocks = 100;
        /** Maximum displayed settings and NLS entries per datasource. Requires restart. */
        private int maxSettings = 40;

        public int getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(int value) {
            maxSessions = OracleRowLimits.requireValid("bootui.oracle.max-sessions", value);
        }

        public int getMaxStatements() {
            return maxStatements;
        }

        public void setMaxStatements(int value) {
            maxStatements = OracleRowLimits.requireValid("bootui.oracle.max-statements", value);
        }

        public int getMaxWaits() {
            return maxWaits;
        }

        public void setMaxWaits(int value) {
            maxWaits = OracleRowLimits.requireValid("bootui.oracle.max-waits", value);
        }

        public int getMaxIndexes() {
            return maxIndexes;
        }

        public void setMaxIndexes(int value) {
            maxIndexes = OracleRowLimits.requireValid("bootui.oracle.max-indexes", value);
        }

        public int getMaxTables() {
            return maxTables;
        }

        public void setMaxTables(int value) {
            maxTables = OracleRowLimits.requireValid("bootui.oracle.max-tables", value);
        }

        public int getMaxTablespaces() {
            return maxTablespaces;
        }

        public void setMaxTablespaces(int value) {
            maxTablespaces = OracleRowLimits.requireValid("bootui.oracle.max-tablespaces", value);
        }

        public int getMaxLocks() {
            return maxLocks;
        }

        public void setMaxLocks(int value) {
            maxLocks = OracleRowLimits.requireValid("bootui.oracle.max-locks", value);
        }

        public int getMaxSettings() {
            return maxSettings;
        }

        public void setMaxSettings(int value) {
            maxSettings = OracleRowLimits.requireValid("bootui.oracle.max-settings", value);
        }
    }

    public static class SqlTrace {

        /**
         * Whether BootUI wraps {@code DataSource} beans with its hand-written JDBC tracing
         * proxy to capture executed SQL. When {@code false}, no data source is wrapped.
         */
        private boolean enabled = true;

        /**
         * Whether new executions are recorded into the in-memory buffer. Recording can be
         * paused and resumed at runtime from the panel without unwrapping {@code DataSource}
         * beans; this sets the initial state.
         */
        private boolean recording = true;

        /**
         * Whether bound statement parameters are captured alongside the SQL text. Off by
         * default because parameter values may contain sensitive data; metadata-only value
         * exposure additionally suppresses parameters even when this is enabled.
         */
        private boolean captureParameters = false;

        /**
         * Whether each captured statement records the first application stack frame that
         * triggered it (e.g. {@code OrderRepository.findByCustomer(OrderRepository.java:42)}),
         * shown per execution and aggregated per group so a flagged N+1 group shows exactly
         * where in the code to go fix it. On by default: unlike bound parameters, a call site
         * names only the application's own code (class/method/line), never a value, so it
         * carries no sensitive-data risk — this toggle is purely about the small per-statement
         * stack-walk cost, not privacy.
         */
        private boolean captureCallSite = true;

        /**
         * Maximum number of executed statements retained in the in-memory ring buffer.
         */
        private int maxEntries = 200;

        /**
         * Executions taking at least this many milliseconds are flagged as slow. Set to
         * {@code 0} to disable slow-query flagging.
         */
        private long slowQueryThresholdMillis = 100;

        /**
         * Percentage of the retained executions reserved for the most recent failed and slow
         * executions, so routine executions are evicted first. Taken out of {@code max-entries},
         * never added to it. Set to {@code 0} to evict strictly oldest first.
         */
        private int reservedSharePercent = 25;

        /**
         * Maximum retained SQL text length; longer statements are truncated.
         */
        private int maxSqlLength = 2000;

        /**
         * Maximum retained length of a single captured parameter value.
         */
        private int maxParameterLength = 200;

        /**
         * Number of times an identical {@code SELECT} must repeat within the buffer before it
         * is flagged as a likely N+1 access pattern. Minimum {@code 2}.
         */
        private int nPlusOneThreshold = 5;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isRecording() {
            return recording;
        }

        public void setRecording(boolean recording) {
            this.recording = recording;
        }

        public boolean isCaptureParameters() {
            return captureParameters;
        }

        public void setCaptureParameters(boolean captureParameters) {
            this.captureParameters = captureParameters;
        }

        public boolean isCaptureCallSite() {
            return captureCallSite;
        }

        public void setCaptureCallSite(boolean captureCallSite) {
            this.captureCallSite = captureCallSite;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public long getSlowQueryThresholdMillis() {
            return slowQueryThresholdMillis;
        }

        public void setSlowQueryThresholdMillis(long slowQueryThresholdMillis) {
            this.slowQueryThresholdMillis = slowQueryThresholdMillis;
        }

        public int getReservedSharePercent() {
            return reservedSharePercent;
        }

        public void setReservedSharePercent(int reservedSharePercent) {
            this.reservedSharePercent = reservedSharePercent;
        }

        public int getMaxSqlLength() {
            return maxSqlLength;
        }

        public void setMaxSqlLength(int maxSqlLength) {
            this.maxSqlLength = maxSqlLength;
        }

        public int getMaxParameterLength() {
            return maxParameterLength;
        }

        public void setMaxParameterLength(int maxParameterLength) {
            this.maxParameterLength = maxParameterLength;
        }

        public int getNPlusOneThreshold() {
            return nPlusOneThreshold;
        }

        public void setNPlusOneThreshold(int nPlusOneThreshold) {
            this.nPlusOneThreshold = nPlusOneThreshold;
        }
    }

    public static class Transactions {

        /**
         * Whether BootUI registers its transaction-execution listener against {@code
         * PlatformTransactionManager} beans to capture transaction boundaries. When {@code false}, no
         * listener is registered.
         */
        private boolean enabled = true;

        /**
         * Whether new transactions are recorded into the in-memory buffer. Recording can be paused
         * and resumed at runtime from the panel without unregistering the listener; this sets the
         * initial state.
         */
        private boolean recording = true;

        /**
         * Maximum number of completed transactions retained in the in-memory ring buffer.
         */
        private int maxEntries = 200;

        /**
         * Transactions taking at least this many milliseconds are flagged as slow. Set to {@code 0}
         * to disable slow-transaction flagging.
         */
        private long slowTransactionThresholdMillis = 200;

        /**
         * Transactions taking at least this many milliseconds are flagged as holding a pooled
         * connection too long. Set to {@code 0} to disable connection-hold flagging.
         */
        private long connectionHoldThresholdMillis = 500;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isRecording() {
            return recording;
        }

        public void setRecording(boolean recording) {
            this.recording = recording;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public long getSlowTransactionThresholdMillis() {
            return slowTransactionThresholdMillis;
        }

        public void setSlowTransactionThresholdMillis(long slowTransactionThresholdMillis) {
            this.slowTransactionThresholdMillis = slowTransactionThresholdMillis;
        }

        public long getConnectionHoldThresholdMillis() {
            return connectionHoldThresholdMillis;
        }

        public void setConnectionHoldThresholdMillis(long connectionHoldThresholdMillis) {
            this.connectionHoldThresholdMillis = connectionHoldThresholdMillis;
        }
    }

    public static class RestClientTrace {

        /**
         * Whether BootUI instruments Spring's {@code RestClient}, {@code RestTemplate}, and
         * {@code WebClient} beans to capture outbound HTTP calls. When {@code false}, no
         * customizer is registered.
         */
        private boolean enabled = true;

        /**
         * Whether new calls are recorded into the in-memory buffer. Recording can be paused
         * and resumed at runtime from the panel without removing the client instrumentation;
         * this sets the initial state.
         */
        private boolean recording = true;

        /**
         * Whether request headers are captured alongside each call. Off by default because
         * header values may contain sensitive data; when enabled, values are captured as-is
         * (subject to truncation) and then masked by header name (e.g. {@code Authorization})
         * at read/report time according to the live exposure policy.
         */
        private boolean captureHeaders = false;

        /**
         * Whether each captured call records the first application stack frame that triggered
         * it (e.g. {@code OrderClient.findAll(OrderClient.java:42)}), shown per call and
         * aggregated per group so a flagged chatty group shows exactly where in the code to go
         * fix it. On by default: unlike headers, a call site names only the application's own
         * code (class/method/line), never a value, so it carries no sensitive-data risk — this
         * toggle is purely about the small per-call stack-walk cost, not privacy.
         */
        private boolean captureCallSite = true;

        /**
         * Maximum number of outbound calls retained in the in-memory ring buffer.
         */
        private int maxEntries = 200;

        /**
         * Calls taking at least this many milliseconds are flagged as slow. Set to {@code 0} to
         * disable slow-call flagging. Defaults higher than SQL Trace's threshold since outbound
         * HTTP calls are typically slower than a single SQL execution.
         */
        private long slowCallThresholdMillis = 1000;

        /**
         * Percentage of the retained calls reserved for the most recent failed, error-response
         * ({@code 4xx}/{@code 5xx}), and slow calls, so routine calls are evicted first. Taken out
         * of {@code max-entries}, never added to it. Set to {@code 0} to evict strictly oldest first.
         */
        private int reservedSharePercent = 25;

        /**
         * Maximum retained length of the request URI and path; longer values are truncated.
         */
        private int maxUriLength = 2000;

        /**
         * Maximum retained length of a single captured header value.
         */
        private int maxHeaderValueLength = 200;

        /**
         * Number of calls to the same method/host/path (with numeric and UUID path segments
         * normalized) within the buffer before the group is flagged as a likely chatty
         * (repeated-call) access pattern. Minimum {@code 2}.
         */
        private int chattyCallThreshold = 5;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isRecording() {
            return recording;
        }

        public void setRecording(boolean recording) {
            this.recording = recording;
        }

        public boolean isCaptureHeaders() {
            return captureHeaders;
        }

        public void setCaptureHeaders(boolean captureHeaders) {
            this.captureHeaders = captureHeaders;
        }

        public boolean isCaptureCallSite() {
            return captureCallSite;
        }

        public void setCaptureCallSite(boolean captureCallSite) {
            this.captureCallSite = captureCallSite;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public long getSlowCallThresholdMillis() {
            return slowCallThresholdMillis;
        }

        public void setSlowCallThresholdMillis(long slowCallThresholdMillis) {
            this.slowCallThresholdMillis = slowCallThresholdMillis;
        }

        public int getReservedSharePercent() {
            return reservedSharePercent;
        }

        public void setReservedSharePercent(int reservedSharePercent) {
            this.reservedSharePercent = reservedSharePercent;
        }

        public int getMaxUriLength() {
            return maxUriLength;
        }

        public void setMaxUriLength(int maxUriLength) {
            this.maxUriLength = maxUriLength;
        }

        public int getMaxHeaderValueLength() {
            return maxHeaderValueLength;
        }

        public void setMaxHeaderValueLength(int maxHeaderValueLength) {
            this.maxHeaderValueLength = maxHeaderValueLength;
        }

        public int getChattyCallThreshold() {
            return chattyCallThreshold;
        }

        public void setChattyCallThreshold(int chattyCallThreshold) {
            this.chattyCallThreshold = chattyCallThreshold;
        }
    }

    public static class HypersistenceOptimizer {

        /**
         * Whether BootUI attaches to an already-created, application-managed Hypersistence Optimizer to show its
         * retained findings in the Hibernate and Database panels and its new runtime events in Live Activity. Off by
         * default: when {@code false}, BootUI registers no bean post-processor or Optimizer event handler and keeps no
         * Optimizer data. BootUI never creates an Optimizer and has no effect when the Optimizer is absent.
         */
        private boolean enabled;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class Kafka {

        /**
         * Whether BootUI captures {@code KafkaTemplate} sends and {@code @KafkaListener} deliveries
         * into the Live Activity stream as {@code MESSAGING} entries. When {@code false}, no
         * {@code KafkaTemplate}/listener container factory bean is post-processed. Only takes effect
         * when {@code spring-kafka} is on the classpath.
         */
        private boolean enabled = true;

        /**
         * Whether a SHA-256 hash of the message key is retained alongside each captured entry (truncated
         * to {@link #maxKeyLength}). The raw key is never retained. On by default since a Kafka key is
         * typically a correlation/partitioning id rather than a secret, but this lets an application
         * disable even the hash when its keys carry sensitive data. The message value/payload is never
         * captured at all.
         */
        private boolean captureKey = true;

        /**
         * Maximum number of captured messages retained in the in-memory ring buffer.
         */
        private int maxEntries = 200;

        /**
         * Maximum retained length of the message key's hex-encoded SHA-256 hash.
         */
        private int maxKeyLength = 16;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isCaptureKey() {
            return captureKey;
        }

        public void setCaptureKey(boolean captureKey) {
            this.captureKey = captureKey;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public int getMaxKeyLength() {
            return maxKeyLength;
        }

        public void setMaxKeyLength(int maxKeyLength) {
            this.maxKeyLength = maxKeyLength;
        }
    }

    /**
     * JMS message capture settings for the Live Activity stream's {@code MESSAGING} entries.
     */
    public static class Jms {

        /**
         * Whether BootUI captures {@link org.springframework.jms.core.JmsTemplate} sends and
         * {@code @JmsListener} deliveries into the Live Activity stream as {@code MESSAGING}
         * entries. When {@code false}, no JMS bean is post-processed. Only takes effect when
         * {@code spring-jms} is on the classpath.
         */
        private boolean enabled = true;

        /**
         * Whether a provider-assigned JMS message ID is retained as a truncated SHA-256 hash. The
         * raw message ID is never stored.
         */
        private boolean captureMessageId = true;

        /** Maximum number of JMS messages retained in the in-memory ring buffer. */
        private int maxEntries = 200;

        /** Maximum retained length of the JMS message ID's hex-encoded SHA-256 hash. */
        private int maxMessageIdLength = 16;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isCaptureMessageId() {
            return captureMessageId;
        }

        public void setCaptureMessageId(boolean captureMessageId) {
            this.captureMessageId = captureMessageId;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public int getMaxMessageIdLength() {
            return maxMessageIdLength;
        }

        public void setMaxMessageIdLength(int maxMessageIdLength) {
            this.maxMessageIdLength = maxMessageIdLength;
        }
    }

    /**
     * WebSockets panel settings: capture toggle and the panel's independent result caps.
     *
     * <p>Frame <em>metadata</em> only — direction, kind, destination, and byte count. BootUI never
     * captures, buffers, logs, or serializes a WebSocket message payload, so there is deliberately no
     * property to turn payload capture on.</p>
     */
    public static class WebSockets {

        /**
         * Whether the WebSockets panel installs its capture bindings at all. When {@code false} no
         * decorator or channel interceptor is contributed, and the panel reports endpoints only.
         */
        private boolean enabled = true;

        /** Whether activity capture starts in the recording state. Toggleable at runtime from the panel. */
        private boolean capturing = true;

        /** Maximum number of endpoints serialized into one report. */
        private int maxEndpoints = 200;

        /** Maximum number of sessions serialized into one report. */
        private int maxSessions = 200;

        /** Maximum number of STOMP subscriptions serialized into one report. */
        private int maxSubscriptions = 500;

        /** Maximum number of activity entries retained in the bounded in-memory buffer. */
        private int maxActivityEntries = 500;

        /** Maximum number of sessions for which per-session counters are retained. */
        private int maxTrackedSessions = 2000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isCapturing() {
            return capturing;
        }

        public void setCapturing(boolean capturing) {
            this.capturing = capturing;
        }

        public int getMaxEndpoints() {
            return maxEndpoints;
        }

        public void setMaxEndpoints(int maxEndpoints) {
            this.maxEndpoints = maxEndpoints;
        }

        public int getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(int maxSessions) {
            this.maxSessions = maxSessions;
        }

        public int getMaxSubscriptions() {
            return maxSubscriptions;
        }

        public void setMaxSubscriptions(int maxSubscriptions) {
            this.maxSubscriptions = maxSubscriptions;
        }

        public int getMaxActivityEntries() {
            return maxActivityEntries;
        }

        public void setMaxActivityEntries(int maxActivityEntries) {
            this.maxActivityEntries = maxActivityEntries;
        }

        public int getMaxTrackedSessions() {
            return maxTrackedSessions;
        }

        public void setMaxTrackedSessions(int maxTrackedSessions) {
            this.maxTrackedSessions = maxTrackedSessions;
        }
    }

    /**
     * Fault Tolerance policy capture settings for the Fault Tolerance panel and the Live Activity stream's
     * {@code FAULT_TOLERANCE} entries.
     *
     * <p>Reading declared policies never depends on these settings: they only control the bounded, in-memory
     * capture of runtime outcomes. Capture is metadata-only — a policy name, its type, the attempt number and
     * the failing exception's class name — and BootUI never alters a policy or forces one to trip.</p>
     */
    public static class FaultTolerance {

        /**
         * Whether BootUI subscribes to the fault tolerance libraries' own event publishers and listeners. When
         * {@code false}, declared policies are still listed but no outcome is captured and no
         * {@code FAULT_TOLERANCE} entry reaches Live Activity.
         */
        private boolean enabled = true;

        /** Maximum number of captured fault tolerance outcomes retained in the in-memory ring buffer. */
        private int maxEvents = 200;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxEvents() {
            return maxEvents;
        }

        public void setMaxEvents(int maxEvents) {
            this.maxEvents = maxEvents;
        }
    }

    /**
     * RabbitMQ (AMQP) message capture settings, feeding the Live Activity stream's
     * {@code MESSAGING} entries (exactly like {@link Kafka}).
     */
    public static class Rabbitmq {
        /**
         * Whether BootUI captures {@code RabbitTemplate} publishes and
         * {@code @RabbitListener} deliveries into the Live Activity stream as
         * {@code MESSAGING} entries. When {@code false}, no {@code RabbitTemplate}/listener
         * container factory bean is post-processed. Only takes effect when
         * {@code spring-boot-starter-amqp} (and thus {@code spring-rabbit}) is on the
         * classpath.
         */
        private boolean enabled = true;

        /**
         * Whether the AMQP correlation ID is retained (as a short SHA-256 hash, truncated to
         * {@link #maxCorrelationIdLength}) alongside each captured entry. Off by default since
         * correlation IDs in AMQP messages can carry business-sensitive identifiers (order IDs,
         * user IDs, etc.). When enabled, only the hash is stored — never the raw value.
         */
        private boolean captureCorrelationId = false;

        /**
         * Maximum number of captured messages retained in the in-memory ring buffer.
         */
        private int maxEntries = 200;

        /**
         * Maximum retained length of a captured correlation ID hash; longer hashes are
         * truncated.
         */
        private int maxCorrelationIdLength = 16;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isCaptureCorrelationId() {
            return captureCorrelationId;
        }

        public void setCaptureCorrelationId(boolean captureCorrelationId) {
            this.captureCorrelationId = captureCorrelationId;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public int getMaxCorrelationIdLength() {
            return maxCorrelationIdLength;
        }

        public void setMaxCorrelationIdLength(int maxCorrelationIdLength) {
            this.maxCorrelationIdLength = maxCorrelationIdLength;
        }
    }

    public static class HttpSessions {

        /**
         * Maximum number of active HTTP sessions returned by the HTTP Sessions panel.
         */
        private int maxSessions = 50;

        public int getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(int maxSessions) {
            this.maxSessions = maxSessions;
        }
    }

    /** Static acquisition and retention limits, validated when the lazy thread reader is created. */
    public static class Threads {
        private int maxThreads = 2048;
        private int maxStackDepth = 128;
        private int maxOwnedLocks = 256;
        private long captureDeadlineMillis = 2000;
        private boolean includeSynchronizers;
        private int maxCaptures = 6;
        private long maxRetainedBytes = 16 * 1024 * 1024L;
        private long maxCaptureBytes = 4 * 1024 * 1024L;
        private long ttlMillis = 300_000;
        private int observationSamples = 3;
        private long observationIntervalMillis = 5000;

        public int getMaxThreads() {
            return maxThreads;
        }

        public void setMaxThreads(int value) {
            maxThreads = value;
        }

        public int getMaxStackDepth() {
            return maxStackDepth;
        }

        public void setMaxStackDepth(int value) {
            maxStackDepth = value;
        }

        public int getMaxOwnedLocks() {
            return maxOwnedLocks;
        }

        public void setMaxOwnedLocks(int value) {
            maxOwnedLocks = value;
        }

        public long getCaptureDeadlineMillis() {
            return captureDeadlineMillis;
        }

        public void setCaptureDeadlineMillis(long value) {
            captureDeadlineMillis = value;
        }

        public boolean isIncludeSynchronizers() {
            return includeSynchronizers;
        }

        public void setIncludeSynchronizers(boolean value) {
            includeSynchronizers = value;
        }

        public int getMaxCaptures() {
            return maxCaptures;
        }

        public void setMaxCaptures(int value) {
            maxCaptures = value;
        }

        public long getMaxRetainedBytes() {
            return maxRetainedBytes;
        }

        public void setMaxRetainedBytes(long value) {
            maxRetainedBytes = value;
        }

        public long getMaxCaptureBytes() {
            return maxCaptureBytes;
        }

        public void setMaxCaptureBytes(long value) {
            maxCaptureBytes = value;
        }

        public long getTtlMillis() {
            return ttlMillis;
        }

        public void setTtlMillis(long value) {
            ttlMillis = value;
        }

        public int getObservationSamples() {
            return observationSamples;
        }

        public void setObservationSamples(int value) {
            observationSamples = value;
        }

        public long getObservationIntervalMillis() {
            return observationIntervalMillis;
        }

        public void setObservationIntervalMillis(long value) {
            observationIntervalMillis = value;
        }
    }

    /** Memory Advisor settings. */
    public static class Memory {

        /** Default for explicit Memory scans; a REST request can override it for one scan. */
        private boolean includeHistogram = true;

        public boolean isIncludeHistogram() {
            return includeHistogram;
        }

        public void setIncludeHistogram(boolean includeHistogram) {
            this.includeHistogram = includeHistogram;
        }
    }

    /**
     * Heap Dump panel settings.
     *
     * <p>A heap dump is a sensitive artifact: it contains plaintext secrets (passwords,
     * tokens, PII) pulled from live memory and bypasses BootUI's value masking. BootUI
     * writes dumps to a local directory and never exposes them over HTTP unless raw
     * download is explicitly enabled. Capture and delete are mutating actions, so they are
     * blocked when the panel or BootUI is read-only.</p>
     */
    public static class HeapDump {

        /**
         * Allow on-demand heap dump capture. When {@code false}, the panel still exposes the
         * live class histogram analysis but the capture endpoint is rejected.
         */
        private boolean captureEnabled = true;

        /**
         * Allow downloading the raw {@code .hprof} file over HTTP. Disabled by default because
         * the raw dump contains unmasked secrets.
         */
        private boolean allowRawDownload = false;

        /**
         * Directory where captured heap dumps are written.
         */
        private String outputDir = ".bootui/heap-dumps";

        /**
         * Maximum number of heap dump files retained on disk. Oldest dumps are deleted first.
         */
        private int maxDumps = 5;

        /**
         * Maximum number of classes retained in memory after a histogram analysis, ordered by
         * retained bytes. Capping this value prevents very large heaps from exhausting memory.
         * Must be &ge; {@code top-classes}.
         */
        private int maxClasses = 1000;

        /**
         * Maximum number of classes returned in the class histogram, ordered by retained bytes.
         */
        private int topClasses = 25;

        public boolean isCaptureEnabled() {
            return captureEnabled;
        }

        public void setCaptureEnabled(boolean captureEnabled) {
            this.captureEnabled = captureEnabled;
        }

        public boolean isAllowRawDownload() {
            return allowRawDownload;
        }

        public void setAllowRawDownload(boolean allowRawDownload) {
            this.allowRawDownload = allowRawDownload;
        }

        public String getOutputDir() {
            return outputDir;
        }

        public void setOutputDir(String outputDir) {
            this.outputDir = outputDir;
        }

        public int getMaxDumps() {
            return maxDumps;
        }

        public void setMaxDumps(int maxDumps) {
            this.maxDumps = maxDumps;
        }

        public int getMaxClasses() {
            return maxClasses;
        }

        public void setMaxClasses(int maxClasses) {
            this.maxClasses = maxClasses;
        }

        public int getTopClasses() {
            return topClasses;
        }

        public void setTopClasses(int topClasses) {
            this.topClasses = topClasses;
        }
    }

    public static class Advisors {
        private volatile int maxRetainedViolations = 10_000;

        private volatile boolean requireDismissalNote = false;

        public int getMaxRetainedViolations() {
            return maxRetainedViolations;
        }

        public void setMaxRetainedViolations(int maxRetainedViolations) {
            if (maxRetainedViolations <= 0) {
                throw new IllegalArgumentException("bootui.advisors.max-retained-violations must be positive.");
            }
            this.maxRetainedViolations = maxRetainedViolations;
        }

        public boolean isRequireDismissalNote() {
            return requireDismissalNote;
        }

        public void setRequireDismissalNote(boolean requireDismissalNote) {
            this.requireDismissalNote = requireDismissalNote;
        }
    }

    public static class RestApi {
        /**
         * Settings for the resource-naming check (RAPI-NAME-001).
         */
        private final Naming naming = new Naming();

        public Naming getNaming() {
            return naming;
        }

        public static class Naming {
            /**
             * Extra words that name actions in this API, matched as a whole path segment or its leading word.
             */
            private volatile List<String> extraActionWords = List.of();

            /**
             * Words that name resources in this API and must never be reported as actions; they win over
             * extra-action-words.
             */
            private volatile List<String> ignoredWords = List.of();

            public List<String> getExtraActionWords() {
                return extraActionWords;
            }

            public void setExtraActionWords(List<String> extraActionWords) {
                this.extraActionWords = List.copyOf(
                        RestApiActionVocabulary.of(extraActionWords, List.of()).extraActionWords());
            }

            public List<String> getIgnoredWords() {
                return ignoredWords;
            }

            public void setIgnoredWords(List<String> ignoredWords) {
                this.ignoredWords = List.copyOf(
                        RestApiActionVocabulary.of(List.of(), ignoredWords).ignoredWords());
            }

            /** The configured vocabulary, validated when each list is bound. */
            public RestApiActionVocabulary vocabulary() {
                return RestApiActionVocabulary.of(extraActionWords, ignoredWords);
            }
        }
    }

    public static class Monitoring {

        /**
         * Hide BootUI's own runtime data from monitoring panels.
         */
        private boolean excludeSelf = true;

        public boolean isExcludeSelf() {
            return excludeSelf;
        }

        public void setExcludeSelf(boolean excludeSelf) {
            this.excludeSelf = excludeSelf;
        }
    }

    public static class Telemetry {

        /**
         * Capture local trace spans and accept OTLP/HTTP trace payloads at the
         * BootUI OTLP endpoint.
         */
        private boolean enabled = true;

        /**
         * Maximum number of distinct traces retained in memory. Oldest are evicted.
         */
        private int maxTraces = 500;

        /**
         * Maximum number of spans retained per trace.
         */
        private int maxSpansPerTrace = 500;

        /**
         * Maximum length of a single attribute string value before truncation.
         */
        private int maxAttributeValueBytes = 4 * 1024;

        /**
         * Drop spans whose route/path attribute starts with the BootUI API path.
         */
        private boolean excludeSelfSpans = true;

        /**
         * Stamp BootUI {@code bootui.*} enrichment attributes on request spans (service identity, SQL
         * volume / N+1 suspicion, exception presence) so a cross-service trace waterfall carries BootUI
         * depth. On by default when telemetry is enabled; set to {@code false} to leave capture on but
         * suppress enrichment.
         */
        private boolean enrich = true;

        /**
         * Maximum payload size (bytes) accepted by the OTLP receiver.
         */
        private int maxRequestBytes = 8 * 1024 * 1024;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxTraces() {
            return maxTraces;
        }

        public void setMaxTraces(int maxTraces) {
            this.maxTraces = maxTraces;
        }

        public int getMaxSpansPerTrace() {
            return maxSpansPerTrace;
        }

        public void setMaxSpansPerTrace(int maxSpansPerTrace) {
            this.maxSpansPerTrace = maxSpansPerTrace;
        }

        public int getMaxAttributeValueBytes() {
            return maxAttributeValueBytes;
        }

        public void setMaxAttributeValueBytes(int maxAttributeValueBytes) {
            this.maxAttributeValueBytes = maxAttributeValueBytes;
        }

        public boolean isExcludeSelfSpans() {
            return excludeSelfSpans;
        }

        public void setExcludeSelfSpans(boolean excludeSelfSpans) {
            this.excludeSelfSpans = excludeSelfSpans;
        }

        public boolean isEnrich() {
            return enrich;
        }

        public void setEnrich(boolean enrich) {
            this.enrich = enrich;
        }

        public int getMaxRequestBytes() {
            return maxRequestBytes;
        }

        public void setMaxRequestBytes(int maxRequestBytes) {
            this.maxRequestBytes = maxRequestBytes;
        }
    }

    public static class Pentesting {

        /** Active Glass-Box pentesting toggle ({@link Mode#ON} by default in local dev/test; permanently disabled in prod/native). */
        private Mode active = Mode.ON;

        /** Safety isolation tier ({@code READ_ONLY} or {@code DISPOSABLE_ENV}; unknown values degrade to {@code READ_ONLY}). */
        private String safetyTier = "READ_ONLY";

        /** Explicit attestation that the target database/environment is disposable. */
        private boolean disposableAttested = false;

        /** Loopback dev/test persona minting ({@link Mode#ON} by default; permanently disabled in prod/native). */
        private Mode personaMinting = Mode.ON;

        /** Path to optional local personas properties file. */
        private String personasFile = ".bootui/personas.properties";

        /** Maximum requests per second across active probes (1..100). */
        private int maxRps = io.github.jdubois.bootui.engine.pentesting.PentestModePolicy.DEFAULT_MAX_RPS;

        /** Maximum total requests per active pentest run (1..5000). */
        private int maxRequests = io.github.jdubois.bootui.engine.pentesting.PentestModePolicy.DEFAULT_MAX_REQUESTS;

        /** Per-probe HTTP timeout (1ms..15s). */
        private Duration requestTimeout =
                io.github.jdubois.bootui.engine.pentesting.PentestModePolicy.DEFAULT_REQUEST_TIMEOUT;

        /** Local ports permitted strictly for persona token acquisition, never attacked. */
        private List<Integer> accessiblePorts = List.of();

        public Mode getActive() {
            return active;
        }

        public void setActive(Mode active) {
            this.active = active == null ? Mode.ON : active;
        }

        public String getSafetyTier() {
            return safetyTier;
        }

        public void setSafetyTier(String safetyTier) {
            this.safetyTier = safetyTier == null || safetyTier.isBlank() ? "READ_ONLY" : safetyTier.trim();
        }

        public io.github.jdubois.bootui.engine.pentesting.PentestSafetyTier resolvedSafetyTier() {
            return io.github.jdubois.bootui.engine.pentesting.PentestSafetyTier.parse(safetyTier);
        }

        public boolean isDisposableAttested() {
            return disposableAttested;
        }

        public void setDisposableAttested(boolean disposableAttested) {
            this.disposableAttested = disposableAttested;
        }

        public Mode getPersonaMinting() {
            return personaMinting;
        }

        public void setPersonaMinting(Mode personaMinting) {
            this.personaMinting = personaMinting == null ? Mode.ON : personaMinting;
        }

        public String getPersonasFile() {
            return personasFile;
        }

        public void setPersonasFile(String personasFile) {
            this.personasFile = personasFile == null || personasFile.isBlank()
                    ? ".bootui/personas.properties"
                    : personasFile.trim();
        }

        public int getMaxRps() {
            return maxRps;
        }

        public void setMaxRps(int maxRps) {
            if (maxRps < 1 || maxRps > 100) {
                throw new IllegalArgumentException("bootui.pentesting.max-rps must be between 1 and 100");
            }
            this.maxRps = maxRps;
        }

        public int getMaxRequests() {
            return maxRequests;
        }

        public void setMaxRequests(int maxRequests) {
            if (maxRequests < 1 || maxRequests > 5_000) {
                throw new IllegalArgumentException("bootui.pentesting.max-requests must be between 1 and 5000");
            }
            this.maxRequests = maxRequests;
        }

        public Duration getRequestTimeout() {
            return requestTimeout;
        }

        public void setRequestTimeout(Duration requestTimeout) {
            if (requestTimeout == null
                    || requestTimeout.isZero()
                    || requestTimeout.isNegative()
                    || requestTimeout.compareTo(Duration.ofSeconds(15)) > 0) {
                throw new IllegalArgumentException("bootui.pentesting.request-timeout must be between 1ms and 15s");
            }
            this.requestTimeout = requestTimeout;
        }

        public List<Integer> getAccessiblePorts() {
            return accessiblePorts;
        }

        public void setAccessiblePorts(List<Integer> accessiblePorts) {
            this.accessiblePorts = accessiblePorts == null ? List.of() : List.copyOf(accessiblePorts);
        }
    }

    public static class Ai {

        /**
         * Number of minutes retained in the per-minute token-usage series.
         */
        private int tokenSeriesMinutes = 60;

        /**
         * Maximum number of recent chat completions surfaced by the AI panel.
         */
        private int maxRecentChats = 100;

        /**
         * When true, BootUI surfaces a banner explaining that prompt/completion content is not captured by default.
         */
        private boolean showContentCaptureBanner = true;

        public int getTokenSeriesMinutes() {
            return tokenSeriesMinutes;
        }

        public void setTokenSeriesMinutes(int tokenSeriesMinutes) {
            this.tokenSeriesMinutes = tokenSeriesMinutes;
        }

        public int getMaxRecentChats() {
            return maxRecentChats;
        }

        public void setMaxRecentChats(int maxRecentChats) {
            this.maxRecentChats = maxRecentChats;
        }

        public boolean isShowContentCaptureBanner() {
            return showContentCaptureBanner;
        }

        public void setShowContentCaptureBanner(boolean showContentCaptureBanner) {
            this.showContentCaptureBanner = showContentCaptureBanner;
        }
    }

    /**
     * Settings for the local MCP (Model Context Protocol) server that exposes BootUI
     * advisors and diagnostics as tools to local AI agents.
     *
     * <p>This property sets the <em>initial</em> state of the
     * server; {@code bootui.mcp.enabled=ON} starts it enabled and exposes the JSON-RPC endpoint at
     * {@code /bootui/api/mcp}. The MCP Server panel can toggle the server on or off at runtime
     * (overriding this value) via {@code POST /bootui/api/mcp-server/toggle}. Even when enabled, the
     * endpoint stays behind the same loopback / Host allow-list / cross-site write defenses as the
     * rest of the BootUI API, and every tool honors the per-panel {@code bootui.panels.*} enable and
     * read-only toggles.
     */
    public static class Mcp {

        /**
         * Initial MCP mode. If unset, MCP starts only for local development without remote access or
         * proxy/gateway trust. Explicit ON enables it; OFF and AUTO start it disabled.
         */
        private Mode enabled;

        /**
         * Maximum number of items returned by paginated read tools (config, beans, mappings,
         * security logs, traces, HTTP exchanges) in a single call.
         */
        private int maxResults = 200;

        /** Maximum request payload bytes; default 1MB. Requests exceeding this are rejected before parsing. */
        private int maxPayloadBytes = 1 * 1024 * 1024;

        /**
         * Maximum number of concurrent MCP tool invocations; default 20. Excess requests get a
         * JSON-RPC error immediately.
         */
        private int maxConcurrentCalls = 20;

        /** Maximum wall-clock duration of one MCP tool invocation; default 30 seconds. */
        private Duration executionTimeout = Duration.ofSeconds(30);

        /** Maximum rendered JSON-RPC response size; default 4MB. */
        private int maxResponseBytes = 4 * 1024 * 1024;

        public Mode getEnabled() {
            return enabled == null ? Mode.OFF : enabled;
        }

        boolean hasConfiguredMode() {
            return enabled != null;
        }

        public void setEnabled(Mode enabled) {
            this.enabled = enabled == null ? Mode.OFF : enabled;
        }

        public int getMaxResults() {
            return maxResults;
        }

        public void setMaxResults(int maxResults) {
            this.maxResults = maxResults;
        }

        public int getMaxPayloadBytes() {
            return maxPayloadBytes;
        }

        public void setMaxPayloadBytes(int maxPayloadBytes) {
            this.maxPayloadBytes = maxPayloadBytes;
        }

        public int getMaxConcurrentCalls() {
            return maxConcurrentCalls;
        }

        public void setMaxConcurrentCalls(int maxConcurrentCalls) {
            this.maxConcurrentCalls = maxConcurrentCalls;
        }

        public Duration getExecutionTimeout() {
            return executionTimeout;
        }

        public void setExecutionTimeout(Duration executionTimeout) {
            this.executionTimeout = executionTimeout == null ? Duration.ofSeconds(30) : executionTimeout;
        }

        public int getMaxResponseBytes() {
            return maxResponseBytes;
        }

        public void setMaxResponseBytes(int maxResponseBytes) {
            this.maxResponseBytes = maxResponseBytes;
        }
    }

    /**
     * Settings for the command-line client endpoint at {@code /bootui/api/cli}, which projects the same tool
     * registry the MCP server exposes onto plain REST so the {@code bootui} CLI and CI jobs can ask a running
     * application one question without running an MCP client.
     *
     * <p>Enabled independently of {@code bootui.mcp.enabled}. The endpoint is a different spelling of data
     * the {@code /bootui/api/**} panel endpoints already return, not a new capability: it stays behind the
     * same loopback / Host allow-list / cross-site-write / authentication-token defenses, and every tool
     * still honors its panel's {@code bootui.panels.*} enable and read-only toggles. Set
     * {@code bootui.cli.enabled=false} to refuse command-line access outright.
     */
    public static class Cli {

        /** Whether {@code /bootui/api/cli} answers. {@code true} by default; {@code false} returns 503. */
        private boolean enabled = true;

        /**
         * Maximum number of items returned by paginated read tools in a single call. Mirrors
         * {@code bootui.mcp.max-results} but is tracked separately so command-line traffic can be tuned
         * without changing what agents see.
         */
        private int maxResults = 200;

        /** Maximum number of concurrent command-line tool invocations; default 20. Excess calls get a 429. */
        private int maxConcurrentCalls = McpProtocol.DEFAULT_MAX_CONCURRENT_CALLS;

        /** Maximum wall-clock duration of one command-line tool invocation; default 30 seconds (504 on expiry). */
        private Duration executionTimeout = Duration.ofMillis(McpProtocol.DEFAULT_EXECUTION_TIMEOUT_MILLIS);

        /**
         * Directory where local instance discovery lease files ({@code <instanceId>.json}) are written.
         * Defaults to {@code ~/.bootui/instances} (or {@code $BOOTUI_HOME/instances}).
         */
        private String instancesDir;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxResults() {
            return maxResults;
        }

        public void setMaxResults(int maxResults) {
            this.maxResults = maxResults;
        }

        public int getMaxConcurrentCalls() {
            return maxConcurrentCalls;
        }

        public void setMaxConcurrentCalls(int maxConcurrentCalls) {
            this.maxConcurrentCalls = maxConcurrentCalls;
        }

        public Duration getExecutionTimeout() {
            return executionTimeout;
        }

        public void setExecutionTimeout(Duration executionTimeout) {
            this.executionTimeout = executionTimeout == null
                    ? Duration.ofMillis(McpProtocol.DEFAULT_EXECUTION_TIMEOUT_MILLIS)
                    : executionTimeout;
        }

        public String getInstancesDir() {
            return instancesDir;
        }

        public void setInstancesDir(String instancesDir) {
            this.instancesDir = instancesDir;
        }
    }

    /**
     * Settings for the runtime journal ({@code docs/PLAN-v2.md} §5.2), which records every runtime event once, in a
     * bounded in-memory structure, and keeps the aggregates observations read.
     */
    /** Runtime Insights ({@code docs/PLAN-v2.md} §5.5), which reads the runtime journal. */
    public static class RuntimeInsights {

        /**
         * Tokens of one model call above which AI usage by route reports the route from that call alone, rather than
         * from three operations.
         */
        private long aiTokenThreshold = AiUsageByRoute.DEFAULT_TOKEN_THRESHOLD;

        public long getAiTokenThreshold() {
            return aiTokenThreshold;
        }

        public void setAiTokenThreshold(long aiTokenThreshold) {
            this.aiTokenThreshold = AiUsageByRoute.validateTokenThreshold(aiTokenThreshold);
        }
    }

    /** Code Inventory ({@code docs/PLAN-v2.md} §5.15), which needs the BootUI agent's inventory sensor. */
    public static class CodeInventory {

        /** Most application classes the scan of the application's class files hashes; past it the scan is partial. */
        private int maxClasses = CodeInventorySettings.DEFAULT_MAX_CLASSES;

        /** Deadline of that scan, which runs off the request path once per run; past it the scan is partial. */
        private Duration scanTimeout = CodeInventorySettings.DEFAULT_SCAN_TIMEOUT;

        public int getMaxClasses() {
            return maxClasses;
        }

        public void setMaxClasses(int maxClasses) {
            if (maxClasses < 1) {
                throw new IllegalArgumentException("bootui.code-inventory.max-classes must be positive.");
            }
            this.maxClasses = maxClasses;
        }

        public Duration getScanTimeout() {
            return scanTimeout;
        }

        public void setScanTimeout(Duration scanTimeout) {
            if (scanTimeout == null || scanTimeout.isNegative() || scanTimeout.isZero()) {
                throw new IllegalArgumentException("bootui.code-inventory.scan-timeout must be positive.");
            }
            this.scanTimeout = scanTimeout;
        }

        /** The engine's settings. */
        public CodeInventorySettings toSettings() {
            return new CodeInventorySettings(maxClasses, scanTimeout);
        }
    }

    public static class RuntimeJournal {

        /** Whether the journal records runtime events. */
        private boolean enabled = true;

        /** Maximum number of events retained as evidence. Aggregates count every event, retained or not. */
        private int maxEvents = RuntimeJournalSettings.DEFAULT_MAX_EVENTS;

        /**
         * Maximum memory the retained events may use, estimated per event. Unset means the smaller of 32 MB and 5 %
         * of the maximum heap.
         */
        private DataSize maxBytes;

        /**
         * Maximum memory the BootUI agent's evidence kept outside the journal may use, estimated: Code Paths' request
         * and route trees, Code Inventory's first calls, and Side Effects' rows. Unset means about 68 MB, the sum of
         * their fixed caps; a smaller value shrinks Code Paths' trees and Side Effects' rows in proportion, and Code
         * Inventory's first calls, bounded by the agent's method limit, are only counted.
         */
        private DataSize agentEvidenceMaxBytes;

        /**
         * Maximum number of events waiting to be recorded. The last 10 % admits only failed or slow events; beyond
         * it, events are dropped and counted, and the application thread never waits.
         */
        private int queueCapacity = RuntimeJournalSettings.DEFAULT_QUEUE_CAPACITY;

        /**
         * Sources to record: {@code http}, {@code sql}, {@code transaction}, {@code connection}, {@code exception}, {@code security}, {@code authorization},
         * {@code rest-client}, {@code cache}, {@code messaging}, {@code scheduled}, {@code log}, {@code mail},
         * {@code fault-tolerance}, {@code ai}, {@code lifecycle}, {@code gc}, and
         * {@code resources}. Unset means every source; an unknown name fails startup.
         */
        private List<String> sources;

        /**
         * File that keeps the summary of the last run across a full JVM restart, such as
         * {@code target/bootui-baseline.bin}: written when a run ends and read at the next start when this JVM keeps no
         * previous run. It holds route templates, statement fingerprints, edges, counts, and histograms only. Relative
         * to the working directory; its directory must exist. Unset writes and reads nothing.
         */
        private String baselineFile;

        /** Rate-adaptive whole-request sampling settings under sustained traffic. */
        private final Sampling sampling = new Sampling();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBaselineFile() {
            return baselineFile;
        }

        public void setBaselineFile(String baselineFile) {
            this.baselineFile = baselineFile;
        }

        public int getMaxEvents() {
            return maxEvents;
        }

        public void setMaxEvents(int maxEvents) {
            this.maxEvents = maxEvents;
        }

        public DataSize getMaxBytes() {
            return maxBytes;
        }

        public void setMaxBytes(DataSize maxBytes) {
            this.maxBytes = maxBytes;
        }

        public DataSize getAgentEvidenceMaxBytes() {
            return agentEvidenceMaxBytes;
        }

        public void setAgentEvidenceMaxBytes(DataSize agentEvidenceMaxBytes) {
            this.agentEvidenceMaxBytes = agentEvidenceMaxBytes;
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }

        public List<String> getSources() {
            return sources;
        }

        public void setSources(List<String> sources) {
            this.sources = sources;
        }

        public Sampling getSampling() {
            return sampling;
        }

        /** The engine settings these properties describe. */
        public RuntimeJournalSettings toSettings() {
            return RuntimeJournalSettings.of(
                    enabled,
                    maxEvents,
                    maxBytes == null ? null : maxBytes.toBytes(),
                    queueCapacity,
                    sources == null ? null : String.join(",", sources),
                    sampling.toSettings());
        }

        /** Rate-adaptive whole-request sampling settings ({@code bootui.runtime-journal.sampling.*}). */
        public static class Sampling {

            /** Whether rate-adaptive sampling above {@code threshold-per-second} is enabled. */
            private boolean enabled = true;

            /** Inbound requests/s at or below which 100 % of requests are sampled. */
            private int thresholdPerSecond =
                    io.github.jdubois.bootui.engine.journal.RequestSamplingSettings.DEFAULT_THRESHOLD_PER_SECOND;

            /** Target routine requests/s sampled globally once arrival exceeds {@code threshold-per-second}. */
            private int targetPerSecond =
                    io.github.jdubois.bootui.engine.journal.RequestSamplingSettings.DEFAULT_TARGET_PER_SECOND;

            /** Minimum routine requests/s sampled per normalized route slot under load so quiet routes are not starved. */
            private int perRouteFloorPerSecond =
                    io.github.jdubois.bootui.engine.journal.RequestSamplingSettings.DEFAULT_PER_ROUTE_FLOOR_PER_SECOND;

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }

            public int getThresholdPerSecond() {
                return thresholdPerSecond;
            }

            public void setThresholdPerSecond(int thresholdPerSecond) {
                this.thresholdPerSecond = thresholdPerSecond;
            }

            public int getTargetPerSecond() {
                return targetPerSecond;
            }

            public void setTargetPerSecond(int targetPerSecond) {
                this.targetPerSecond = targetPerSecond;
            }

            public int getPerRouteFloorPerSecond() {
                return perRouteFloorPerSecond;
            }

            public void setPerRouteFloorPerSecond(int perRouteFloorPerSecond) {
                this.perRouteFloorPerSecond = perRouteFloorPerSecond;
            }

            public io.github.jdubois.bootui.engine.journal.RequestSamplingSettings toSettings() {
                return new io.github.jdubois.bootui.engine.journal.RequestSamplingSettings(
                        enabled, thresholdPerSecond, targetPerSecond, perRouteFloorPerSecond);
            }
        }
    }

    /**
     * The BootUI Java agent ({@code docs/PLAN-v2.md} §5.13). These settings are read by an
     * {@code EnvironmentPostProcessor} before the context exists, so they take effect at the next start.
     */
    public static class Agent {

        /** Whether this application claims the BootUI agent when the JVM runs with it attached. */
        private boolean enabled = true;

        /**
         * Whether this application claims the BootUI agent when {@code bootui.enabled=ON} forces BootUI on despite an
         * active {@code bootui.disabled-profiles} entry, such as {@code prod}. Off by default: the agent must never be
         * attached to a production JVM.
         */
        private boolean allowInDisabledProfiles;

        /**
         * Application package prefixes the agent may instrument, in addition to the main application class's package
         * and the auto-configuration packages.
         */
        private List<String> packages = new ArrayList<>();

        /**
         * The claim's mode: {@code dev}, {@code test}, or {@code auto}, which is {@code test} when the application starts
         * under JUnit, TestNG, Cucumber, or Spring Boot's test support. A development application takes the agent over
         * from a test one.
         */
        private String mode = "auto";

        /**
         * The agent sensors this application asks for. {@code executors} propagates a request's context through the
         * JDK's executors, so work handed to a raw thread pool or {@code CompletableFuture} is owned by its request.
         * {@code inventory} records which application methods ran in this run and which jars loaded classes.
         * {@code code-paths} times the application's bean methods per request, as call trees.
         * {@code processes} records the processes the application starts, for Side Effects: the command's file name,
         * never its arguments or environment. {@code network} records the hosts the application connects to, the
         * datagrams it sends, and the names the JVM resolves, for Side Effects: a host and port, never a byte sent or
         * received. {@code files} records the files the application opens, deletes, moves, and copies, as path
         * patterns, never contents. {@code blocking} records {@code Thread.sleep}, {@code Object.wait},
         * {@code LockSupport.park}, and the network and files sensors' blocking operations started on an event loop, for
         * Side Effects. {@code resources} reports the sockets, file streams, and channels a request or a job left open
         * past the request or never closed before the collector reclaimed them, never contents. An unknown sensor id
         * fails the application's start.
         * {@code threads}, opt-in, also propagates a request's context into threads started from application code and
         * into virtual threads. {@code environment}, opt-in, records the names of the environment variables and system
         * properties the application reads, never their values. {@code caught-exceptions}, opt-in, reports the exceptions
         * application code catches and which of them are thrown again, never their message, to the runtime journal.
         */
        private List<String> sensors = new ArrayList<>(AgentSensorSettings.DEFAULT_SENSORS);

        /**
         * The records the agent's transport ring holds before it drops new ones, clamped to 1,024 to 4,194,304 and
         * rounded up to a power of two. Each record takes 64 bytes; the first claim of the JVM sizes the ring.
         */
        private int ringCapacity = AgentSensorSettings.DEFAULT_RING_CAPACITY;

        private final Executors executors = new Executors();

        private final SecuritySinks securitySinks = new SecuritySinks();

        public boolean isEnabled() {
            return enabled;
        }

        public boolean isAllowInDisabledProfiles() {
            return allowInDisabledProfiles;
        }

        public void setAllowInDisabledProfiles(boolean allowInDisabledProfiles) {
            this.allowInDisabledProfiles = allowInDisabledProfiles;
        }

        public SecuritySinks getSecuritySinks() {
            return securitySinks;
        }

        public List<String> getSensors() {
            return sensors;
        }

        public void setSensors(List<String> sensors) {
            this.sensors = sensors == null ? new ArrayList<>() : sensors;
        }

        public Executors getExecutors() {
            return executors;
        }

        public int getRingCapacity() {
            return ringCapacity;
        }

        public void setRingCapacity(int ringCapacity) {
            this.ringCapacity = ringCapacity;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getPackages() {
            return packages;
        }

        public void setPackages(List<String> packages) {
            this.packages = packages == null ? new ArrayList<>() : packages;
        }

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            String value = mode == null ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
            if (!value.equals("auto") && !value.equals("dev") && !value.equals("test")) {
                throw new IllegalArgumentException("bootui.agent.mode must be auto, dev, or test.");
            }
            this.mode = value;
        }

        /** Settings of the agent's {@code security-sinks} sensor ({@code docs/PLAN-v2.md} §5.16, M5-6b). */
        public static class SecuritySinks {

            /**
             * Whether the current request's query and path parameter values of at least 4 characters are held while the
             * request runs, so a sink it reaches (SQL text, a command, a file path, an outbound URL) can be checked for
             * one appearing verbatim. Opt-in. The values are compared, never stored, logged, or displayed, and are
             * forgotten when the response completes. Needs the {@code security-sinks} sensor.
             */
            private boolean requestValues;

            public boolean isRequestValues() {
                return requestValues;
            }

            public void setRequestValues(boolean requestValues) {
                this.requestValues = requestValues;
            }
        }

        /** Settings of the agent's {@code executors} sensor ({@code docs/PLAN-v2.md} M5-2). */
        public static class Executors {

            /**
             * Task class-name prefixes the sensor never propagates, because they already carry their context, such as
             * Micrometer's and Spring's context-propagating wrappers.
             */
            private List<String> skipTasks = new ArrayList<>(AgentSensorSettings.DEFAULT_SKIP_TASKS);

            /**
             * Worker thread-name prefixes the sensor never propagates to, because their executor carries the context
             * itself. With Reactor's automatic context propagation on, Reactor's scheduler threads are added.
             */
            private List<String> skipThreads = new ArrayList<>(AgentSensorSettings.DEFAULT_SKIP_THREADS);

            /**
             * How long a task's work is attributed to the request that handed it over; work recorded later, and tasks
             * ending later, are not.
             */
            private Duration maxHandoff = AgentHandoffs.DEFAULT_MAX_HANDOFF;

            public List<String> getSkipTasks() {
                return skipTasks;
            }

            public void setSkipTasks(List<String> skipTasks) {
                this.skipTasks = skipTasks == null ? new ArrayList<>() : skipTasks;
            }

            public List<String> getSkipThreads() {
                return skipThreads;
            }

            public void setSkipThreads(List<String> skipThreads) {
                this.skipThreads = skipThreads == null ? new ArrayList<>() : skipThreads;
            }

            public Duration getMaxHandoff() {
                return maxHandoff;
            }

            public void setMaxHandoff(Duration maxHandoff) {
                if (maxHandoff == null || maxHandoff.isNegative() || maxHandoff.isZero()) {
                    throw new IllegalArgumentException("bootui.agent.executors.max-handoff must be positive.");
                }
                this.maxHandoff = maxHandoff;
            }
        }
    }

    /**
     * Settings for the CPU ledger and resource track ({@code docs/PLAN-v2.md} §5.11), which sweep the JVM on one BootUI
     * daemon thread while the runtime journal records the {@code resources} source.
     */
    public static class Resources {

        /** How often the sampler sweeps the JVM's threads, CPU time, and heap. At least 100 ms. */
        private Duration sampleInterval = ResourceSettings.DEFAULT_SAMPLE_INTERVAL;

        /** The most platform threads one sweep reads; the CPU time of the others counts as the JVM's own work. */
        private int maxThreads = ResourceSettings.DEFAULT_MAX_THREADS;

        private final Jfr jfr = new Jfr();

        public Duration getSampleInterval() {
            return sampleInterval;
        }

        public void setSampleInterval(Duration sampleInterval) {
            this.sampleInterval = sampleInterval;
        }

        public int getMaxThreads() {
            return maxThreads;
        }

        public void setMaxThreads(int maxThreads) {
            this.maxThreads = maxThreads;
        }

        public Jfr getJfr() {
            return jfr;
        }

        /** The engine settings these properties describe. */
        public ResourceSettings toSettings() {
            return new ResourceSettings(sampleInterval, maxThreads, jfr.getMaxDuration());
        }

        /** Runtime Insights' opt-in <b>Profile resources</b> session ({@code docs/PLAN-v2.md} §5.11, D17). */
        public static class Jfr {

            /** How long a session records once the developer starts it. Between 1 s and 10 min. */
            private Duration maxDuration = ResourceSettings.DEFAULT_JFR_MAX_DURATION;

            public Duration getMaxDuration() {
                return maxDuration;
            }

            public void setMaxDuration(Duration maxDuration) {
                this.maxDuration = maxDuration;
            }
        }
    }

    /**
     * Settings for the read-only Live Activity panel, which merges BootUI's existing in-memory
     * signal buffers (HTTP exchanges, SQL trace, exceptions, security events) into one
     * reverse-chronological stream and offers a Symfony-style per-request profile. All data is
     * sourced through the existing controllers, so masking, self-filtering and buffer bounds are
     * inherited; these settings only tune presentation and correlation heuristics.
     */
    public static class Activity {

        /**
         * Maximum number of normalized entries returned in a single activity-stream page after
         * merging and sorting all sources.
         */
        private int maxEntries = 200;

        /**
         * Duration in milliseconds at or above which a request is slow, on every stack: it sets the
         * {@code SLOW} severity of Live Activity request and scheduled-task entries, and classifies
         * HTTP exchanges for the reserved share of the HTTP Exchanges buffer. Set to {@code 0} to
         * disable slow classification.
         */
        private long requestSlowThresholdMs = 1000;

        /**
         * Number of identical normalized SELECT statements correlated to a single request above
         * which an N+1 hint is surfaced in the per-request profile.
         */
        private int nPlusOneThreshold = 5;

        /**
         * Optional durable-storage backend for captured entries, in addition to today's
         * in-memory-only default.
         */
        private ActivityPersistence persistence = new ActivityPersistence();

        /**
         * Maximum number of recent {@code @Scheduled} task executions retained for the
         * {@code SCHEDULED} entries in the activity stream.
         */
        private int maxScheduledTaskRuns = 200;

        /**
         * Where the activity stream comes from: {@code journal}, rendering the runtime journal's retained events with
         * every child nested by request or execution id. {@code buffers}, 1.x's feed, was removed in 2.0.0 and fails
         * the start; with the journal disabled, the panel buffers serve the feed on their own. A request may override it
         * with {@code ?source=}.
         */
        private String feedSource = "journal";

        public String getFeedSource() {
            return feedSource;
        }

        /** Rejects a removed or unknown source while binding, so it fails the start rather than a later request. */
        public void setFeedSource(String feedSource) {
            ActivityFeedSource.parseConfigured(feedSource);
            this.feedSource = feedSource;
        }

        /** The feed source these properties name. */
        public ActivityFeedSource feedSource() {
            return ActivityFeedSource.parseConfigured(feedSource);
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public long getRequestSlowThresholdMs() {
            return requestSlowThresholdMs;
        }

        public void setRequestSlowThresholdMs(long requestSlowThresholdMs) {
            this.requestSlowThresholdMs = requestSlowThresholdMs;
        }

        public int getNPlusOneThreshold() {
            return nPlusOneThreshold;
        }

        public void setNPlusOneThreshold(int nPlusOneThreshold) {
            this.nPlusOneThreshold = nPlusOneThreshold;
        }

        public ActivityPersistence getPersistence() {
            return persistence;
        }

        public void setPersistence(ActivityPersistence persistence) {
            this.persistence = persistence == null ? new ActivityPersistence() : persistence;
        }

        public int getMaxScheduledTaskRuns() {
            return maxScheduledTaskRuns;
        }

        public void setMaxScheduledTaskRuns(int maxScheduledTaskRuns) {
            this.maxScheduledTaskRuns = maxScheduledTaskRuns;
        }
    }

    /**
     * Settings for the Email Viewer panel, which intercepts every {@code JavaMailSender.send(...)} call
     * into a bounded ring buffer before delegating to the real sender (pass-through by default).
     */
    public static class Email {

        /** Maximum number of captured messages retained; the oldest is evicted once full. */
        private int maxEntries = 100;

        /**
         * When {@code true}, captured messages are recorded but never actually handed to the real mail
         * transport (like MailDev/GreenMail's dev-trap behavior). Off by default, so BootUI never
         * silently swallows application mail.
         */
        private boolean devTrap = false;

        /**
         * When {@code true}, captured recipients/subject/body are masked unless {@code bootui.expose-
         * values=FULL}, matching BootUI's config/secret masking. Off by default: email content is
         * ordinary application data (not credentials), so it is revealed by default — like Laravel
         * Telescope's Mail watcher and like BootUI's own HTTP Exchanges/SQL Trace panels — decoupled
         * from the global secret-exposure flag so reading a test email never requires exposing
         * unrelated production secrets (or vice versa).
         */
        private boolean maskContent = false;

        /**
         * Maximum number of characters retained per captured text/HTML body; a longer body is truncated
         * at capture time. Bounds memory for a single oversized message the same way {@link #maxEntries}
         * bounds the number of retained messages (attachment content is never captured in the first
         * place, so only bodies need this cap).
         */
        private int maxBodyLength = 200_000;

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public boolean isDevTrap() {
            return devTrap;
        }

        public void setDevTrap(boolean devTrap) {
            this.devTrap = devTrap;
        }

        public boolean isMaskContent() {
            return maskContent;
        }

        public void setMaskContent(boolean maskContent) {
            this.maskContent = maskContent;
        }

        public int getMaxBodyLength() {
            return maxBodyLength;
        }

        public void setMaxBodyLength(int maxBodyLength) {
            this.maxBodyLength = maxBodyLength;
        }
    }

    /**
     * Configures the optional durable-storage backend for Live Activity. Disabled by default, which
     * keeps today's behavior unchanged: entries live only in the small in-memory buffers of the four
     * signal sources and nothing survives a restart. When enabled, captured entries are additionally
     * buffered and flushed to a SQL database over direct JDBC, so the dashboard can page back through
     * history beyond what fits in memory.
     */
    public static class ActivityPersistence {

        /**
         * Opaque namespace that isolates durable journal rows. When blank, {@code instance-id} is
         * used as a migration input and otherwise a stable SHA-256-derived {@code local-<hex>} value
         * is derived from the sanitized local user and host names.
         */
        private String namespaceId;

        /**
         * Application key within the durable namespace. When blank, the adapter uses Spring's existing
         * run application key.
         */
        private String applicationId;

        /**
         * Whether captured Live Activity entries are also durably persisted, in addition to today's
         * in-memory-only default. Disabled by default: no background thread, connection or bean beyond
         * what already exists is created while this is {@code false}.
         */
        private boolean enabled = false;

        /**
         * Where the durable store gets its JDBC connections from: {@code SHARED} reuses the host
         * application's own {@code DataSource} bean (the same one BootUI's SQL Trace panel may already
         * be tracing), {@code DEDICATED} opens a small, non-pooled connection of BootUI's own using the
         * {@code dedicated-*} properties below.
         */
        private DataSourceMode dataSourceMode = DataSourceMode.SHARED;

        /** JDBC URL for {@code data-source-mode=DEDICATED}, otherwise ignored. */
        private String dedicatedJdbcUrl;

        /** Username for {@code data-source-mode=DEDICATED}, otherwise ignored. */
        private String dedicatedUsername;

        /** Password for {@code data-source-mode=DEDICATED}, otherwise ignored. */
        private String dedicatedPassword;

        /**
         * Optional explicit JDBC driver class to load for {@code data-source-mode=DEDICATED}; blank
         * lets the driver auto-register itself from the classpath (the usual case for a modern JDBC 4+
         * driver).
         */
        private String dedicatedDriverClassName;

        /**
         * Legacy Live Activity table name and durable journal table prefix. Must be a plain SQL
         * identifier.
         */
        private String tableName = "bootui_activity";

        /** How often buffered entries are flushed to durable storage. */
        private Duration flushInterval = Duration.ofSeconds(5);

        /**
         * Capacity of both the in-memory hot read cache (entries visible immediately, even before
         * their scheduled flush) and the pending-flush queue (entries awaiting their first durable
         * write).
         */
        private int bufferMaxEntries = 500;

        /** Maximum number of durable journal entries waiting to be flushed. */
        private int maxPendingEntries = 500;

        /** Maximum byte size of durable journal entries waiting to be flushed. */
        private DataSize maxPendingBytes = DataSize.ofMegabytes(32);

        /** Maximum number of recent durable journal entries retained in the hot read cache. */
        private int hotMaxEntries = 500;

        /**
         * How long persisted rows are kept before being pruned; entries older than this are eligible
         * for deletion on this instance's own next prune pass. Only this instance's own rows are ever
         * pruned.
         */
        private Duration retention = Duration.ofDays(7);

        /** Whether archive readers may explicitly opt in to querying other namespaces. */
        private boolean readerArchiveCrossNamespace = false;

        /**
         * Legacy Live Activity partition key. For migration, a configured value supplies the durable
         * {@link #namespaceId} when {@code namespace-id} is blank.
         */
        private String instanceId;

        public String getNamespaceId() {
            return namespaceId;
        }

        public void setNamespaceId(String namespaceId) {
            this.namespaceId = namespaceId;
        }

        public String getApplicationId() {
            return applicationId;
        }

        public void setApplicationId(String applicationId) {
            this.applicationId = applicationId;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public DataSourceMode getDataSourceMode() {
            return dataSourceMode;
        }

        public void setDataSourceMode(DataSourceMode dataSourceMode) {
            this.dataSourceMode = dataSourceMode == null ? DataSourceMode.SHARED : dataSourceMode;
        }

        public String getDedicatedJdbcUrl() {
            return dedicatedJdbcUrl;
        }

        public void setDedicatedJdbcUrl(String dedicatedJdbcUrl) {
            this.dedicatedJdbcUrl = dedicatedJdbcUrl;
        }

        public String getDedicatedUsername() {
            return dedicatedUsername;
        }

        public void setDedicatedUsername(String dedicatedUsername) {
            this.dedicatedUsername = dedicatedUsername;
        }

        public String getDedicatedPassword() {
            return dedicatedPassword;
        }

        public void setDedicatedPassword(String dedicatedPassword) {
            this.dedicatedPassword = dedicatedPassword;
        }

        public String getDedicatedDriverClassName() {
            return dedicatedDriverClassName;
        }

        public void setDedicatedDriverClassName(String dedicatedDriverClassName) {
            this.dedicatedDriverClassName = dedicatedDriverClassName;
        }

        public String getTableName() {
            return tableName;
        }

        public void setTableName(String tableName) {
            this.tableName = tableName;
        }

        public Duration getFlushInterval() {
            return flushInterval;
        }

        public void setFlushInterval(Duration flushInterval) {
            this.flushInterval = flushInterval;
        }

        public int getBufferMaxEntries() {
            return bufferMaxEntries;
        }

        public void setBufferMaxEntries(int bufferMaxEntries) {
            this.bufferMaxEntries = bufferMaxEntries;
        }

        public int getMaxPendingEntries() {
            return maxPendingEntries;
        }

        public void setMaxPendingEntries(int maxPendingEntries) {
            this.maxPendingEntries = maxPendingEntries;
        }

        public DataSize getMaxPendingBytes() {
            return maxPendingBytes;
        }

        public void setMaxPendingBytes(DataSize maxPendingBytes) {
            this.maxPendingBytes = maxPendingBytes;
        }

        public int getHotMaxEntries() {
            return hotMaxEntries;
        }

        public void setHotMaxEntries(int hotMaxEntries) {
            this.hotMaxEntries = hotMaxEntries;
        }

        public Duration getRetention() {
            return retention;
        }

        public void setRetention(Duration retention) {
            this.retention = retention;
        }

        public boolean isReaderArchiveCrossNamespace() {
            return readerArchiveCrossNamespace;
        }

        public void setReaderArchiveCrossNamespace(boolean readerArchiveCrossNamespace) {
            this.readerArchiveCrossNamespace = readerArchiveCrossNamespace;
        }

        public String getInstanceId() {
            return instanceId;
        }

        public void setInstanceId(String instanceId) {
            this.instanceId = instanceId;
        }

        /** Where the durable store gets its JDBC connections from. */
        public enum DataSourceMode {
            SHARED,
            DEDICATED
        }
    }

    public static class Authentication {

        /**
         * Optional bearer token for non-loopback API access. When blank, BootUI generates one at
         * startup.
         */
        private String token;

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }
    }

    public static class FreeOnIdle {

        /**
         * Whether BootUI releases its live in-memory diagnostic buffers (captured SQL, ingested
         * traces, and the request/security correlation windows) after the console has been idle for
         * {@code timeout}, and stops recording into them until the console is used again. The
         * Exceptions and Log Tail buffers are kept so a recent error is still visible when you open
         * the console. Has no effect in production, where BootUI is inactive.
         */
        private boolean enabled = true;

        /**
         * How long the console may go without any request before its live buffers are released. The
         * timer resets on every BootUI request (loading the UI, API polling, or opening a stream), so
         * an open console never reclaims; only a genuinely unused one does. Clamped to a minimum of
         * one second.
         */
        private Duration timeout = Duration.ofMinutes(5);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }
    }
}
