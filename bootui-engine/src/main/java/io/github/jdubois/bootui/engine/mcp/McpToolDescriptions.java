package io.github.jdubois.bootui.engine.mcp;

import java.util.Map;

/** Agent-oriented descriptions for every BootUI MCP tool. */
public final class McpToolDescriptions {

    private static final String AGENT_SENSOR_SWITCH_GUIDANCE =
            " Before switching, read get_agent_status and get_side_effects for the sensor and confirm its current "
                    + "coverage. Enable only when the investigation needs evidence that this sensor uniquely records; "
                    + "explain the collection and performance trade-off and obtain the user's approval first. "
                    + "Sensors: threads propagates context through Thread operations and retransforms java.lang.Thread, "
                    + "so it is opt-in and a failed self-test leaves it off until restart; files records path patterns "
                    + "for file operations, never contents, and is on by default; environment records environment and "
                    + "system-property names, never values, and measured about 6.8% throughput cost on a property-heavy "
                    + "route; thread-activity records threads and executors per request and added about 11.5% overhead "
                    + "on a thread-per-request route (16.6% with default sensors, above the 10% overall budget); "
                    + "thread-locals scans pooled-thread local maps and reports field identity, "
                    + "never values; security-sinks records JDK checks (unfiltered deserialization, weak algorithms, "
                    + "trust-manager configuration) and request input reaching SQL, commands, file paths, or outbound "
                    + "URLs, with values redacted in reports. Request-value matching also retains query/path values in "
                    + "memory while requests run and is only active when bootui.agent.security-sinks.request-values=true "
                    + "was set at startup; it cannot be enabled by this switch. Security-sinks JDK checks measured about "
                    + "3.9% extra throughput cost on the benchmark route, and request matching about 3%. Switches last "
                    + "only for this JVM, are not persisted, and change the evidence available to run comparisons. "
                    + "Disable the sensor after the investigation if it is no longer needed; read get_agent_status again "
                    + "to verify the result.";

    private static final Map<String, String> COMMON = Map.ofEntries(
            Map.entry(
                    "architecture_scan",
                    "Actively scan application classes for architecture and dependency violations. Use for structural "
                            + "reviews; verify each finding against intended module boundaries before changing code."),
            Map.entry(
                    "hibernate_scan",
                    "Actively inspect JPA/Hibernate mappings and persistence configuration for correctness and "
                            + "performance risks. Verify findings against actual query paths and database behavior."),
            Map.entry(
                    "database_advisor_scan",
                    "Actively introspect the physical database schema (tables, columns, keys, indexes) via read-only "
                            + "JDBC metadata, plus PostgreSQL/MySQL/MariaDB catalog checks and Hibernate mapping "
                            + "cross-reference when available. The scan is bounded; anything it could not read is "
                            + "reported as a diagnostic rather than as a passing check. Verify findings against the "
                            + "live schema before changing it."),
            Map.entry(
                    "build_advisor_scan",
                    "Inspect local Maven or Gradle declarations without running the build. Check coverage before interpreting zero findings. "
                            + "tipCount counts optional performance tips separately. Read get_build_advisor_report for the tips and snippets."),
            Map.entry(
                    "memory_scan",
                    "Actively analyze JVM memory and return prioritized findings. Uses bootui.memory.include-histogram "
                            + "(default true): the histogram requests full GC and may pause the JVM; false skips "
                            + "histogram-dependent checks without requesting GC. scan.includeHistogram records the "
                            + "selected mode. Run only when memory evidence is needed."),
            Map.entry(
                    "security_scan",
                    "On explicit request, review application security configuration and bounded local declarations "
                            + "for SpotBugs/FindSecBugs, Semgrep, SonarQube, or CodeQL. BootUI never runs these tools; "
                            + "a local-analyzer-only result does not assess runtime security. Also passively review "
                            + "declared WebSocket wildcard origins (SEC-WS-001, INFO, once per endpoint). Unexposed "
                            + "policies limit coverage; HTTP CORS is not handshake policy evidence. No handshake is attempted. "
                            + "SEC-TLS-001 (INFO) checks for missing hybrid ML-KEM groups in JSSE defaults, not negotiated TLS. "
                            + "This may initialize the default SSL context and load key and trust stores. Treat results as review "
                            + "evidence and verify exploitability before proposing a fix."),
            Map.entry(
                    "pentest_scan",
                    "Actively send bounded synthetic probes to this application's loopback endpoint and return security "
                            + "findings. Run only with permission and verify findings before remediation."),
            Map.entry(
                    "get_live_activity",
                    "Newest events and entry ids only. For why a route is slow, what a reload changed, or what a test "
                            + "run did not exercise, call get_runtime_insights or get_runtime_run_comparison first. At most limit "
                            + "(25) entries; query selects an entry type (SQL, EXCEPTION, REST_CLIENT, ...), a severity "
                            + "(SLOW, WARN, ERROR), or text in the summary, detail, path, or method, such as a route; "
                            + "combine namespace:<value>, application:<value>, run:<value>, instance:<value>, and "
                            + "route:<value> qualifiers to select durable scope; entries retain their origins, and "
                            + "unscoped output warns when it spans multiple applications or runs; "
                            + "pageInfo.hasMore means more entries matched or older ones were not searched (a warning then names "
                            + "the window searched), and typeCounts counts every retained entry."),
            Map.entry(
                    "get_runtime_insights",
                    "Return what this run did that no single panel shows, compacted: coverage first, the checks that "
                            + "did not fully run, then at most limit (8) observations with an id, status, one "
                            + "sentence, counts, an exemplar request id for get_request_profile, a verify line, and "
                            + "whether the default list shows it. query is empty, all, new, security, diff, latency, "
                            + "an observation kind, or a route, table, bean, or class; past the limit, listed rows "
                            + "come first and every kind is listed once before any kind twice. "
                            + "The insufficient and partial counts cover every observation matching this query, "
                            + "including rows omitted by the limit. "
                            + "requests counts completed HTTP exchanges only: zero is not proof nothing ran when "
                            + "an observation names a request or execution, a non-HTTP limitation, or eviction says "
                            + "otherwise. A run-level observation with no exemplar does not. The empty query shares "
                            + "the panel's review-candidate default, which leaves routine time breakdowns, 4xx "
                            + "exception summaries, non-growing AI totals, and garbage collection and heap rows out; "
                            + "a limitation names each kind it left out with its count, and all, a kind, or a route "
                            + "lists them. An empty "
                            + "list "
                            + "means not exercised only when limitations say so. INSUFFICIENT, PARTIAL, "
                            + "NOT_APPLICABLE, and UNAVAILABLE are not successes. next names at most three follow-up "
                            + "calls, each a tool with its arguments and the equivalent bootui command."),
            Map.entry(
                    "get_runtime_insight",
                    "Return one Runtime Insights observation by its id from get_runtime_insights, with every check "
                            + "to verify and at most 20 evidence rows. Drill down with get_request_profile on its "
                            + "exemplar request. An unknown or evicted id is a tool error naming get_runtime_insights, "
                            + "which lists the current ids; available=false with a reason means Runtime Insights is "
                            + "unavailable. The observation status is explicit: insufficient evidence and partial "
                            + "source coverage are not a clean result."),
            Map.entry(
                    "get_runtime_impact",
                    "For a route, bean, class, method (Class#method, with parameter types for one overload, or a "
                            + "bare method name), repository, table, cache, host, or event type id: the routes this run "
                            + "exercised through it, those it did not, and those sharing a resource with it, at most 8 "
                            + "each with totals, a limitation naming the rest, or AMBIGUOUS with candidates. With the BootUI agent, a method's observed routes are those whose "
                            + "requests executed it; notObserved routes ran without showing it, which proves nothing. "
                            + "A checklist of what was and was not exercised, never a verdict that a change is safe. For AMBIGUOUS, "
                            + "NOT_FOUND, or UNAVAILABLE, next names the call that resolves it."),
            Map.entry(
                    "get_runtime_run_comparison",
                    "Compare this run with a kept one: id is optional, previous or a run id. Omitted or previous selects the newest kept run "
                            + "including runs without HTTP traffic; runs lists the others. Comparability first, then "
                            + "codeChanges (with the BootUI agent: changed and added methods, executed or not, and the "
                            + "routes that ran them), then sideEffects (with the agent: hosts, file patterns, processes, and "
                            + "variable names a route, job, or startup uses new or no longer, per sensor COMPARED only when "
                            + "it recorded both runs whole, else NOT_COMPARED with the reason), then at most 8 behavior rows "
                            + "and edges; latency is left out. INSUFFICIENT and NOT_COMPARABLE never "
                            + "mean no change. Call after tests to verify a change. next names the follow-up calls. A run "
                            + "id no kept run has is a tool error naming previous and the kept run ids."),
            Map.entry(
                    "get_resource_profile",
                    "Read Runtime Insights' JFR Profile resources session state, route samples, and differential "
                            + "baseline comparison without starting a recording. Returns state (IDLE, RUNNING, "
                            + "COMPLETED, FAILED, or UNAVAILABLE), sampler (jdk.CPUTimeSample or jdk.ExecutionSample), "
                            + "CPU samples, estimated allocated bytes, virtual-thread pinning events and duration, up "
                            + "to 20 sampled routes with top application frames, baselinePinned, and comparison "
                            + "against the PINNED or PREVIOUS_RECORDING baseline (per-route status GREW, SHRANK, NEW, "
                            + "GONE, or UNCHANGED, CPU sample share delta, allocated bytes delta, pinning delta, and "
                            + "hot frame changes). Optional query filters routes and comparison rows by route, frame, "
                            + "or status (grew, shrank, new, gone, unchanged). CPU is statistical sample counts, never "
                            + "exact wall-clock duration; on JDK 24 and later (JEP 491), synchronized blocks no longer "
                            + "pin virtual threads."),
            Map.entry(
                    "start_resource_profile",
                    "Start a bounded JFR Profile resources recording in Runtime Insights. An action: obtain explicit "
                            + "user approval before starting a JFR session; refused while Runtime Insights or BootUI "
                            + "is read-only. Records CPU samples, allocation samples, and virtual-thread pinning "
                            + "bounded by bootui.resources.jfr.max-duration (default 30s), joined to request segments "
                            + "when the session completes or stop_resource_profile ends it. Poll get_resource_profile "
                            + "until state is COMPLETED after exercising the agreed workload, or call "
                            + "stop_resource_profile once the workload finishes. Starting a second session "
                            + "automatically retains the previous completed session for comparison unless a baseline "
                            + "was explicitly pinned with pin_resource_profile_baseline."),
            Map.entry(
                    "stop_resource_profile",
                    "Stop the running JFR Profile resources recording immediately and return its joined route samples "
                            + "and baseline comparison. An action: use with user approval to end a session started by "
                            + "start_resource_profile once the agreed workload finishes; refused while Runtime "
                            + "Insights or BootUI is read-only."),
            Map.entry(
                    "pin_resource_profile_baseline",
                    "Pin the latest completed JFR Profile resources recording as the baseline for differential "
                            + "comparison. An action: obtain user approval unless covered by bounded verification; "
                            + "refused while Runtime Insights or BootUI is read-only, and refused as a tool error if "
                            + "no completed Profile resources session exists for this application yet. Later "
                            + "recordings compare against this pinned baseline until clear_resource_profile_baseline "
                            + "is called."),
            Map.entry(
                    "clear_resource_profile_baseline",
                    "Clear any retained JFR Profile resources baseline recording for this application. An action: ask "
                            + "the user for approval first; refused while Runtime Insights or BootUI is read-only. "
                            + "Idempotent when no baseline is retained."),
            Map.entry(
                    "get_request_profile",
                    "Open a profileable request or scheduled/message execution id from get_live_activity or a "
                            + "get_runtime_insights exemplar. Returns source=journal with the recorded timeline, route or "
                            + "execution label, authorizations, resources and touched metadata when retained, plus HTTP-exchange "
                            + "details when available; otherwise source=buffers "
                            + "with the HTTP-exchange profile (SQL N+1 groups, exceptionGroupId, and correlation "
                            + "tiers). An id neither retains is a tool error; available=false with source=none means "
                            + "the journal is off or the id cannot be profiled, and says why. Journal "
                            + "events follow panel visibility and exposure policy; do not infer absent work from a "
                            + "missing event."),
            Map.entry(
                    "get_exceptions",
                    "List recent exception groups, newest first. Use a returned id with get_exception_detail for stack "
                            + "frames, causes, and individual occurrences. With the BootUI agent's caught-exceptions "
                            + "sensor, caughtInCode summarizes exceptions application code caught: a finding was not "
                            + "seen rethrown or logged at WARN or above while the evidence was complete; unknown "
                            + "means incomplete evidence, never swallowed. caughtInCode also reports counts for rows "
                            + "below the finding threshold (insufficient) and rows whose outcomes are unknown, pending, "
                            + "or counted only (partial); these are evidence states, not findings. totalExceptions "
                            + "counts the occurrences in the "
                            + "retained groups, so clear_exceptions resets it."),
            Map.entry(
                    "get_exception_detail",
                    "Return stack frames, causes, and occurrences for one exact exception-group id obtained from "
                            + "get_exceptions, or an EXCEPTION entry's exceptionGroupId in get_live_activity. An "
                            + "unknown or cleared id is a tool error."),
            Map.entry(
                    "get_security_logs",
                    "Return a bounded, newest-first snapshot of authentication and authorization audit events. "
                            + "Correlate timestamps and principals with live activity."),
            Map.entry(
                    "get_sql_traces",
                    "Return the current bounded SQL trace snapshot with statements and timings. Application SQL may "
                            + "contain sensitive values; correlate it locally with request or trace identifiers. "
                            + "The retention object reports capacity and retained, reserved, and evicted counts: "
                            + "failed and slow statements are kept longer, so the window is not complete. At most limit (20) "
                            + "newest entries matching query (SQL text, category, call site, error, or request, trace, "
                            + "or execution id); page.hasMore means narrow the query or raise limit. totalCaptured counts the "
                            + "statements recorded since startup, which clear_sql_traces does not reset; stats and "
                            + "entries cover the retained window only."),
            Map.entry(
                    "get_transactions",
                    "Return the current bounded transaction-boundary snapshot with outcomes, timings, nesting, and "
                            + "correlated SQL counts. propagation describes observed boundaries: NEW (physical begin "
                            + "without a known parent), REQUIRES_NEW (child physical begin), NESTED (savepoint), or "
                            + "UNKNOWN (begin failed or ownership unverified), not declared annotation values. A joining method adds no boundary. "
                            + "Use it to verify which local operations actually ran in a "
                            + "transaction. totalCaptured counts the transactions recorded since startup, which "
                            + "clear_transactions does not reset; stats and entries cover the retained window only. "
                            + "Reactive or JTA capture records physical begin/commit/rollback callbacks, not a complete "
                            + "parent or savepoint hierarchy. SQL and connection counts cover JDBC work on the begin "
                            + "thread only, not R2DBC statements or JDBC work moved to another thread."),
            Map.entry(
                    "get_traces",
                    "Return a bounded, newest-first snapshot of distributed and local traces captured by BootUI. Use "
                            + "trace ids to correlate activity, exceptions, SQL, and HTTP exchanges."),
            Map.entry(
                    "get_log_tail",
                    "Return the latest buffered application log snapshot. Messages follow bootui.expose-values: "
                            + "secret-like assignments are masked by default and messages are omitted under "
                            + "METADATA_ONLY, but other sensitive text may remain; use them only in the local "
                            + "diagnostic context. At most limit (50) newest lines matching query (level, logger, thread, or "
                            + "message); page.hasMore means more lines matched."),
            Map.entry(
                    "get_http_exchanges",
                    "Return a bounded, newest-first snapshot of application HTTP request/response metadata. Correlate "
                            + "paths, statuses, and timings with live activity and traces. The retention object "
                            + "reports capacity and retained, reserved, and evicted counts: 5xx and slow exchanges "
                            + "are kept longer, so the window is not complete. At most limit (25) exchanges; page.hasMore means "
                            + "more were retained."),
            Map.entry(
                    "get_http_routes",
                    "Return route performance rankings over the retained HTTP exchanges: per method and route "
                            + "template, request and status-class counts, average, p50, p95, p99 and maximum "
                            + "duration, and share of request time, plus the evidence window. limit is the number "
                            + "of routes per ranking criterion. Figures cover the retained window only, not "
                            + "service-level metrics."),
            Map.entry(
                    "get_overview",
                    "Return stable application identity and runtime context, including versions, active profiles, and "
                            + "BootUI status. Use this before interpreting other results."),
            Map.entry(
                    "get_config",
                    "Search effective configuration by name or displayed value and return a bounded result. Name "
                            + "search is relaxed-binding aware: it ignores case and treats `_` and `-` as `.`, so the "
                            + "dotted, kebab-case, and `UPPER_SNAKE_CASE` spellings of one property all find it — "
                            + "`bootui.mcp.enabled` also finds a value supplied as the environment variable "
                            + "`BOOTUI_MCP_ENABLED`, which is enumerated under that literal name. Values are matched "
                            + "literally, and each row reports the exact name and source its property source published. "
                            + "In `page`, `total` counts every property before filtering while `matched` counts the "
                            + "query hits, so `matched: 0` means this query found nothing, not that the property is "
                            + "absent — retry with a shorter query before concluding it is unset. Secret-like "
                            + "configuration values are masked; prefer a narrow query. At most limit (25) properties; "
                            + "propertySuggestions, the browser's completion list, is always empty here."),
            Map.entry(
                    "get_mappings",
                    "Search request routes and handlers and return a bounded result, including the application's "
                            + "effective `basePath` prefix when configured. Use a path, HTTP concept, or handler "
                            + "name as the query when locating an endpoint."),
            Map.entry(
                    "vulnerabilities_scan",
                    "Run the Dependencies advisor's explicit vulnerability scan (OSV.dev by default) for known "
                            + "vulnerabilities in this application's dependencies and return severity-ranked findings. "
                            + "This sends package names/versions to the configured vulnerability provider and, when "
                            + "enabled, CVE ids to FIRST for optional EPSS enrichment; run only with approval. Check "
                            + "`scan.status`, `scan.message`, `coverage` and `scan.packagesSkipped`: partial or unknown "
                            + "evidence is not a clean result, and inventory coverage does not prove reachability. Fixed "
                            + "versions are supported affected-interval candidates, not verified installable upgrades. "
                            + "Verify compatibility before changing a dependency. EPSS is the highest available per-CVE "
                            + "probability, not a combined probability or severity; optional enrichment failure retains "
                            + "provider findings."),
            Map.entry(
                    "get_loggers",
                    "Search configured loggers by case-insensitive name and return their configured and effective "
                            + "levels, bounded by limit. Use to confirm actual logging levels before or after a code or "
                            + "configuration change."),
            Map.entry(
                    "get_scheduled_tasks",
                    "Return the current scheduled task inventory and recent run history, including timing and outcome. "
                            + "Use to confirm a scheduled job actually ran, and when, rather than assuming from source "
                            + "alone."),
            Map.entry(
                    "get_cache_stats",
                    "Return current cache manager and cache statistics (hits, misses, size) for each configured cache. "
                            + "Use to verify cache behavior before proposing a caching change."),
            Map.entry(
                    "get_database_connection_pools",
                    "Return current connection pool configuration and live metrics (active, idle, pending connections) "
                            + "for each configured datasource. Use to inspect pool settings and instantaneous "
                            + "saturation; call get_database_connection_pool_sizing (bootui db pool-sizing) for "
                            + "evidence-qualified maximum-pool-size candidates, hold-time checks, and verified "
                            + "configuration snippets from recorded traffic."),
            Map.entry(
                    "get_database_connection_pool_sizing",
                    "Return passive, evidence-qualified maximum-pool-size assessments across configured JDBC "
                            + "connection pools from retained runtime journal checkouts. Each pool entry reports its "
                            + "`status` (`INSUFFICIENT_EVIDENCE`, `NO_RESIZE_NEEDED`, `SHORTEN_HOLD_TIME_FIRST`, or "
                            + "`CANDIDATE_EXPERIMENT`), separated `observed` (checkouts, timeouts, queue waits, "
                            + "non-SQL hold share) and `simulated` (FIFO arrival replay with `targetMet` and "
                            + "`lowerBound` flags) quantities, explicit `limitations`, `validationSteps`, and a "
                            + "framework-verified `configuration` snippet only when a candidate experiment is "
                            + "justified and the property binding is verified. Absence of contention is not proof a "
                            + "pool is sized for production peak load. Reading this tool never resizes a pool or "
                            + "authorizes configuration edits; check `DB-POOL-002` against database `max_connections` "
                            + "and obtain explicit user approval before modifying configuration and restarting or "
                            + "reloading."),
            Map.entry(
                    "get_architecture_report",
                    "Return the last completed Architecture advisor report without starting a new classpath scan. Use "
                            + "this cached evidence before deciding whether an active architecture_scan is necessary."),
            Map.entry(
                    "get_hibernate_report",
                    "Return the last completed Hibernate advisor report without starting a new mapping scan. Use this "
                            + "cached evidence before deciding whether an active hibernate_scan is necessary. When "
                            + "the application runs Hypersistence Optimizer, its retained findings appear in the "
                            + "separate optimizer section, which does not affect BootUI rule scores."),
            Map.entry(
                    "postgresql_read",
                    "Actively read PostgreSQL's own pg_stat_* and pg_catalog views for the application datasources "
                            + "and record what the server currently reports: the live session snapshot, cache hit and "
                            + "rollback ratios, connection usage, transaction-ID age, the top normalized statements, "
                            + "index and relation activity, autovacuum state, replication and notable settings. This "
                            + "is a runtime view, not an advisor: it grades nothing and emits no findings. The read is "
                            + "bounded and read-only. Read every section's `reason` before trusting its rows: a "
                            + "section BootUI read only partly stays `AVAILABLE` and carries a non-null `reason`, so "
                            + "`status` alone does not mean complete, while `SKIPPED` and `FAILED` mark a section it "
                            + "did not read at all. A `hint` is a methodology caveat on rows that were read, not "
                            + "missing evidence. `truncated` means the row cap was reached, and any of these degrades "
                            + "the database and report `status` to `PARTIAL`. The usual cause is a role without "
                            + "pg_monitor membership, which hides other backends from the session list and the "
                            + "statement text and replica details from their sections. Budget exhaustion is reported "
                            + "in `reason`, not as row-cap truncation. An empty replica list proves absence only when "
                            + "`replication.replicasAvailable` is true; otherwise the list was not read."),
            Map.entry(
                    "get_postgresql_report",
                    "Return the last completed PostgreSQL runtime view without querying the server again. Before any "
                            + "read has run its `status` is `NOT_READ` and it carries no rows, which means nothing has "
                            + "been looked at rather than that nothing is wrong. Its session snapshot is only as "
                            + "current as that read, so prefer an active postgresql_read when the question is about "
                            + "what the database is doing right now. Check each section's `reason` for missing coverage; "
                            + "an empty replica list proves absence only when `replication.replicasAvailable` is true."),
            Map.entry(
                    "get_database_advisor_report",
                    "Return the last completed Database advisor report without querying schema metadata again. Use this "
                            + "cached evidence before deciding whether an active database_advisor_scan is necessary. When "
                            + "the application runs Hypersistence Optimizer, its database server, JDBC Driver, and "
                            + "connection pool findings appear in the separate optimizer section."),
            Map.entry(
                    "mysql_read",
                    "Actively read the application's MySQL JDBC datasources using bounded, read-only statistics "
                            + "queries. Returns sessions and blocking, normalized statement rankings, table/index "
                            + "activity, InnoDB metrics, local replication channels and curated settings. This is "
                            + "an operational observation, not an advisor or health score. Inspect each section's "
                            + "scope, reason and hint: server-wide counters include other clients, and default-schema "
                            + "association is not exhaustive access to that schema. Unknown values are null; large "
                            + "counters are exact decimal strings. Row-cap truncation is distinct from permission, "
                            + "instrumentation and timeout limitations. An empty replication list establishes absence "
                            + "only when its section was successfully read. Never enables monitoring, reads application "
                            + "records or returns raw session/sample SQL."),
            Map.entry(
                    "get_mysql_report",
                    "Return the last completed MySQL operational report without contacting the database. NOT_READ "
                            + "means no current evidence, not a healthy database; exposure-policy changes invalidate "
                            + "the cached report. Check readAt, per-section scope and limitations before using it. "
                            + "Use mysql_read only when an explicitly approved fresh observation is needed."),
            Map.entry(
                    "oracle_read",
                    "Actively read the application's Oracle Database 19c+ JDBC datasources using bounded, read-only, "
                            + "pack-free queries (never AWR/ASH, SQL Monitor, GV$, V$OPEN_CURSOR, or DBA_FREE_SPACE). "
                            + "Returns vital signs and DB time composition, sessions/blocking/open cursors, "
                            + "literal-redacted statement rankings with fetch/parse signals, non-idle wait events, "
                            + "schema tables/stats freshness, indexes, tablespaces/undo, and curated settings/NLS. "
                            + "This is an operational observation, not an advisor or health score. Inspect each "
                            + "section's scope, reason and hint: instance and container counters include other "
                            + "clients, and ungranted SYS.V_$* or SYS.DBA_* views degrade only their section. Unknown "
                            + "values are null; large counters and signatures are exact decimal strings."),
            Map.entry(
                    "get_oracle_report",
                    "Return the last completed Oracle operational report without contacting the database. NOT_READ "
                            + "means no current evidence, not a healthy database; exposure-policy changes invalidate "
                            + "the cached report. Check readAt, per-section scope, reason, and limitations before "
                            + "using it. Use oracle_read only when an explicitly approved fresh observation is needed."),
            Map.entry(
                    "get_build_report",
                    "Read recent observed Maven builds without starting a build or an advisor scan. Each build "
                            + "shows the 10 slowest modules, goal executions and downloads, the first 10 cache "
                            + "decisions and up to 10 dependencies per shown module. When available, parallelism covers "
                            + "the full reactor, not just the preview. Worker utilization is not CPU usage. "
                            + "downloadSummary counts all recorded attempts, including observed Maven mirrors and confirmed "
                            + "HTTP 429 failures. Missing evidence does not establish direct access to Central. Check limitations for omissions. "
                            + "Compare workspace.checkoutId and historyId with the recorder output. Plain Maven and IDE builds "
                            + "are not recorded. Missing telemetry does not mean the build succeeded or that no builds ran."),
            Map.entry(
                    "get_build_advisor_report",
                    "Read the cached Build advisor report without rescanning. Check scan status and coverage before "
                            + "requesting build_advisor_scan. Verify workspace.checkoutId against bootui maven doctor or bootui gradle doctor for workspace.tool before edits. "
                            + "In rules, TIP entries are optional, not findings. Review snippet "
                            + "and followUpSnippets before proposing changes. Running builds requires separate approval."),
            Map.entry(
                    "get_memory_report",
                    "Return the last completed Memory advisor report without triggering a class histogram or full GC. "
                            + "Use this cached evidence before deciding whether an active memory_scan is necessary."),
            Map.entry(
                    "get_security_report",
                    "Return the last completed Security advisor report without starting a new configuration scan. Use "
                            + "this cached evidence before deciding whether an active security_scan is necessary. A "
                            + "no-Spring-Security report can include local analyzer declarations, declared WebSocket "
                            + "wildcard origins and JSSE defaults; local-analyzer-only advice does not assess runtime security. "
                            + "No SEC-TLS-001 finding does not prove hybrid key exchange support."),
            Map.entry(
                    "get_pentest_report",
                    "Return the last completed Pentesting report without sending any HTTP probes. Use this "
                            + "cached evidence before deciding whether an active pentest_scan is necessary."),
            Map.entry(
                    "get_pentest_surface",
                    "Return the read-only unified pentesting attack-surface map (mapped HTTP routes, authentication "
                            + "posture, AI/MCP endpoints, @Tool methods, runtime-model table and outbound-host reach, "
                            + "and unexercised routes) with optional query filtering and bounded limit. Performs no "
                            + "network calls or mutations."),
            Map.entry(
                    "get_pentest_status",
                    "Return the live Glass-Box pentesting supervisor status (mode DORMANT/ARMED/DISABLED, effective "
                            + "safety tier READ_ONLY/DISPOSABLE_ENV, RPS and request-budget limits, and copyable setup "
                            + "snippets) without executing any probes."),
            Map.entry(
                    "pentest_abort",
                    "Immediately trip the panic-abort flag on the active pentesting supervisor, halting any in-flight "
                            + "active probe run and returning the updated supervisor status."),
            Map.entry(
                    "get_pentest_personas",
                    "List configured (.bootui/personas.properties) and simulated local test users (roles, tenant "
                            + "tags, and credential-presence flags without exposing raw tokens or cookies)."),
            Map.entry(
                    "get_pentest_targets",
                    "Return the opt-in authorization target-learning status (learning state, capture availability, "
                            + "learned URL and route counts, bounds, and active limitations) without executing probes."),
            Map.entry(
                    "start_pentest_targets",
                    "Start learning live eligible 2xx GET application resource URLs into the bounded in-memory "
                            + "target catalog (subsequent traffic only, no backfill) for authorization matrix scans."),
            Map.entry(
                    "stop_pentest_targets",
                    "Pause live authorization target learning while retaining already-learned resource URLs for "
                            + "subsequent authorization matrix scans."),
            Map.entry(
                    "clear_pentest_targets",
                    "Clear all retained traffic-learned authorization target URLs and per-route exclusion notes from "
                            + "memory."),
            Map.entry(
                    "pentest_bola_scan",
                    "Run supervised multi-user Broken Object Level Authorization (BOLA/IDOR) and Broken Function "
                            + "Level Authorization (BFLA) verification on literal 127.0.0.1 loopback when "
                            + "bootui.pentesting.active=ON, testing combined Attack Surface + recorded GET URLs by "
                            + "default (or query=\"surface\" / query=\"recorded\") and confirming leaks via an "
                            + "independent second replay."),
            Map.entry(
                    "get_pentest_findings",
                    "Return the cached active Glass-Box pentesting report (replay-verified findings, source-to-sink "
                            + "proof chains, and count of discarded unproven candidates) without executing probes."),
            Map.entry(
                    "pentest_probe",
                    "Run supervised active Glass-Box probes on literal 127.0.0.1 loopback when "
                            + "bootui.pentesting.active=ON, discarding any candidate that fails independent "
                            + "two-replay verification."),
            Map.entry(
                    "pentest_retest",
                    "Re-verify one replay-verified pentesting finding <id> from get_pentest_findings or pentest_probe "
                            + "(or all retained verified findings when id is omitted) after a code or configuration "
                            + "fix, marking each RESOLVED or STILL_VULNERABLE."),
            Map.entry(
                    "get_rest_api_report",
                    "Return the last completed REST API advisor report without starting a new endpoint scan. Use this "
                            + "cached evidence before deciding whether an active rest_api_scan is necessary. Its exposure "
                            + "inventory reports undocumented and apparently unauthenticated routes; unknown evidence is "
                            + "not a finding and Quarkus routes are partial build-time declarations."),
            Map.entry(
                    "get_vulnerabilities_report",
                    "Return the Dependencies advisor's cached vulnerability report, or the local dependency inventory "
                            + "before the first scan, without contacting the configured vulnerability provider or any "
                            + "other network service. Inspect "
                            + "`scan.status`, `scan.message`, "
                            + "`coverage` and `scan.packagesSkipped` before interpreting absent findings. Partial results "
                            + "retain available evidence; UNKNOWN severity is not zero risk. Coverage describes the "
                            + "inventory provider's accounting, not shaded-library discovery or exploitability. With the "
                            + "BootUI agent, `runtimeReach` says whether a dependency's classes, or a class its advisory "
                            + "names, loaded in this JVM: a prioritization hint that never changes severity, and "
                            + "NOT_LOADED means not loaded yet, not unreachable. Advisory triage records a developer "
                            + "decision, not a fix: CONFIRMED stays active; ACCEPTED_RISK is not resolved "
                            + "and projects to VEX exploitable with will_not_fix. Decisions are CycloneDX VEX statements "
                            + "in the project's VEX file; legacy DISMISSED has no inferred VEX state. Local licence evidence is informational "
                            + "and does not change vulnerability scoring; an empty or incomplete preview is not clearance. "
                            + "Each dependency retains at most one licence entry in this compact view. At most limit (10) "
                            + "dependencies, vulnerable first, matching query (coordinates, severity, licence value, SPDX "
                            + "ID or category, or an advisory id or alias); totals stay "
                            + "whole-report counts and page.matched counts the query hits. Each dependency lists at most 5 "
                            + "advisories, active and most severe first, without details and with at most 3 references "
                            + "and symbols; advisories.omitted and advisories.detailsOmitted count what was left out. "
                            + "Query an exact group:artifact to list all its advisories, or an exact advisory id or "
                            + "alias to read it whole."),
            Map.entry(
                    "get_metrics",
                    "Search the current application metrics inventory and return a bounded page of local meter values. "
                            + "Use a narrow metric-name query when diagnosing one runtime signal. At most limit (25) meters; "
                            + "page.hasMore means more matched."),
            Map.entry(
                    "get_live_memory",
                    "Return a passive snapshot of current JVM heap, non-heap, and per-memory-pool usage without "
                            + "requesting GC or a class histogram. Sizing recommendations come from get_jvm_tuning; "
                            + "garbage collection and class-loading meters from get_metrics; threads from get_threads."),
            Map.entry(
                    "get_agent_status",
                    "Return the BootUI Java agent's status: NOT_ATTACHED, DORMANT, ARMED, HELD by another application, "
                            + "DISARMED, UNAVAILABLE, FAILED, or DISABLED with a reason; versions, the current claim, "
                            + "sensors, and setup snippets that attach it. This read never claims, installs, or "
                            + "changes the agent. Sensors are summarized (state, counters, failures); query with a sensor id, such "
                            + "as executors, to list only matching sensors with their hooks and self-test steps. Every "
                            + "matching sensor is listed, so the tool takes no limit. Once the executors sensor has "
                            + "counted overflow, a task object several requests submit may have run with another "
                            + "request's context."),
            Map.entry(
                    "enable_agent_sensor",
                    "With the user's authorization, switch on one supported BootUI Java agent sensor for this "
                            + "application now and for later claims in this JVM; the override is not persisted. id is "
                            + "one of threads, files, environment, thread-activity, thread-locals, or security-sinks. "
                            + "The agent must be attached, armed for this application, and support runtime switches. "
                            + "Returns the updated Java Agent report; use get_agent_status to verify recording."
                            + AGENT_SENSOR_SWITCH_GUIDANCE),
            Map.entry(
                    "disable_agent_sensor",
                    "With the user's authorization, switch off one supported BootUI Java agent sensor for this "
                            + "application now and for later claims in this JVM; the override is not persisted. id is "
                            + "one of threads, files, environment, thread-activity, thread-locals, or security-sinks. "
                            + "The agent must be attached, armed for this application, and support runtime switches. "
                            + "Returns the updated Java Agent report; use get_agent_status to verify it stopped recording."
                            + AGENT_SENSOR_SWITCH_GUIDANCE),
            Map.entry(
                    "get_code_inventory",
                    "Return Code Inventory: did the code that changed since the previous run execute in this run? "
                            + "Advertised only while the BootUI agent's inventory sensor records this run (see "
                            + "get_agent_status). Counts "
                            + "first (N of M tracked methods executed, changed, added, removed, dependencies), then at "
                            + "most limit (25) rows of query: changed (the default; methods changed or added since the "
                            + "previous DevTools restart or Quarkus live reload, not executed first, with the first "
                            + "request id and route that ran each), never-executed, not-tracked, executed, "
                            + "dependencies (declared jars not loaded in this run first), or a package, class, or "
                            + "method name. "
                            + "NOT_TRACKED is not NEVER_EXECUTED; a jar not loaded in this run is not proof it is "
                            + "unused."),
            Map.entry(
                    "get_code_paths",
                    "Return Code Paths: which application bean methods each route spends its time in, from the BootUI "
                            + "agent's code-paths sensor. Advertised only while that sensor records this run (see "
                            + "get_agent_status). Without query, the routes slowest warm median first, at most limit "
                            + "(10), each with its top methods by self time; with query, the routes whose label, top "
                            + "methods, or any method their requests ran (a route's first request included) contain it, "
                            + "and for a single route its method nodes with the most self time; baseline reports "
                            + "whether a PINNED or PREVIOUS_RUN snapshot is retained for compare_code_paths. "
                            + "Times are per warm request; each node's calls list the SQL, REST client, cache, and AI "
                            + "calls recorded while it was the innermost instrumented method on their thread, whose time "
                            + "is part of its self time; calls recorded on another thread carry no stamp and show under "
                            + "no node. An assemblyOnly route's handler ran on an event loop, returned a reactive or "
                            + "asynchronous result, or BootUI could not tell where its work ran, so its tree times "
                            + "assembly, not the work. Node percentiles are approximate, from log2 buckets."),
            Map.entry(
                    "compare_code_paths",
                    "Compare Code Paths route and method call trees against the retained baseline. Advertised only "
                            + "while the BootUI agent's code-paths sensor records this run (see get_agent_status). "
                            + "Uses the explicit baseline from pin_code_paths_baseline (comparing the post-pin warm "
                            + "window within the same run, or the new run after a reload) or the automatic "
                            + "PREVIOUS_RUN baseline retained across a live reload; without a baseline, returns "
                            + "matched=0 and a limitation naming pin_code_paths_baseline. Without query, lists routes "
                            + "with regressions first (SLOWER, FASTER, NEW, NOT_EXERCISED, UNCHANGED), at most limit "
                            + "(10); query accepts slower, faster, new, not-exercised, unchanged, or a route or method "
                            + "name. When one route matches, hottestNodes lists its method nodes ordered by largest "
                            + "own-time and call-count change, with diff status (SLOWER, FASTER, NEW, REMOVED, "
                            + "UNCHANGED), baselineOwnMillis, deltaOwnMillis, deltaOwnPercent, and "
                            + "deltaCallsPerRequest. NOT_EXERCISED means no warm request reached that baseline route "
                            + "since the baseline, never that the route disappeared. An assemblyOnly route times "
                            + "handler assembly only."),
            Map.entry(
                    "pin_code_paths_baseline",
                    "Pin the current settled Code Paths warm trees as the baseline for differential comparison. An "
                            + "action: ask the user for approval first unless bounded verification already permits it; "
                            + "refused while Code Paths or BootUI is read-only. Opens a post-pin measurement window "
                            + "in the current run so subsequent warm requests compare cleanly against the pre-pin "
                            + "baseline without restarting the JVM; calling it again after post-pin traffic merges "
                            + "updated routes while preserving un-exercised baseline routes. Refused as a tool error "
                            + "when no route has a warm call tree yet (send a warmup request plus measured requests "
                            + "and wait about two seconds first)."),
            Map.entry(
                    "clear_code_paths_baseline",
                    "Clear any retained Code Paths baseline snapshot and close any post-pin measurement window. An "
                            + "action: ask the user for approval first; refused while Code Paths or BootUI is "
                            + "read-only. Idempotent when no baseline is retained."),
            Map.entry(
                    "start_method_probe",
                    "Start a method probe: an action that retransforms one application method of the running "
                            + "application to record its next 20 invocations, for at most 60 seconds (five probes at "
                            + "once), then removes itself; it ends with the run. Ask the user for separate approval "
                            + "before starting one, even when other tools were approved. id is the method, "
                            + "binary.Class#name, with its JVM descriptor for an overloaded one, as Code Paths, Code "
                            + "Inventory, and get_code_paths name it (com.example.PriceService#quote(I)J); it must be a "
                            + "method the agent instrumented, in the application's packages. Refused while the Code "
                            + "Paths panel or BootUI is read-only, without the BootUI agent, or when five probes run. "
                            + "Returns the probe, starting: retransformation happens afterwards, so call "
                            + "get_method_probe with its id until it is active before running the code, run the code "
                            + "before its endsAt, then call it again. "
                            + "Metadata only, in every exposure mode: durations, thread kind, request id, outcome, "
                            + "exception type, and calling frame, never argument or return values."),
            Map.entry(
                    "get_method_probe",
                    "Return a method probe by the id start_method_probe returned: its state (starting, active, ending, ended, failed), why it ended "
                            + "or failed, and each recorded invocation's duration, thread kind, request id, outcome or "
                            + "exception type, and calling frame. Metadata only, never argument or return values. Poll "
                            + "it until active before running the code: invocations at 0 is evidence the path never "
                            + "reached the method only when the probe was active before the code ran and is still "
                            + "active, or the code finished before its endsAt and it did not end early; a probe that "
                            + "never became active, failed, or ended before the code finished is inconclusive. An "
                            + "active "
                            + "probe waitingForClass has not seen its class load in this run yet, and an async method's "
                            + "durations time the assembly of its result only. An unknown or expired probe id is a "
                            + "tool error."),
            Map.entry(
                    "get_side_effects",
                    "Return Side Effects: what the application does outside the JVM, from the BootUI agent's "
                            + "side-effect sensors; this version records the processes it starts, its network: "
                            + "connects, datagram sends, and host names the JVM resolved, the blocking calls (sleep, wait, "
                            + "park, a blocking network or file operation) started on an event loop, the sockets, and "
                            + "with files the streams, a request left open or never closed (resources), and, opt-in, the "
                            + "files it opens, deletes, moves, and copies, the environment variables and system "
                            + "properties it reads, the threads it starts and executors it creates (thread-activity), "
                            + "the thread locals a request or a job left set on its pooled thread (thread-locals), "
                            + "and request input reaching a sink (security-sinks, request-input-in-sink) with JDK checks: "
                            + "deserialization without a filter, weak algorithms, and trust managers. "
                            + "Advertised only while "
                            + "the agent is armed for this run (see get_agent_status). Every sensor first, with its "
                            + "coverage (recording, not-claimed, not-available in this version, ...), without its hooks "
                            + "or, when none of its rows is listed, its fixed limitations unless query names that sensor, "
                            + "then at most limit "
                            + "(20) rows, most frequent first, matching query: a sensor id such as processes, network, "
                            + "files, or blocking, 'not captured' for hidden outbound calls, or part of a route, target, client, or "
                            + "call site. A row is attributed to a request's route, work no request owns, startup, or a "
                            + "thread family, with the call site, the bean method it ran inside, counts, failures, "
                            + "exits or connections, times, and up to three request ids. A process row names the "
                            + "command's file name only, never its arguments or environment; a network row names a host "
                            + "and port, the client recognized from the calling frames, and whether a visible panel "
                            + "(REST Client Trace, SQL Trace, a broker's panel, Email) captured the work, never a byte "
                            + "sent or received; a file row a path pattern (./ for the working directory, $TMPDIR, ~, ids "
                            + "as {n}) with its kind, location, and origin (application, library, class-path, jdk, "
                            + "logging), never contents; an environment row a name, never its value; a blocking row the "
                            + "operation, the event loop's thread family, and how long it blocked, not-applicable on "
                            + "Spring MVC, which runs no event loop; a thread-activity row a thread's family or an "
                            + "executor's class, how many a request started (count / requests), how many were still "
                            + "running when their request ended (leftRunning), and executors shut down (completed) or "
                            + "reclaimed without a shutdown (failed), library and JDK pools by origin, never what a "
                            + "thread holds; a thread-locals row the static field holding a thread local left set "
                            + "(kind left set, inheritable, or with initial value), by how many requests, set during the "
                            + "request with no call site, never its value; a resources row the resource's kind (file "
                            + "input stream, file channel, socket, ...) and its target as the files and network rows "
                            + "show it, by origin (application, or a library the application called), how many were "
                            + "reclaimed by the garbage collector never closed (failed: the leak), still open after their "
                            + "request (leftRunning) and closed after it (completed), both a pool's or a cache's hand-off "
                            + "rather than a leak, never contents; a security-sinks row the SQL text, command "
                            + "and argument index, file path pattern, or outbound URL that a request parameter's value "
                            + "reached unchanged, with that value redacted to {name}, the parameter's name, and a "
                            + "sentence stating the fact (for SQL, inside or outside a literal), a fact to check in the "
                            + "code; or a JDK check: an ObjectInputStream read without a filter with the classes read, "
                            + "a weak MessageDigest or Cipher algorithm asked for by application or library code "
                            + "(origin), or a trust manager, default hostname verifier, or SSL socket factory the "
                            + "application installed, never a value."),
            Map.entry(
                    "get_jvm_tuning",
                    "Return the current JVM sizing facts and generated tuning recommendations using detected defaults: "
                            + "the JVM's arguments, the memory calculation, suggested options, and the Kubernetes "
                            + "recommendation; per-pool usage comes from get_live_memory. This is a passive calculation "
                            + "and does not change JVM or container settings."),
            Map.entry(
                    "get_jvm_tuning_advisor",
                    "Return passive, evidence-driven JVM memory planning notes, steady-state workload and organic GC "
                            + "observations, version- and vendor-gated garbage-collector candidate hypotheses, and "
                            + "comparability-gated previous-versus-current run comparisons without requesting GC, "
                            + "class histograms, thread dumps, or JFR recordings. Optional query qualifiers "
                            + "(jdk:<version>, vendor:<name>, cores:<count>, memory:<mib>, "
                            + "objective:<latency|throughput|footprint|balanced|development>, slo:<ms>) evaluate a target "
                            + "deployment; omitted qualifiers stay null rather than assumed. Candidate flags are "
                            + "hypotheses that require a JVM restart and controlled before/after run comparison; "
                            + "recommendedWinner requires a clear improvement without material regressions. Development "
                            + "compares two cold starts without traffic minimums; other objectives require at least "
                            + "30 HTTP requests and 20 warm latency samples per run."),
            Map.entry(
                    "get_startup_check",
                    "Return launch-level signals of this JVM that affect start-up time, as derived values only: the "
                            + "JDK version and vendor, the launch form (JAR, MAIN_CLASS, or UNKNOWN), whether classes "
                            + "load through the Spring Boot nested-JAR class loader, whether an AOT cache or CDS "
                            + "archive is requested and actually mapped, whether the BootUI Java agent is attached, the "
                            + "garbage collectors, processors, maximum heap, uptime, and the framework facts the "
                            + "runtime knows (lazy initialization, JSP engine, Tomcat TLD skip patterns, start-up "
                            + "duration), null when unknown. Findings carry an id (STARTUP-*), a severity, evidence, a "
                            + "suggested optimization, and how BootUI confirms the change. applicable is false on a "
                            + "GraalVM native image. Findings describe how this JVM was launched, which in development "
                            + "usually differs from production; confirm the production launch before ranking them. "
                            + "This reads MXBeans and system properties only and changes nothing; per-bean start-up "
                            + "steps come from get_startup_timeline."),
            Map.entry(
                    "get_heap_dump_report",
                    "Return passive heap-dump status, file metadata, and any already-cached analysis. This does not "
                            + "capture, analyze, download, or delete a heap dump."),
            Map.entry(
                    "get_threads",
                    "Search the current JVM thread snapshot and return a bounded page of thread states and stack "
                            + "summaries. This does not generate or download the raw thread-dump artifact. At most limit (25) "
                            + "threads; page.hasMore means more matched."),
            Map.entry(
                    "capture_thread_snapshot",
                    "Explicitly acquire one bounded, masked platform-thread capture for retained analysis. "
                            + "Collection can briefly pause the JVM. No virtual-thread census is implied. "
                            + "Obtain permission for the collection cost. No Java agent is required. "
                            + "Inspect get_thread_analysis using the returned capture id; never infer a complete population "
                            + "or complete lock ownership when quality reports omissions."),
            Map.entry(
                    "get_thread_snapshots",
                    "List retained thread capture metadata without acquiring JVM stacks. Captures expire or can be cleared; "
                            + "use capture_thread_snapshot explicitly to collect evidence."),
            Map.entry(
                    "get_thread_analysis",
                    "Read retained contention roots, direct/transitive impact, cycles, unresolved waits and exact visible-stack "
                            + "groups. id is a capture id from capture_thread_snapshot or get_thread_snapshots; omit it for "
                            + "the latest retained capture. An expired explicit id never falls back to fresh evidence. "
                            + "Follow rootBlockers[].observationId and blockedObservationIds with get_thread_detail "
                            + "to inspect both the lock owner and its blocked waiters before proposing a source fix. "
                            + "This tool accepts id only; section page.hasMore or truncated ID lists mean incomplete "
                            + "coverage, not absence of other blockers. A cycle is not automatically a native "
                            + "deadlock and repeated visible stacks are not proof of a hang."),
            Map.entry(
                    "get_thread_detail",
                    "Read one retained thread's masked stack and lock context using its exact capture-scoped observation "
                            + "id from get_thread_analysis, not a live numeric thread id or finite session id. "
                            + "Inspect thread.stackTrace, lockOwnerId, activity and truncation/ownership flags; "
                            + "locate relevant application frames in source before changing synchronization. "
                            + "No JVM collection occurs and no native lock identity is inferred."),
            Map.entry(
                    "clear_thread_snapshots",
                    "Clear retained thread evidence. An active finite observation can collect its remaining samples; "
                            + "use cancel_thread_observation first to stop it. Cleared samples are reported explicitly."),
            Map.entry(
                    "start_thread_observation",
                    "Explicitly start a finite bounded thread observation using configured sample count and cadence. "
                            + "This schedules JVM stack acquisitions, not continuous monitoring. Obtain permission for the "
                            + "collection cost. Read get_thread_observation with the returned observation id; repeated "
                            + "sampled stacks do not establish continuous inactivity or a busy loop. While running, "
                            + "poll retained status only: live get_threads, snapshots, and downloads share acquisition "
                            + "and can fail a scheduled sample. Busy or missed samples fail without retrying."),
            Map.entry(
                    "get_thread_observation",
                    "Read finite observation status and bounded comparisons without collecting another sample. "
                            + "id comes from start_thread_observation; omit it for the latest session. CPU is an adjacent "
                            + "counter delta over a measured interval, not a lifetime total or a wall-clock utilization guess."),
            Map.entry(
                    "cancel_thread_observation",
                    "Cancel the finite observation id returned by start_thread_observation. A native JVM management call "
                            + "already in flight cannot be interrupted; cancellation prevents its publication and future samples."),
            Map.entry(
                    "get_profile_diff",
                    "Return the current active-profile configuration comparison using masked local configuration data. "
                            + "Use it to identify profile-specific differences without changing profiles."),
            Map.entry(
                    "get_flyway_migrations",
                    "Return the current Flyway migration history and status without running migrate or clean. Verify "
                            + "pending and failed migrations against the configured datasource."),
            Map.entry(
                    "get_liquibase_changesets",
                    "Return the current Liquibase change-set history and status without running update. Verify pending "
                            + "and failed changesets against the configured datasource."),
            Map.entry(
                    "get_rest_client_traces",
                    "Return the current bounded REST-client trace snapshot with masked headers and bodies according to "
                            + "BootUI exposure policy. This does not send requests or change recording state. The "
                            + "retention object reports capacity and retained, reserved, and evicted counts: failed, "
                            + "error, and slow calls are kept longer, so the window is not complete. totalCaptured counts the calls "
                            + "recorded since startup, which clear_rest_client_traces does not reset; stats and "
                            + "entries cover the retained window only. At most limit (20) newest entries matching "
                            + "query (method, URI, host, path, status, client type, error, call site, or request, "
                            + "trace, or execution id); page.hasMore means narrow the query or raise limit."),
            Map.entry(
                    "get_ai_overview",
                    "Return the local AI-framework telemetry overview derived from already-captured OTLP spans. This "
                            + "does not invoke a model, send a prompt, or make any network request. "
                            + "aiFrameworkDetected says whether any supported AI framework is present on every stack; "
                            + "springAiDetected is Spring AI only, so it is always false on Quarkus, and "
                            + "langChain4jDetected covers LangChain4j, including Quarkus LangChain4j."),
            Map.entry(
                    "get_emails",
                    "Return the bounded local email-capture inventory with content governed by BootUI exposure policy. "
                            + "This does not send, download, or delete any message."),
            Map.entry(
                    "get_kafka_activity",
                    "Return the bounded local Kafka activity snapshot captured from application producers and consumers. "
                            + "This does not publish, consume, clear, or contact a broker."),
            Map.entry(
                    "get_hibernate_statistics",
                    "Return the live Hibernate ORM statistics of the application's persistence unit: sessions, "
                            + "transactions, entity and collection loads, fetches, and writes, query executions with "
                            + "the slowest query, and query and second-level cache hits, misses, and puts per region. "
                            + "Counters are cumulative since startup or since statistics were enabled. available=false "
                            + "with unavailableReason when no SessionFactory is found or statistics are off; this read "
                            + "never enables them, and enableAvailable=true means the user can enable them for this "
                            + "run from the Hibernate Statistics panel."),
            Map.entry(
                    "get_websockets",
                    "Return the WebSocket endpoints, live sessions, STOMP subscriptions and broker prefixes, and a "
                            + "bounded newest-first activity log of connects, disconnects, and frames, with aggregate "
                            + "counters. Metadata only: a frame's size, never its payload. frameCaptureSupported and "
                            + "sessionTrackingSupported say what this stack can observe, with the reason when not, so "
                            + "an empty list is not proof no client connected; the *Truncated flags mark capped lists. "
                            + "This read never opens, closes, or sends on a connection, and does not clear the log."),
            Map.entry(
                    "get_rabbitmq_activity",
                    "Return the bounded local RabbitMQ activity snapshot captured from application publishers and "
                            + "listeners. This does not publish, consume, clear, or contact a broker."),
            Map.entry(
                    "get_dev_services",
                    "Return the current local Dev Services or development-service inventory and masked connection "
                            + "metadata. This does not start, stop, restart, or contact a service."),
            Map.entry(
                    "clear_sql_traces",
                    "Clear the bounded in-memory SQL trace buffer. This does not execute SQL or change whether trace "
                            + "recording is enabled."),
            Map.entry(
                    "pause_sql_trace_recording",
                    "Pause SQL trace recording. Existing buffered traces remain available until explicitly cleared."),
            Map.entry(
                    "resume_sql_trace_recording",
                    "Resume SQL trace recording. This only affects BootUI's bounded local capture and does not execute "
                            + "SQL."),
            Map.entry(
                    "clear_traces",
                    "Clear BootUI's bounded in-memory trace buffer. This does not contact a telemetry backend or alter "
                            + "application tracing configuration."),
            Map.entry(
                    "clear_rest_client_traces",
                    "Clear the bounded in-memory REST-client trace buffer. This does not send an HTTP request or change "
                            + "recording state."),
            Map.entry(
                    "pause_rest_client_recording",
                    "Pause REST-client trace recording. Existing buffered calls remain available until explicitly "
                            + "cleared."),
            Map.entry(
                    "resume_rest_client_recording",
                    "Resume REST-client trace recording. This only affects BootUI's bounded local capture and sends no "
                            + "HTTP request."),
            Map.entry(
                    "clear_exceptions",
                    "Clear BootUI's bounded in-memory exception groups and occurrences. This does not suppress, handle, or "
                            + "change application exceptions."),
            Map.entry(
                    "analyze_heap_dump",
                    "Analyze the live JVM heap with a value-free class histogram (HotSpot GC.class_histogram, which "
                            + "requests a garbage collection) and return the Heap Dump report: top classes by instance count and "
                            + "shallow size, never object values. It reads the running heap, not a dump file, so it "
                            + "works with no captured dump (dumpCount 0) and reports capture.status ANALYZED. It never "
                            + "writes, captures, downloads, or deletes a heap dump."));

    /** How the shared tools of the platform-aware {@code spring} panel behave on Quarkus. */
    private static final String QUARKUS_APPLICATION_ADVISOR =
            "On Quarkus, the same tool runs the Quarkus application advisor (QA-* rules) instead.";

    /** Why a Quarkus agent still calls a Spring-named tool. */
    private static final String SPRING_NAMED_ON_QUARKUS = "The tool keeps its Spring name, shared with Spring Boot, so"
            + " published CLI binaries and agent configurations keep working.";

    /** Advisors whose findings carry structured violation locations. */
    private static final java.util.Set<String> LOCATED_ADVISORS =
            java.util.Set.of("architecture", "rest_api", "hibernate");

    private McpToolDescriptions() {}

    public static String forStack(String name, McpToolCatalog.Stack stack) {
        return switch (stack) {
            case SPRING_MVC, SPRING_WEBFLUX -> spring(name);
            case QUARKUS -> quarkus(name);
            case STANDALONE -> standalone(name);
        };
    }

    /** Guidance for tools explicitly supported by the plain Java listener. */
    public static String standalone(String name) {
        McpToolCatalog.require(name, McpToolCatalog.Stack.STANDALONE);
        String description =
                switch (name) {
                    case "get_http_exchanges" ->
                        "List retained HTTP exchanges, newest first. Only the method, declared servlet mapping, "
                                + "status and timing are captured. No raw URLs, headers or bodies. The bounded window "
                                + "may favor failures and slow requests. Limit defaults to 25.";
                    case "get_http_routes" ->
                        "Rank retained HTTP requests by route and method. A catch-all servlet mapping can combine many "
                                + "application routes. Use get_http_exchanges for the underlying request timings.";
                    case "get_overview" ->
                        "Return the application identity and runtime context. Check the Plain Java run identity before "
                                + "comparing evidence from different JVM launches.";
                    case "get_config" ->
                        "Search configuration by name or displayed value. This read covers system properties and environment "
                                + "variables only. Secret-like values are masked; metadata-only mode omits values. Prefer a "
                                + "narrow query; limit defaults to 25. page.total counts all properties before filtering "
                                + "and page.matched counts query hits.";
                    case "get_vulnerabilities_report" ->
                        "Read the local dependency inventory. This lists Maven and embedded CycloneDX metadata only, "
                                + "without contacting a provider or scanning for vulnerabilities. Filter by coordinates; "
                                + "limit defaults to 10. Missing findings do not mean the dependencies are safe.";
                    case "get_agent_status" ->
                        "Read the BootUI Java agent's status. This read-only tool never claims, installs, or changes the agent. "
                                + "Use query to filter any reported sensors by id; an empty list is not proof of inactivity.";
                    case "get_live_memory" ->
                        "Return current heap, non-heap and per-pool memory usage without requesting GC or a class histogram. "
                                + "Use get_jvm_tuning for sizing recommendations and get_threads for thread states.";
                    case "get_jvm_tuning_advisor" ->
                        "Return passive JVM memory planning and garbage collector guidance. Optional query qualifiers "
                                + "(jdk:<version>, vendor:<name>, cores:<count>, memory:<mib>, "
                                + "objective:<latency|throughput|footprint|balanced|development>, slo:<ms>) model a target "
                                + "deployment without requesting GC, thread dumps, class histograms or JFR recordings. "
                                + "Treat candidate flags as hypotheses, not measured improvements.";
                    case "get_startup_check" ->
                        "Read launch-level JVM startup signals and recommendations. These are derived values only, "
                                + "including the JDK, launch form, garbage collectors and heap size. Verify STARTUP-* "
                                + "findings against the intended launch; this read changes nothing.";
                    default -> common(name);
                };
        return description + advisorGuidance(name, false) + compactAnswer(name) + footprintGuidance(name);
    }

    public static String spring(String name) {
        return springDescription(name) + advisorGuidance(name, false) + compactAnswer(name) + footprintGuidance(name);
    }

    private static String springDescription(String name) {
        return switch (name) {
            case "spring_scan" ->
                "Actively inspect Spring configuration and bean usage for correctness and maintainability risks. "
                        + "Verify each finding against effective configuration before changing code. "
                        + QUARKUS_APPLICATION_ADVISOR;
            case "rest_api_scan" ->
                "Actively inspect REST endpoints and API design for correctness and maintainability risks. "
                        + "Capture the bounded API exposure inventory without making network requests. Read "
                        + "get_rest_api_report for details and verify recommendations against the public API contract.";
            case "graalvm_scan" ->
                "Actively assess Spring native-image readiness without the longer dependency metadata scan. Verify "
                        + "reflection and resource findings against the intended native build.";
            case "crac_scan" ->
                "Actively assess Spring checkpoint/restore readiness. Verify resource-lifecycle findings in an actual "
                        + "CRaC checkpoint and restore test.";
            case "get_spring_report" ->
                "Return the last completed Spring advisor report without starting a new application scan. Use this "
                        + "cached evidence before deciding whether an active spring_scan is necessary. "
                        + QUARKUS_APPLICATION_ADVISOR;
            case "get_spring_rule_violations" -> common(name) + " " + QUARKUS_APPLICATION_ADVISOR;
            case "get_graalvm_report" ->
                "Return the last completed GraalVM readiness report without starting a new classpath or dependency "
                        + "scan. Use cached findings before deciding whether graalvm_scan is necessary.";
            case "get_crac_report" ->
                "Return the last completed CRaC readiness report without starting a new resource-lifecycle scan. Use "
                        + "cached findings before deciding whether crac_scan is necessary.";
            case "get_health" ->
                "Return the current aggregated Actuator health tree. Distinguish unavailable health infrastructure "
                        + "from an unhealthy application.";
            case "get_beans" ->
                "Search Spring beans by name or type and return a bounded result. Use this to verify runtime wiring, "
                        + "not as proof that a bean is exercised. At most limit (25) beans; page.hasMore means more "
                        + "matched.";
            case "get_conditions" ->
                "Search Spring auto-configuration condition evaluation outcomes by case-insensitive name and return "
                        + "matched, unmatched, and unconditional entries. Use to confirm why a bean or auto-configuration "
                        + "was or was not applied, rather than guessing from source. At most limit (25) entries, "
                        + "positive matches then negative ones; query also narrows unconditionalClasses and "
                        + "exclusions, whose counts stay totals.";
            case "get_http_sessions" ->
                "Return the bounded active embedded-Tomcat HTTP-session inventory without creating, clearing, or "
                        + "invalidating a session. Attribute values remain masked by the panel contract.";
            case "get_startup_timeline" ->
                "Return the captured Spring startup-step timeline after filtering BootUI's own steps. This passive read "
                        + "does not restart the application or start a new recording. At most limit (25) slowest "
                        + "steps first (a parent includes its children) matching query (a step name or tag value, such "
                        + "as a bean name).";
            case "get_spring_data_repositories" ->
                "Return available Spring Data metadata from already initialized repository factories. An empty list "
                        + "does not rule out lazy repositories. This read does not initialize factories, invoke "
                        + "repository methods, or execute database queries.";
            case "get_spring_security" ->
                "Return the current Spring Security filter-chain and authentication configuration report. This passive "
                        + "read does not authenticate, authorize, or send a request through a chain.";
            case "get_devtools_status" ->
                "Return the current Spring Boot DevTools restart, classpath-watching, and development "
                        + "property-defaults status. This passive read does not restart the application or modify "
                        + "watched files.";
            case "get_jms_activity" ->
                "Return the bounded local JMS activity snapshot captured from application templates and listeners. "
                        + "This does not send, receive, clear, or contact a broker.";
            case "get_fault_tolerance" ->
                "Return the configured Resilience4j and Spring Retry policy inventory with live counters and circuit "
                        + "breaker state, plus a bounded metadata-only event history. This read never opens, closes, "
                        + "resets, or otherwise mutates a policy.";
            case "clear_transactions" ->
                "Clear the bounded in-memory Spring transaction trace buffer. This does not begin, commit, or roll "
                        + "back an application transaction.";
            case "pause_transaction_recording" ->
                "Pause Spring transaction-boundary recording. Existing buffered transactions remain available until "
                        + "explicitly cleared.";
            case "resume_transaction_recording" ->
                "Resume Spring transaction-boundary recording. This only affects BootUI's bounded local capture.";
            default -> common(name);
        };
    }

    public static String quarkus(String name) {
        return quarkusDescription(name) + advisorGuidance(name, true) + compactAnswer(name) + footprintGuidance(name);
    }

    private static String quarkusDescription(String name) {
        return switch (name) {
            case "spring_scan" ->
                "Actively run the Quarkus application advisor: inspect Quarkus configuration and idioms for "
                        + "correctness and maintainability risks. Verify each finding against effective configuration "
                        + "before changing code. " + SPRING_NAMED_ON_QUARKUS;
            case "get_spring_report" ->
                "Return the last completed Quarkus application advisor report without starting a new application scan. "
                        + "Use this cached evidence before deciding whether an active spring_scan is necessary. "
                        + SPRING_NAMED_ON_QUARKUS;
            case "get_spring_rule_violations" ->
                common(name) + " On Quarkus, the rules are the Quarkus application advisor's QA-* rules. "
                        + SPRING_NAMED_ON_QUARKUS;
            case "rest_api_scan" ->
                "Actively inspect JAX-RS resources and API design for correctness and maintainability risks. Capture "
                        + "the bounded API exposure inventory from partial build-time declarations without making "
                        + "network requests. Read get_rest_api_report for details and verify recommendations against "
                        + "the public API contract.";
            case "get_health" ->
                "Return the current aggregated SmallRye Health tree. Distinguish unavailable health infrastructure "
                        + "from an unhealthy application.";
            case "get_beans" ->
                "Search Arc/CDI beans by name or type and return a bounded result. Use this to verify runtime wiring, "
                        + "not as proof that a bean is exercised. At most limit (25) beans; page.hasMore means more "
                        + "matched.";
            case "get_fault_tolerance" ->
                "Return the SmallRye Fault Tolerance policy inventory declared by application annotations, including "
                        + "effective MicroProfile configuration overrides and live named circuit breaker state, plus a "
                        + "bounded metadata-only event history. This read never mutates a policy.";
            default -> common(name);
        };
    }

    private static String common(String name) {
        if (name.equals("get_low_footprint")) {
            return "Read low-footprint mode without changing recording: active, sinceEpochMillis, agentAttached, "
                    + "components with suspension outcomes, and warnings. The Java agent is not paused.";
        }
        if (name.equals("enable_low_footprint")) {
            return "Enable low-footprint mode: pause BootUI recording, irreversibly discard buffered diagnostics, "
                    + "and request GC (a hint the JVM may ignore). Ask for approval first. Idempotent: enabling "
                    + "again does not clear or request GC again. Returns a compact acknowledgement with offload "
                    + "totals and failures; get_low_footprint lists component outcomes. An active Java agent keeps running.";
        }
        if (name.equals("disable_low_footprint")) {
            return "Disable low-footprint mode and release its recording hold. Cleared data cannot be recovered; "
                    + "individually paused recorders stay paused. Ask for approval first. Idempotent. Returns a compact acknowledgement "
                    + "with state and warnings; get_low_footprint lists component outcomes.";
        }
        if (McpToolCatalog.byName(name)
                .map(entry -> entry.schema() == McpToolSchema.RULE_VIOLATIONS)
                .orElse(false)) {
            return "Read one page of retained violations for the exact rule id from "
                    + name.replace("_rule_violations", "_report")
                    + " and that cached report's violationDetails.scanId. "
                    + "This never starts a scan. Default offset 0 and limit 100; limit is capped at min(1000, transport max-results). "
                    + "Advance by page.returned while page.hasMore; page.total and page.matched count retained entries, "
                    + "not violationCount. If truncated, retention overflow or unavailable upstream details prevent a complete list. Verify each finding "
                    + "before changing code. A refusal is a tool error whose text says why: an unknown rule (not a rule "
                    + "of this advisor), a rule with no findings in that scan (it passed, was skipped, or failed), or a stale or missing scanId, "
                    + "for which reread the cached report rather than start a new scan. On MCP -32003 byte-budget "
                    + "refusal, retry the same scanId and offset "
                    + "with a smaller limit; a refusal is not an empty or completed page. A non-empty locations list "
                    + "aligns index-for-index with violations (a null entry has no location); an empty list means no "
                    + "violation on the page has one. A page's violationCount is the scan's total; where its suppressed "
                    + "list is non-empty, entries marked true were dismissed by the developer and no longer count in "
                    + "the report.";
        }
        String description = COMMON.get(name);
        if (description == null) {
            throw new IllegalArgumentException("Missing MCP tool description: " + name);
        }
        return description;
    }

    private static String footprintGuidance(String name) {
        if (name.startsWith("resume_") || name.equals("start_method_probe") || name.equals("start_resource_profile")) {
            return " Refused while low-footprint mode is active; call disable_low_footprint first with approval.";
        }
        return McpLowFootprint.affected(name)
                ? " While relevant capture is held, lowFootprint identifies paused or partially paused evidence, "
                        + "not a quiet application; native statistics and Java-agent instrumentation may still run."
                : "";
    }

    /** What every active advisor scan answers with instead of its report (see {@link McpScanSummaries}). */
    private static final String SCAN_SUMMARY = " It answers with a compact summary, not the report: scan, "
            + "findingsFound, severityCounts, at most 10 topFindings (id, title, severity, count), most severe first, "
            + "moreFindings counting the findings left out, evidence";

    /**
     * The compact answer of a capture-control tool or of an active scan that is not a rule advisor, or the empty
     * string for any other tool.
     */
    private static String compactAnswer(String name) {
        return switch (name) {
            case "clear_sql_traces", "pause_sql_trace_recording", "resume_sql_trace_recording" ->
                controlAck("get_sql_traces", "");
            case "clear_transactions", "pause_transaction_recording", "resume_transaction_recording" ->
                controlAck("get_transactions", "");
            case "clear_rest_client_traces", "pause_rest_client_recording", "resume_rest_client_recording" ->
                controlAck("get_rest_client_traces", "");
            case "clear_exceptions" ->
                controlAck(
                        "get_exceptions",
                        " Here retained counts exception groups, and totalCaptured is null: the panel keeps no "
                                + "lifetime count.");
            case "clear_traces" ->
                controlAck("get_traces", " Here totalCaptured is null: the panel keeps no lifetime count.");
            case "pentest_scan", "graalvm_scan", "crac_scan" ->
                SCAN_SUMMARY + ". Read the cached report with get_" + name.replace("_scan", "_report")
                        + " without scanning again.";
            case "vulnerabilities_scan" ->
                SCAN_SUMMARY + ", plus dependencies, scanningEnabled and coverage. A finding is a vulnerable "
                        + "dependency: its coordinates, its most severe advisory, its highest severity, and its "
                        + "advisory count. Read every advisory with get_vulnerabilities_report without scanning again.";
            case "postgresql_read" ->
                " It answers with a summary, not the rows: status, message, readAt, truncated, and each database's "
                        + "status, message and sections (id, status, reason, rowCount, truncated). Read the rows, "
                        + "hints and replication details with get_postgresql_report, which returns this read "
                        + "without querying again.";
            case "mysql_read" ->
                " It answers with a summary, not the rows: status, message, readAt, truncated, and each "
                        + "datasource's status, message and sections (id, status, reason, rowCount, truncated). Read "
                        + "the rows, scopes and hints with get_mysql_report, which returns this read without querying "
                        + "again.";
            case "oracle_read" ->
                " It answers with a summary, not the rows: status, message, readAt, truncated, and each "
                        + "datasource's status, message and sections (id, status, reason, rowCount, truncated). Read "
                        + "the rows, scopes and hints with get_oracle_report, which returns this read without querying "
                        + "again.";
            default -> "";
        };
    }

    private static String controlAck(String readTool, String note) {
        return " Answers with a compact acknowledgement, not the panel: action, available, unavailableReason, "
                + "capturing, retained (the entries still held), capacity, and totalCaptured, the entries recorded "
                + "since startup, which a clear does not reset." + note + " Read the entries with " + readTool + ".";
    }

    private static String advisorGuidance(String name, boolean quarkus) {
        String advisor =
                switch (name) {
                    case "architecture_scan", "get_architecture_report" -> "architecture";
                    case "hibernate_scan", "get_hibernate_report" -> "hibernate";
                    case "spring_scan", "get_spring_report" -> "spring";
                    case "rest_api_scan", "get_rest_api_report" -> "rest_api";
                    case "memory_scan", "get_memory_report" -> "memory";
                    case "build_advisor_scan", "get_build_advisor_report" -> "build_advisor";
                    case "security_scan", "get_security_report" -> "security";
                    case "database_advisor_scan", "get_database_advisor_report" -> "database_advisor";
                    default -> null;
                };
        if (advisor == null) {
            return "";
        }
        if (name.endsWith("_scan")) {
            // The scan answers with a summary; the report's guidance is written once, on get_<advisor>_report.
            return SCAN_SUMMARY + " and violationDetails.scanId. Read the cached report with get_" + advisor
                    + "_report and page a rule's retained violations with get_" + advisor
                    + "_rule_violations, without scanning again.";
        }
        int sampleLimit = quarkus && (advisor.equals("spring") || advisor.equals("security")) ? 20 : 10;
        return " sampleViolations are bounded previews (up to " + sampleLimit + "), not the full violationCount. "
                + "Use violationDetails.scanId with get_" + advisor + "_rule_violations to page cached retained "
                + "details without scanning again. Check truncated for missing details, including retention overflow; a terminal page does not "
                + "guarantee completeness when truncated. Verify each finding before changing code."
                + (LOCATED_ADVISORS.contains(advisor)
                        ? " sampleLocations aligns index-for-index with sampleViolations when non-empty (a null entry"
                                + " has no location): className, memberName, kind, sourceFile, line, sourcePath and"
                                + " precision (LINE, MEMBER or CLASS). Open sourcePath at line to go straight to the"
                                + " code; violationDetails.locationNotes says why a path is missing."
                        : "")
                + (advisor.equals("hibernate") || advisor.equals("database_advisor")
                        ? " A result's violationCount counts active findings: suppressedCount findings the developer"
                                + " dismissed one by one are left out of it, of findingsFound, of severityCounts and of"
                                + " the score."
                        : "")
                + (advisor.equals("hibernate")
                        ? " When scan.status is PARTIAL, read diagnostics (source rule id or discovery, unit, level,"
                                + " message) for rules and units that failed or lacked evidence, and a result's"
                                + " coverageNote for units whose findings come from a partial evaluation; INFO"
                                + " diagnostics are advisor limits by design. Diagnostics are capped at 200: when"
                                + " capped, a final entry with source diagnostics states how many were omitted, so a"
                                + " missing unit entry does not prove complete coverage."
                        : "");
    }
}
