package io.github.jdubois.bootui.quarkus.javaagent;

import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.engine.javaagent.AgentSensorSettings;
import io.quarkus.runtime.RuntimeValue;
import io.quarkus.runtime.annotations.Recorder;
import java.util.List;

/**
 * Claims the BootUI Java agent at static init in dev and test launch modes ({@code docs/PLAN-v2.md} D34), as early as
 * Quarkus allows, with values captured at build time: it reads no runtime configuration. A live reload runs static init
 * again in the same slot, which replaces the previous start's claim. Without the agent's bridge on the bootstrap class
 * path it claims nothing.
 */
@Recorder
public class BootUiAgentRecorder {

    /** Claims the agent for this start of {@code application}, with the default sensors. */
    public RuntimeValue<QuarkusAgentClaim> claim(String application, String mode, List<String> packages) {
        AgentSensorSettings defaults = AgentSensorSettings.defaults();
        return claim(
                application,
                mode,
                packages,
                defaults.sensors(),
                defaults.skipTasks(),
                defaults.skipThreads(),
                defaults.maxHandoff().toMillis(),
                defaults.ringCapacity());
    }

    /**
     * Claims the agent for this start of {@code application}, asking for {@code sensors} ({@code bootui.agent.sensors})
     * with the executors sensor's options ({@code bootui.agent.executors.*}) and the transport ring's capacity
     * ({@code bootui.agent.ring-capacity}).
     */
    public RuntimeValue<QuarkusAgentClaim> claim(
            String application,
            String mode,
            List<String> packages,
            List<String> sensors,
            List<String> skipTasks,
            List<String> skipThreads,
            long maxHandoffMillis,
            int ringCapacity) {
        return claim(
                application,
                mode,
                packages,
                sensors,
                skipTasks,
                skipThreads,
                maxHandoffMillis,
                ringCapacity,
                List.of());
    }

    /**
     * Claims the agent for this start of {@code application}, as {@link #claim(String, String, List, List, List, List,
     * long, int)} does, with the application archive's bean classes for the {@code code-paths} sensor, read at build
     * time ({@code docs/PLAN-v2.md} M5-4a).
     */
    public RuntimeValue<QuarkusAgentClaim> claim(
            String application,
            String mode,
            List<String> packages,
            List<String> sensors,
            List<String> skipTasks,
            List<String> skipThreads,
            long maxHandoffMillis,
            int ringCapacity,
            List<String> beanClasses) {
        return new RuntimeValue<>(QuarkusAgentClaim.start(
                application,
                mode,
                packages,
                sensors,
                skipTasks,
                skipThreads,
                maxHandoffMillis,
                ringCapacity,
                beanClasses));
    }

    /**
     * Sets {@code bootui.agent.security-sinks.request-values}, read at build time: the adapters push no request value
     * unless it is on ({@code docs/PLAN-v2.md} M5-6b, D37).
     */
    public void requestValues(boolean on) {
        AgentRequestValues.configure(on);
    }

    /**
     * Releases the agent because this application's agent support is off ({@code bootui.agent.enabled=false}): removes
     * its transformers unless another application's armed claim holds it.
     */
    public RuntimeValue<QuarkusAgentClaim> release(String application, String mode) {
        return new RuntimeValue<>(QuarkusAgentClaim.release(application, mode));
    }
}
