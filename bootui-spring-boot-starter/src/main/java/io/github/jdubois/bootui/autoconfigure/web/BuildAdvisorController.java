package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.BuildAdvisorReport;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.build.BuildService;
import io.github.jdubois.bootui.engine.panel.BuildPanelPolicy;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/build-advisor")
public class BuildAdvisorController implements AdvisorViolationsEndpoint {

    private final BuildService service;
    private final DismissedRulesStore dismissedRules;

    public BuildAdvisorController(BuildService service, DismissedRulesStore dismissedRules) {
        this.service = service;
        this.dismissedRules = dismissedRules;
    }

    @GetMapping
    public BuildAdvisorReport buildAdvisor() {
        BuildPanelPolicy.requireAvailable(service);
        return service.applyDismissals(service.lastReport(), dismissedRules.load());
    }

    @PostMapping("/scan")
    public BuildAdvisorReport scan() {
        BuildPanelPolicy.requireAvailable(service);
        return service.applyDismissals(service.scan(), dismissedRules.load());
    }

    @Override
    public AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        BuildPanelPolicy.requireAvailable(service);
        return service.ruleViolations(ruleId, scanId, offset, limit);
    }
}
