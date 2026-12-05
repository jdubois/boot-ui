package io.github.jdubois.bootui.autoconfigure.spring;

import static io.github.jdubois.bootui.autoconfigure.spring.SpringObservations.Fact.*;

import io.github.jdubois.bootui.autoconfigure.spring.SpringModel.BeanRef;
import io.github.jdubois.bootui.autoconfigure.spring.SpringObservations.AsyncSelection;
import io.github.jdubois.bootui.core.dto.SpringRuleResultDto;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.bind.Bindable;

final class SpringRules {
    static final Set<String> RETIRED_RULE_IDS = SpringRuleRegistry.RETIRED_RULE_IDS;

    private SpringRules() {}
}

abstract class AbstractSpringRule implements SpringRule {
    static final String BOOT = "https://docs.spring.io/spring-boot/reference/";
    private final SpringRuleDefinition definition;

    AbstractSpringRule(
            String id,
            String name,
            SpringCategory category,
            String severity,
            String description,
            String recommendation,
            String reference) {
        this.definition = new SpringRuleDefinition(
                "SPRING-" + id,
                name,
                category,
                severity,
                description,
                recommendation,
                reference.startsWith("https:") ? reference : BOOT + reference);
    }

    @Override
    public final SpringRuleDefinition definition() {
        return definition;
    }

    abstract SpringRuleResultDto evaluateRule(SpringContext context);

    @Override
    public final SpringRuleResultDto evaluate(SpringContext context) {
        context.observations().evaluation().begin();
        SpringRuleResultDto result = evaluateObserved(context);
        context.observations().evaluation().finish(result);
        return result;
    }

    private SpringRuleResultDto evaluateObserved(SpringContext context) {
        try {
            return evaluateRule(context);
        } catch (RuntimeException | LinkageError ex) {
            // Exception messages, causes and property values can contain credentials.
            return SpringRuleSupport.error(
                    definition,
                    "Required configuration or metadata could not be inspected safely; no runtime conclusion was made.");
        }
    }

    SpringRuleResultDto pass() {
        return SpringRuleSupport.pass(definition);
    }

    SpringRuleResultDto skipped(String reason) {
        return SpringRuleSupport.skipped(definition, reason);
    }

    SpringRuleResultDto unknown(SpringContext context) {
        return unknown(context, "Required non-eager metadata is unavailable or custom; observation is unknown.");
    }

    SpringRuleResultDto unknown(SpringContext context, String reason) {
        context.observations().evaluation().unknown(reason);
        return skipped(reason);
    }

    SpringRuleResultDto violation(SpringContext context, String detail) {
        return violation(context, List.of(detail));
    }

    SpringRuleResultDto violation(SpringContext context, List<String> details) {
        return violation(context, null, details);
    }

    SpringRuleResultDto violation(SpringContext context, String severityOverride, List<String> details) {
        return details.isEmpty()
                ? pass()
                : SpringRuleSupport.violation(definition, severityOverride, details, context.violationCollector());
    }

    static String names(List<BeanRef> refs) {
        return refs.stream()
                .limit(10)
                .map(ref -> SpringRuleSupport.detail(ref.name()))
                .collect(Collectors.joining(", "));
    }

    SpringRuleResultDto candidates(SpringContext context, List<BeanRef> refs, String subject) {
        context.applies(!refs.isEmpty());
        if (refs.stream().anyMatch(ref -> !ref.metadataKnown())) return unknown(context);
        if (refs.size() > 1 && !SpringModel.hasResolvedCandidateMetadata(refs))
            return violation(
                    context,
                    subject + " default candidate metadata is unresolved: " + names(refs)
                            + ". Qualified/name-matched injection points may be intentional; execution is not established.");
        return pass();
    }

    SpringRuleResultDto webLink(SpringContext context, SpringRuleResultDto result) {
        return context.reactive() ? result.withLearnMoreUrl(BOOT + "web/reactive.html") : result;
    }
}

final class BeanDefinitionOverridingRule extends AbstractSpringRule {
    BeanDefinitionOverridingRule() {
        super(
                "WIRING-001",
                "Review bean definition overriding permission",
                SpringCategory.BEAN_WIRING,
                "MEDIUM",
                "The observed bean factory permits replacement of same-name definitions; this does not prove an override occurred.",
                "Keep overriding disabled unless replacement is deliberate. Review effective factory configuration, not only spring.main properties.",
                "features/spring-application.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        Boolean value = c.observations().get(OVERRIDING, Boolean.class);
        c.applies(value != null);
        return value == null
                ? unknown(c)
                : value
                        ? violation(
                                c,
                                "The current bean factory permits bean definition overriding; no actual replacement was inferred.")
                        : pass();
    }
}

final class CircularReferencesAllowedRule extends AbstractSpringRule {
    CircularReferencesAllowedRule() {
        super(
                "WIRING-002",
                "Review circular-reference permission",
                SpringCategory.BEAN_WIRING,
                "MEDIUM",
                "The current bean factory permits circular-reference resolution. This is not evidence of a dependency cycle.",
                "Prefer explicit acyclic dependencies and disable circular-reference permission unless deliberately required.",
                "features/spring-application.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        Boolean value = c.observations().get(CIRCULAR, Boolean.class);
        c.applies(value != null);
        return value == null
                ? unknown(c)
                : value
                        ? violation(
                                c,
                                "The current bean factory permits circular-reference resolution; no cycle was inferred.")
                        : pass();
    }
}

final class DuplicateObjectMapperRule extends AbstractSpringRule {
    DuplicateObjectMapperRule() {
        super(
                "WIRING-003",
                "Review default JSON mapper selection",
                SpringCategory.BEAN_WIRING,
                "INFO",
                "Checks Jackson 2 ObjectMapper and Jackson 3 JsonMapper groups independently for unresolved default candidate metadata.",
                "Review qualifiers, aliases, primary/default/fallback flags and intended mapper use. Multiple mappers can be legitimate.",
                "features/json.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.observations().incomplete().isEmpty()) return unknown(c);
        List<String> details = new ArrayList<>();
        for (List<BeanRef> group : c.objectMappers().stream()
                .collect(Collectors.groupingBy(BeanRef::group))
                .values()) {
            SpringRuleResultDto result = candidates(c, group, "Same-type JSON mapper");
            if ("SKIPPED".equals(result.status())) return unknown(c);
            details.addAll(result.sampleViolations());
        }
        return violation(c, details);
    }
}

final class AmbiguousTaskExecutorRule extends AbstractSpringRule {
    AmbiguousTaskExecutorRule() {
        super(
                "WIRING-004",
                "Review default async executor selection",
                SpringCategory.BEAN_WIRING,
                "INFO",
                "With async enabled, unresolved default TaskExecutor metadata is a review opportunity, not proof of failed injection.",
                "Review @Async qualifiers and AsyncConfigurer. Framework taskExecutor fallback and Boot's applicationTaskExecutor wrapper are distinct; naming alone does not resolve all consumers.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.asyncEnabled()) return skipped("Async annotation processing is not present.");
        if (c.observations().yes(ASYNC_QUALIFIED_ONLY))
            return skipped("All observed @Async declarations specify an explicit executor qualifier.");
        AsyncSelection selection = c.observations().get(ASYNC_SELECTION, AsyncSelection.class);
        c.applies(selection != null);
        return selection == null
                ? unknown(c)
                : selection == AsyncSelection.AMBIGUOUS
                        ? violation(
                                c,
                                "Default async candidate metadata is unresolved; explicit qualifiers/configurers and other consumers require separate review.")
                        : pass();
    }
}

final class AmbiguousDataSourceRule extends AbstractSpringRule {
    AmbiguousDataSourceRule() {
        super(
                "WIRING-005",
                "Review default DataSource selection",
                SpringCategory.BEAN_WIRING,
                "INFO",
                "Multiple DataSources are legal. This checks only default candidate metadata, not individual consumers.",
                "Review primary/default/fallback flags, qualifiers and name/alias matching at injection points.",
                "data/sql.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        return c.observations().incomplete().isEmpty() ? candidates(c, c.dataSources(), "DataSource") : unknown(c);
    }
}

final class AmbiguousTransactionManagerRule extends AbstractSpringRule {
    AmbiguousTransactionManagerRule() {
        super(
                "WIRING-006",
                "Review default imperative transaction manager",
                SpringCategory.BEAN_WIRING,
                "INFO",
                "Checks PlatformTransactionManager metadata only; reactive transaction execution and qualified consumers are outside this observation.",
                "Review @Transactional qualifiers and TransactionManagementConfigurer. The transactionManager name is not a universal Java-configuration override.",
                "https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (c.transactionManagementConfigurerPresent()
                || !c.observations().incomplete().isEmpty()) return unknown(c);
        return candidates(c, c.transactionManagers(), "Imperative transaction manager");
    }
}

final class RestTemplateInUseRule extends AbstractSpringRule {
    RestTemplateInUseRule() {
        super(
                "WIRING-007",
                "Review RestTemplate migration",
                SpringCategory.BEAN_WIRING,
                "LOW",
                "A RestTemplate bean is declared, not necessarily used. RestTemplate is in maintenance mode: Framework 7.0 does not deprecate it, but 7.1 deprecates it for removal in 8.0 in favor of RestClient.",
                "When migrating active call sites, inject Boot's RestClient.Builder to retain shared customizations. Keep dependency-required RestTemplate usage deliberate.",
                "https://docs.spring.io/spring-framework/reference/integration/rest-clients.html#migrating-to-restclient");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        return c.targets(c.restTemplates()).isEmpty()
                ? c.observations().incomplete().isEmpty() ? pass() : unknown(c)
                : violation(
                        c,
                        "Declared RestTemplate bean(s): " + names(c.restTemplates())
                                + "; review actual call sites before migration.");
    }
}

final class DefaultPackageComponentsRule extends AbstractSpringRule {
    DefaultPackageComponentsRule() {
        super(
                "WIRING-008",
                "Review default-package application beans",
                SpringCategory.BEAN_WIRING,
                "LOW",
                "Resolved application product types, including @Bean return types, are in the unnamed package. A POJO there does not itself trigger classpath-wide scanning.",
                "Prefer named application packages. Only a component-scan root in the default package implies classpath-wide scanning.",
                "using/structuring-your-code.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        c.applies(c.beanDefinitionCount() > 0);
        if (c.defaultPackageBeans().isEmpty() && !c.observations().incomplete().isEmpty()) return unknown(c);
        return violation(
                c,
                c.defaultPackageBeans().stream()
                        .limit(50)
                        .map(name -> "Default-package application product: " + SpringRuleSupport.detail(name))
                        .toList());
    }
}

final class MutableSingletonFieldRule extends AbstractSpringRule {
    MutableSingletonFieldRule() {
        super(
                "WIRING-009",
                "Review public mutable singleton fields",
                SpringCategory.BEAN_WIRING,
                "LOW",
                "Public mutable application fields are a shared-state review prompt, not proof of a data race. Injection, configuration binding, synthetic and Kotlin accessor-backed fields are excluded.",
                "Review ownership and synchronization of exposed state; encapsulate mutations where appropriate.",
                "https://docs.spring.io/spring-framework/reference/core/beans/factory-scopes.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        c.applies(c.beanDefinitionCount() > 0);
        return c.mutableSingletonFields().isEmpty()
                        && !c.observations().incomplete().isEmpty()
                ? unknown(c)
                : violation(c, c.mutableSingletonFields());
    }
}

final class DormantResilienceAnnotationsRule extends AbstractSpringRule {
    DormantResilienceAnnotationsRule() {
        super(
                "WIRING-010",
                "Enable resilience processing for @Retryable and @ConcurrencyLimit beans",
                SpringCategory.BEAN_WIRING,
                "HIGH",
                "Application beans declare @Retryable or @ConcurrencyLimit without the corresponding resilience or retry BeanPostProcessor/advisor registered in the bean factory, so the annotations have no runtime effect.",
                "Add @EnableResilientMethods on a @Configuration class for Spring Framework 7 @Retryable and @ConcurrencyLimit, or @EnableRetry for Spring Retry @Retryable.",
                "https://docs.spring.io/spring-framework/reference/core/resilience.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        c.applies(c.beanDefinitionCount() > 0 || !c.dormantResilienceBeans().isEmpty());
        if (c.observations().yes(BEAN_INDEX_INCOMPLETE)) return unknown(c);
        if (!c.observations().incomplete().isEmpty()) {
            if (c.dormantResilienceBeans().isEmpty()) return unknown(c);
            c.observations()
                    .evaluation()
                    .unknown("Required non-eager metadata is unavailable or custom; observation is unknown.");
        }
        return violation(c, c.dormantResilienceBeans());
    }
}

final class DormantInfrastructureAnnotationsRule extends AbstractSpringRule {
    DormantInfrastructureAnnotationsRule() {
        super(
                "WIRING-011",
                "Enable infrastructure for @Async, @Cacheable, and @Transactional beans",
                SpringCategory.BEAN_WIRING,
                "HIGH",
                "Application beans declare @Async, @Cacheable/@CachePut/@CacheEvict/@Caching, or @Transactional without the corresponding annotation processor, advisor, or transaction manager registered in the bean factory.",
                "Add @EnableAsync or @EnableCaching on a @Configuration class, or ensure @EnableTransactionManagement and a TransactionManager bean are present for @Transactional beans.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        c.applies(c.beanDefinitionCount() > 0 || !c.dormantInfrastructureBeans().isEmpty());
        if (c.observations().yes(BEAN_INDEX_INCOMPLETE)) return unknown(c);
        if (!c.observations().incomplete().isEmpty()) {
            if (c.dormantInfrastructureBeans().isEmpty()) return unknown(c);
            c.observations()
                    .evaluation()
                    .unknown("Required non-eager metadata is unavailable or custom; observation is unknown.");
        }
        return violation(c, c.dormantInfrastructureBeans());
    }
}

final class DormantSchedulingAnnotationsRule extends AbstractSpringRule {
    DormantSchedulingAnnotationsRule() {
        super(
                "WIRING-012",
                "Review @Scheduled methods without scheduling infrastructure",
                SpringCategory.BEAN_WIRING,
                "MEDIUM",
                "Application beans declare @Scheduled/@Schedules without a ScheduledAnnotationBeanPostProcessor or ScheduledTaskHolder in the observed bean factory. Scheduling may be intentionally disabled for this context; absence does not establish a production defect.",
                "Review whether scheduling is intended in this run. Keep deliberate profile/property exclusions; add @EnableScheduling on a @Configuration class only when these methods should be scheduled.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        c.applies(c.beanDefinitionCount() > 0 || !c.dormantSchedulingBeans().isEmpty());
        if (c.observations().yes(BEAN_INDEX_INCOMPLETE)) return unknown(c);
        if (!c.observations().incomplete().isEmpty()) {
            if (c.dormantSchedulingBeans().isEmpty()) return unknown(c);
            c.observations()
                    .evaluation()
                    .unknown("Required non-eager metadata is unavailable or custom; observation is unknown.");
        }
        return violation(c, c.dormantSchedulingBeans());
    }
}

final class Jackson2AutoConfigurationActiveRule extends AbstractSpringRule {
    Jackson2AutoConfigurationActiveRule() {
        super(
                "CONFIG-007",
                "Review the deprecated Jackson 2 auto-configuration",
                SpringCategory.CONFIGURATION,
                "LOW",
                "Boot's spring-boot-jackson2 auto-configuration is registered. Boot 4.0 ships it only as a migration stop-gap, deprecated for removal in Boot 4.3. This identifies the active module, not which mapper serializes HTTP payloads; the check matches the 4.1 class name.",
                "Identify what pulls spring-boot-jackson2 (dependency tree), then migrate its spring.jackson2.* settings and Jackson2ObjectMapperBuilderCustomizer beans to the Jackson 3 equivalents (spring.jackson.*, JsonMapperBuilderCustomizer) with payload compatibility tests.",
                "features/json.html#features.json.jackson2");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        Boolean active = c.observations().get(JACKSON2_AUTOCONFIGURATION, Boolean.class);
        if (!c.applies(active != null)) return unknown(c);
        return active
                ? violation(
                        c,
                        "Boot's deprecated Jackson 2 auto-configuration (spring-boot-jackson2, removal planned for Boot 4.3) is registered; plan the Jackson 3 migration.")
                : pass();
    }
}

final class PropertiesMigratorPresentRule extends AbstractSpringRule {
    PropertiesMigratorPresentRule() {
        super(
                "CONFIG-008",
                "Remove the properties migrator after migrating",
                SpringCategory.CONFIGURATION,
                "INFO",
                "spring-boot-properties-migrator is on the classpath. It is a temporary upgrade aid that reports legacy keys at startup and can temporarily remap renamed ones. An ongoing migration is expected; this does not establish which keys are currently translated.",
                "Fix the keys the migrator reports at startup (and SPRING-CONFIG-003 findings), then remove the dependency and verify configuration-dependent behavior after a restart.",
                "https://docs.spring.io/spring-boot/upgrading.html#upgrading.to-feature");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        return c.observed(c.observations().yes(PROPERTIES_MIGRATOR))
                ? violation(
                        c,
                        "spring-boot-properties-migrator is on the classpath; legacy keys may currently depend on its temporary remapping. Remove it once migration is complete.")
                : pass();
    }
}

final class DebugOrTraceLoggingRule extends AbstractSpringRule {
    DebugOrTraceLoggingRule() {
        super(
                "CONFIG-002",
                "Review broad verbose logging configuration",
                SpringCategory.CONFIGURATION,
                "INFO",
                "Configured debug/trace intent may increase output and expose internals (INFO by default; MEDIUM with production-like effective profiles). It does not establish current runtime logger levels; debug=true affects selected loggers.",
                "Review the diagnostic need and configure targeted logger levels. Runtime logging changes require separate observation.",
                "features/logging.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        boolean prod = c.isProductionProfileActive();
        List<String> details = new ArrayList<>();
        for (String key : List.of("debug", "trace")) {
            String value = c.observed(c.hostBind(key, String.class));
            if (value != null && !value.equals("false"))
                details.add(
                        key + " is configured for selected diagnostic loggers, not every logger's effective level.");
        }
        List<String> loggers = prod && c.entityManagerFactoryPresent()
                ? List.of("root", "web", "org.springframework")
                : List.of("root", "web", "sql", "org.springframework", "org.hibernate");
        for (String logger : loggers) {
            String value = c.firstProperty("logging.level." + logger);
            if (value == null) continue;
            String normalized = value.toUpperCase(java.util.Locale.ROOT);
            if (!Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL", "OFF", "ALL")
                    .contains(normalized)) throw new IllegalArgumentException();
            if (Set.of("TRACE", "DEBUG", "ALL").contains(normalized))
                details.add("Broad verbose logging is configured for " + logger
                        + "; current effective levels are not established.");
        }
        return violation(c, prod ? SpringRuleSupport.MEDIUM : SpringRuleSupport.INFO, details);
    }
}

final class RemovedOrRenamedPropertyRule extends AbstractSpringRule {
    RemovedOrRenamedPropertyRule() {
        super(
                "CONFIG-003",
                "Review renamed or removed Boot 4 properties",
                SpringCategory.CONFIGURATION,
                "MEDIUM",
                "Source-verified legacy keys for the detected Spring Boot 4 minor line remain configured. The properties migrator can translate supported renames; presence does not prove the key has no effect.",
                "Migrate to current keys and test binding, including codec settings under spring.http.codecs. Remove settings for removed features.",
                "https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        List<String> details = new ArrayList<>();
        for (var entry :
                SpringMigrationProperties.entriesFor(c.springBootVersion()).entrySet())
            if (c.observed(c.hasProperty(entry.getKey()))) details.add(entry.getKey() + " — " + entry.getValue() + ".");
        return violation(c, details);
    }
}

final class MissingApplicationNameRule extends AbstractSpringRule {
    MissingApplicationNameRule() {
        super(
                "CONFIG-004",
                "Consider a stable application name",
                SpringCategory.CONFIGURATION,
                "INFO",
                "Boot's application-name defaults are absent. Other logging, metrics or tracing identifiers may be configured independently.",
                "Set spring.application.name when Boot's shared identifier is useful for this application.",
                "features/spring-application.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        return c.observed(c.firstProperty("spring.application.name")) == null
                ? violation(c, "spring.application.name is absent; Boot's application-name defaults are unavailable.")
                : pass();
    }
}

final class ConfigOnNotFoundIgnoreRule extends AbstractSpringRule {
    ConfigOnNotFoundIgnoreRule() {
        super(
                "CONFIG-005",
                "Review globally ignored missing configuration",
                SpringCategory.CONFIGURATION,
                "MEDIUM",
                "Explicit spring.config.on-not-found=ignore suppresses missing-config failures globally; no missing file is inferred.",
                "Prefer optional: on individual optional locations rather than globally suppressing missing configuration.",
                "features/external-config.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        return "ignore".equalsIgnoreCase(c.observed(c.firstProperty("spring.config.on-not-found")))
                ? violation(c, "Global on-not-found=ignore is configured; no actual missing location was observed.")
                : pass();
    }
}

final class Jackson2DefaultsCompatibilityRule extends AbstractSpringRule {
    Jackson2DefaultsCompatibilityRule() {
        super(
                "CONFIG-006",
                "Review Jackson 2-compatible defaults",
                SpringCategory.CONFIGURATION,
                "INFO",
                "Applicable Jackson 3 configuration requests Jackson 2-compatible defaults. This is not the Jackson 2 implementation or a deprecated compatibility setting.",
                "Document intent and add payload compatibility tests before changing defaults; no mandatory removal deadline is implied.",
                "features/json.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.observed(c.isPropertyTrue("spring.jackson.use-jackson2-defaults"))) return pass();
        return c.observations().yes(JACKSON3_CONFIGURATION)
                ? violation(
                        c,
                        "Jackson 3 Boot configuration requests Jackson 2-compatible defaults; document intent and test payload compatibility before any change.")
                : unknown(c);
    }
}

final class DevToolsOnClasspathRule extends AbstractSpringRule {
    DevToolsOnClasspathRule() {
        super(
                "PROFILE-002",
                "Review DevTools packaging for production-like profiles",
                SpringCategory.PROFILES,
                "INFO",
                "DevTools classpath presence alongside production-like effective profile names is a packaging review heuristic, not evidence of active restart or LiveReload.",
                "Verify development-only packaging. Ordinary dev/local use is expected; profile names do not prove deployment.",
                "using/devtools.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        return c.applies(c.devToolsPresent()) && c.isProductionProfileActive()
                ? violation(
                        c,
                        "DevTools is present with a production-like effective profile name (naming heuristic only); restart and LiveReload activity are not established.")
                : pass();
    }
}

final class ProfileValidationDisabledRule extends AbstractSpringRule {
    ProfileValidationDisabledRule() {
        super(
                "PROFILE-003",
                "Review disabled profile-name validation",
                SpringCategory.PROFILES,
                "INFO",
                "Disabling profile-name validation is a supported flexibility choice, not proof of invalid profiles.",
                "Document why unrestricted profile names are needed; retain validation when its naming constraints fit.",
                "features/profiles.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        return c.observed(c.isPropertyFalse("spring.profiles.validate"))
                ? violation(c, "Profile-name validation is explicitly disabled; no invalid name was inferred.")
                : pass();
    }
}

final class VirtualThreadsAvailableRule extends AbstractSpringRule {
    VirtualThreadsAvailableRule() {
        super(
                "PERF-001",
                "Consider virtual threads for applicable blocking work",
                SpringCategory.PERFORMANCE,
                "INFO",
                "Java 24+ MVC or observed Boot task execution can offer a virtual-thread opportunity without synchronized-monitor pinning (JEP 491), not a guaranteed speedup. Pure reactive HTTP is not the target.",
                "Measure blocking workload suitability and downstream concurrency limits. CPU work does not become faster. In Boot 4, spring.threads.virtual.enabled=true also switches Reactor boundedElastic to virtual threads while leaving reactive event loops unchanged.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.virtualThreadsSupported()) return skipped("Virtual threads require Java 21+.");
        Integer version = c.observations().get(JAVA_FEATURE_VERSION, Integer.class);
        if (version != null && version < 24)
            return skipped(
                    "Virtual-thread adoption prompt applies on JDK 24+ (JEP 491); on JDK 21-23 synchronized blocks can pin carrier threads.");
        c.applies(c.dispatcherServletPresent() || c.bootApplicationTaskExecutorPresent());
        if (c.bind("spring.threads.virtual.enabled", Boolean.class) != null) return pass();
        if (!c.dispatcherServletPresent() && !c.bootApplicationTaskExecutorPresent())
            return skipped("No applicable MVC or Boot task-execution evidence; reactive HTTP alone is inapplicable.");
        return violation(
                c,
                "Virtual threads are available on JDK 24+ (JEP 491) but not configured for applicable MVC/Boot task execution. Measure blocking workloads; reactive event loops are unchanged.");
    }
}

final class VirtualThreadsOverriddenByPoolRule extends AbstractSpringRule {
    VirtualThreadsOverriddenByPoolRule() {
        super(
                "PERF-002",
                "Review pooled executor routing",
                SpringCategory.PERFORMANCE,
                "INFO",
                "An application-declared pooled executor coexists with enabled virtual-thread configuration. Actual routing and its thread factory may be unknown; a pool can itself use virtual threads. Pools declared by Spring's own configuration, such as STOMP channel executors, are not the application's choice and are excluded.",
                "Review intended executor usage, CPU isolation and bounded concurrency before any change. Co-presence does not cancel virtual-thread benefits.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.applies(c.virtualThreadsSupported() && !c.pooledTaskExecutors().isEmpty())
                || !c.isVirtualThreadsEnabled()) return pass();
        return violation(
                c,
                c.pooledTaskExecutors().stream()
                        .filter(pool -> !pool.frameworkOwned())
                        .map(
                                pool -> SpringRuleSupport.detail(
                                        "ThreadPoolTaskExecutor bean '" + pool.name() + "' "
                                                + (pool.declaringClass() == null
                                                        ? "of type " + pool.beanClass()
                                                                + " (declaring configuration not resolved)"
                                                        : "declared by " + pool.declaringClass())
                                                + " coexists with virtual-thread configuration. Its routing and thread factory are not inferred; review intentional pooling."))
                        .toList());
    }
}

final class AsyncWithoutCustomExecutorRule extends AbstractSpringRule {
    AsyncWithoutCustomExecutorRule() {
        super(
                "PERF-003",
                "Review Framework default async fallback",
                SpringCategory.PERFORMANCE,
                "LOW",
                "Positive default-selection metadata identifies Framework's SimpleAsyncTaskExecutor fallback, not an unreviewed Boot pool size.",
                "Choose deliberate concurrency and admission control for default @Async work. A virtual-thread property alone does not change Framework fallback.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.asyncEnabled()) return skipped("Async annotation processing is not present.");
        if (c.observations().yes(ASYNC_QUALIFIED_ONLY))
            return skipped("All observed @Async declarations specify an explicit executor qualifier.");
        AsyncSelection selection = c.observations().get(ASYNC_SELECTION, AsyncSelection.class);
        c.applies(selection != null);
        return selection == null
                ? unknown(c)
                : selection == AsyncSelection.FRAMEWORK_FALLBACK
                        ? violation(
                                c,
                                "Default @Async selection falls back to Framework's SimpleAsyncTaskExecutor, creating a new platform thread per task without a configured concurrency limit.")
                        : pass();
    }
}

final class SchedulerPoolTooSmallRule extends AbstractSpringRule {
    SchedulerPoolTooSmallRule() {
        super(
                "PERF-005",
                "Review single-thread scheduler overlap",
                SpringCategory.PERFORMANCE,
                "INFO",
                "Multiple registered application tasks share a positively identified one-thread scheduler. Overlap requirements, not task count alone, determine suitability.",
                "Review task duration and overlap requirements before changing concurrency. Preserve fixed-delay semantics; do not automatically increase the pool or enable virtual threads.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.schedulingEnabled()) return skipped("Scheduling is not enabled.");
        Integer tasks = c.observations().get(SCHEDULED_TASK_COUNT, Integer.class);
        c.applies(tasks != null && tasks > 0);
        if (tasks != null && tasks < 2) return pass();
        Integer size = c.observations().get(SCHEDULER_POOL_SIZE, Integer.class);
        if (tasks == null)
            return unknown(
                    c,
                    "Scheduled task registrations are unavailable, qualified or customized; their shared scheduler is unknown.");
        if (c.observations().yes(SCHEDULER_NON_POOL))
            return skipped(
                    "The observed scheduler is SimpleAsyncTaskScheduler, not a single-thread task execution pool.");
        return size == null
                ? unknown(c, "The selected scheduler or its native execution pool could not be observed safely.")
                : size == 1
                        ? violation(
                                c,
                                "Multiple registered application tasks share an observed one-thread scheduler; review overlap requirements and fixed-delay semantics.")
                        : pass();
    }
}

final class UnboundedAsyncQueueRule extends AbstractSpringRule {
    UnboundedAsyncQueueRule() {
        super(
                "PERF-006",
                "Review an unbounded default async queue",
                SpringCategory.PERFORMANCE,
                "LOW",
                "The positively selected default @Async executor has an observed effectively unbounded queue, including explicit Integer.MAX_VALUE capacity, which can also leave a finite maxPoolSize above corePoolSize unreachable.",
                "Review bounded queueing, rejection/backpressure and downstream admission control. Virtual threads are not admission control.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.asyncEnabled()) return skipped("Async annotation processing is not present.");
        if (c.observations().yes(ASYNC_QUALIFIED_ONLY))
            return skipped("All observed @Async declarations specify an explicit executor qualifier.");
        if (c.observations().yes(ASYNC_NON_POOL))
            return skipped(
                    "The observed default @Async executor is SimpleAsyncTaskExecutor, which does not use a task queue.");
        Integer capacity = c.observations().get(ASYNC_QUEUE_CAPACITY, Integer.class);
        c.applies(capacity != null);
        if (capacity == null) return unknown(c);
        if (capacity != Integer.MAX_VALUE) return pass();
        Integer unreachableMax = c.observations().get(ASYNC_UNREACHABLE_MAX_POOL_SIZE, Integer.class);
        return violation(
                c,
                unreachableMax != null
                        ? "The observed default @Async executor queue is effectively unbounded and maxPoolSize ("
                                + unreachableMax
                                + ") exceeds corePoolSize, so the pool never expands beyond corePoolSize."
                        : "The observed default @Async executor queue is effectively unbounded; backlog can increase heap use under sustained load.");
    }
}

final class VirtualThreadsBeforeJep491Rule extends AbstractSpringRule {
    VirtualThreadsBeforeJep491Rule() {
        super(
                "PERF-007",
                "Review virtual threads on a JDK before 24",
                SpringCategory.PERFORMANCE,
                "INFO",
                "Virtual threads are enabled for applicable MVC or Boot task execution on JDK 21-23. Before JEP 491 (JDK 24), blocking inside synchronized pins the carrier thread and the scheduler does not compensate, so heavy pinned blocking can starve carriers. This is a runtime-version review prompt, not observed pinning.",
                "Prefer JDK 24 or later (25 is LTS) for virtual threads. Otherwise load-test with JFR jdk.VirtualThreadPinned events and review libraries that block inside synchronized; absent events under light load do not prove safety.",
                "https://openjdk.org/jeps/491");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.virtualThreadsSupported()) return skipped("Virtual threads require Java 21+.");
        if (!c.dispatcherServletPresent() && !c.bootApplicationTaskExecutorPresent())
            return skipped("No applicable MVC or Boot task-execution evidence; reactive HTTP alone is inapplicable.");
        c.applies(true);
        if (!c.isVirtualThreadsEnabled()) return pass();
        Integer version = c.observations().get(JAVA_FEATURE_VERSION, Integer.class);
        if (version == null) return unknown(c, "The running Java feature version was not observed.");
        return version < 24
                ? violation(
                        c,
                        "Virtual threads are enabled on JDK " + version
                                + ", before JEP 491 removed synchronized pinning; review pinned blocking under load.")
                : pass();
    }
}

final class VirtualThreadsExecutorBackoffRule extends AbstractSpringRule {
    VirtualThreadsExecutorBackoffRule() {
        super(
                "PERF-008",
                "Review applicationTaskExecutor back-off when virtual threads are enabled",
                SpringCategory.PERFORMANCE,
                "MEDIUM",
                "With spring.threads.virtual.enabled=true on Java 21+, Spring Boot's TaskExecutorConfigurations backs off from creating the virtual-thread applicationTaskExecutor whenever any Executor bean is present unless spring.task.execution.mode=force is set.",
                "Set spring.task.execution.mode=force so Boot still registers its virtual-thread applicationTaskExecutor alongside custom or framework Executor beans, or define an explicit applicationTaskExecutor bean if custom routing is intentional.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.virtualThreadsSupported()) return skipped("Virtual threads require Java 21+.");
        if (!c.taskExecutionPropertiesPresent())
            return skipped("Boot task execution auto-configuration (TaskExecutionProperties) is not present.");
        c.applies(true);
        if (!c.isVirtualThreadsEnabled()) return pass();
        String mode = c.firstProperty("spring.task.execution.mode");
        if (mode != null) {
            String normalized = mode.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
            if (!Set.of("auto", "force").contains(normalized)) throw new IllegalArgumentException();
            if ("force".equals(normalized)) return pass();
        }
        if (c.bootApplicationTaskExecutorPresent()
                || SpringModel.hasName(c.executors(), "applicationTaskExecutor")
                || SpringModel.hasName(c.taskExecutors(), "applicationTaskExecutor")) {
            return pass();
        }
        if (c.observations().yes(BEAN_INDEX_INCOMPLETE)
                || !c.observations().incomplete().isEmpty()) {
            return unknown(c);
        }
        if (c.executors().isEmpty()) {
            return pass();
        }
        return violation(
                c,
                "spring.threads.virtual.enabled=true is set, but Boot's applicationTaskExecutor backed off because Executor bean(s) are present ("
                        + names(c.executors())
                        + "); set spring.task.execution.mode=force if Boot's virtual-thread applicationTaskExecutor is still needed.");
    }
}

final class IgnoredVirtualThreadPoolPropertiesRule extends AbstractSpringRule {
    IgnoredVirtualThreadPoolPropertiesRule() {
        super(
                "PERF-009",
                "Review task pool properties ignored under virtual threads",
                SpringCategory.PERFORMANCE,
                "LOW",
                "Configured spring.task.execution.pool.* or spring.task.scheduling.pool.size properties have no effect when Spring Boot's virtual-thread SimpleAsyncTaskExecutor or SimpleAsyncTaskScheduler is active.",
                "Remove unused pool sizing properties under virtual threads, or use spring.task.execution.simple.concurrency-limit and spring.task.scheduling.simple.concurrency-limit when bounded concurrency is needed.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.virtualThreadsSupported()) return skipped("Virtual threads require Java 21+.");
        boolean virtualExecutor = c.observations().yes(BOOT_VIRTUAL_TASK_EXECUTOR);
        boolean virtualScheduler = c.observations().yes(BOOT_VIRTUAL_TASK_SCHEDULER);
        if (!c.isVirtualThreadsEnabled()) {
            c.applies(virtualExecutor || virtualScheduler || c.bootApplicationTaskExecutorPresent());
            return pass();
        }
        if (!c.applies(virtualExecutor || virtualScheduler))
            return skipped("No Boot virtual-thread SimpleAsyncTaskExecutor or SimpleAsyncTaskScheduler was observed.");
        List<String> details = new ArrayList<>();
        boolean hasApplicationPool = c.pooledTaskExecutors().stream().anyMatch(pool -> !pool.frameworkOwned());
        if (virtualExecutor && !hasApplicationPool) {
            for (String key : List.of(
                    "spring.task.execution.pool.core-size",
                    "spring.task.execution.pool.max-size",
                    "spring.task.execution.pool.queue-capacity",
                    "spring.task.execution.pool.keep-alive",
                    "spring.task.execution.pool.allow-core-thread-timeout",
                    "spring.task.execution.pool.shutdown.accept-tasks-after-context-close")) {
                if (c.hasProperty(key)) {
                    details.add(
                            key
                                    + " is configured but ignored by Boot's virtual-thread SimpleAsyncTaskExecutor; use spring.task.execution.simple.concurrency-limit to bound concurrency.");
                }
            }
        }
        if (virtualScheduler && c.hasProperty("spring.task.scheduling.pool.size")) {
            details.add(
                    "spring.task.scheduling.pool.size is configured but ignored by Boot's virtual-thread SimpleAsyncTaskScheduler; use spring.task.scheduling.simple.concurrency-limit to bound concurrency.");
        }
        return violation(c, details);
    }
}

final class IncompleteTaskShutdownTerminationRule extends AbstractSpringRule {
    IncompleteTaskShutdownTerminationRule() {
        super(
                "PERF-011",
                "Review incomplete task executor or scheduler shutdown termination settings",
                SpringCategory.PERFORMANCE,
                "MEDIUM",
                "Configured spring.task.execution.shutdown or spring.task.scheduling.shutdown settings enable await-termination without a positive await-termination-period (or set await-termination-period without await-termination=true under virtual threads), so shutdown does not wait for in-flight tasks.",
                "Configure both await-termination=true and a positive await-termination-period together on spring.task.execution.shutdown and spring.task.scheduling.shutdown when graceful task drain is required.",
                "features/task-execution-and-scheduling.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        List<String> details = new ArrayList<>();
        for (String scope : List.of("execution", "scheduling")) {
            String prefix = "spring.task." + scope + ".shutdown.";
            Boolean await = c.bind(prefix + "await-termination", Boolean.class);
            Duration period = c.firstDurationProperty(prefix + "await-termination-period");
            c.applies(c.taskExecutionPropertiesPresent()
                    || c.bootApplicationTaskExecutorPresent()
                    || c.schedulingEnabled()
                    || await != null
                    || period != null);
            if (Boolean.TRUE.equals(await) && (period == null || period.isZero() || period.isNegative())) {
                details.add(prefix
                        + "await-termination=true is configured without a positive "
                        + prefix
                        + "await-termination-period, so shutdown does not wait for active tasks to complete.");
            } else if (period != null && period.isNegative()) {
                details.add(prefix
                        + "await-termination-period is negative; configure a positive duration with "
                        + prefix
                        + "await-termination=true.");
            } else if (c.virtualThreadsSupported()
                    && c.isVirtualThreadsEnabled()
                    && !Boolean.TRUE.equals(await)
                    && period != null
                    && !period.isZero()) {
                details.add(prefix
                        + "await-termination-period is configured without "
                        + prefix
                        + "await-termination=true, which has no effect when virtual threads are enabled.");
            }
        }
        return violation(c, details);
    }
}

final class HikariVirtualThreadsVersionRule extends AbstractSpringRule {
    HikariVirtualThreadsVersionRule() {
        super(
                "PERF-012",
                "Upgrade HikariCP before 7.1.0 when virtual threads are enabled",
                SpringCategory.PERFORMANCE,
                "MEDIUM",
                "HikariCP versions before 7.1.0 call Thread.yield() inside ConcurrentBag under pool contention, which can saturate virtual-thread carrier threads when spring.threads.virtual.enabled=true (HikariCP#2398).",
                "Upgrade to HikariCP 7.1.0 or later (managed by Spring Boot 4.2.0+), where ConcurrentBag avoids carrier-thread spin contention under virtual threads.",
                "https://github.com/brettwooldridge/HikariCP/issues/2398");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.virtualThreadsSupported()) return skipped("Virtual threads require Java 21+.");
        Boolean hikari = c.observations().get(HIKARI_DATASOURCE, Boolean.class);
        if (Boolean.FALSE.equals(hikari)
                || (hikari == null
                        && c.dataSources().isEmpty()
                        && c.observations().inventoryAvailable()
                        && c.observations().incomplete().isEmpty())) {
            return skipped("No HikariDataSource bean was observed.");
        }
        if (!c.isVirtualThreadsEnabled()) {
            if (Boolean.TRUE.equals(hikari)) {
                c.applies(true);
                return pass();
            }
            return skipped("Virtual threads are not enabled.");
        }
        if (!Boolean.TRUE.equals(hikari)) {
            return unknown(c, "DataSource provider metadata is unavailable; HikariCP usage could not be verified.");
        }
        c.applies(true);
        String rawVersion = c.observations().get(HIKARI_VERSION, String.class);
        int[] parsed = parseMajorMinor(rawVersion);
        if (parsed == null) {
            return unknown(
                    c,
                    "HikariCP implementation version metadata is unavailable; carrier-thread contention check was skipped.");
        }
        if (parsed[0] < 7 || (parsed[0] == 7 && parsed[1] < 1)) {
            return violation(
                    c,
                    "HikariCP " + SpringRuleSupport.detail(rawVersion)
                            + " is active with virtual threads enabled; versions before 7.1.0 use Thread.yield() in ConcurrentBag and can saturate carrier threads under contention (HikariCP#2398). Upgrade to 7.1.0+.");
        }
        return pass();
    }

    private static int[] parseMajorMinor(String version) {
        if (version == null) {
            return null;
        }
        String trimmed = version.trim();
        int dot = trimmed.indexOf('.');
        if (dot <= 0 || dot + 1 >= trimmed.length()) {
            return null;
        }
        int minorEnd = dot + 1;
        while (minorEnd < trimmed.length() && Character.isDigit(trimmed.charAt(minorEnd))) {
            minorEnd++;
        }
        if (minorEnd == dot + 1) {
            return null;
        }
        try {
            int major = Integer.parseInt(trimmed.substring(0, dot));
            int minor = Integer.parseInt(trimmed.substring(dot + 1, minorEnd));
            return major >= 0 && minor >= 0 ? new int[] {major, minor} : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}

final class InMemoryCacheManagerRule extends AbstractSpringRule {
    InMemoryCacheManagerRule() {
        super(
                "CACHE-001",
                "Review concurrent-map cache capacity",
                SpringCategory.PERFORMANCE,
                "INFO",
                "An exact ConcurrentMapCacheManager has no built-in capacity or expiry policy. NoOp stores nothing; bounded in-process providers such as Caffeine are valid.",
                "Review cache growth and expiry requirements. A distributed provider is not universally required.",
                "io/caching.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.cachingEnabled()) return skipped("Caching annotation infrastructure is absent.");
        var details = c.targets(c.cacheManagers()).stream()
                .filter(m -> "org.springframework.cache.concurrent.ConcurrentMapCacheManager".equals(m.className()))
                .limit(50)
                .map(m -> "ConcurrentMapCacheManager has no built-in capacity/expiry policy: "
                        + SpringRuleSupport.detail(m.name()))
                .toList();
        boolean missing = c.cacheManagers().isEmpty()
                || c.cacheManagers().stream()
                        .anyMatch(m -> m.className() == null
                                || !Set.of(
                                                "org.springframework.cache.concurrent.ConcurrentMapCacheManager",
                                                "org.springframework.cache.support.NoOpCacheManager",
                                                "org.springframework.cache.caffeine.CaffeineCacheManager")
                                        .contains(m.className()));
        String reason =
                "Cache manager provider metadata is unavailable or custom; only native managers and BootUI's own activity decorator can be classified.";
        if (missing) {
            if (details.isEmpty()) return unknown(c, reason);
            c.observations().evaluation().unknown(reason);
        }
        return details.isEmpty() ? pass() : violation(c, details);
    }
}

final class ResponseCompressionDisabledRule extends AbstractSpringRule {
    ResponseCompressionDisabledRule() {
        super(
                "WEB-001",
                "Consider origin response compression",
                SpringCategory.WEB,
                "INFO",
                "Compression is not configured for an attributable Boot origin server; this does not establish whether client responses are compressed at the edge.",
                "If no proxy/CDN already compresses, measure compressible response sizes and CPU cost before evaluating origin compression.",
                "web/servlet.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        Boolean configured = c.bind("server.compression.enabled", Boolean.class);
        c.applies(configured != null);
        SpringRuleResultDto result = configured != null
                ? pass()
                : c.applies(c.observations().yes(BOOT_WEB_SERVER))
                        ? violation(
                                c,
                                "Boot origin compression is not configured. If the edge does not compress, evaluate response sizes, bandwidth and CPU cost.")
                        : unknown(c);
        return webLink(c, result);
    }
}

final class GracefulShutdownDisabledRule extends AbstractSpringRule {
    GracefulShutdownDisabledRule() {
        super(
                "WEB-002",
                "Review immediate or zero-grace shutdown",
                SpringCategory.WEB,
                "MEDIUM",
                "Explicit immediate shutdown or exactly zero phase timeout can prevent graceful request completion on an applicable embedded web runtime. Boot 4 defaults to graceful.",
                "Review lifecycle requirements and allow positive shutdown time where graceful completion is required; no dropped request was observed.",
                "web/graceful-shutdown.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.applies(c.observations().yes(BOOT_WEB_SERVER))) return unknown(c);
        String shutdown = c.firstProperty("server.shutdown");
        if (shutdown != null && !Set.of("immediate", "graceful").contains(shutdown.toLowerCase(java.util.Locale.ROOT)))
            throw new IllegalArgumentException();
        Duration timeout = c.firstDurationProperty("spring.lifecycle.timeout-per-shutdown-phase");
        if (timeout != null && timeout.isNegative()) throw new IllegalArgumentException();
        return "immediate".equalsIgnoreCase(shutdown) || timeout != null && timeout.isZero()
                ? violation(
                        c,
                        "Immediate shutdown or exactly zero phase grace is configured; in-flight work may not have time to finish.")
                : pass();
    }
}

final class ErrorDetailsExposedRule extends AbstractSpringRule {
    ErrorDetailsExposedRule() {
        super(
                "WEB-004",
                "Review configured fallback error details",
                SpringCategory.WEB,
                "MEDIUM",
                "Application-configured Boot fallback error settings permit exception details. Custom handling can differ. DevTools' development-only defaults are not the application's configuration and are ignored. on-param is caller-controlled, not confidentiality protection.",
                "Use never/false where details must remain private. Review custom handling separately; do not use on-param as access control.",
                "web/servlet.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.applies(c.observations().yes(BOOT_ERROR_HANDLING))) return webLink(c, unknown(c));
        List<String> details = new ArrayList<>();
        if (Boolean.TRUE.equals(c.hostBind("spring.web.error.include-exception", Boolean.class)))
            details.add("Boot fallback error configuration includes exception types; custom responses may differ.");
        for (String key : List.of("include-stacktrace", "include-message", "include-binding-errors")) {
            String value = c.firstHostProperty("spring.web.error." + key);
            if (value == null || value.isEmpty()) continue;
            // Boot's lenient enum binding ignores case and separators (on-param, ON_PARAM, onparam).
            String normalized = value.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
            if (!Set.of("never", "always", "onparam").contains(normalized)) throw new IllegalArgumentException();
            if (!normalized.equals("never"))
                details.add("spring.web.error." + key
                        + " allows fallback error details; on-param is not an access-control boundary.");
        }
        return webLink(c, violation(c, details));
    }
}

final class HttpClientTimeoutsUnsetRule extends AbstractSpringRule {
    HttpClientTimeoutsUnsetRule() {
        super(
                "WEB-005",
                "Review Boot HTTP client timeout policy",
                SpringCategory.WEB,
                "INFO",
                "Attributable Boot builder defaults or named service-group configuration lacks a complete timeout policy. Programmatic per-client values and transport defaults are not established.",
                "Review effective per-client deadlines and overrides. One complete group does not establish settings for other groups or arbitrary client beans.",
                "io/rest-client.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.applies(
                c.observations().yes(HTTP_CLIENT_DEFAULTS) || c.observations().yes(HTTP_SERVICE_GROUPS))) {
            if (c.observations().yes(HTTP_CLIENTS_ABSENT)
                    && c.observations().inventoryAvailable()
                    && c.observations().incomplete().isEmpty()
                    && !c.restClientBeanPresent()
                    && !c.webClientBeanPresent()
                    && c.restTemplates().isEmpty()) {
                return skipped("No managed HTTP-client, builder, or service-group configuration was observed.");
            }
            return unknown(c);
        }
        Duration connect = c.bind("spring.http.clients.connect-timeout", Duration.class);
        Duration read = c.bind("spring.http.clients.read-timeout", Duration.class);
        Map<String, Map<String, Object>> groups = c.bind(
                "spring.http.serviceclient",
                Bindable.of(org.springframework.core.ResolvableType.forType(
                        new org.springframework.core.ParameterizedTypeReference<
                                Map<String, Map<String, Object>>>() {})));
        List<String> details = new ArrayList<>();
        if (c.observations().yes(HTTP_CLIENT_DEFAULTS) && (connect == null || read == null))
            details.add(
                    "Boot global builder defaults lack a complete connect/read timeout policy; effective per-client deadlines are not established.");
        if (c.observations().yes(HTTP_SERVICE_GROUPS) && groups != null) {
            if (groups.size() > 100) throw new IllegalArgumentException();
            for (var group : groups.entrySet()) {
                if (group.getKey().length() > 256 || group.getValue().size() > 100)
                    throw new IllegalArgumentException();
                String prefix = "spring.http.serviceclient.[" + group.getKey() + "].";
                Duration groupConnect = c.bind(prefix + "connect-timeout", Duration.class);
                Duration groupRead = c.bind(prefix + "read-timeout", Duration.class);
                if ((groupConnect == null && connect == null) || (groupRead == null && read == null))
                    details.add(
                            "A named Boot service group lacks a complete connect/read timeout policy; review its effective per-client deadlines.");
            }
        }
        return violation(c, details);
    }
}

final class RedundantTomcatThreadsRule extends AbstractSpringRule {
    RedundantTomcatThreadsRule() {
        super(
                "WEB-007",
                "Review a Tomcat cap with a virtual executor",
                SpringCategory.WEB,
                "LOW",
                "Requires observed Boot-managed Tomcat virtual executor customization, Java virtual-thread support and an explicit thread cap. Factory type plus a property is insufficient.",
                "When the observed virtual executor handles requests, review the redundant thread cap and enforce admission control independently.",
                "web/servlet.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.applies(c.virtualThreadsSupported() && c.tomcatWebServerPresent()))
            return skipped("Applicable Java/Tomcat support is absent.");
        Integer cap = c.firstIntegerProperty("server.tomcat.threads.max");
        if (cap == null) return pass();
        return c.observations().yes(TOMCAT_VIRTUAL_EXECUTOR)
                ? violation(
                        c,
                        "A Boot-managed Tomcat virtual executor is observed alongside an explicit thread cap; review the cap's applicability.")
                : unknown(c);
    }
}

final class UnlimitedMultipartRequestRule extends AbstractSpringRule {
    UnlimitedMultipartRequestRule() {
        super(
                "WEB-008",
                "Review an unlimited multipart request size",
                SpringCategory.WEB,
                "LOW",
                "The multipart configuration on Boot's DispatcherServlet registration has no total request-size limit (negative max-request-size). Boot defaults to 10MB, so this requires explicit configuration. Parts above the in-memory threshold are written to disk; proxy and container limits are not observed, and Tomcat's form-post limit does not bound file parts. A finite total limit with an unlimited per-file size is still bounded and passes.",
                "Configure a workload-appropriate spring.servlet.multipart.max-request-size (and max-file-size), and enforce request-body limits at the edge too. No universal size is prescribed.",
                "https://docs.spring.io/spring-boot/how-to/spring-mvc.html#howto.spring-mvc.multipart-file-uploads");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (c.reactive()) return skipped("Servlet multipart configuration does not apply to WebFlux.");
        if (c.observations().yes(MULTIPART_DISABLED)) {
            c.applies(true);
            return pass();
        }
        Long request = c.observations().get(MULTIPART_MAX_REQUEST_SIZE, Long.class);
        if (!c.applies(request != null))
            return unknown(
                    c, "Boot's DispatcherServlet registration or its multipart configuration could not be observed.");
        if (request >= 0) return pass();
        Long file = c.observations().get(MULTIPART_MAX_FILE_SIZE, Long.class);
        return violation(
                c,
                "Multipart requests have no total size limit"
                        + (file != null && file < 0 ? " and no per-file limit" : "")
                        + "; uploads are bounded only by unobserved proxy/container limits and disk space.");
    }
}

final class OpenSessionInViewEnabledRule extends AbstractSpringRule {
    OpenSessionInViewEnabledRule() {
        super(
                "JPA-001",
                "Review servlet Open Session in View",
                SpringCategory.PERSISTENCE,
                "MEDIUM",
                "Observed servlet OSIV registration extends a persistence context across request handling. This does not prove a held JDBC connection or N+1 queries.",
                "Review explicit fetching through joins, entity graphs or DTOs. For Boot registration consider spring.jpa.open-in-view=false; custom registrations need separate changes.",
                "data/sql.html#data.sql.jpa-and-spring-data.open-entity-manager-in-view");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (c.reactive()) return skipped("Servlet Open Session in View does not apply to WebFlux.");
        var observation = c.observations().get(OSIV, SpringObservations.OsivObservation.class);
        String evidence = observation == null ? null : observation.registration();
        if (evidence == null
                && !c.entityManagerFactoryPresent()
                && (observation == null || observation.complete())
                && c.observations().inventoryAvailable()
                && c.observations().incomplete().isEmpty()) {
            return skipped("No JPA infrastructure or servlet OSIV registration was observed.");
        }
        c.applies(evidence != null || c.entityManagerFactoryPresent());
        String reason =
                "Servlet OSIV registration coverage is incomplete: handler mappings or filter registrations are unavailable or custom; configuration alone does not prove absence.";
        if (observation == null || !observation.complete()) {
            if (evidence == null) return unknown(c, reason);
            c.observations().evaluation().unknown(reason);
        }
        return evidence == null
                ? pass()
                : violation(
                        c,
                        "Observed " + evidence
                                + "; review persistence-context boundaries and explicit fetching, not inferred connection lifetime.");
    }
}

final class InMemoryDatasourceInProductionRule extends AbstractSpringRule {
    InMemoryDatasourceInProductionRule() {
        super(
                "DATA-001",
                "Review in-memory JDBC with production-like profiles",
                SpringCategory.PERSISTENCE,
                "MEDIUM",
                "An observed supported DataSource URL identifies memory storage with a production-like effective profile name. Profile naming is a heuristic, not proof of deployment.",
                "Review durability requirements and effective connection configuration. URLs and credentials are never displayed.",
                "data/sql.html#data.sql.datasource.embedded");
    }

    @Override
    @SuppressWarnings("unchecked")
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.isProductionProfileActive())
            return skipped("No production-like effective profile name; deployment purpose is not inferred.");
        List<String> details = c.observations().get(JDBC_IN_MEMORY_DETAILS, List.class);
        String kind = c.observations().get(JDBC_KIND, String.class);
        boolean incomplete = c.observations().yes(JDBC_INCOMPLETE);
        c.applies(kind != null || (details != null && !details.isEmpty()));
        if (details != null && !details.isEmpty()) {
            if (incomplete) {
                c.observations()
                        .evaluation()
                        .unknown("Required non-eager metadata is unavailable or custom; observation is unknown.");
            }
            return violation(c, details);
        }
        if (kind == null || incomplete) return unknown(c);
        return kind.endsWith(" memory")
                ? violation(
                        c,
                        "Observed supported JDBC memory storage with a production-like effective profile name (naming heuristic); review durability. URL omitted.")
                : pass();
    }
}

final class InMemoryR2dbcInProductionRule extends AbstractSpringRule {
    InMemoryR2dbcInProductionRule() {
        super(
                "DATA-002",
                "Review in-memory R2DBC with production-like profiles",
                SpringCategory.PERSISTENCE,
                "MEDIUM",
                "Supported, attributable Boot R2DBC memory configuration accompanies production-like effective profile names. Custom connection details and inactive properties are not runtime evidence.",
                "Review durability and effective provider configuration; URLs and credentials are omitted.",
                "data/sql.html#data.sql.r2dbc.embedded");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.isProductionProfileActive())
            return skipped("No production-like effective profile name; deployment purpose is not inferred.");
        String kind = c.observations().get(R2DBC_KIND, String.class);
        if (!c.applies(kind != null)) return unknown(c);
        return kind.equals("H2 memory")
                ? violation(
                        c,
                        "Supported Boot R2DBC configuration requests H2 memory storage with a production-like effective profile name (naming heuristic). URL omitted.")
                : pass();
    }
}

final class ActuatorExposeAllRule extends AbstractSpringRule {
    ActuatorExposeAllRule() {
        super(
                "MGMT-001",
                "Review host wildcard Actuator exposure",
                SpringCategory.MANAGEMENT,
                "MEDIUM",
                "Host wildcard exposure includes applicable endpoints allowed by access policy. Exclusions and access suppression apply; BootUI contributions are ignored.",
                "Prefer an intentional endpoint allowlist. Port equality and profile names do not establish public reachability or authorization.",
                "actuator/endpoints.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (c.applicationSecurityChainPresent()) return skipped(ActuatorExposure.DEFERRED_TO_SECURITY_ADVISOR);
        if (!c.applies(ActuatorExposure.applicable(c))) return unknown(c);
        return ActuatorExposure.exposesAll(c) && ActuatorExposure.anyAccessible(c)
                ? violation(
                        c,
                        "Host wildcard web exposure permits applicable Actuator endpoints after exclusions/access policy; network reachability and authorization are not established.")
                : pass();
    }
}

final class SensitiveActuatorEndpointsExposedRule extends AbstractSpringRule {
    SensitiveActuatorEndpointsExposedRule() {
        super(
                "MGMT-002",
                "Review explicitly exposed sensitive Actuator endpoints",
                SpringCategory.MANAGEMENT,
                "MEDIUM",
                "Explicit host exposure and access settings allow known sensitive endpoint reads. Optional absent endpoints are not inferred.",
                "Review exposure and authorization separately. Diagnostic details are available only to callers allowed to access the endpoint.",
                "actuator/endpoints.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (c.applicationSecurityChainPresent()) return skipped(ActuatorExposure.DEFERRED_TO_SECURITY_ADVISOR);
        if (!c.applies(ActuatorExposure.applicable(c))) return unknown(c);
        if (ActuatorExposure.exposesAll(c)) return pass();
        List<String> details = new ArrayList<>();
        for (String id : ActuatorExposure.SENSITIVE_READ_ENDPOINTS)
            if (ActuatorExposure.includeTokens(c).contains(id) && ActuatorExposure.isReadable(c, id))
                details.add("Known endpoint '" + id
                        + "' is explicitly web-exposed with read access; caller authorization is not assessed.");
        details.sort(String::compareTo);
        return violation(c, details);
    }
}

final class ActuatorShowValuesAlwaysRule extends AbstractSpringRule {
    ActuatorShowValuesAlwaysRule() {
        super(
                "MGMT-003",
                "Review Actuator values and health details",
                SpringCategory.MANAGEMENT,
                "MEDIUM",
                "Host show-values=always may disclose raw configuration values to callers allowed to access the endpoint. Health details describe probes, not raw config values.",
                "Use when-authorized where appropriate and separately secure endpoint access. BootUI-contributed defaults are ignored.",
                "actuator/endpoints.html#actuator.endpoints.sanitization");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.applies(ActuatorExposure.applicable(c))) return unknown(c);
        List<String> details = new ArrayList<>();
        for (var entry : List.of(
                Map.entry("env", "management.endpoint.env.show-values"),
                Map.entry("configprops", "management.endpoint.configprops.show-values"),
                Map.entry("health", "management.endpoint.health.show-details"),
                Map.entry("health", "management.endpoint.health.show-components"))) {
            String id = entry.getKey();
            if (c.applicationSecurityChainPresent() && !id.equals("health")) continue;
            String key = entry.getValue();
            String value = c.firstHostProperty(key);
            if (value == null) continue;
            String normalized = value.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
            if (!Set.of("never", "always", "whenauthorized").contains(normalized)) throw new IllegalArgumentException();
            if (normalized.equals("always") && ActuatorExposure.isReadable(c, id))
                details.add(key + "=always permits " + (id.equals("health") ? "probe details" : "configuration values")
                        + " for callers allowed to access this endpoint.");
        }
        return violation(c, details);
    }
}

final class DangerousActuatorEndpointsAccessibleRule extends AbstractSpringRule {
    DangerousActuatorEndpointsAccessibleRule() {
        super(
                "MGMT-004",
                "Review granted heapdump or shutdown web access",
                SpringCategory.MANAGEMENT,
                "HIGH",
                "Boot 4.1.1 heapdump and shutdown both default to access=none. A finding requires known endpoint evidence, exposure and effective read/write permission.",
                "Keep dangerous endpoints inaccessible unless explicitly needed and protect authorized access. No network reachability is inferred.",
                "actuator/endpoints.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (c.applicationSecurityChainPresent()) return skipped(ActuatorExposure.DEFERRED_TO_SECURITY_ADVISOR);
        if (!c.applies(ActuatorExposure.applicable(c))) return unknown(c);
        List<String> details = new ArrayList<>();
        if (ActuatorExposure.shutdownAccessible(c))
            details.add(
                    "Known shutdown endpoint has web exposure and effective write permission; authorized operation can stop the application.");
        if (ActuatorExposure.heapdumpAccessible(c))
            details.add(
                    "Known heapdump endpoint has web exposure and effective read permission; heap dumps can contain secrets.");
        return violation(c, details);
    }
}

final class UnlimitedCodecAggregationRule extends AbstractSpringRule {
    UnlimitedCodecAggregationRule() {
        super(
                "REACTIVE-003",
                "Review explicitly unlimited codec aggregation",
                SpringCategory.REACTIVE,
                "LOW",
                "Observed Boot codec configuration explicitly requests unlimited (-1) aggregation on WebFlux. Unset and positive limits are not violations.",
                "Review bounded aggregation for expected payloads. No universal byte threshold is prescribed; codec aggregation is not a universal body/upload size limit.",
                "web/reactive.html");
    }

    @Override
    SpringRuleResultDto evaluateRule(SpringContext c) {
        if (!c.reactive()) return skipped("This is not a WebFlux application.");
        // Validate the current namespace without confusing it with the startup-bound observation.
        c.bind("spring.http.codecs.max-in-memory-size", org.springframework.util.unit.DataSize.class);
        if (!c.applies(c.observations().yes(BOOT_CODEC_CONFIGURATION))) return unknown(c);
        Long limit = c.observations().get(CODEC_LIMIT, Long.class);
        return limit != null && limit == -1
                ? violation(
                        c,
                        "Observed Boot codec metadata requests explicitly unlimited aggregation (-1); review bounded aggregation, not a universal HTTP body/upload limit.")
                : pass();
    }
}
