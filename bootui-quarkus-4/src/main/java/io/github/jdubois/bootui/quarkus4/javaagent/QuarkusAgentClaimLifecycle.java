package io.github.jdubois.bootui.quarkus4.javaagent;

import io.github.jdubois.bootui.engine.codepaths.CodePathsService;
import io.github.jdubois.bootui.engine.inventory.CodeInventoryService;
import io.github.jdubois.bootui.engine.javaagent.AgentCaughtExceptions;
import io.github.jdubois.bootui.engine.javaagent.AgentClaim;
import io.github.jdubois.bootui.engine.javaagent.AgentHandoffs;
import io.github.jdubois.bootui.engine.sideeffects.SideEffectsService;
import io.quarkus.runtime.ImageMode;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.function.Supplier;

/**
 * Follows this start's claim on the BootUI Java agent through the application's lifecycle ({@code docs/PLAN-v2.md}
 * D34): refines it once the application started, attaches the engine's {@link AgentHandoffs}, and starts Code
 * Inventory, Code Paths, Side Effects, and the caught exceptions' routing, and disarms it when the application stops, which a live reload does
 * before the next start claims again. Disarming is idempotent, so the shutdown event and the bean's destruction may
 * both disarm.
 */
@Singleton
public class QuarkusAgentClaimLifecycle {

    private final AgentClaim claim;
    private final AgentHandoffs handoffs;
    private final Supplier<CodeInventoryService> codeInventory;
    private final Supplier<CodePathsService> codePaths;
    private final Supplier<SideEffectsService> sideEffects;
    private Supplier<AgentCaughtExceptions> caughtExceptions = () -> null;
    private volatile CodePathsService startedCodePaths;
    private volatile SideEffectsService startedSideEffects;

    @Inject
    public QuarkusAgentClaimLifecycle(
            Instance<QuarkusAgentClaim> claim,
            Instance<AgentHandoffs> handoffs,
            Instance<CodeInventoryService> codeInventory,
            Instance<CodePathsService> codePaths,
            Instance<SideEffectsService> sideEffects,
            Instance<AgentCaughtExceptions> caughtExceptions) {
        this(
                ImageMode.current() == ImageMode.JVM && claim.isResolvable()
                        ? claim.get().claim()
                        : null,
                ImageMode.current() == ImageMode.JVM && handoffs.isResolvable() ? handoffs.get() : null,
                () -> codeInventory.isResolvable() ? codeInventory.get() : null,
                () -> codePaths.isResolvable() ? codePaths.get() : null,
                () -> sideEffects.isResolvable() ? sideEffects.get() : null);
        this.caughtExceptions = () -> caughtExceptions.isResolvable() ? caughtExceptions.get() : null;
    }

    QuarkusAgentClaimLifecycle(AgentClaim claim) {
        this(claim, null);
    }

    QuarkusAgentClaimLifecycle(AgentClaim claim, AgentHandoffs handoffs) {
        this(claim, handoffs, () -> null);
    }

    QuarkusAgentClaimLifecycle(AgentClaim claim, AgentHandoffs handoffs, Supplier<CodeInventoryService> codeInventory) {
        this(claim, handoffs, codeInventory, () -> null);
    }

    QuarkusAgentClaimLifecycle(
            AgentClaim claim,
            AgentHandoffs handoffs,
            Supplier<CodeInventoryService> codeInventory,
            Supplier<CodePathsService> codePaths) {
        this(claim, handoffs, codeInventory, codePaths, () -> null);
    }

    QuarkusAgentClaimLifecycle(
            AgentClaim claim,
            AgentHandoffs handoffs,
            Supplier<CodeInventoryService> codeInventory,
            Supplier<CodePathsService> codePaths,
            Supplier<SideEffectsService> sideEffects) {
        this.claim = claim;
        this.handoffs = handoffs;
        this.codeInventory = codeInventory == null ? () -> null : codeInventory;
        this.codePaths = codePaths == null ? () -> null : codePaths;
        this.sideEffects = sideEffects == null ? () -> null : sideEffects;
    }

    void onStart(@Observes StartupEvent event) {
        if (ImageMode.current() != ImageMode.JVM) {
            return;
        }
        if (claim != null && claim.armed()) {
            // The application archive's packages were claimed at static init; nothing more is known at startup.
            claim.refine(List.of());
            if (handoffs != null) {
                // The engine is ready: the agent starts propagating requests' context into JDK executors.
                claim.attach(handoffs);
            }
            // Code Inventory's drainer and scan of this start's class files (PLAN-v2 §5.15).
            CodeInventoryService inventory = codeInventory.get();
            if (inventory != null) {
                inventory.start();
            }
            // Code Paths' request trees from the code-paths sensor (PLAN-v2 §5.14); the bean was claimed with this
            // start's bean classes at static init.
            CodePathsService paths = codePaths.get();
            if (paths != null) {
                paths.start();
                startedCodePaths = paths;
            }
            // Caught exceptions into the runtime journal (PLAN-v2 M5-6a), when the claim asked for the sensor.
            AgentCaughtExceptions caught = caughtExceptions.get();
            if (caught != null) {
                caught.start();
            }
            // Side Effects' rows from the side-effect sensors (PLAN-v2 §5.16): startup ends here for its attribution.
            SideEffectsService effects = sideEffects.get();
            if (effects != null) {
                effects.start();
                startedSideEffects = effects;
            }
        }
    }

    void onStop(@Observes ShutdownEvent event) {
        if (ImageMode.current() != ImageMode.JVM) {
            return;
        }
        CodePathsService paths = startedCodePaths;
        if (paths != null) {
            paths.endRun();
        }
        // Side Effects freezes the run's keys while the claim still says which sensors recorded (M5-7b).
        SideEffectsService effects = startedSideEffects;
        if (effects != null) {
            effects.endRun();
        }
        disarm();
    }

    @PreDestroy
    void disarm() {
        if (claim != null) {
            claim.disarm();
        }
    }
}
