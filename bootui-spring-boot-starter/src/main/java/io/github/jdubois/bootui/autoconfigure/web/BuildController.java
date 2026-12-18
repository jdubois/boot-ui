package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.engine.build.BuildService;
import io.github.jdubois.bootui.engine.build.MavenBuildHistory;
import io.github.jdubois.bootui.engine.panel.BuildPanelPolicy;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/build")
public class BuildController {

    private final BuildService service;

    public BuildController(BuildService service) {
        this.service = service;
    }

    @GetMapping
    public MavenBuildHistory.Report build() {
        BuildPanelPolicy.requireAvailable(service);
        return service.report();
    }
}
