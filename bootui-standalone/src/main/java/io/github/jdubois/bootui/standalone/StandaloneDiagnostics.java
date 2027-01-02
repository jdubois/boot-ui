package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.engine.mcp.McpToolCatalog.Stack.STANDALONE;

import io.github.jdubois.bootui.core.dto.OverviewDto;
import io.github.jdubois.bootui.engine.config.ConfigService;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.heapdump.HeapDumpService;
import io.github.jdubois.bootui.engine.heapdump.HeapDumpSettings;
import io.github.jdubois.bootui.engine.javaagent.AgentBridgeAccess;
import io.github.jdubois.bootui.engine.javaagent.AgentSetupSnippets;
import io.github.jdubois.bootui.engine.javaagent.JavaAgentService;
import io.github.jdubois.bootui.engine.javaagent.JavaAgentSettings;
import io.github.jdubois.bootui.engine.mcp.McpAgentViews;
import io.github.jdubois.bootui.engine.mcp.McpArguments;
import io.github.jdubois.bootui.engine.mcp.McpLowFootprint;
import io.github.jdubois.bootui.engine.mcp.McpScanSummaries;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolCatalog;
import io.github.jdubois.bootui.engine.mcp.McpToolClientException;
import io.github.jdubois.bootui.engine.mcp.McpToolDescriptions;
import io.github.jdubois.bootui.engine.mcp.ThreadAnalysisMcpTools;
import io.github.jdubois.bootui.engine.memory.JvmTuningAdvisorService;
import io.github.jdubois.bootui.engine.memory.LowFootprintService;
import io.github.jdubois.bootui.engine.memory.MemoryAgentViews;
import io.github.jdubois.bootui.engine.memory.MemoryOffloadService;
import io.github.jdubois.bootui.engine.memory.MemoryReportProvider;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.startup.StartupCheck;
import io.github.jdubois.bootui.engine.startup.StartupCheckContext;
import io.github.jdubois.bootui.spi.HealthProbeManifest;
import io.github.jdubois.bootui.spi.MemoryRuntimeConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** One set of diagnostic services and retained evidence per listener, never shared across restarts. */
final class StandaloneDiagnostics implements AutoCloseable {
    private final StandaloneThreads threads;
    private final MemoryReportProvider live;
    private final JvmTuningAdvisorService tuning;
    private final MemoryOffloadService offload;
    private final LowFootprintService footprint;
    private final HeapDumpService heap;
    private final ConfigService configuration;
    private final StandaloneDependencies dependencies = new StandaloneDependencies();
    private final StandaloneAdvisors advisors;
    private final JavaAgentService agent;
    private final StandaloneHttp http;

    StandaloneDiagnostics(StandaloneSettings settings, RunIdentity run, StandaloneHttp http) {
        this.http = http;
        var source = settings.source();
        configuration = new ConfigService(new StandaloneConfiguration(), settings);
        live = new MemoryReportProvider(new PlainRuntime(), settings);
        tuning = new JvmTuningAdvisorService(null, null, settings);
        heap = new HeapDumpService(new HeapDumpSettings(
                source.get("bootui.heap-dump.output-dir", ".bootui/heap-dumps"),
                source.flag("bootui.heap-dump.capture-enabled", true),
                source.flag("bootui.heap-dump.allow-raw-download", false),
                source.positive("bootui.heap-dump.max-dumps", 5),
                source.positive("bootui.heap-dump.max-classes", 1000),
                source.positive("bootui.heap-dump.top-classes", 25)));
        agent = new JavaAgentService(
                AgentBridgeAccess.locate(), null, JavaAgentSettings.of(AgentSetupSnippets.STANDALONE, true, null));
        threads = new StandaloneThreads(settings, run, this::lowFootprint);
        List<Object> stores = http == null ? List.of(threads.analysis()) : List.of(threads.analysis(), http.buffer());
        offload = new MemoryOffloadService(() -> stores);
        footprint = new LowFootprintService(() -> stores, offload);
        boolean initialized = false;
        try {
            advisors = new StandaloneAdvisors(
                    settings,
                    threads.dumps(),
                    settings.panel(BootUiPanels.ARCHITECTURE).available());
            initialized = true;
        } finally {
            if (!initialized) threads.close();
        }
    }

    private boolean lowFootprint() {
        return footprint.active();
    }

    /** Same services, scan snapshots, and thread captures as REST; registration never invokes a handler. */
    List<McpTool> tools(StandaloneSettings settings, OverviewDto overview) {
        var tools = new ArrayList<McpTool>();
        tools.add(tool("get_overview", args -> overview));
        if (http != null) {
            tools.add(tool("get_http_exchanges", args -> http.exchanges(null, null, null, null, null, args.limit())));
            tools.add(tool("get_http_routes", args -> http.routes(args.limit(), null)));
        }
        tools.add(tool(
                "get_config",
                args -> McpAgentViews.config(configuration.list(args.query(), null, false, null, args.limit()))));
        tools.add(tool("get_agent_status", args -> McpAgentViews.agentStatus(agent.report(), args.query())));
        tools.add(tool(
                "get_vulnerabilities_report",
                args -> McpAgentViews.vulnerabilities(dependencies.report(), args.query(), args.limit())));
        tools.add(tool(
                "get_live_memory",
                args -> MemoryAgentViews.liveMemory(live.buildReport(null, null, null, null, false))));
        tools.add(tool(
                "get_jvm_tuning", args -> MemoryAgentViews.jvmTuning(live.buildReport(null, null, null, null, false))));
        tools.add(tool("get_jvm_tuning_advisor", args -> {
            try {
                return tuning.adviseFromQuery(args.query());
            } catch (IllegalArgumentException invalid) {
                throw new McpToolClientException(400, invalid.getMessage());
            }
        }));
        tools.add(tool("get_startup_check", args -> StartupCheck.report(StartupCheckContext.unknown())));
        tools.add(tool("get_heap_dump_report", args -> heap.report()));
        tools.add(tool("analyze_heap_dump", args -> heap.analyze()));
        tools.add(tool("memory_scan", args -> McpScanSummaries.memory(advisors.memory(true, null))));
        tools.add(tool("get_memory_report", args -> advisors.memory(false, null)));
        tools.add(tool("architecture_scan", args -> McpScanSummaries.architecture(advisors.architecture(true))));
        tools.add(tool("get_architecture_report", args -> advisors.architecture(false)));
        for (String advisor : List.of(BootUiPanels.MEMORY, BootUiPanels.ARCHITECTURE)) {
            tools.add(tool(
                    "get_" + advisor + "_rule_violations",
                    args -> advisors.violations(advisor, args.id(), args.scanId(), args.offset(), args.limit())));
        }
        tools.add(tool("get_threads", args -> threads.dumps().report(args.query(), null, 0, args.limit())));
        tools.addAll(ThreadAnalysisMcpTools.tools(threads.analysis(), STANDALONE));
        tools.addAll(McpLowFootprint.tools(footprint, STANDALONE));
        return tools.stream()
                .filter(tool -> settings.panel(tool.panelId()).available())
                .map(tool -> McpLowFootprint.decorate(tool, footprint))
                .toList();
    }

    private static McpTool tool(String name, Function<McpArguments, Object> handler) {
        var entry = McpToolCatalog.require(name, STANDALONE);
        return new McpTool(
                name, McpToolDescriptions.standalone(name), entry.schema(), entry.panelId(), entry.action(), handler);
    }

    Object handle(StandaloneRequest request) {
        String path = request.path();
        if (path.equals("/threads") || path.startsWith("/threads/")) return threads.handle(request);
        return switch (request.method() + " " + path) {
            case "GET /http-exchanges" ->
                http.exchanges(
                        request.param("q"),
                        request.param("method"),
                        request.param("statusClass"),
                        request.param("route"),
                        request.integer("offset"),
                        request.integer("limit"));
            case "GET /http-exchanges/routes" -> http.routes(request.integer("limit"), request.param("route"));
            case "GET /config" ->
                configuration.list(
                        request.param("q"),
                        request.param("source"),
                        request.flag("overridesOnly", false),
                        request.integer("offset"),
                        request.integer("limit"));
            case "GET /java-agent" -> agent.report();
            case "GET /vulnerabilities" -> dependencies.report();
            case "GET /live-memory", "GET /jvm-tuning" -> {
                if (request.flag("kubernetesActuatorEnabled", false)) {
                    throw new IllegalArgumentException("Plain Java has no default Kubernetes health probe endpoints.");
                }
                yield live.buildReport(
                        request.longValue("totalMemoryMb"),
                        request.integer("threadCount"),
                        request.integer("headRoomPercent"),
                        request.flag("kubernetesBurstableEnabled", false),
                        false);
            }
            case "GET /jvm-tuning/advisor" ->
                tuning.advise(
                        request.param("targetJavaVersion"),
                        request.param("targetJvmVendor"),
                        request.param("cpuCores"),
                        request.param("memoryBudgetMb"),
                        request.param("objective"),
                        request.param("latencySloMs"));
            case "GET /jvm-tuning/startup-check" -> StartupCheck.report(StartupCheckContext.unknown());
            case "GET /live-memory/footprint" -> footprint.status();
            case "POST /live-memory/footprint" ->
                request.booleanBody("enabled") ? footprint.enable() : footprint.disable();
            case "POST /live-memory/offload" -> offload.offload();
            case "GET /heap-dump" -> heap.report(request.param("filter"), request.param("smartFilter"));
            case "POST /heap-dump/capture" ->
                heap.capture(
                        request.flag("live", true), request.body().isBlank() ? null : request.booleanBody("confirm"));
            case "POST /heap-dump/analyze" -> heap.analyze();
            case "POST /heap-dump/delete" -> {
                var names = StandaloneRequest.parse(request.body()).get("name");
                if (names == null || names.size() != 1)
                    throw new IllegalArgumentException("Expected one heap dump name.");
                yield heap.delete(names.get(0));
            }
            case "GET /heap-dump/download" ->
                heap.rawDownloadAllowed() ? heap.resolveExisting(request.param("name")) : null;
            default -> advisors.handle(request);
        };
    }

    @Override
    public void close() {
        if (http != null) http.buffer().suspendForIdle();
        threads.close();
    }

    private static final class PlainRuntime implements MemoryRuntimeConfig {
        @Override
        public boolean virtualThreadsEnabled() {
            return false;
        }

        @Override
        public String virtualThreadsProperty() {
            return null;
        }

        @Override
        public boolean kubernetesHealthProbesEnabled() {
            return false;
        }

        @Override
        public HealthProbeManifest healthProbeManifest() {
            return new HealthProbeManifest(
                    null,
                    null,
                    null,
                    null,
                    "Plain Java provides no default HTTP probes. Configure health checks for your application.");
        }
    }
}
