package io.github.jdubois.bootui.sample.catalog;

import io.github.jdubois.bootui.sample.catalog.SamplePoolSizingScenarioService.PoolScenarioResult;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sample endpoints for exercising the Database Connection Pools sizing panel across healthy within-capacity traffic,
 * SQL-bound pool saturation ({@code CANDIDATE_EXPERIMENT}), and outbound-call hold saturation
 * ({@code SHORTEN_HOLD_TIME_FIRST}).
 */
@RestController
@RequestMapping("/api/sample/pool-scenarios")
public class SamplePoolSizingScenarioController {

    private final SamplePoolSizingScenarioService scenarios;

    public SamplePoolSizingScenarioController(SamplePoolSizingScenarioService scenarios) {
        this.scenarios = scenarios;
    }

    @GetMapping("/steady")
    public PoolScenarioResult steady(@RequestParam(name = "requests", defaultValue = "24") int requests) {
        return scenarios.runSteadyWithinCapacity(requests);
    }

    @GetMapping("/sql-burst")
    public PoolScenarioResult sqlBurst(
            @RequestParam(name = "requests", defaultValue = "36") int requests,
            @RequestParam(name = "ms", defaultValue = "95") long sqlMillis) {
        return scenarios.runSqlSaturationBurst(requests, sqlMillis);
    }

    @GetMapping("/remote-hold-burst")
    public PoolScenarioResult remoteHoldBurst(
            @RequestParam(name = "requests", defaultValue = "36") int requests,
            @RequestParam(name = "ms", defaultValue = "125") long remoteMillis) {
        return scenarios.runRemoteHoldSaturationBurst(requests, remoteMillis);
    }

    @GetMapping("/fast-query")
    public Map<String, Object> fastQuery() {
        long rows = scenarios.runSqlStep(0L);
        return Map.of("rows", rows);
    }

    @GetMapping("/slow-query")
    public Map<String, Object> slowQuery(@RequestParam(name = "ms", defaultValue = "95") long sqlMillis) {
        long rows = scenarios.runSqlStep(sqlMillis);
        return Map.of("rows", rows, "sqlMillis", sqlMillis);
    }

    @GetMapping("/remote-hold")
    public Map<String, Object> remoteHold(@RequestParam(name = "ms", defaultValue = "125") long remoteMillis) {
        long rows = scenarios.runRemoteHoldStep(remoteMillis);
        return Map.of("rows", rows, "remoteMillis", remoteMillis);
    }
}
