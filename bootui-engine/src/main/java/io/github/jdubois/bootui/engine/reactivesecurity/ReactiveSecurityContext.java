package io.github.jdubois.bootui.engine.reactivesecurity;

import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import io.github.jdubois.bootui.engine.security.SecurityEvaluation;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Read-only inputs handed to every reactive Spring Security advisor rule: the observed
 * {@code SecurityWebFilterChain}s, CORS facts, and the precomputed environment snapshot. Built by
 * {@link ReactiveSecurityScanner} from a {@link ReactiveSecurityObservation}.
 */
record ReactiveSecurityContext(
        List<WebFilterChainObservation> chains,
        List<CorsConfigObservation> corsConfigs,
        boolean corsObservationComplete,
        ReactiveSecurityEnvironmentSnapshot environment,
        SecurityEvaluation evaluation,
        AdvisorViolationCollector violationCollector,
        List<ReactiveSecurityObservation.PasswordEncoderObservation> passwordEncoders,
        boolean passwordEncodersObserved,
        List<String> reactiveJwtDecoderTypes,
        Set<String> enabledMethodFamilies,
        Set<String> usedMethodFamilies,
        boolean methodFamiliesKnown,
        boolean generatedUserDetailsServicePresent) {

    ReactiveSecurityContext(
            List<WebFilterChainObservation> chains,
            List<CorsConfigObservation> corsConfigs,
            boolean corsObservationComplete,
            ReactiveSecurityEnvironmentSnapshot environment,
            SecurityEvaluation evaluation,
            AdvisorViolationCollector violationCollector,
            List<ReactiveSecurityObservation.PasswordEncoderObservation> passwordEncoders,
            boolean passwordEncodersObserved,
            List<String> reactiveJwtDecoderTypes,
            Set<String> enabledMethodFamilies,
            Set<String> usedMethodFamilies,
            boolean methodFamiliesKnown) {
        this(
                chains,
                corsConfigs,
                corsObservationComplete,
                environment,
                evaluation,
                violationCollector,
                passwordEncoders,
                passwordEncodersObserved,
                reactiveJwtDecoderTypes,
                enabledMethodFamilies,
                usedMethodFamilies,
                methodFamiliesKnown,
                false);
    }

    ReactiveSecurityContext(
            List<WebFilterChainObservation> chains,
            List<CorsConfigObservation> corsConfigs,
            boolean corsObservationComplete,
            ReactiveSecurityEnvironmentSnapshot environment) {
        this(
                chains,
                corsConfigs,
                corsObservationComplete,
                environment,
                new SecurityEvaluation(),
                null,
                List.of(),
                true,
                List.of(),
                Set.of(),
                Set.of(),
                true,
                false);
    }

    ReactiveSecurityContext(
            List<WebFilterChainObservation> chains,
            List<CorsConfigObservation> corsConfigs,
            boolean corsObservationComplete,
            ReactiveSecurityEnvironmentSnapshot environment,
            SecurityEvaluation evaluation,
            AdvisorViolationCollector violationCollector) {
        this(
                chains,
                corsConfigs,
                corsObservationComplete,
                environment,
                evaluation,
                violationCollector,
                List.of(),
                true,
                List.of(),
                Set.of(),
                Set.of(),
                true,
                false);
    }

    boolean applies(boolean applicable) {
        return evaluation.applies(applicable);
    }

    boolean required(boolean known) {
        return evaluation.required(known);
    }

    private static final List<String> SENSITIVE_ACTUATOR_ENDPOINTS = List.of(
            "env",
            "beans",
            "configprops",
            "heapdump",
            "threaddump",
            "shutdown",
            "loggers",
            "mappings",
            "httpexchanges",
            "startup",
            "logfile",
            "sessions");

    ReactiveSecurityContext {
        chains = List.copyOf(chains);
        corsConfigs = List.copyOf(corsConfigs);
        environment = environment == null ? ReactiveSecurityEnvironmentSnapshot.empty() : environment;
        passwordEncoders = passwordEncoders == null ? List.of() : List.copyOf(passwordEncoders);
        reactiveJwtDecoderTypes = reactiveJwtDecoderTypes == null ? List.of() : List.copyOf(reactiveJwtDecoderTypes);
        enabledMethodFamilies = enabledMethodFamilies == null ? Set.of() : Set.copyOf(enabledMethodFamilies);
        usedMethodFamilies = usedMethodFamilies == null ? Set.of() : Set.copyOf(usedMethodFamilies);
    }

    static ReactiveSecurityContext from(ReactiveSecurityObservation observation) {
        return from(observation, null);
    }

    static ReactiveSecurityContext from(ReactiveSecurityObservation observation, AdvisorViolationCollector collector) {
        return new ReactiveSecurityContext(
                observation.chains(),
                observation.corsConfigs(),
                observation.corsObservationComplete(),
                observation.environment(),
                new SecurityEvaluation(),
                collector,
                observation.passwordEncoders(),
                observation.passwordEncodersObserved(),
                observation.reactiveJwtDecoderTypes(),
                observation.enabledMethodFamilies(),
                observation.usedMethodFamilies(),
                observation.methodFamiliesKnown(),
                observation.generatedUserDetailsServicePresent());
    }

    boolean isTlsConfigured() {
        return environment.globalTlsConfigured();
    }

    private static Set<String> tokenize(String commaSeparated) {
        if (commaSeparated == null || commaSeparated.isBlank()) {
            return Set.of();
        }
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : commaSeparated.toLowerCase(Locale.ROOT).split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                tokens.add(trimmed);
            }
        }
        return tokens;
    }

    Set<String> effectiveSensitiveActuatorExposure() {
        if (environment.effectiveActuatorEndpoints() != null) {
            Set<String> exposed = new LinkedHashSet<>(environment.effectiveActuatorEndpoints());
            exposed.retainAll(SENSITIVE_ACTUATOR_ENDPOINTS);
            return exposed;
        }
        String include = environment.managementExposureInclude();
        if (include == null) {
            return Set.of();
        }
        String normalized = include.trim();
        Set<String> excluded = tokenize(environment.managementExposureExclude());
        boolean wildcardInclude = normalized.equals("*");
        if (excluded.contains("*")) {
            return Set.of();
        }
        Set<String> included = wildcardInclude ? Set.of() : tokenize(normalized);
        Set<String> exposed = new LinkedHashSet<>();
        for (String sensitive : SENSITIVE_ACTUATOR_ENDPOINTS) {
            boolean isIncluded = wildcardInclude || included.contains(sensitive);
            if (isIncluded && !excluded.contains(sensitive)) {
                exposed.add(sensitive);
            }
        }
        return exposed;
    }

    boolean exposesBeyondHealthAndInfo() {
        if (environment.effectiveActuatorEndpoints() != null) {
            return environment.effectiveActuatorEndpoints().stream()
                    .anyMatch(endpoint -> !endpoint.equals("health") && !endpoint.equals("info"));
        }
        String include = environment.managementExposureInclude();
        if (include == null) {
            return false;
        }
        String normalized = include.toLowerCase(Locale.ROOT).trim();
        Set<String> excluded = tokenize(environment.managementExposureExclude());
        if (excluded.contains("*")) {
            return false;
        }
        if (normalized.equals("*")) {
            if (excluded.isEmpty()) {
                return true;
            }
            return !excluded.containsAll(SENSITIVE_ACTUATOR_ENDPOINTS);
        }
        for (String token : normalized.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty() || trimmed.equals("health") || trimmed.equals("info")) {
                continue;
            }
            if (!excluded.contains(trimmed)) {
                return true;
            }
        }
        return false;
    }

    boolean isProductionProfileActive() {
        for (String profile : environment.activeProfiles()) {
            if (profile == null) {
                continue;
            }
            String normalized = profile.toLowerCase(Locale.ROOT);
            if (normalized.equals("prod")
                    || normalized.equals("production")
                    || normalized.equals("staging")
                    || normalized.startsWith("prod-")
                    || normalized.endsWith("-prod")
                    || normalized.endsWith("-production")) {
                return true;
            }
        }
        return false;
    }

    Set<String> suspectedHardcodedSecretKeys() {
        return environment.suspectedHardcodedSecretKeys();
    }
}
