package io.github.jdubois.bootui.engine.security;

import java.util.List;

/**
 * Framework-neutral observation of AI/LLM endpoints, {@code @Tool} methods, model generation limits, and runtime
 * anonymous AI tool activity for {@link AgenticSecurityRules}.
 */
public record AgenticSecurityObservation(
        boolean aiSurfacePresent,
        List<ExposedAiRoute> publicAiRoutes,
        List<UnprotectedTool> unprotectedSideEffectTools,
        List<String> unboundedModelConfigs,
        List<String> anonymousRuntimeToolRoutes,
        boolean complete,
        boolean failed,
        boolean routesAssessed,
        boolean toolsAssessed,
        boolean configsAssessed,
        boolean runtimeAssessed) {

    public AgenticSecurityObservation(
            boolean aiSurfacePresent,
            List<ExposedAiRoute> publicAiRoutes,
            List<UnprotectedTool> unprotectedSideEffectTools,
            List<String> unboundedModelConfigs,
            List<String> anonymousRuntimeToolRoutes,
            boolean complete,
            boolean failed) {
        this(
                aiSurfacePresent,
                publicAiRoutes,
                unprotectedSideEffectTools,
                unboundedModelConfigs,
                anonymousRuntimeToolRoutes,
                complete,
                failed,
                complete && !failed,
                complete && !failed,
                complete && !failed,
                complete && !failed);
    }

    public AgenticSecurityObservation {
        publicAiRoutes = publicAiRoutes == null ? List.of() : List.copyOf(publicAiRoutes);
        unprotectedSideEffectTools =
                unprotectedSideEffectTools == null ? List.of() : List.copyOf(unprotectedSideEffectTools);
        unboundedModelConfigs = unboundedModelConfigs == null ? List.of() : List.copyOf(unboundedModelConfigs);
        anonymousRuntimeToolRoutes =
                anonymousRuntimeToolRoutes == null ? List.of() : List.copyOf(anonymousRuntimeToolRoutes);
    }

    public static AgenticSecurityObservation notApplicable() {
        return new AgenticSecurityObservation(
                false, List.of(), List.of(), List.of(), List.of(), true, false, false, false, false, false);
    }

    public record ExposedAiRoute(String method, String pattern, String surfaceKind) {}

    public record UnprotectedTool(String methodSignature, String sideEffectSummary) {}
}
