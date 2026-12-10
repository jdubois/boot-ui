package io.github.jdubois.bootui.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.PoolSizingRecommendationDto;
import io.github.jdubois.bootui.core.dto.PoolSizingReportDto;
import io.github.jdubois.bootui.engine.datasource.PoolSizingRecommendationService;
import io.github.jdubois.bootui.sample.catalog.SamplePoolSizingScenarioService;
import io.github.jdubois.bootui.sample.catalog.SamplePoolSizingScenarioService.PoolScenarioResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.client.RestClient;

@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "spring.docker.compose.enabled=false",
            "bootui.show-banner=false",
            "bootui.overrides-file=target/bootui-pool-sizing-scenarios-overrides.properties"
        })
class SamplePoolSizingScenariosIntegrationTests {

    @LocalServerPort
    int port;

    @Autowired
    SamplePoolSizingScenarioService scenarios;

    @Test
    void samplePoolScenariosDriveNoResizeNeededCandidateExperimentAndShortenHoldTimeFirstInAnyOrder() {
        PoolScenarioResult steady = scenarios.runSteadyWithinCapacity(24);
        assertThat(steady.succeeded()).isEqualTo(24);

        PoolSizingRecommendationDto afterSteady = primaryRecommendation();
        assertThat(afterSteady.status()).isEqualTo(PoolSizingRecommendationService.STATUS_NO_RESIZE_NEEDED);
        assertThat(afterSteady.headline()).contains("No resize needed under observed traffic.");
        assertThat(afterSteady.observed().peakActiveConnections()).isLessThanOrEqualTo(10);
        assertThat(afterSteady.observed().peakQueuedWaiters()).isZero();
        assertThat(afterSteady.candidateMaximumPoolSize()).isNull();

        PoolScenarioResult sqlBurst = scenarios.runSqlSaturationBurst(36, 95L);
        assertThat(sqlBurst.succeeded()).isEqualTo(36);

        PoolSizingRecommendationDto afterSqlBurst = primaryRecommendation();
        assertThat(afterSqlBurst.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(afterSqlBurst.observed().peakActiveConnections()).isLessThanOrEqualTo(10);
        assertThat(afterSqlBurst.observed().peakQueuedWaiters()).isPositive();
        assertThat(afterSqlBurst.observed().nonSqlHoldPercent()).isLessThan(50);
        assertThat(afterSqlBurst.candidateMaximumPoolSize()).isGreaterThan(10);
        assertThat(afterSqlBurst.configuration().snippet())
                .contains("spring.datasource.hikari.maximum-pool-size=" + afterSqlBurst.candidateMaximumPoolSize());
        assertThat(afterSqlBurst.runtimeInsightsObservationId()).startsWith("pool-demand:");

        PoolScenarioResult remoteHold = scenarios.runRemoteHoldSaturationBurst(36, 125L);
        assertThat(remoteHold.succeeded()).isEqualTo(36);

        PoolSizingRecommendationDto afterRemoteHold = primaryRecommendation();
        assertThat(afterRemoteHold.status()).isEqualTo(PoolSizingRecommendationService.STATUS_SHORTEN_HOLD_TIME_FIRST);
        assertThat(afterRemoteHold.observed().peakActiveConnections()).isLessThanOrEqualTo(10);
        assertThat(afterRemoteHold.observed().nonSqlHoldPercent()).isGreaterThan(50);
        assertThat(afterRemoteHold.observed().outboundCallHoldPercent()).isPositive();
        assertThat(afterRemoteHold.explanation()).contains("GET /api/sample/pool-scenarios/remote-hold");
        assertThat(afterRemoteHold.candidateMaximumPoolSize()).isNull();
        assertThat(afterRemoteHold.configuration().snippet()).isNull();

        // Running scenario 1 again after scenario 3 cleanly resets the window back to NO_RESIZE_NEEDED.
        PoolScenarioResult steadyAgain = scenarios.runSteadyWithinCapacity(24);
        assertThat(steadyAgain.succeeded()).isEqualTo(24);
        PoolSizingRecommendationDto backToSteady = primaryRecommendation();
        assertThat(backToSteady.status()).isEqualTo(PoolSizingRecommendationService.STATUS_NO_RESIZE_NEEDED);
        assertThat(backToSteady.observed().peakQueuedWaiters()).isZero();
    }

    private PoolSizingRecommendationDto primaryRecommendation() {
        PoolSizingReportDto report = RestClient.create()
                .get()
                .uri("http://127.0.0.1:" + port + "/bootui/api/database-connection-pools/sizing")
                .retrieve()
                .body(PoolSizingReportDto.class);
        assertThat(report).isNotNull();
        return report.pools().stream()
                .filter(pool -> "dataSource".equals(pool.beanName()))
                .findFirst()
                .orElseThrow();
    }
}
