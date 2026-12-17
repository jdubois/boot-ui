package io.github.jdubois.bootui.quarkus.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The opt-in Hypersistence Optimizer integration against a CDI-managed Optimizer double. Its own test profile turns the
 * integration on and gives this class its own application, so reading Live Activity here cannot make SQL Trace look
 * available to the tests that check it starts unavailable.
 */
@QuarkusTest
@TestProfile(BootUiQuarkusHypersistenceOptimizerTest.OptimizerEnabledProfile.class)
class BootUiQuarkusHypersistenceOptimizerTest {

    @TestHTTPResource
    URL baseUrl;

    @Inject
    HypersistenceOptimizer optimizer;

    @Test
    void attachesToTheExistingApplicationOptimizerForBothViews() throws InterruptedException {
        optimizer.getEvents();
        JsonNode hibernate = awaitRetainedOptimizerFinding();
        assertThat(hibernate.path("optimizer").isObject()).isTrue();
        assertThat(hibernate.path("optimizer").path("findings").toString()).contains("RetainedMappingEvent");

        optimizer.publish(new RuntimeOptimizerEvent());

        JsonNode activity = probe().get("/bootui/api/activity?source=buffers").json();
        assertThat(activity.path("typeCounts").path("HYPERSISTENCE_OPTIMIZER").asInt())
                .isEqualTo(1);
        assertThat(activity.path("entries").toString())
                .contains("RuntimeOptimizerEvent")
                .doesNotContain("secret title");
    }

    private BootUiHttpProbe probe() {
        return new BootUiHttpProbe(baseUrl.toExternalForm());
    }

    private JsonNode awaitRetainedOptimizerFinding() throws InterruptedException {
        // A lazily created Optimizer is discovered by a read at most once per discovery interval.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        JsonNode latest;
        do {
            latest = probe().get("/bootui/api/hibernate").json();
            if (latest.path("optimizer").path("findings").toString().contains("RetainedMappingEvent")) {
                return latest;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return latest;
    }

    public static final class OptimizerEnabledProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("bootui.hypersistence-optimizer.enabled", "true");
        }
    }

    private static final class RuntimeOptimizerEvent implements io.hypersistence.optimizer.core.event.Event {
        @Override
        public Priority getPriority() {
            return Priority.CRITICAL;
        }

        @Override
        public String getDescription() {
            return "The [SELECT p FROM Post p WHERE p.title = 'secret title'] query was slow.";
        }
    }
}
