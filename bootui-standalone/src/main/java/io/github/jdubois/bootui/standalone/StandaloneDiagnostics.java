package io.github.jdubois.bootui.standalone;

import io.github.jdubois.bootui.core.dto.PanelDto;
import io.github.jdubois.bootui.engine.config.ConfigService;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.heapdump.HeapDumpService;
import io.github.jdubois.bootui.engine.heapdump.HeapDumpSettings;
import io.github.jdubois.bootui.engine.javaagent.AgentBridgeAccess;
import io.github.jdubois.bootui.engine.javaagent.AgentSetupSnippets;
import io.github.jdubois.bootui.engine.javaagent.JavaAgentService;
import io.github.jdubois.bootui.engine.javaagent.JavaAgentSettings;
import io.github.jdubois.bootui.engine.memory.JvmTuningAdvisorService;
import io.github.jdubois.bootui.engine.memory.LowFootprintService;
import io.github.jdubois.bootui.engine.memory.MemoryOffloadService;
import io.github.jdubois.bootui.engine.memory.MemoryReportProvider;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.startup.StartupCheck;
import io.github.jdubois.bootui.engine.startup.StartupCheckContext;
import io.github.jdubois.bootui.spi.HealthProbeManifest;
import io.github.jdubois.bootui.spi.MemoryRuntimeConfig;
import java.util.List;
import java.util.Map;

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

    StandaloneDiagnostics(StandaloneSettings settings, RunIdentity run, Map<String, PanelDto> panels) {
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
        offload = new MemoryOffloadService(() -> List.of(threads.analysis()));
        footprint = new LowFootprintService(() -> List.of(threads.analysis()), offload);
        boolean initialized = false;
        try {
            advisors = new StandaloneAdvisors(
                    settings,
                    threads.dumps(),
                    panels.get(BootUiPanels.ARCHITECTURE).available());
            initialized = true;
        } finally {
            if (!initialized) threads.close();
        }
    }

    private boolean lowFootprint() {
        return footprint.active();
    }

    Object handle(StandaloneRequest request) {
        String path = request.path();
        if (path.equals("/threads") || path.startsWith("/threads/")) return threads.handle(request);
        return switch (request.method() + " " + path) {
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
