package io.github.jdubois.bootui.engine.journal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AdaptiveRequestSamplerTests {

    @Test
    void samplesEveryRequestAtOrBelowThresholdAndResumesFullSamplingAfterBurstSubsides() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        AdaptiveRequestSampler sampler =
                new AdaptiveRequestSampler(new RequestSamplingSettings(true, 100, 50, 5), clock::get);

        // 100 requests within 500 ms stays at threshold: 100 % sampled.
        for (int i = 0; i < 100; i++) {
            clock.addAndGet(5_000_000L);
            assertThat(sampler.sampleRequest("GET", "/owners/" + i)).isTrue();
        }
        assertThat(sampler.sampledRequests()).isEqualTo(100);
        assertThat(sampler.unsampledRequests()).isZero();
        assertThat(sampler.active()).isFalse();

        // Crossing 100 req/s activates pacing and sheds surplus routine requests.
        int burstSampled = 0;
        for (int i = 0; i < 400; i++) {
            clock.addAndGet(500_000L); // 2,000 req/s for 200 ms
            if (sampler.sampleRequest("GET", "/owners/" + i)) {
                burstSampled++;
            }
        }
        assertThat(sampler.active()).isTrue();
        assertThat(sampler.unsampledRequests()).isPositive();
        assertThat(burstSampled).isBetween(8, 15);

        // Advance past the 1-second rolling window: arrival drops below threshold and 100 % capture resumes.
        clock.addAndGet(1_500_000_000L);
        for (int i = 0; i < 20; i++) {
            clock.addAndGet(10_000_000L);
            assertThat(sampler.sampleRequest("GET", "/owners/" + i)).isTrue();
        }
        assertThat(sampler.currentlyAboveThreshold()).isFalse();
    }

    @Test
    void pacesSteadyHighTrafficNearTargetRateWithoutSecondBoundarySpikes() {
        AtomicLong clock = new AtomicLong(10_000_000_000L);
        AdaptiveRequestSampler sampler =
                new AdaptiveRequestSampler(new RequestSamplingSettings(true, 100, 50, 5), clock::get);

        // Warm up 1 second at 2,000 req/s so all 4 rolling 250 ms buckets are hot.
        for (int i = 0; i < 2_000; i++) {
            clock.addAndGet(500_000L);
            sampler.sampleRequest("GET", "/owners/" + i);
        }

        // Measure the next 3 full seconds (6,000 requests at 2,000 req/s): expect ~50/s = ~150 total.
        int sampledInSteadyState = 0;
        for (int sec = 0; sec < 3; sec++) {
            int sampledThisSecond = 0;
            for (int i = 0; i < 2_000; i++) {
                clock.addAndGet(500_000L);
                if (sampler.sampleRequest("GET", "/owners/" + i)) {
                    sampledThisSecond++;
                }
            }
            assertThat(sampledThisSecond)
                    .as("steady-state second %d has no boundary spike", sec)
                    .isBetween(45, 56);
            sampledInSteadyState += sampledThisSecond;
        }
        assertThat(sampledInSteadyState).isBetween(140, 165);
    }

    @Test
    void preservesPerRouteFairnessForLowTrafficEndpointsUnderFlood() {
        AtomicLong clock = new AtomicLong(5_000_000_000L);
        AdaptiveRequestSampler sampler =
                new AdaptiveRequestSampler(new RequestSamplingSettings(true, 100, 50, 5), clock::get);

        // Flood /owners/{id} at 2,000 req/s for 3 seconds while hitting /vets at 1 req/s and /admin/health at 3 req/s.
        int vetsSampled = 0;
        int healthSampled = 0;
        for (int sec = 0; sec < 3; sec++) {
            for (int i = 0; i < 2_000; i++) {
                clock.addAndGet(500_000L);
                sampler.sampleRequest("GET", "/owners/" + (sec * 2_000 + i));
                if (i == 777) {
                    if (sampler.sampleRequest("GET", "/vets")) {
                        vetsSampled++;
                    }
                }
                if (i == 300 || i == 900 || i == 1500) {
                    if (sampler.sampleRequest("GET", "/admin/health")) {
                        healthSampled++;
                    }
                }
            }
        }
        assertThat(vetsSampled).as("1 req/s endpoint is 100 % sampled").isEqualTo(3);
        assertThat(healthSampled)
                .as("3 req/s endpoint below floor is 100 % sampled")
                .isEqualTo(9);
    }

    @Test
    void normalizesParameterizedPathSegmentsWhileKeepingApiVersionsDistinct() {
        assertThat(AdaptiveRequestSampler.routeSlot("GET", "/owners/1"))
                .isEqualTo(AdaptiveRequestSampler.routeSlot("GET", "/owners/987654"));
        assertThat(AdaptiveRequestSampler.routeSlot("GET", "/orders/550e8400-e29b-41d4-a716-446655440000"))
                .isEqualTo(AdaptiveRequestSampler.routeSlot("GET", "/orders/123e4567-e89b-12d3-a456-426614174000"));
        assertThat(AdaptiveRequestSampler.routeSlot("GET", "/owners/1?expand=pets"))
                .isEqualTo(AdaptiveRequestSampler.routeSlot("GET", "/owners/42"));
        assertThat(AdaptiveRequestSampler.routeSlot("GET", "/api/v1/orders"))
                .isNotEqualTo(AdaptiveRequestSampler.routeSlot("GET", "/api/v2/orders"));
    }

    @Test
    void disabledSamplerAlwaysSamplesEverything() {
        AtomicLong clock = new AtomicLong(0L);
        AdaptiveRequestSampler sampler = new AdaptiveRequestSampler(RequestSamplingSettings.disabled(), clock::get);

        for (int i = 0; i < 1_000; i++) {
            clock.addAndGet(100_000L);
            assertThat(sampler.sampleRequest("GET", "/owners/" + i)).isTrue();
        }
        assertThat(sampler.unsampledRequests()).isZero();
        assertThat(sampler.active()).isFalse();
    }
}
