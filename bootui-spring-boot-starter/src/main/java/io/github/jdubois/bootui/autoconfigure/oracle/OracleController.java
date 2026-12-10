package io.github.jdubois.bootui.autoconfigure.oracle;

import io.github.jdubois.bootui.core.dto.OracleInsightReport;
import io.github.jdubois.bootui.engine.oracle.OracleInsightService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Shared MVC/WebFlux binding; all collection and cached-report policy belongs to the engine. */
@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/oracle")
public class OracleController {

    private final OracleInsightService service;

    public OracleController(OracleInsightService service) {
        this.service = service;
    }

    @GetMapping
    public OracleInsightReport report() {
        return service.report();
    }

    @PostMapping("/read")
    public OracleInsightReport read() {
        return service.read();
    }
}
