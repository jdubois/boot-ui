package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.core.dto.JvmTuningAdvisorReport;
import io.github.jdubois.bootui.core.dto.LiveMemoryReport;
import io.github.jdubois.bootui.core.dto.StartupCheckReport;
import io.github.jdubois.bootui.engine.mcp.McpToolClientException;
import io.github.jdubois.bootui.engine.memory.JvmTuningAdvisorService;
import io.github.jdubois.bootui.engine.memory.MemoryReportProvider;
import io.github.jdubois.bootui.engine.startup.StartupCheck;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/jvm-tuning")
public class JvmTuningController {

    private final MemoryReportProvider provider;
    private final SpringStartupCheckFacts startupFacts;
    private final JvmTuningAdvisorService advisorService;

    public JvmTuningController(MemoryReportProvider provider, SpringStartupCheckFacts startupFacts) {
        this(provider, startupFacts, new JvmTuningAdvisorService(null, null, null));
    }

    @Autowired
    public JvmTuningController(
            MemoryReportProvider provider,
            SpringStartupCheckFacts startupFacts,
            JvmTuningAdvisorService advisorService) {
        this.provider = provider;
        this.startupFacts = startupFacts;
        this.advisorService = advisorService;
    }

    @GetMapping
    public LiveMemoryReport jvmTuning(
            @RequestParam(name = "totalMemoryMb", required = false) Long totalMemoryMb,
            @RequestParam(name = "threadCount", required = false) Integer threadCount,
            @RequestParam(name = "headRoomPercent", required = false) Integer headRoomPercent,
            @RequestParam(name = "kubernetesBurstableEnabled", required = false) Boolean kubernetesBurstableEnabled,
            @RequestParam(name = "kubernetesActuatorEnabled", required = false) Boolean kubernetesActuatorEnabled) {
        return provider.buildReport(
                totalMemoryMb, threadCount, headRoomPercent, kubernetesBurstableEnabled, kubernetesActuatorEnabled);
    }

    @GetMapping("/advisor")
    public JvmTuningAdvisorReport advisor(
            @RequestParam(name = "targetJavaVersion", required = false) String targetJavaVersion,
            @RequestParam(name = "targetJvmVendor", required = false) String targetJvmVendor,
            @RequestParam(name = "cpuCores", required = false) String cpuCores,
            @RequestParam(name = "memoryBudgetMb", required = false) String memoryBudgetMb,
            @RequestParam(name = "objective", required = false) String objective,
            @RequestParam(name = "latencySloMs", required = false) String latencySloMs) {
        return advisorService.advise(
                targetJavaVersion, targetJvmVendor, cpuCores, memoryBudgetMb, objective, latencySloMs);
    }

    public JvmTuningAdvisorReport advisorForMcp(String query) {
        try {
            return advisorService.adviseFromQuery(query);
        } catch (IllegalArgumentException ex) {
            throw new McpToolClientException(400, ex.getMessage() == null ? "Invalid request" : ex.getMessage());
        }
    }

    @GetMapping("/startup-check")
    public StartupCheckReport startupCheck() {
        return StartupCheck.report(startupFacts.context());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", ex.getMessage() == null ? "Invalid request" : ex.getMessage()));
    }
}
