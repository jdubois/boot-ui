package io.github.jdubois.bootui.engine.architecture;

import java.util.Optional;

/**
 * Immutable description of one curated architecture rule. The definition is independent of the
 * application under analysis; the matching {@link ArchitectureRule} decides whether the rule
 * applies and produces an outcome.
 */
record ArchitectureRuleDefinition(
        String id,
        String name,
        ArchitectureCategory category,
        String severity,
        String description,
        String recommendation,
        String learnMoreUrl) {

    /**
     * Plain Java is opt-in: even the coding category includes Spring's JUL convention, field injection
     * and asynchronous CDI observers. Keep the same ids and severities, but don't prescribe a container.
     */
    Optional<ArchitectureRuleDefinition> standalone() {
        return switch (id) {
            case "ARCH-PKG-001",
                    "ARCH-CODE-002",
                    "ARCH-CODE-007",
                    "ARCH-CODE-008",
                    "ARCH-CODE-009",
                    "ARCH-CODE-010",
                    "ARCH-CODE-015" -> Optional.of(this);
            case "ARCH-MOD-001" ->
                guidance(name, description, recommendation, "https://www.archunit.org/userguide/html/000_Index.html");
            case "ARCH-CODE-001" ->
                guidance(
                        name,
                        description,
                        recommendation,
                        "https://docs.oracle.com/en/java/javase/17/docs/api/java.logging/java/util/logging/Logger.html");
            case "ARCH-CODE-006" ->
                guidance(
                        name,
                        "Detects System.exit(int) outside a main entry point and all calls to Runtime.exit(int) or Runtime.halt(int).",
                        "Return control to the caller. If the process needs an exit code, call System.exit from main.",
                        learnMoreUrl);
            case "ARCH-CODE-012" ->
                guidance(
                        "Loggers should be private and final",
                        "Checks logger field modifiers, allowing a protected final instance logger initialized for the concrete subclass in an abstract base class.",
                        "Make logger fields private and final; either static or instance loggers are valid.",
                        learnMoreUrl);
            case "ARCH-CODE-013" ->
                guidance(
                        name,
                        "Detects dependencies from application classes to test-only APIs such as JUnit, Mockito and AssertJ.",
                        recommendation,
                        learnMoreUrl);
            case "ARCH-CODE-014" ->
                guidance(
                        name,
                        description,
                        "Make the field final, reduce its visibility, or move mutable state to an instance field.",
                        learnMoreUrl);
            case "ARCH-CODE-017" ->
                guidance(
                        name,
                        description,
                        "Prefer an ExecutorService with explicit shutdown. Use a ThreadFactory to customize its threads.",
                        learnMoreUrl);
            case "ARCH-CODE-019" ->
                guidance(
                        "Classes should not store stateful JDK processors in static fields",
                        "Static fields can share mutable formatters, XML processors, cryptographic engines and regex matchers across threads.",
                        recommendation,
                        learnMoreUrl);
            default -> Optional.empty();
        };
    }

    private Optional<ArchitectureRuleDefinition> guidance(
            String name, String description, String recommendation, String learnMoreUrl) {
        return Optional.of(new ArchitectureRuleDefinition(
                id, name, category, severity, description, recommendation, learnMoreUrl));
    }
}
