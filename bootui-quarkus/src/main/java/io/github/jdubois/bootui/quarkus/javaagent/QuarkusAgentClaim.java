package io.github.jdubois.bootui.quarkus.javaagent;

import io.github.jdubois.bootui.engine.javaagent.AgentBridgeAccess;
import io.github.jdubois.bootui.engine.javaagent.AgentClaim;
import io.github.jdubois.bootui.engine.javaagent.AgentSensorSettings;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * This application start's claim on the BootUI Java agent, published as a synthetic bean
 * at static init ({@code docs/PLAN-v2.md} D34). It holds no claim when the JVM runs without the agent or when
 * {@code bootui.agent.enabled=false}; holding the claim here keeps the claim's capture and reopen functions strongly
 * reachable for the run, as the bridge holds them weakly. It also carries the build-time {@code bootui.agent.enabled},
 * so the Java Agent panel reports the value the claim was decided with, never a runtime value it cannot change.
 */
public final class QuarkusAgentClaim {

    private static final QuarkusAgentClaim NONE = new QuarkusAgentClaim(null, true);

    private static final QuarkusAgentClaim DISABLED = new QuarkusAgentClaim(null, false);

    private final AgentClaim claim;
    private final boolean enabled;

    QuarkusAgentClaim(AgentClaim claim) {
        this(claim, true);
    }

    private QuarkusAgentClaim(AgentClaim claim, boolean enabled) {
        this.claim = claim;
        this.enabled = enabled;
    }

    public static QuarkusAgentClaim start(
            String application,
            String mode,
            List<String> packages,
            List<String> sensors,
            List<String> skipTasks,
            List<String> skipThreads,
            long maxHandoffMillis,
            int ringCapacity,
            List<String> beanClasses) {
        AgentBridgeAccess access = AgentBridgeAccess.locate();
        if (!access.present()) {
            return none();
        }
        String owner = application + "@" + UUID.randomUUID().toString().substring(0, 8);
        AgentSensorSettings settings;
        try {
            settings = new AgentSensorSettings(
                    sensors, skipTasks, skipThreads, Duration.ofMillis(maxHandoffMillis), ringCapacity);
        } catch (IllegalArgumentException ex) {
            // Only with the agent attached, as on Spring: an id no version of the agent lists fails the start.
            throw new IllegalStateException(ex.getMessage(), ex);
        }
        String notAvailable = settings.notAvailableWarning();
        if (notAvailable != null) {
            Logger.getLogger(QuarkusAgentClaim.class.getName()).warning(notAvailable);
        }
        return new QuarkusAgentClaim(
                AgentClaim.claim(access, application, owner, mode, packages, settings, beanClasses));
    }

    public static QuarkusAgentClaim release(String application, String mode) {
        AgentBridgeAccess access = AgentBridgeAccess.locate();
        if (access.present()) {
            AgentClaim.release(access, application, mode);
        }
        return disabled();
    }

    /** No claim, with agent support enabled: the JVM runs without the agent. */
    public static QuarkusAgentClaim none() {
        return NONE;
    }

    /** No claim, because the build set {@code bootui.agent.enabled=false}. */
    public static QuarkusAgentClaim disabled() {
        return DISABLED;
    }

    /** This run's claim, or {@code null}. */
    public AgentClaim claim() {
        return claim;
    }

    /** The build-time {@code bootui.agent.enabled}. */
    public boolean enabled() {
        return enabled;
    }
}
