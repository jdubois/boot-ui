package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.core.dto.LiveMemoryReport;
import io.github.jdubois.bootui.core.dto.StartupCheckReport;
import io.github.jdubois.bootui.engine.memory.MemoryReportProvider;
import io.github.jdubois.bootui.engine.startup.StartupCheck;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/jvm-tuning")
public class JvmTuningController {

    private final MemoryReportProvider provider;
    private final SpringStartupCheckFacts startupFacts;

    public JvmTuningController(MemoryReportProvider provider, SpringStartupCheckFacts startupFacts) {
        this.provider = provider;
        this.startupFacts = startupFacts;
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

    @GetMapping("/startup-check")
    public StartupCheckReport startupCheck() {
        return StartupCheck.report(startupFacts.context());
    }
}
