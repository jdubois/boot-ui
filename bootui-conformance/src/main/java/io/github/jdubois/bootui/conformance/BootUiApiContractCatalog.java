package io.github.jdubois.bootui.conformance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Framework-neutral catalog of BootUI's black-box read and action contracts.
 *
 * <p>Read contracts intentionally describe stable DTO families and semantic fields rather than complete
 * payload snapshots. Action contracts list every state-changing adapter route, including infrastructure
 * writes that are deliberately outside panel read-only gating.
 */
public final class BootUiApiContractCatalog {

    private static final Set<Runtime> SPRING = Set.of(Runtime.SPRING_MVC, Runtime.SPRING_WEBFLUX);
    private static final Set<Runtime> ALL = Set.of(Runtime.SPRING_MVC, Runtime.SPRING_WEBFLUX, Runtime.QUARKUS);

    private static final List<ReadContract> READS = List.of(
            read(
                    "overview",
                    "/overview",
                    fields(
                            "applicationName", JsonType.STRING,
                            "frameworkName", JsonType.STRING,
                            "frameworkVersion", JsonType.NULLABLE_STRING,
                            "javaVersion", JsonType.STRING,
                            "activeProfiles", JsonType.ARRAY,
                            "activation", JsonType.OBJECT,
                            "run", JsonType.OBJECT)),
            read(
                    "health",
                    "/health",
                    fields(
                            "status", JsonType.STRING,
                            "components", JsonType.ARRAY,
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "setup", JsonType.ARRAY)),
            capabilityList(
                    "http-sessions",
                    "/http-sessions",
                    "sessions",
                    "totalSessions",
                    fields("actionEnabled", JsonType.BOOLEAN, "valueExposure", JsonType.STRING)),
            read(
                    "metrics",
                    "/metrics",
                    fields(
                            "metricsAvailable", JsonType.BOOLEAN,
                            "total", JsonType.INTEGER,
                            "meters", JsonType.ARRAY,
                            "groups", JsonType.ARRAY,
                            "catalogueVersion", JsonType.STRING)),
            memory("live-memory", "/live-memory"),
            memory("jvm-tuning", "/jvm-tuning"),
            read(
                    "heap-dump",
                    "/heap-dump",
                    fields(
                            "hotspotAvailable", JsonType.BOOLEAN,
                            "captureEnabled", JsonType.BOOLEAN,
                            "dumpCount", JsonType.INTEGER,
                            "dumps", JsonType.ARRAY,
                            "topClasses", JsonType.ARRAY)),
            pagedCapabilityList("threads", "/threads", "available", "threads", "totalThreads"),
            advisor("memory", "/memory", "results"),
            read(
                    "build",
                    "/build",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "message", JsonType.NULLABLE_STRING,
                            "builds", JsonType.ARRAY)),
            locatedAdvisor("build-advisor", "/build-advisor", "results"),
            read("startup", "/startup", fields("steps", JsonType.ARRAY)),
            advisor("graalvm", "/graalvm", "findings"),
            inventory("scheduled", "/scheduled", "schedulingPresent", "tasks"),
            read(
                    "fault-tolerance",
                    "/fault-tolerance",
                    fields(
                            "faultTolerancePresent", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "captureEnabled", JsonType.BOOLEAN,
                            "providers", JsonType.ARRAY,
                            "totalPolicies", JsonType.INTEGER,
                            "policies", JsonType.ARRAY,
                            "policyCountsByType", JsonType.OBJECT,
                            "events", JsonType.ARRAY,
                            "maxEvents", JsonType.INTEGER,
                            "warnings", JsonType.ARRAY)),
            pagedList(
                    "config",
                    "/config",
                    "properties",
                    fields(
                            "activeProfiles", JsonType.ARRAY,
                            "sources", JsonType.ARRAY,
                            "propertySuggestions", JsonType.ARRAY,
                            "overrideCount", JsonType.INTEGER)),
            read(
                    "profile-diff",
                    "/profile-diff",
                    fields("activeProfiles", JsonType.ARRAY, "profileSources", JsonType.ARRAY)),
            pagedList("loggers", "/loggers", "loggers", fields("availableLevels", JsonType.ARRAY)),
            pagedList("beans", "/beans", "beans", fields("total", JsonType.INTEGER)),
            pagedList(
                    "conditions",
                    "/conditions",
                    "positiveMatches",
                    fields(
                            "negativeMatches", JsonType.ARRAY,
                            "unconditionalClasses", JsonType.ARRAY,
                            "exclusions", JsonType.ARRAY,
                            "counts", JsonType.OBJECT)),
            pagedList(
                    "mappings",
                    "/mappings/flat",
                    "mappings",
                    fields("total", JsonType.INTEGER, "basePath", JsonType.STRING)),
            inventory("data", "/data/repositories", "springDataPresent", "repositories"),
            inventory("flyway", "/flyway/migrations", "flywayPresent", "databases"),
            inventory("liquibase", "/liquibase/changesets", "liquibasePresent", "databases"),
            inventory("database-connection-pools", "/database-connection-pools/pools", "poolLibraryPresent", "pools"),
            locatedAdvisor("hibernate", "/hibernate", "results"),
            locatedAdvisor("database-advisor", "/database-advisor", "results"),
            // A runtime view, not an advisor: no severities, no findings, no score. The contract is the
            // read's own outcome plus the evidence it did and did not gather.
            read(
                    "postgresql",
                    "/postgresql",
                    fields(
                            "localOnly",
                            JsonType.BOOLEAN,
                            "disclaimer",
                            JsonType.STRING,
                            "status",
                            JsonType.STRING,
                            "databasesRead",
                            JsonType.INTEGER,
                            "truncated",
                            JsonType.BOOLEAN,
                            "databases",
                            JsonType.ARRAY,
                            "diagnostics",
                            JsonType.ARRAY,
                            "limitations",
                            JsonType.ARRAY)),
            read(
                    "mysql",
                    "/mysql",
                    fields(
                            "localOnly", JsonType.BOOLEAN,
                            "disclaimer", JsonType.STRING,
                            "status", JsonType.STRING,
                            "dataSourcesRead", JsonType.INTEGER,
                            "truncated", JsonType.BOOLEAN,
                            "dataSources", JsonType.ARRAY,
                            "diagnostics", JsonType.ARRAY,
                            "limitations", JsonType.ARRAY)),
            read(
                    "oracle",
                    "/oracle",
                    fields(
                            "localOnly", JsonType.BOOLEAN,
                            "disclaimer", JsonType.STRING,
                            "status", JsonType.STRING,
                            "dataSourcesRead", JsonType.INTEGER,
                            "truncated", JsonType.BOOLEAN,
                            "dataSources", JsonType.ARRAY,
                            "diagnostics", JsonType.ARRAY,
                            "limitations", JsonType.ARRAY)),
            read(
                    "hibernate-statistics",
                    "/hibernate-statistics",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "enableAvailable", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "statistics", JsonType.NULLABLE_OBJECT)),
            read(
                    "cache",
                    "/cache",
                    fields(
                            "cacheAvailable", JsonType.BOOLEAN,
                            "clearEnabled", JsonType.BOOLEAN,
                            "managerCount", JsonType.INTEGER,
                            "cacheCount", JsonType.INTEGER,
                            "tierCount", JsonType.INTEGER,
                            "truncated", JsonType.BOOLEAN,
                            "managers", JsonType.ARRAY,
                            "operations", JsonType.ARRAY,
                            "warnings", JsonType.ARRAY)),
            read(
                    "spring-security",
                    "/spring-security",
                    fields(
                            "springSecurityPresent", JsonType.BOOLEAN,
                            "chains", JsonType.ARRAY,
                            "auth", JsonType.OBJECT)),
            advisor("security", "/security", "results"),
            read(
                    "security-logs",
                    "/security-logs",
                    fields(
                            "auditEventsPresent", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "typeSummaries", JsonType.ARRAY,
                            "events", JsonType.ARRAY,
                            "page", JsonType.OBJECT)),
            advisor("pentesting", "/pentesting", "findings"),
            read(
                    "ai",
                    "/ai/overview",
                    fields(
                            "enabled", JsonType.BOOLEAN,
                            "springAiDetected", JsonType.BOOLEAN,
                            "langChain4jDetected", JsonType.BOOLEAN,
                            "aiFrameworkDetected", JsonType.BOOLEAN,
                            "totalChats", JsonType.INTEGER,
                            "tokensByModel", JsonType.OBJECT,
                            "callsByModel", JsonType.OBJECT,
                            "recent", JsonType.ARRAY)),
            read(
                    "traces",
                    "/traces",
                    fields(
                            "enabled", JsonType.BOOLEAN,
                            "retained", JsonType.INTEGER,
                            "capacity", JsonType.INTEGER,
                            "traces", JsonType.ARRAY)),
            array("log-tail", "/log-tail/recent"),
            capabilityList(
                    "exceptions",
                    "/exceptions",
                    "groups",
                    "totalExceptions",
                    // Caught in application code (PLAN-v2 M5-6): null without the agent's caught-exceptions sensor.
                    fields("caughtInCode", JsonType.NULLABLE_OBJECT)),
            pagedList(
                    "http-exchanges",
                    "/http-exchanges",
                    "exchanges",
                    fields(
                            "total", JsonType.INTEGER,
                            "recorded", JsonType.INTEGER,
                            "hiddenSelf", JsonType.INTEGER,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "retention", JsonType.NULLABLE_OBJECT)),
            locatedAdvisor("architecture", "/architecture", "results"),
            locatedAdvisor("rest-api", "/rest-api", "results"),
            read(
                    "vulnerabilities",
                    "/vulnerabilities",
                    fields(
                            "scanningEnabled", JsonType.BOOLEAN,
                            "total", JsonType.INTEGER,
                            "vulnerable", JsonType.INTEGER,
                            "severityCounts", JsonType.ARRAY,
                            "scan", JsonType.OBJECT,
                            "dependencies", JsonType.ARRAY,
                            // Runtime reach (PLAN-v2 §5.15): unavailable, with why, without the agent.
                            "runtimeReach", JsonType.NULLABLE_OBJECT)),
            read(
                    "dev-services",
                    "/dev-services",
                    fields(
                            "dockerComposePresent", JsonType.BOOLEAN,
                            "testcontainersPresent", JsonType.BOOLEAN,
                            "snapshotTimestamp", JsonType.NUMBER,
                            "total", JsonType.INTEGER,
                            "services", JsonType.ARRAY,
                            "warnings", JsonType.ARRAY)),
            read(
                    "devtools",
                    "/devtools",
                    fields(
                            "devToolsPresent", JsonType.BOOLEAN,
                            "restartAvailable", JsonType.BOOLEAN,
                            "restartUnavailableReason", JsonType.NULLABLE_STRING,
                            "restartPending", JsonType.BOOLEAN,
                            "automaticRestartEnabled", JsonType.BOOLEAN,
                            "automaticRestartReason", JsonType.NULLABLE_STRING,
                            "watchedClasspathEntries", JsonType.INTEGER,
                            "pollIntervalMillis", JsonType.NULLABLE_NUMBER,
                            "quietPeriodMillis", JsonType.NULLABLE_NUMBER,
                            "triggerFile", JsonType.NULLABLE_STRING,
                            "triggerFileOmitted", JsonType.BOOLEAN,
                            "logConditionEvaluationDelta", JsonType.NULLABLE_BOOLEAN,
                            "propertyDefaultsActive", JsonType.BOOLEAN,
                            "propertyDefaultsReason", JsonType.NULLABLE_STRING,
                            "valuesOmitted", JsonType.BOOLEAN,
                            "propertyDefaults", JsonType.ARRAY)),
            advisor("spring", "/spring", "results"),
            advisor("crac", "/crac", "findings"),
            capture("sql-trace", "/sql-trace", "entries", fields("retention", JsonType.NULLABLE_OBJECT)),
            capture("transactions", "/transactions", "entries"),
            capture(
                    "rest-client-trace",
                    "/rest-client-trace",
                    "entries",
                    fields("retention", JsonType.NULLABLE_OBJECT)),
            read(
                    "mcp-server",
                    "/mcp-server",
                    fields(
                            "enabled", JsonType.BOOLEAN,
                            "configuredMode", JsonType.STRING,
                            "overridden", JsonType.BOOLEAN,
                            "endpoint", JsonType.STRING,
                            "supportedProtocolVersions", JsonType.ARRAY,
                            "timeouts", JsonType.INTEGER,
                            "cancellations", JsonType.INTEGER,
                            "progressDropped", JsonType.INTEGER,
                            "toolCount", JsonType.INTEGER,
                            "tools", JsonType.ARRAY)),
            read(
                    "tailscale-access",
                    "/tailscale-access",
                    fields(
                            "enabled", JsonType.BOOLEAN,
                            "configuredMode", JsonType.STRING,
                            "overridden", JsonType.BOOLEAN,
                            "canToggle", JsonType.BOOLEAN,
                            "vetoed", JsonType.BOOLEAN,
                            "locked", JsonType.BOOLEAN,
                            "request", JsonType.OBJECT,
                            "applicationProtected", JsonType.BOOLEAN,
                            "applicationOnlyUserCount", JsonType.INTEGER,
                            "applicationOnlyUserNames", JsonType.ARRAY,
                            "allowedUserCount", JsonType.INTEGER,
                            "allowedUsers", JsonType.ARRAY,
                            "allowedUserNames", JsonType.ARRAY,
                            "temporaryUser", JsonType.BOOLEAN,
                            "readiness", JsonType.ARRAY,
                            "accessLog", JsonType.OBJECT,
                            "port", JsonType.INTEGER,
                            "apiPath", JsonType.STRING)),
            read(
                    "cli",
                    "/cli",
                    fields(
                            "enabled", JsonType.BOOLEAN,
                            "serverName", JsonType.STRING,
                            "serverVersion", JsonType.STRING,
                            "endpoint", JsonType.STRING,
                            "maxResults", JsonType.INTEGER,
                            "callCount", JsonType.INTEGER,
                            "toolCount", JsonType.INTEGER,
                            "tools", JsonType.ARRAY)),
            read(
                    "activity",
                    "/activity",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "entries", JsonType.ARRAY,
                            "typeCounts", JsonType.OBJECT,
                            "sources", JsonType.ARRAY,
                            "warnings", JsonType.ARRAY,
                            "pageInfo", JsonType.NULLABLE_OBJECT,
                            "persistenceOption", JsonType.NULLABLE_OBJECT)),
            read(
                    "runtime-insights",
                    "/runtime-insights",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "window", JsonType.NULLABLE_OBJECT,
                            "coverage", JsonType.ARRAY,
                            "checks", JsonType.ARRAY,
                            "observations", JsonType.ARRAY,
                            "limitations", JsonType.ARRAY,
                            "notExercised", JsonType.ARRAY,
                            "notExercisedOmitted", JsonType.INTEGER)),
            read(
                    "java-agent",
                    "/java-agent",
                    fields(
                            "state", JsonType.STRING,
                            "reason", JsonType.NULLABLE_STRING,
                            "agentVersion", JsonType.NULLABLE_STRING,
                            "bootUiVersion", JsonType.STRING,
                            "protocol", JsonType.NULLABLE_INTEGER,
                            "expectedProtocol", JsonType.INTEGER,
                            "jdk", JsonType.STRING,
                            "loadMode", JsonType.NULLABLE_STRING,
                            "jarPath", JsonType.NULLABLE_STRING,
                            "startupMicros", JsonType.NULLABLE_INTEGER,
                            "claim", JsonType.NULLABLE_OBJECT,
                            "heldBy", JsonType.NULLABLE_STRING,
                            "sensors", JsonType.ARRAY,
                            "toggles", JsonType.ARRAY,
                            "retransformation", JsonType.NULLABLE_OBJECT,
                            "counters", JsonType.NULLABLE_OBJECT,
                            "messages", JsonType.ARRAY,
                            "warnings", JsonType.ARRAY,
                            "setup", JsonType.OBJECT,
                            "setup.jarPath", JsonType.STRING,
                            "setup.jarFound", JsonType.BOOLEAN,
                            "setup.buildTool", JsonType.STRING,
                            "setup.snippets", JsonType.ARRAY)),
            read(
                    "code-inventory",
                    "/code-inventory",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "run", JsonType.NULLABLE_OBJECT,
                            "scan", JsonType.NULLABLE_OBJECT,
                            "methods", JsonType.NULLABLE_OBJECT,
                            "changes", JsonType.NULLABLE_OBJECT,
                            "dependencies", JsonType.NULLABLE_OBJECT,
                            "limitations", JsonType.ARRAY,
                            "recordingClearedAt", JsonType.NULLABLE_INTEGER)),
            read(
                    "code-paths",
                    "/code-paths",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "status", JsonType.NULLABLE_OBJECT,
                            "routes", JsonType.ARRAY,
                            "excludedMethods", JsonType.ARRAY,
                            "limitations", JsonType.ARRAY,
                            "baseline", JsonType.NULLABLE_OBJECT)),
            read(
                    "side-effects",
                    "/side-effects",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "sensors", JsonType.ARRAY,
                            "limitations", JsonType.ARRAY)),
            capabilityList("email", "/email", "messages", "total", fields("devTrapEnabled", JsonType.BOOLEAN)),
            capture("kafka", "/kafka", "messages"),
            capture("rabbitmq", "/rabbitmq", "messages"),
            capture("jms", "/jms", "messages"),
            read(
                    "websockets",
                    "/websockets",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "framework", JsonType.NULLABLE_STRING,
                            "capturing", JsonType.BOOLEAN,
                            "frameCaptureSupported", JsonType.BOOLEAN,
                            "frameCaptureUnavailableReason", JsonType.NULLABLE_STRING,
                            "sessionTrackingSupported", JsonType.BOOLEAN,
                            "sessionTrackingUnavailableReason", JsonType.NULLABLE_STRING,
                            "brokerPrefixes", JsonType.ARRAY,
                            "applicationDestinationPrefixes", JsonType.ARRAY,
                            "userDestinationPrefix", JsonType.NULLABLE_STRING,
                            "maxEndpoints", JsonType.INTEGER,
                            "maxSessions", JsonType.INTEGER,
                            "maxSubscriptions", JsonType.INTEGER,
                            "maxActivityEntries", JsonType.INTEGER,
                            "endpointsTruncated", JsonType.BOOLEAN,
                            "sessionsTruncated", JsonType.BOOLEAN,
                            "subscriptionsTruncated", JsonType.BOOLEAN,
                            "endpoints", JsonType.ARRAY,
                            "sessions", JsonType.ARRAY,
                            "subscriptions", JsonType.ARRAY,
                            "activity", JsonType.ARRAY,
                            "stats", JsonType.OBJECT,
                            "warnings", JsonType.ARRAY)));

    /**
     * The Live Activity per-request profile, {@code GET /activity/request/{id}}. It is a detail read of the
     * {@code activity} panel rather than its root read, so it is kept out of {@link #reads()}. Every field
     * is present even when the profile is unavailable, so an older client that ignores the later sections
     * and a newer one that reads them see one shape on every adapter.
     */
    private static final ReadContract REQUEST_PROFILE = read(
            "activity",
            "/activity/request/conformance-unknown-request",
            fields(
                    "available", JsonType.BOOLEAN,
                    "unavailableReason", JsonType.NULLABLE_STRING,
                    "request", JsonType.NULLABLE_OBJECT,
                    "sql", JsonType.ARRAY,
                    "sqlGroups", JsonType.ARRAY,
                    "sqlCorrelationApproximate", JsonType.BOOLEAN,
                    "exceptions", JsonType.ARRAY,
                    "security", JsonType.ARRAY,
                    "trace", JsonType.NULLABLE_OBJECT,
                    "timing", JsonType.NULLABLE_OBJECT,
                    "notes", JsonType.ARRAY,
                    "restCalls", JsonType.ARRAY,
                    "cacheAccesses", JsonType.ARRAY,
                    "sections", JsonType.ARRAY,
                    "correlationTiers", JsonType.ARRAY,
                    "approximate", JsonType.BOOLEAN));

    /**
     * The runtime journal's status block, a detail read of the {@code activity} panel ({@code docs/PLAN-v2.md} §5.2),
     * kept out of {@link #reads()} like {@link #requestProfile()}. {@code oldestRetainedAt} is a nullable number, so it
     * is not listed.
     */
    private static final ReadContract RUNTIME_JOURNAL = read(
            "activity",
            "/activity/journal",
            fields(
                    "enabled", JsonType.BOOLEAN,
                    "runId", JsonType.NULLABLE_STRING,
                    "retainedEvents", JsonType.INTEGER,
                    "retainedBytes", JsonType.INTEGER,
                    "maxEvents", JsonType.INTEGER,
                    "maxBytes", JsonType.INTEGER,
                    "reservedEvents", JsonType.INTEGER,
                    "reservedCapacity", JsonType.INTEGER,
                    "evictedEvents", JsonType.INTEGER,
                    "bindingBound", JsonType.NULLABLE_STRING,
                    "queueDepth", JsonType.INTEGER,
                    "queueCapacity", JsonType.INTEGER,
                    "recorded", JsonType.OBJECT,
                    "dropped", JsonType.OBJECT,
                    "droppedEvents", JsonType.INTEGER,
                    "previousRuns", JsonType.ARRAY,
                    "previousRunsUnavailable", JsonType.NULLABLE_STRING,
                    "agentEvidence", JsonType.NULLABLE_OBJECT));

    /**
     * The run's resource track and CPU ledger, a detail read of the {@code activity} panel ({@code docs/PLAN-v2.md}
     * §5.11), kept out of {@link #reads()} like {@link #runtimeJournal()}.
     */
    private static final ReadContract RUNTIME_RESOURCES = read(
            "activity",
            "/activity/resources",
            fields(
                    "available", JsonType.BOOLEAN,
                    "unavailableReason", JsonType.NULLABLE_STRING,
                    "families", JsonType.ARRAY,
                    "points", JsonType.ARRAY,
                    "totals", JsonType.OBJECT));

    /**
     * Code Inventory's paged lists ({@code docs/PLAN-v2.md} §5.15), reads of the {@code code-inventory} panel kept out
     * of {@link #reads()}: each answers the same shape with or without the BootUI agent, {@code available: false} and
     * empty without it.
     */
    private static final List<ReadContract> CODE_INVENTORY_LISTS = List.of(
            read(
                    "code-inventory",
                    "/code-inventory/changes",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "counts", JsonType.NULLABLE_OBJECT,
                            "changes", JsonType.ARRAY,
                            "page", JsonType.OBJECT)),
            read(
                    "code-inventory",
                    "/code-inventory/methods?status=never-executed",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "packages", JsonType.ARRAY,
                            "classes", JsonType.ARRAY,
                            "methods", JsonType.ARRAY,
                            "page", JsonType.OBJECT)),
            read(
                    "code-inventory",
                    "/code-inventory/dependencies",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "counts", JsonType.NULLABLE_OBJECT,
                            "dependencies", JsonType.ARRAY,
                            "page", JsonType.OBJECT)));

    /**
     * The Exceptions panel's <b>Caught in application code</b> section ({@code docs/PLAN-v2.md} M5-6), a read of the
     * {@code exceptions} panel kept out of {@link #reads()}: it answers the same shape with or without the BootUI agent,
     * {@code available: false} and no rows without it.
     */
    private static final ReadContract CAUGHT_EXCEPTIONS = read(
            "exceptions",
            "/exceptions/caught",
            fields(
                    "available", JsonType.BOOLEAN,
                    "unavailableReason", JsonType.NULLABLE_STRING,
                    "limitations", JsonType.ARRAY,
                    "settling", JsonType.INTEGER,
                    "occurrences", JsonType.INTEGER,
                    "findings", JsonType.INTEGER,
                    "insufficient", JsonType.INTEGER,
                    "partial", JsonType.INTEGER,
                    "rows", JsonType.ARRAY));

    /**
     * One exception group's detail read ({@code GET /exceptions/{id}}), a detail read of the {@code exceptions} panel
     * kept out of {@link #reads()}.
     */
    private static final ReadContract EXCEPTION_DETAIL = read(
            "exceptions",
            "/exceptions/conformance-exception-group",
            fields(
                    "group", JsonType.OBJECT,
                    "frames", JsonType.ARRAY,
                    "causes", JsonType.ARRAY,
                    "occurrences", JsonType.ARRAY));

    /**
     * One recorded occurrence inside {@code GET /exceptions/{id}}, including its per-occurrence binding/validation
     * diagnostics.
     */
    private static final ReadContract EXCEPTION_OCCURRENCE = read(
            "exceptions",
            "/exceptions/conformance-exception-group#occurrences[]",
            fields(
                    "timestamp", JsonType.NUMBER,
                    "thread", JsonType.NULLABLE_STRING,
                    "requestMethod", JsonType.NULLABLE_STRING,
                    "requestPath", JsonType.NULLABLE_STRING,
                    "handler", JsonType.NULLABLE_STRING,
                    "source", JsonType.NULLABLE_STRING,
                    "traceId", JsonType.NULLABLE_STRING,
                    "requestId", JsonType.NULLABLE_STRING,
                    "executionId", JsonType.NULLABLE_STRING,
                    "bindingDiagnostics", JsonType.ARRAY,
                    "bindingDiagnosticsTruncated", JsonType.BOOLEAN));

    /** One metadata-only binding/validation diagnostic on an {@link #exceptionOccurrence()}. */
    private static final ReadContract BINDING_DIAGNOSTIC = read(
            "exceptions",
            "/exceptions/conformance-exception-group#occurrences[].bindingDiagnostics[]",
            fields(
                    "targetType", JsonType.STRING,
                    "fieldPath", JsonType.STRING,
                    "reason", JsonType.STRING));

    /**
     * One Side Effects sensor's rows ({@code docs/PLAN-v2.md} §5.16), a read of the {@code side-effects} panel kept out of
     * {@link #reads()}: it answers the same shape with or without the BootUI agent, {@code available: false} and no rows
     * without it.
     */
    private static final ReadContract SIDE_EFFECTS_SENSOR = read(
            "side-effects",
            "/side-effects/sensor?sensor=processes",
            fields(
                    "available", JsonType.BOOLEAN,
                    "unavailableReason", JsonType.NULLABLE_STRING,
                    "sensor", JsonType.OBJECT,
                    "sensor.id", JsonType.STRING,
                    "sensor.state", JsonType.STRING,
                    "rows", JsonType.ARRAY,
                    "page", JsonType.OBJECT,
                    "limitations", JsonType.ARRAY));

    /**
     * Code Paths' tree reads, Beans at runtime, and method probes ({@code docs/PLAN-v2.md} §5.14), reads of the
     * {@code code-paths} panel kept out of {@link #reads()}: each answers the same shape with or without the BootUI agent, {@code available:
     * false} and empty without it, and {@code found: false} for a route or request this run has no tree for.
     */
    private static final List<ReadContract> CODE_PATHS_TREES = List.of(
            read(
                    "code-paths",
                    "/code-paths/route?route=GET%20%2Fnot-a-route",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "route", JsonType.NULLABLE_STRING,
                            "found", JsonType.BOOLEAN,
                            "assemblyOnly", JsonType.BOOLEAN,
                            "warmRequests", JsonType.NUMBER,
                            "firstRequestMillis", JsonType.NULLABLE_NUMBER,
                            "firstRequestId", JsonType.NULLABLE_STRING,
                            "ownMillis", JsonType.NUMBER,
                            "handlerMillis", JsonType.NULLABLE_NUMBER,
                            "shareOf", JsonType.STRING,
                            "depth", JsonType.NUMBER,
                            "nodes", JsonType.ARRAY,
                            "methods", JsonType.ARRAY,
                            "exemplarRequestIds", JsonType.ARRAY,
                            "page", JsonType.OBJECT,
                            "limitations", JsonType.ARRAY,
                            "baseline", JsonType.NULLABLE_OBJECT,
                            "routeDiff", JsonType.NULLABLE_OBJECT)),
            read(
                    "code-paths",
                    "/code-paths/requests/0000000000000000",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "requestId", JsonType.NULLABLE_STRING,
                            "found", JsonType.BOOLEAN,
                            "route", JsonType.NULLABLE_STRING,
                            "assemblyOnly", JsonType.BOOLEAN,
                            "ownMillis", JsonType.NUMBER,
                            "asyncMillis", JsonType.NUMBER,
                            "cut", JsonType.BOOLEAN,
                            "droppedCalls", JsonType.NUMBER,
                            "nodes", JsonType.ARRAY,
                            "topMethods", JsonType.ARRAY,
                            "limitations", JsonType.ARRAY)),
            read(
                    "code-paths",
                    "/code-paths/beans",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "beansAvailable", JsonType.BOOLEAN,
                            "edges", JsonType.ARRAY,
                            "observedEdges", JsonType.NUMBER,
                            "declaredEdges", JsonType.NUMBER,
                            "notCalled", JsonType.NUMBER,
                            "omitted", JsonType.NUMBER,
                            "limitations", JsonType.ARRAY)),
            read(
                    "code-paths",
                    "/code-paths/probes",
                    fields(
                            "available", JsonType.BOOLEAN,
                            "unavailableReason", JsonType.NULLABLE_STRING,
                            "maxActive", JsonType.NUMBER,
                            "maxInvocations", JsonType.NUMBER,
                            "windowSeconds", JsonType.NUMBER,
                            "probes", JsonType.ARRAY,
                            "limitations", JsonType.ARRAY,
                            "shapesAvailable", JsonType.BOOLEAN,
                            "shapesUnavailableReason", JsonType.NULLABLE_STRING)));

    /**
     * One Runtime Insights observation with its evidence, a detail read of the {@code runtime-insights} panel
     * ({@code docs/PLAN-v2.md} §5.5), kept out of {@link #reads()}. An unknown id answers the same shape, unavailable.
     */
    private static final ReadContract RUNTIME_INSIGHT = read(
            "runtime-insights",
            "/runtime-insights/insights/conformance-unknown:0000000000",
            fields(
                    "available", JsonType.BOOLEAN,
                    "unavailableReason", JsonType.NULLABLE_STRING,
                    "observation", JsonType.NULLABLE_OBJECT,
                    "columns", JsonType.ARRAY,
                    "rows", JsonType.ARRAY,
                    "truncated", JsonType.INTEGER));

    /**
     * The current run compared with a kept run, a read of the {@code runtime-insights} panel ({@code docs/PLAN-v2.md}
     * §5.8), kept out of {@link #reads()} like {@link #runtimeInsight()}. Its run and restart-cost objects are nullable
     * when no run is kept or the journal is off.
     */
    private static final ReadContract RUN_COMPARISON = read(
            "runtime-insights",
            "/runtime-insights/comparison",
            fields(
                    "status", JsonType.STRING,
                    "reason", JsonType.NULLABLE_STRING,
                    "current", JsonType.NULLABLE_OBJECT,
                    "previous", JsonType.NULLABLE_OBJECT,
                    "runs", JsonType.ARRAY,
                    "notComparableReasons", JsonType.ARRAY,
                    "behavior", JsonType.ARRAY,
                    "edges", JsonType.ARRAY,
                    "restartCost", JsonType.OBJECT,
                    "latency", JsonType.ARRAY,
                    "limitations", JsonType.ARRAY,
                    "codeChanges", JsonType.NULLABLE_OBJECT,
                    "sideEffects", JsonType.NULLABLE_OBJECT));

    /**
     * The <b>Profile resources</b> session's state, a read of the {@code runtime-insights} panel ({@code docs/PLAN-v2.md}
     * §5.11) kept out of {@link #reads()}: reading it starts nothing, and it answers the same shape whether no session
     * ran, one runs, or JFR is unavailable. Its nullable times are not listed.
     */
    private static final ReadContract RESOURCE_PROFILE = read(
            "runtime-insights",
            "/runtime-insights/resource-profile",
            fields(
                    "state", JsonType.STRING,
                    "reason", JsonType.NULLABLE_STRING,
                    "sampler", JsonType.NULLABLE_STRING,
                    "maxDurationSeconds", JsonType.INTEGER,
                    "cpuSamples", JsonType.INTEGER,
                    "outsideSamples", JsonType.INTEGER,
                    "requests", JsonType.INTEGER,
                    "virtualThreadPinningSupported", JsonType.BOOLEAN,
                    "pinnedEvents", JsonType.INTEGER,
                    "outsidePinnedEvents", JsonType.INTEGER,
                    "pinnedDurationMicros", JsonType.INTEGER,
                    "routes", JsonType.ARRAY,
                    "routesOmitted", JsonType.INTEGER,
                    "limitations", JsonType.ARRAY,
                    "baselinePinned", JsonType.BOOLEAN,
                    "comparison", JsonType.NULLABLE_OBJECT));

    /**
     * What a change to one symbol reaches, a read of the {@code runtime-insights} panel ({@code docs/PLAN-v2.md} §5.7),
     * kept out of {@link #reads()}: an unknown symbol answers the same shape, not found or unavailable.
     */
    private static final ReadContract CHANGE_IMPACT = read(
            "runtime-insights",
            "/runtime-insights/impact?symbol=conformanceUnknownSymbol",
            fields(
                    "status", JsonType.STRING,
                    "reason", JsonType.NULLABLE_STRING,
                    "symbol", JsonType.STRING,
                    "node", JsonType.NULLABLE_STRING,
                    "candidates", JsonType.ARRAY,
                    "structuralReach", JsonType.INTEGER,
                    "observed", JsonType.ARRAY,
                    "observedTotal", JsonType.INTEGER,
                    "notExercised", JsonType.ARRAY,
                    "notExercisedTotal", JsonType.INTEGER,
                    "notExercisedUndetermined", JsonType.BOOLEAN,
                    "sharedResources", JsonType.ARRAY,
                    "sharedResourcesTotal", JsonType.INTEGER,
                    "limitations", JsonType.ARRAY,
                    "observedFrom", JsonType.NULLABLE_STRING,
                    "methods", JsonType.ARRAY,
                    "methodStatus", JsonType.NULLABLE_STRING,
                    "notObserved", JsonType.ARRAY,
                    "notObservedTotal", JsonType.INTEGER,
                    "next", JsonType.ARRAY));

    /**
     * The symbols change impact can check that match what was typed, a read of the {@code runtime-insights} panel
     * ({@code docs/PLAN-v2.md} §5.7) kept out of {@link #reads()}: a query nothing matches answers the same shape.
     */
    private static final ReadContract CHANGE_IMPACT_SYMBOLS = read(
            "runtime-insights",
            "/runtime-insights/impact/symbols?query=conformanceUnknownSymbol",
            fields(
                    "available", JsonType.BOOLEAN,
                    "unavailableReason", JsonType.NULLABLE_STRING,
                    "query", JsonType.STRING,
                    "symbols", JsonType.ARRAY,
                    "total", JsonType.INTEGER));

    /**
     * One request as the runtime journal recorded it, a detail read of the {@code activity} panel ({@code docs/PLAN-v2.md}
     * §5.3, §5.11), kept out of {@link #reads()} like {@link #requestProfile()}. Its nullable objects and numbers are
     * not listed.
     */
    private static final ReadContract REQUEST_JOURNAL_PROFILE = read(
            "activity",
            "/activity/request/conformance-unknown-request/journal",
            fields(
                    "available", JsonType.BOOLEAN,
                    "unavailableReason", JsonType.NULLABLE_STRING,
                    "requestId", JsonType.NULLABLE_STRING,
                    "route", JsonType.NULLABLE_STRING,
                    "timeline", JsonType.ARRAY,
                    "gcPauses", JsonType.ARRAY,
                    "touched", JsonType.OBJECT,
                    "notes", JsonType.ARRAY,
                    "authorizations", JsonType.ARRAY,
                    "baselineComparison", JsonType.NULLABLE_OBJECT));

    private static final List<ActionContract> ACTIONS = buildActions();

    private BootUiApiContractCatalog() {}

    public static List<ReadContract> reads() {
        return READS;
    }

    public static Map<String, ReadContract> readsByPanel() {
        Map<String, ReadContract> contracts = new LinkedHashMap<>();
        READS.forEach(contract -> contracts.put(contract.panelId(), contract));
        return Map.copyOf(contracts);
    }

    /** The per-request profile detail read of the {@code activity} panel, for an id that is never captured. */
    public static ReadContract requestProfile() {
        return REQUEST_PROFILE;
    }

    /** The runtime journal's status block, a detail read of the {@code activity} panel. */
    public static ReadContract runtimeJournal() {
        return RUNTIME_JOURNAL;
    }

    /** The journal request profile's read contract ({@code docs/PLAN-v2.md} §5.3, §5.11). */
    public static ReadContract requestJournalProfile() {
        return REQUEST_JOURNAL_PROFILE;
    }

    /** The Exceptions panel's caught-in-code read contract ({@code docs/PLAN-v2.md} M5-6). */
    public static ReadContract caughtExceptions() {
        return CAUGHT_EXCEPTIONS;
    }

    /** One exception group's detail read contract ({@code GET /exceptions/{id}}). */
    public static ReadContract exceptionDetail() {
        return EXCEPTION_DETAIL;
    }

    /** One exception occurrence's contract inside {@link #exceptionDetail()}. */
    public static ReadContract exceptionOccurrence() {
        return EXCEPTION_OCCURRENCE;
    }

    /** One binding/validation diagnostic's contract inside {@link #exceptionOccurrence()}. */
    public static ReadContract bindingDiagnostic() {
        return BINDING_DIAGNOSTIC;
    }

    /** One Side Effects sensor's rows' read contract ({@code docs/PLAN-v2.md} §5.16). */
    public static ReadContract sideEffectsSensor() {
        return SIDE_EFFECTS_SENSOR;
    }

    /** Code Paths' tree reads' contracts ({@code docs/PLAN-v2.md} §5.14). */
    public static List<ReadContract> codePathsTrees() {
        return CODE_PATHS_TREES;
    }

    /** Code Inventory's paged lists' read contracts ({@code docs/PLAN-v2.md} §5.15). */
    public static List<ReadContract> codeInventoryLists() {
        return CODE_INVENTORY_LISTS;
    }

    /** The resource track's read contract ({@code docs/PLAN-v2.md} §5.11). */
    public static ReadContract runtimeResources() {
        return RUNTIME_RESOURCES;
    }

    /** One Runtime Insights observation's evidence, a detail read of its panel ({@code docs/PLAN-v2.md} §5.5). */
    public static ReadContract runtimeInsight() {
        return RUNTIME_INSIGHT;
    }

    /** The change impact's read contract ({@code docs/PLAN-v2.md} §5.7). */
    public static ReadContract changeImpact() {
        return CHANGE_IMPACT;
    }

    /** The change impact's symbol suggestions' read contract ({@code docs/PLAN-v2.md} §5.7). */
    public static ReadContract changeImpactSymbols() {
        return CHANGE_IMPACT_SYMBOLS;
    }

    /** The <b>Profile resources</b> session's read contract ({@code docs/PLAN-v2.md} §5.11). */
    public static ReadContract resourceProfile() {
        return RESOURCE_PROFILE;
    }

    /** The run comparison's read contract ({@code docs/PLAN-v2.md} §5.8). */
    public static ReadContract runComparison() {
        return RUN_COMPARISON;
    }

    /** Panels serving cached rule violation pages, including when their scan action is read-only. */
    public static List<String> ruleAdvisors() {
        return List.of(
                "architecture",
                "hibernate",
                "spring",
                "rest-api",
                "memory",
                "security",
                "database-advisor",
                "build-advisor");
    }

    public static List<ActionContract> actions() {
        return ACTIONS;
    }

    public static List<ActionContract> actions(Runtime runtime) {
        return ACTIONS.stream()
                .filter(action -> action.runtimes().contains(runtime))
                .toList();
    }

    private static List<ActionContract> buildActions() {
        List<ActionContract> actions = new ArrayList<>();

        springMvc(actions, "http-sessions.clear", "http-sessions", "POST", "/http-sessions/session-key/clear");
        springMvc(
                actions, "http-sessions.invalidate", "http-sessions", "POST", "/http-sessions/session-key/invalidate");
        all(actions, "live-memory.offload", "live-memory", "POST", "/live-memory/offload");
        all(actions, "live-memory.footprint", "live-memory", "POST", "/live-memory/footprint");
        all(actions, "heap-dump.capture", "heap-dump", "POST", "/heap-dump/capture");
        all(actions, "heap-dump.analyze", "heap-dump", "POST", "/heap-dump/analyze");
        all(actions, "heap-dump.delete", "heap-dump", "POST", "/heap-dump/delete");
        all(actions, "threads.download", "threads", "POST", "/threads/download");
        all(actions, "threads.capture", "threads", "POST", "/threads/captures");
        all(actions, "threads.clear", "threads", "POST", "/threads/captures/clear");
        all(
                actions,
                "threads.export",
                "threads",
                "POST",
                "/threads/captures/00000000-0000-0000-0000-000000000000/export");
        all(actions, "threads.observe", "threads", "POST", "/threads/observations");
        all(
                actions,
                "threads.cancel",
                "threads",
                "POST",
                "/threads/observations/00000000-0000-0000-0000-000000000000/cancel");
        all(actions, "memory.scan", "memory", "POST", "/memory/scan");
        all(actions, "build-advisor.scan", "build-advisor", "POST", "/build-advisor/scan");
        all(
                actions,
                "runtime-insights.resource-profile",
                "runtime-insights",
                "POST",
                "/runtime-insights/resource-profile");
        all(
                actions,
                "runtime-insights.resource-profile.stop",
                "runtime-insights",
                "POST",
                "/runtime-insights/resource-profile/stop");
        all(
                actions,
                "runtime-insights.resource-profile.baseline.pin",
                "runtime-insights",
                "POST",
                "/runtime-insights/resource-profile/baseline");
        all(
                actions,
                "runtime-insights.resource-profile.baseline.clear",
                "runtime-insights",
                "DELETE",
                "/runtime-insights/resource-profile/baseline");
        spring(actions, "graalvm.scan.cancel", "graalvm", "POST", "/graalvm/scan/cancel");
        spring(actions, "graalvm.scan", "graalvm", "POST", "/graalvm/scan");
        spring(actions, "graalvm.install", "graalvm", "POST", "/graalvm/install");
        spring(actions, "graalvm.install-all", "graalvm", "POST", "/graalvm/install/all");
        spring(actions, "graalvm.dockerfile.install", "graalvm", "POST", "/graalvm/dockerfile/install");
        spring(actions, "config.override.put", "config", "POST", "/config/overrides");
        spring(actions, "config.override.delete", "config", "DELETE", "/config/overrides/conformance.key");
        all(actions, "loggers.level", "loggers", "POST", "/loggers/io.github.jdubois.bootui.conformance");
        all(actions, "security.scan", "security", "POST", "/security/scan");
        all(actions, "pentesting.scan", "pentesting", "POST", "/pentesting/scan");
        all(actions, "pentesting.targets.start", "pentesting", "POST", "/pentesting/targets/start");
        all(actions, "pentesting.targets.stop", "pentesting", "POST", "/pentesting/targets/stop");
        all(actions, "pentesting.targets.clear", "pentesting", "POST", "/pentesting/targets/clear");
        all(actions, "hibernate.scan", "hibernate", "POST", "/hibernate/scan");
        all(actions, "hibernate-statistics.enable", "hibernate-statistics", "POST", "/hibernate-statistics/enable");
        all(actions, "database-advisor.scan", "database-advisor", "POST", "/database-advisor/scan");
        all(actions, "postgresql.read", "postgresql", "POST", "/postgresql/read");
        all(actions, "mysql.read", "mysql", "POST", "/mysql/read");
        all(actions, "oracle.read", "oracle", "POST", "/oracle/read");
        all(actions, "cache.clear", "cache", "POST", "/cache/clear");
        all(actions, "traces.clear", "traces", "DELETE", "/traces");
        all(actions, "exceptions.clear", "exceptions", "DELETE", "/exceptions");
        all(actions, "exceptions.status", "exceptions", "POST", "/exceptions/conformance-unknown-fingerprint/status");
        all(actions, "code-paths.baseline.pin", "code-paths", "POST", "/code-paths/baseline");
        all(actions, "code-paths.baseline.clear", "code-paths", "DELETE", "/code-paths/baseline");
        all(actions, "code-paths.probe.start", "code-paths", "POST", "/code-paths/probes");
        all(actions, "code-paths.probe.stop", "code-paths", "POST", "/code-paths/probes/0/stop");
        all(actions, "code-paths.probe.delete", "code-paths", "DELETE", "/code-paths/probes/0");
        all(actions, "java-agent.sensor.switch", "java-agent", "POST", "/java-agent/sensors/environment");
        all(actions, "http-probe.execute", "http-probe", "POST", "/http-probe");
        all(actions, "architecture.scan", "architecture", "POST", "/architecture/scan");
        all(actions, "vulnerabilities.scan", "vulnerabilities", "POST", "/vulnerabilities/scan");
        all(actions, "vulnerabilities.triage", "vulnerabilities", "POST", "/vulnerabilities/triage");
        all(actions, "vulnerabilities.triage.clear", "vulnerabilities", "DELETE", "/vulnerabilities/triage");
        spring(actions, "devtools.restart", "devtools", "POST", "/devtools/restart");
        spring(actions, "dev-services.restart", "dev-services", "POST", "/dev-services/services/conformance/restart");
        quarkus(actions, "dev-services.restart", "dev-services", "POST", "/dev-services/conformance/restart");
        all(actions, "flyway.migrate", "flyway", "POST", "/flyway/migrate");
        all(actions, "flyway.clean", "flyway", "POST", "/flyway/clean");
        all(actions, "liquibase.update", "liquibase", "POST", "/liquibase/update");
        all(actions, "rest-api.scan", "rest-api", "POST", "/rest-api/scan");
        all(actions, "spring.scan", "spring", "POST", "/spring/scan");
        spring(actions, "crac.scan", "crac", "POST", "/crac/scan");
        spring(actions, "crac.dockerfile.install", "crac", "POST", "/crac/dockerfile/install");
        spring(actions, "crac.entrypoint.install", "crac", "POST", "/crac/entrypoint/install");
        spring(actions, "crac.install-all", "crac", "POST", "/crac/install/all");
        all(actions, "sql-trace.clear", "sql-trace", "POST", "/sql-trace/clear");
        all(actions, "sql-trace.recording", "sql-trace", "POST", "/sql-trace/recording");
        spring(actions, "transactions.clear", "transactions", "POST", "/transactions/clear");
        spring(actions, "transactions.recording", "transactions", "POST", "/transactions/recording");
        all(actions, "rest-client-trace.clear", "rest-client-trace", "POST", "/rest-client-trace/clear");
        all(actions, "rest-client-trace.recording", "rest-client-trace", "POST", "/rest-client-trace/recording");
        all(actions, "mcp-server.toggle", "mcp-server", "POST", "/mcp-server/toggle");
        all(actions, "tailscale-access.toggle", "tailscale-access", "POST", "/tailscale-access/toggle");
        all(actions, "tailscale-access.check", "tailscale-access", "POST", "/tailscale-access/check");
        all(actions, "tailscale-access.local-user", "tailscale-access", "POST", "/tailscale-access/local-user");
        all(actions, "activity.use-existing-datasource", "activity", "POST", "/activity/use-existing-datasource");
        all(actions, "activity.clear-recording", "activity", "POST", "/activity/journal/clear");
        all(actions, "email.clear", "email", "DELETE", "/email");
        all(actions, "kafka.clear", "kafka", "DELETE", "/kafka");
        all(actions, "rabbitmq.clear", "rabbitmq", "DELETE", "/rabbitmq");
        spring(actions, "jms.clear", "jms", "DELETE", "/jms");
        all(actions, "websockets.clear", "websockets", "DELETE", "/websockets");
        all(actions, "websockets.capture", "websockets", "POST", "/websockets/capture");

        infrastructure(actions, "dismissed-rules.dismiss", "POST", "/dismissed-rules/conformance-rule", ALL, true);
        infrastructure(actions, "dismissed-rules.restore", "DELETE", "/dismissed-rules/conformance-rule", ALL, true);
        infrastructure(actions, "dismissed-findings.dismiss", "POST", "/dismissed-findings", ALL, true);
        infrastructure(actions, "dismissed-findings.restore", "DELETE", "/dismissed-findings", ALL, true);
        infrastructure(actions, "mcp.bridge", "POST", "/mcp", ALL, false);
        infrastructure(actions, "cli.tool", "POST", "/cli/tools/get_overview", ALL, false);
        infrastructure(actions, "otlp.ingest", "POST", "/otlp/v1/traces", SPRING, false);
        return List.copyOf(actions);
    }

    private static ReadContract read(String panelId, String path, Map<String, JsonType> fields) {
        return new ReadContract(panelId, path, JsonType.OBJECT, fields);
    }

    private static ReadContract array(String panelId, String path) {
        return new ReadContract(panelId, path, JsonType.ARRAY, Map.of());
    }

    private static ReadContract advisor(String panelId, String path, String resultField) {
        return read(
                panelId,
                path,
                fields(
                        "localOnly",
                        JsonType.BOOLEAN,
                        "disclaimer",
                        JsonType.STRING,
                        "severityCounts",
                        JsonType.ARRAY,
                        "scan",
                        JsonType.OBJECT,
                        "scan.status",
                        JsonType.STRING,
                        resultField,
                        JsonType.ARRAY));
    }

    /**
     * An advisor whose report always exposes the retrieval metadata, with the notes that explain a missing source path
     * and the comparison with the previous scan ({@code null} on the first scan and for an advisor that does not key
     * its findings). Most also add {@code sampleLocations} to each result.
     */
    private static ReadContract locatedAdvisor(String panelId, String path, String resultField) {
        return read(
                panelId,
                path,
                fields(
                        "localOnly",
                        JsonType.BOOLEAN,
                        "disclaimer",
                        JsonType.STRING,
                        "severityCounts",
                        JsonType.ARRAY,
                        "scan",
                        JsonType.OBJECT,
                        "scan.status",
                        JsonType.STRING,
                        resultField,
                        JsonType.ARRAY,
                        "violationDetails",
                        JsonType.OBJECT,
                        "violationDetails.locationNotes",
                        JsonType.ARRAY,
                        "violationDetails.changes",
                        JsonType.NULLABLE_OBJECT));
    }

    private static ReadContract memory(String panelId, String path) {
        return read(
                panelId,
                path,
                fields(
                        "heap", JsonType.OBJECT,
                        "nonHeap", JsonType.OBJECT,
                        "pools", JsonType.ARRAY,
                        "jvmInputArguments", JsonType.ARRAY,
                        "suggestedJvmOptions", JsonType.STRING,
                        "calculation", JsonType.OBJECT));
    }

    private static ReadContract inventory(String panelId, String path, String availabilityField, String itemsField) {
        return read(
                panelId,
                path,
                fields(availabilityField, JsonType.BOOLEAN, "total", JsonType.INTEGER, itemsField, JsonType.ARRAY));
    }

    private static ReadContract capabilityList(
            String panelId, String path, String itemsField, String totalField, Map<String, JsonType> additionalFields) {
        Map<String, JsonType> required = new LinkedHashMap<>(fields(
                "available",
                JsonType.BOOLEAN,
                "unavailableReason",
                JsonType.NULLABLE_STRING,
                totalField,
                JsonType.NUMBER,
                itemsField,
                JsonType.ARRAY));
        required.putAll(additionalFields);
        return read(panelId, path, required);
    }

    private static ReadContract pagedCapabilityList(
            String panelId, String path, String availabilityField, String itemsField, String totalField) {
        return read(
                panelId,
                path,
                fields(
                        availabilityField,
                        JsonType.BOOLEAN,
                        "unavailableReason",
                        JsonType.NULLABLE_STRING,
                        totalField,
                        JsonType.INTEGER,
                        itemsField,
                        JsonType.ARRAY,
                        "page",
                        JsonType.OBJECT));
    }

    private static ReadContract pagedList(
            String panelId, String path, String itemsField, Map<String, JsonType> additionalFields) {
        Map<String, JsonType> required =
                new LinkedHashMap<>(fields(itemsField, JsonType.ARRAY, "page", JsonType.OBJECT));
        required.putAll(additionalFields);
        return read(panelId, path, required);
    }

    private static ReadContract capture(String panelId, String path, String itemsField) {
        return capture(panelId, path, itemsField, Map.of());
    }

    private static ReadContract capture(
            String panelId, String path, String itemsField, Map<String, JsonType> additionalFields) {
        Map<String, JsonType> required = new LinkedHashMap<>(fields(
                "available",
                JsonType.BOOLEAN,
                "unavailableReason",
                JsonType.NULLABLE_STRING,
                "capturing",
                JsonType.BOOLEAN,
                "totalCaptured",
                JsonType.NUMBER,
                itemsField,
                JsonType.ARRAY));
        required.putAll(additionalFields);
        return read(panelId, path, required);
    }

    private static Map<String, JsonType> fields(Object... pairs) {
        Map<String, JsonType> fields = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            fields.put((String) pairs[index], (JsonType) pairs[index + 1]);
        }
        return Map.copyOf(fields);
    }

    private static void all(List<ActionContract> actions, String id, String panelId, String method, String path) {
        actions.add(new ActionContract(id, panelId, method, path, ALL, true));
    }

    private static void spring(List<ActionContract> actions, String id, String panelId, String method, String path) {
        actions.add(new ActionContract(id, panelId, method, path, SPRING, true));
    }

    private static void springMvc(List<ActionContract> actions, String id, String panelId, String method, String path) {
        actions.add(new ActionContract(id, panelId, method, path, Set.of(Runtime.SPRING_MVC), true));
    }

    private static void quarkus(List<ActionContract> actions, String id, String panelId, String method, String path) {
        actions.add(new ActionContract(id, panelId, method, path, Set.of(Runtime.QUARKUS), true));
    }

    private static void infrastructure(
            List<ActionContract> actions,
            String id,
            String method,
            String path,
            Set<Runtime> runtimes,
            boolean blockedByGlobalReadOnly) {
        actions.add(new ActionContract(id, null, method, path, runtimes, blockedByGlobalReadOnly));
    }

    public enum Runtime {
        SPRING_MVC,
        SPRING_WEBFLUX,
        QUARKUS
    }

    public enum JsonType {
        STRING,
        BOOLEAN,
        INTEGER,
        NUMBER,
        ARRAY,
        OBJECT,
        NULLABLE_STRING,
        NULLABLE_OBJECT,
        NULLABLE_INTEGER,
        NULLABLE_NUMBER,
        NULLABLE_BOOLEAN
    }

    public record ReadContract(
            String panelId, String relativePath, JsonType rootType, Map<String, JsonType> requiredFields) {

        public ReadContract {
            requiredFields = Map.copyOf(requiredFields);
        }
    }

    public record ActionContract(
            String id,
            String panelId,
            String method,
            String relativePath,
            Set<Runtime> runtimes,
            boolean blockedByGlobalReadOnly) {

        public ActionContract {
            runtimes = Set.copyOf(runtimes);
        }
    }
}
