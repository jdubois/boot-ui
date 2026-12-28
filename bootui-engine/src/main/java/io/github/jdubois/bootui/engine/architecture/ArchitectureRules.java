package io.github.jdubois.bootui.engine.architecture;

import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.conditions.ArchConditions.beAnnotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static io.github.jdubois.bootui.engine.architecture.ArchitectureRuleSupport.observed;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.AccessTarget.MethodCallTarget;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaEnumConstant;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMember;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.domain.properties.CanBeAnnotated;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.EvaluationResult;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.lang.conditions.ArchConditions;
import com.tngtech.archunit.library.GeneralCodingRules;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassReader;
import io.github.jdubois.bootui.core.dto.ArchitectureRuleResultDto;
import io.github.jdubois.bootui.engine.archunit.ArchUnitBytecodeImports;
import io.github.jdubois.bootui.engine.archunit.KotlinBytecode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;

/**
 * Base class for curated architecture rules backed by a single ArchUnit {@link ArchRule}.
 *
 * <p>Subclasses build the rule for the current context; any failure to build or evaluate it is
 * captured and reported as an {@code ERROR} outcome so one broken rule never aborts the scan.</p>
 */
abstract class AbstractArchitectureRule implements ArchitectureRule {

    private final ArchitectureRuleDefinition definition;

    AbstractArchitectureRule(ArchitectureRuleDefinition definition) {
        this.definition = definition;
    }

    @Override
    public final ArchitectureRuleDefinition definition() {
        return definition;
    }

    /**
     * Builds the ArchUnit rule for this evaluation, or returns {@code null} to skip the rule.
     */
    abstract ArchRule rule(ArchitectureContext context);

    @Override
    public ArchitectureRuleResultDto evaluate(ArchitectureContext context) {
        ArchitectureRuleDefinition effective = definition;
        try {
            if (context != null) {
                context.evidence().reset();
                if (context.platform() == ArchitecturePlatform.STANDALONE) {
                    var standalone = definition.standalone();
                    if (standalone.isEmpty()) {
                        context.evidence().complete(false);
                        return ArchitectureRuleSupport.skipped(definition, "Rule is not applicable to plain Java.");
                    }
                    effective = standalone.get();
                }
                context = context.forCategory(definition.category());
            }
            ArchRule rule = rule(context);
            if (rule == null) {
                if (context != null) context.evidence().complete(false);
                return ArchitectureRuleSupport.skipped(effective, "Rule is not applicable to the imported classes.");
            }
            return ArchitectureRuleSupport.evaluate(effective, rule, context);
            // Catch LinkageError as well as RuntimeException so one rule that trips over an unresolvable class
            // reports an ERROR result instead of aborting the whole scan; VirtualMachineError still propagates.
        } catch (RuntimeException | LinkageError ex) {
            return ArchitectureRuleSupport.error(
                    effective, "Rule could not be evaluated (" + ex.getClass().getSimpleName() + ").");
        }
    }
}

/**
 * Spring stereotype annotation type names, matched by name so the rules work even when the
 * annotation classes themselves are not on the BootUI classpath.
 */
final class SpringStereotypes {

    static final String CONTROLLER = "org.springframework.stereotype.Controller";
    static final String REST_CONTROLLER = "org.springframework.web.bind.annotation.RestController";
    static final String REPOSITORY = "org.springframework.stereotype.Repository";
    static final String COMPONENT = "org.springframework.stereotype.Component";
    static final String SERVICE = "org.springframework.stereotype.Service";
    static final String CONFIGURATION = "org.springframework.context.annotation.Configuration";
    static final String AUTOWIRED = "org.springframework.beans.factory.annotation.Autowired";
    static final String VALUE = "org.springframework.beans.factory.annotation.Value";

    static final String TRANSACTIONAL = "org.springframework.transaction.annotation.Transactional";
    static final String JAKARTA_TRANSACTIONAL = "jakarta.transaction.Transactional";
    static final String JAVAX_TRANSACTIONAL = "javax.transaction.Transactional";
    static final String ASYNC = "org.springframework.scheduling.annotation.Async";
    static final String CACHEABLE = "org.springframework.cache.annotation.Cacheable";
    static final String CACHE_EVICT = "org.springframework.cache.annotation.CacheEvict";
    static final String CACHE_PUT = "org.springframework.cache.annotation.CachePut";
    static final String CACHING = "org.springframework.cache.annotation.Caching";
    static final String SCHEDULED = "org.springframework.scheduling.annotation.Scheduled";
    static final String EVENT_LISTENER = "org.springframework.context.event.EventListener";
    static final String TRANSACTIONAL_EVENT_LISTENER =
            "org.springframework.transaction.event.TransactionalEventListener";
    static final String APPLICATION_MODULE_LISTENER = "org.springframework.modulith.events.ApplicationModuleListener";
    // Spring Modulith 1.x carried the same annotation directly under org.springframework.modulith.
    static final String LEGACY_APPLICATION_MODULE_LISTENER = "org.springframework.modulith.ApplicationModuleListener";
    static final String CONFIGURATION_PROPERTIES =
            "org.springframework.boot.context.properties.ConfigurationProperties";
    static final String BEAN = "org.springframework.context.annotation.Bean";
    static final String SPRING_BOOT_APPLICATION = "org.springframework.boot.autoconfigure.SpringBootApplication";
    static final String SPRING_BOOT_CONFIGURATION = "org.springframework.boot.SpringBootConfiguration";
    static final String AUTO_CONFIGURATION = "org.springframework.boot.autoconfigure.AutoConfiguration";
    static final String POST_CONSTRUCT = "jakarta.annotation.PostConstruct";
    static final String PRE_DESTROY = "jakarta.annotation.PreDestroy";
    static final String BEAN_FACTORY_POST_PROCESSOR =
            "org.springframework.beans.factory.config.BeanFactoryPostProcessor";
    static final String BEAN_POST_PROCESSOR = "org.springframework.beans.factory.config.BeanPostProcessor";

    // Spring Framework 7 core resilience annotations and Spring Retry: both are applied through an AOP proxy.
    static final String RETRYABLE = "org.springframework.resilience.annotation.Retryable";
    static final String CONCURRENCY_LIMIT = "org.springframework.resilience.annotation.ConcurrencyLimit";
    static final String SPRING_RETRY_RETRYABLE = "org.springframework.retry.annotation.Retryable";

    // Method security is enforced by AOP interceptors, so a call that skips the proxy skips the check.
    static final String PRE_AUTHORIZE = "org.springframework.security.access.prepost.PreAuthorize";
    static final String POST_AUTHORIZE = "org.springframework.security.access.prepost.PostAuthorize";
    static final String PRE_FILTER = "org.springframework.security.access.prepost.PreFilter";
    static final String POST_FILTER = "org.springframework.security.access.prepost.PostFilter";
    static final String SECURED = "org.springframework.security.access.annotation.Secured";
    static final String ROLES_ALLOWED = "jakarta.annotation.security.RolesAllowed";

    static final String JAKARTA_INJECT = "jakarta.inject.Inject";
    static final String JAVAX_INJECT = "javax.inject.Inject";
    static final String JAVAX_RESOURCE = "javax.annotation.Resource";
    static final String JAVAX_POST_CONSTRUCT = "javax.annotation.PostConstruct";
    static final String JAVAX_PRE_DESTROY = "javax.annotation.PreDestroy";

    static final DescribedPredicate<CanBeAnnotated> CONTROLLER_ANNOTATED = annotatedWith(CONTROLLER)
            .or(annotatedWith(REST_CONTROLLER))
            .as("annotated with @Controller or @RestController");

    static final DescribedPredicate<CanBeAnnotated> REPOSITORY_ANNOTATED =
            annotatedWith(REPOSITORY).as("annotated with @Repository");

    static final DescribedPredicate<CanBeAnnotated> SERVICE_ANNOTATED =
            annotatedWith(SERVICE).as("annotated with @Service");

    static final DescribedPredicate<CanBeAnnotated> SERVICE_OR_REPOSITORY_ANNOTATED =
            annotatedWith(SERVICE).or(annotatedWith(REPOSITORY)).as("annotated with @Service or @Repository");

    static final DescribedPredicate<CanBeAnnotated> CONFIGURATION_ANNOTATED =
            annotatedWith(CONFIGURATION).as("annotated with @Configuration");

    static final DescribedPredicate<CanBeAnnotated> TRANSACTIONAL_ANNOTATED = annotatedWith(TRANSACTIONAL)
            .or(annotatedWith(JAKARTA_TRANSACTIONAL))
            .as("annotated with @Transactional");

    static final DescribedPredicate<CanBeAnnotated> ASYNC_ANNOTATED =
            annotatedWith(ASYNC).as("annotated with @Async");

    static final DescribedPredicate<CanBeAnnotated> CACHE_OPERATION_ANNOTATED = annotatedWith(CACHEABLE)
            .or(annotatedWith(CACHE_EVICT))
            .or(annotatedWith(CACHE_PUT))
            .or(annotatedWith(CACHING))
            .as("annotated with a Spring cache operation");

    static final DescribedPredicate<CanBeAnnotated> CONFIGURATION_PROPERTIES_ANNOTATED =
            annotatedWith(CONFIGURATION_PROPERTIES).as("annotated with @ConfigurationProperties");

    static final DescribedPredicate<CanBeAnnotated> BEAN_ANNOTATED =
            annotatedWith(BEAN).as("annotated with @Bean");

    static final DescribedPredicate<CanBeAnnotated> LIFECYCLE_CALLBACK_ANNOTATED = annotatedWith(POST_CONSTRUCT)
            .or(annotatedWith(PRE_DESTROY))
            .as("annotated with @PostConstruct or @PreDestroy");

    static final DescribedPredicate<CanBeAnnotated> RESILIENCE_ANNOTATED = annotatedWith(RETRYABLE)
            .or(annotatedWith(CONCURRENCY_LIMIT))
            .or(annotatedWith(SPRING_RETRY_RETRYABLE))
            .as("annotated with @Retryable or @ConcurrencyLimit");

    static final DescribedPredicate<CanBeAnnotated> METHOD_SECURITY_ANNOTATED = annotatedWith(PRE_AUTHORIZE)
            .or(annotatedWith(POST_AUTHORIZE))
            .or(annotatedWith(PRE_FILTER))
            .or(annotatedWith(POST_FILTER))
            .or(annotatedWith(SECURED))
            .or(annotatedWith(ROLES_ALLOWED))
            .as("annotated with a method security annotation");

    // Method-level only: these mirror the interceptors Spring applies through a proxy. Class-level @Retryable,
    // @ConcurrencyLimit and method security are deliberately absent from CLASS_LEVEL_PROXY_ANNOTATED below.
    static final DescribedPredicate<CanBeAnnotated> PROXIED_METHOD_ANNOTATED = TRANSACTIONAL_ANNOTATED
            .or(annotatedWith(ASYNC))
            .or(CACHE_OPERATION_ANNOTATED)
            .or(RESILIENCE_ANNOTATED)
            .or(METHOD_SECURITY_ANNOTATED)
            .as("annotated with @Transactional, @Async, a Spring cache operation, @Retryable, @ConcurrencyLimit,"
                    + " or a method security annotation");

    // Class-level @Async / cache operations make every method proxied, so self-invocation always loses
    // the behaviour. Class-level @Transactional is deliberately excluded here: a self-call to another
    // method of the same class simply joins the existing class-level transaction, so flagging it is noise.
    // Class-level @ConcurrencyLimit is excluded because the outer call already holds the shared permit (a
    // proxied nested call could even deadlock at a limit of 1), and class-level @Retryable or method
    // security because the outer call is already retried or authorized under the same declaration.
    static final DescribedPredicate<CanBeAnnotated> CLASS_LEVEL_PROXY_ANNOTATED = annotatedWith(ASYNC)
            .or(CACHE_OPERATION_ANNOTATED)
            .as("a class annotated with @Async or a Spring cache operation");

    private SpringStereotypes() {}
}

/**
 * Recognizes classes a Spring or CDI container manages, so rules about injection and lifecycle annotations judge only
 * classes those containers actually process, never a class that another injector (Guice, Dagger) may own.
 */
final class ContainerBeans {

    private static final String SCOPE = "jakarta.inject.Scope";
    private static final String NORMAL_SCOPE = "jakarta.enterprise.context.NormalScope";
    private static final String STEREOTYPE = "jakarta.enterprise.inject.Stereotype";
    private static final String PRODUCES = "jakarta.enterprise.inject.Produces";

    // Matched by name as well, so recognition holds when the annotation type's own meta-annotations cannot be read.
    private static final Set<String> BEAN_DEFINING_ANNOTATIONS = Set.of(
            SpringStereotypes.SERVICE,
            SpringStereotypes.REPOSITORY,
            SpringStereotypes.CONTROLLER,
            SpringStereotypes.REST_CONTROLLER,
            SpringStereotypes.CONFIGURATION,
            "jakarta.enterprise.context.ApplicationScoped",
            "jakarta.enterprise.context.RequestScoped",
            "jakarta.enterprise.context.SessionScoped",
            "jakarta.enterprise.context.ConversationScoped",
            "jakarta.enterprise.context.Dependent",
            "jakarta.inject.Singleton",
            "jakarta.ws.rs.Path",
            "jakarta.ws.rs.ext.Provider");

    private final Set<String> producedTypes = new HashSet<>();

    ContainerBeans(Iterable<JavaClass> classes) {
        for (JavaClass javaClass : classes) {
            for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                if (method.isAnnotatedWith(SpringStereotypes.BEAN) || method.isAnnotatedWith(PRODUCES)) {
                    producedTypes.add(method.getRawReturnType().getName());
                }
            }
        }
    }

    /** Whether a Spring or CDI container registers this class as a bean in the scanned application. */
    boolean isManaged(JavaClass javaClass) {
        return producedTypes.contains(javaClass.getName()) || isAnnotatedBean(javaClass);
    }

    /** Whether the class carries a Spring stereotype or a CDI bean-defining annotation, directly or composed. */
    static boolean isAnnotatedBean(JavaClass javaClass) {
        if (javaClass.isAnnotatedWith(SpringStereotypes.COMPONENT)
                || javaClass.isMetaAnnotatedWith(SpringStereotypes.COMPONENT)
                || javaClass.isMetaAnnotatedWith(SpringStereotypes.CONFIGURATION)) {
            return true;
        }
        for (JavaAnnotation<?> annotation : javaClass.getAnnotations()) {
            JavaClass type = annotation.getRawType();
            if (BEAN_DEFINING_ANNOTATIONS.contains(type.getName())
                    || type.isAnnotatedWith(SCOPE)
                    || type.isAnnotatedWith(NORMAL_SCOPE)
                    || type.isAnnotatedWith(STEREOTYPE)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a class declares {@code @Bean} or CDI producer methods, which makes it container infrastructure. */
    static boolean declaresFactoryMethods(JavaClass javaClass) {
        return ArchitectureRuleSupport.declaredMethods(javaClass).stream()
                .anyMatch(method -> method.isAnnotatedWith(SpringStereotypes.BEAN) || method.isAnnotatedWith(PRODUCES));
    }
}

/**
 * The legacy {@code javax.*} injection and lifecycle annotations ARCH-SPRING-024 reports, shared with
 * ARCH-CODE-016 so one annotation is never reported under both IDs.
 */
final class LegacyJavaxInjection {

    private LegacyJavaxInjection() {}

    /**
     * Why the container ignores this member's legacy annotation, or empty when ARCH-SPRING-024 does not report it.
     * Callbacks are reported on any class: neither supported container reads {@code javax.annotation} callbacks.
     * Injection points are reported only on container beans, since Guice or Dagger may still own a plain class, and
     * a member that also carries its Jakarta counterpart, or a sole constructor the container injects implicitly,
     * keeps working.
     */
    static Optional<String> ignoredAnnotation(JavaMember member, ContainerBeans beans) {
        if (member.isAnnotatedWith(SpringStereotypes.JAVAX_POST_CONSTRUCT)
                && !member.isAnnotatedWith(SpringStereotypes.POST_CONSTRUCT)) {
            return Optional.of("javax.annotation.PostConstruct");
        }
        if (member.isAnnotatedWith(SpringStereotypes.JAVAX_PRE_DESTROY)
                && !member.isAnnotatedWith(SpringStereotypes.PRE_DESTROY)) {
            return Optional.of("javax.annotation.PreDestroy");
        }
        if (!beans.isManaged(member.getOwner())) {
            return Optional.empty();
        }
        if (member.isAnnotatedWith(SpringStereotypes.JAVAX_INJECT)
                && !member.isAnnotatedWith(SpringStereotypes.JAKARTA_INJECT)
                && !member.isAnnotatedWith(SpringStereotypes.AUTOWIRED)
                && !isImplicitlyInjectedConstructor(member)) {
            return Optional.of("javax.inject.Inject");
        }
        if (member.isAnnotatedWith(SpringStereotypes.JAVAX_RESOURCE)
                && !member.isAnnotatedWith("jakarta.annotation.Resource")) {
            return Optional.of("javax.annotation.Resource");
        }
        return Optional.empty();
    }

    // Both Spring and Arc inject through a class's only constructor without any annotation.
    private static boolean isImplicitlyInjectedConstructor(JavaMember member) {
        return member instanceof JavaConstructor
                && ArchitectureRuleSupport.declaredConstructors(member.getOwner())
                                .size()
                        == 1;
    }
}

/**
 * Flags cyclic dependencies between the top-level package slices under each application base
 * package. Cycles are the single highest-value, project-agnostic architecture smell.
 */
final class FreeOfPackageCyclesRule extends AbstractArchitectureRule {

    private static final int MAX_SAMPLES = 10;

    FreeOfPackageCyclesRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-PKG-001",
                "Packages should be free of cycles",
                ArchitectureCategory.PACKAGE_STRUCTURE,
                "HIGH",
                "Detects cyclic dependencies between the top-level package slices under the application base package.",
                "Break the dependency cycle by extracting shared types or inverting one of the dependencies so"
                        + " packages form a directed acyclic graph.",
                "https://www.archunit.org/userguide/html/000_Index.html#_cycle_checks"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return null; // Evaluation is handled per base package below.
    }

    @Override
    public ArchitectureRuleResultDto evaluate(ArchitectureContext context) {
        try {
            if (context != null) context.evidence().reset();
            int totalViolations = 0;
            List<String> samples = new ArrayList<>();
            List<String> retained = new ArrayList<>();
            int retentionLimit = context.violationCollector().remainingCapacity();
            for (String basePackage : sliceRoots(context.basePackages())) {
                Set<String> slices = new HashSet<>();
                for (JavaClass type : context.classes()) {
                    if (type.getPackageName().startsWith(basePackage + ".")) {
                        slices.add(type.getPackageName()
                                .substring(basePackage.length() + 1)
                                .split("\\.", 2)[0]);
                    }
                }
                if (slices.size() < 2) continue;
                context.evidence().observed();
                ArchRule rule = SlicesRuleDefinition.slices()
                        .matching(basePackage + ".(*)..")
                        .should()
                        .beFreeOfCycles()
                        .allowEmptyShould(true);
                EvaluationResult evaluation = rule.evaluate(context.classes());
                if (!evaluation.hasViolation()) {
                    continue;
                }
                List<String> details = evaluation.getFailureReport().getDetails();
                context.evidence().markUsableIf(!details.isEmpty());
                totalViolations += details.size();
                for (String detail : details) {
                    if (samples.size() < MAX_SAMPLES) samples.add(ArchitectureRuleSupport.detail(detail));
                    if (retained.size() < retentionLimit) retained.add(ArchitectureRuleSupport.detail(detail));
                    if (samples.size() >= MAX_SAMPLES && retained.size() >= retentionLimit) break;
                }
            }
            context.evidence().complete(totalViolations > 0);
            if (totalViolations == 0) {
                return ArchitectureRuleSupport.pass(definition());
            }
            context.violationCollector()
                    .record(definition().id(), totalViolations, retained, java.util.function.UnaryOperator.identity());
            return ArchitectureRuleSupport.result(
                    definition(), ArchitectureRuleSupport.VIOLATION, totalViolations, samples);
            // See AbstractArchitectureRule#evaluate: LinkageError is caught to degrade to an ERROR result rather
            // than aborting the scan; VirtualMachineError (e.g. OutOfMemoryError) is intentionally not caught.
        } catch (RuntimeException | LinkageError ex) {
            return ArchitectureRuleSupport.error(
                    definition(),
                    "Rule could not be evaluated (" + ex.getClass().getSimpleName() + ").");
        }
    }

    /**
     * Returns the configured base packages plus any shared multi-segment parent package roots across
     * clusters of base packages (for example {@code com.acme} when {@code com.acme.inventory} and
     * {@code com.acme.order} are both roots), never collapsing to a single-segment top-level package
     * such as {@code com} or {@code org}.
     */
    static List<String> sliceRoots(List<String> basePackages) {
        List<String> roots = new ArrayList<>(basePackages);
        Set<String> seenParents = new LinkedHashSet<>(basePackages);
        for (int i = 0; i < basePackages.size(); i++) {
            String left = basePackages.get(i);
            for (int j = i + 1; j < basePackages.size(); j++) {
                String right = basePackages.get(j);
                String common = commonPackagePrefix(left, right);
                if (common.indexOf('.') > 0
                        && !common.equals(left)
                        && !common.equals(right)
                        && seenParents.add(common)) {
                    roots.add(common);
                }
            }
        }
        return roots;
    }

    private static String commonPackagePrefix(String left, String right) {
        String[] leftSegments = left.split("\\.");
        String[] rightSegments = right.split("\\.");
        int min = Math.min(leftSegments.length, rightSegments.length);
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < min; i++) {
            if (!leftSegments[i].equals(rightSegments[i])) {
                break;
            }
            if (i > 0) {
                prefix.append('.');
            }
            prefix.append(leftSegments[i]);
        }
        return prefix.toString();
    }
}

/**
 * Flags direct use of {@code System.out} / {@code System.err}, which bypasses structured logging.
 */
final class NoStandardStreamsRule extends AbstractArchitectureRule {

    NoStandardStreamsRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-001",
                "Classes should not access standard streams",
                ArchitectureCategory.CODING_PRACTICES,
                "LOW",
                "Detects direct use of System.out or System.err instead of a logging framework.",
                "Replace System.out / System.err calls with a logger (e.g. SLF4J) so output is structured and"
                        + " configurable.",
                "https://docs.spring.io/spring-boot/reference/features/logging.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        if (!context.classes().isEmpty()) context.evidence().observed();
        return GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;
    }
}

/**
 * Flags throwing generic exception types such as {@code Exception} or {@code RuntimeException}.
 */
final class NoGenericExceptionsRule extends AbstractArchitectureRule {

    NoGenericExceptionsRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-002",
                "Classes should not throw generic exceptions",
                ArchitectureCategory.CODING_PRACTICES,
                "LOW",
                "Detects throwing of generic exception types such as Exception, RuntimeException, or Throwable.",
                "Throw specific, meaningful exception types so callers can handle failures precisely.",
                "https://docs.oracle.com/javase/tutorial/essential/exceptions/index.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        if (!context.classes().isEmpty()) context.evidence().observed();
        return GeneralCodingRules.NO_CLASSES_SHOULD_THROW_GENERIC_EXCEPTIONS;
    }
}

/**
 * Flags use of {@code java.util.logging} instead of a logging facade such as SLF4J.
 */
final class NoJavaUtilLoggingRule extends AbstractArchitectureRule {

    NoJavaUtilLoggingRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-003",
                "Classes should not use java.util.logging",
                ArchitectureCategory.CODING_PRACTICES,
                "INFO",
                "Detects application code that assigns a field of a java.util.logging type, typically a"
                        + " java.util.logging.Logger field, instead of using the project logging facade on Spring."
                        + " This is an informational convention: Spring Boot routes JUL into its configured logging"
                        + " system by default, but custom handlers or disabled bridging can leave routing gaps."
                        + " Tuning a JUL-based library's logger without storing it is not reported. Not evaluated on"
                        + " Quarkus, where java.util.logging is a built-in logging API backed by JBoss LogManager.",
                "Prefer the project logging facade (SLF4J over Logback by default in Spring Boot) as a convention."
                        + " Verify JUL routing separately when customizing handlers or bridges.",
                "https://docs.spring.io/spring-boot/reference/features/logging.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        if (context.platform() == ArchitecturePlatform.QUARKUS) {
            // Quarkus lists JUL as a built-in logging API, and its documented @LoggingFilter extension point
            // must implement java.util.logging.Filter, so flagging JUL there reports idiomatic code.
            return null;
        }
        if (!context.classes().isEmpty()) context.evidence().observed();
        return GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;
    }
}

/**
 * Flags calls that forcibly terminate the JVM ({@code System.exit(int)}, {@code Runtime.exit(int)},
 * or {@code Runtime.halt(int)}), which bypass orderly application and container shutdown.
 *
 * <p>{@code System.exit(int)} is exempt when called directly from a static {@code main} method: this
 * is Spring Boot's own officially documented pattern for propagating an {@code ExitCodeGenerator}
 * result from CLI/batch applications, {@code System.exit(SpringApplication.exit(context, ...))}. See
 * /**
 * Flags calls that forcibly terminate the JVM ({@code System.exit(int)}, {@code Runtime.exit(int)},
 * or {@code Runtime.halt(int)}), which bypass orderly application and container shutdown.
 *
 * <p>{@code System.exit(int)} is exempt when called directly from a {@code main} entry point — a
 * static {@code void main(String[])} / {@code void main()} (or Kotlin file-facade {@code fun main}),
 * or a JDK 25 / JEP 512 non-static instance {@code void main()} / {@code void main(String[])} on a
 * class that is not a container-managed bean or endpoint: this
 * is Spring Boot's own officially documented pattern for propagating an {@code ExitCodeGenerator}
 * result from CLI/batch applications, {@code System.exit(SpringApplication.exit(context, ...))}. See
 * the Spring Boot reference docs, "Application Exit":
 * https://docs.spring.io/spring-boot/reference/features/spring-application.html#features.spring-application.application-exit
 * . A {@code System.exit} call from anywhere else &mdash; a service, controller, or other
 * business-logic class &mdash; is still flagged, as are all {@code Runtime.exit}/{@code Runtime.halt}
 * calls regardless of origin.
 */
final class NoSystemExitRule extends AbstractArchitectureRule {

    NoSystemExitRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-006",
                "Classes should not forcibly terminate the JVM",
                ArchitectureCategory.CODING_PRACTICES,
                "HIGH",
                "Detects calls to System.exit(int), Runtime.exit(int), or Runtime.halt(int), which abruptly"
                        + " terminate the JVM and bypass orderly shutdown. Exempts System.exit(int) called directly"
                        + " from a static main entry point (or a JEP 512 instance main entry point on an unmanaged"
                        + " class), which is Spring Boot's documented"
                        + " System.exit(SpringApplication.exit(context, ...)) exit-code idiom for CLI/batch apps.",
                "Let the container or application framework manage the lifecycle instead of calling System.exit() or"
                        + " Runtime.exit()/halt(). If you do need to propagate a process exit code from a CLI/batch"
                        + " application, call System.exit(SpringApplication.exit(context, ...)) from the main"
                        + " entry point only.",
                "https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/System.html#exit(int)"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(DescribedPredicate.alwaysTrue(), context))
                .should()
                .callMethodWhere(
                        new DescribedPredicate<JavaMethodCall>(
                                "System.exit(int) is called from a method other than a main entry point") {
                            @Override
                            public boolean test(JavaMethodCall call) {
                                return isSystemExit(call.getTarget())
                                        && !isMainEntryPoint(call.getOrigin(), context.platform());
                            }
                        })
                .orShould()
                .callMethod(Runtime.class, "exit", int.class)
                .orShould()
                .callMethod(Runtime.class, "halt", int.class)
                .as("Classes should not forcibly terminate the JVM");
    }

    private static boolean isSystemExit(MethodCallTarget target) {
        return target.getName().equals("exit")
                && target.getOwner().isEquivalentTo(System.class)
                && target.getRawParameterTypes().size() == 1
                && target.getRawParameterTypes().get(0).isEquivalentTo(int.class);
    }

    private static boolean isMainEntryPoint(JavaCodeUnit origin, ArchitecturePlatform platform) {
        if (!(origin instanceof JavaMethod method) || !method.getName().equals("main")) {
            return false;
        }
        Set<JavaModifier> modifiers = method.getModifiers();
        if (modifiers.contains(JavaModifier.PRIVATE)
                || modifiers.contains(JavaModifier.ABSTRACT)
                || !method.getRawReturnType().isEquivalentTo(void.class)) {
            return false;
        }
        List<JavaClass> parameters = method.getRawParameterTypes();
        boolean validParameters = parameters.isEmpty()
                || (parameters.size() == 1 && parameters.get(0).isEquivalentTo(String[].class));
        if (!validParameters) {
            return false;
        }
        if (modifiers.contains(JavaModifier.STATIC)) {
            return true;
        }
        return platform == ArchitecturePlatform.STANDALONE || !ContainerBeans.isAnnotatedBean(method.getOwner());
    }
}

/**
 * Flags dependencies on unsupported JDK-internal packages ({@code sun..}, {@code jdk.internal..},
 * and the internal {@code com.sun..internal..} subtrees), which are not part of the public API and
 * may change or disappear. Exported {@code com.sun.*} APIs (for example {@code com.sun.net.httpserver}
 * or {@code com.sun.management}) are intentionally not flagged.
 */
final class NoJdkInternalApiRule extends AbstractArchitectureRule {

    NoJdkInternalApiRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-007",
                "Classes should not access JDK-internal APIs",
                ArchitectureCategory.CODING_PRACTICES,
                "MEDIUM",
                "Detects dependencies on unsupported JDK-internal packages such as sun.., jdk.internal.., or"
                        + " com.sun..internal.. subtrees. Since JDK 17 most of them are strongly encapsulated and need"
                        + " --add-exports or --add-opens, and sun.misc.Unsafe memory access is deprecated for removal.",
                "Depend only on public, supported APIs so the code stays portable across JDK versions: for example"
                        + " VarHandle or the Foreign Function & Memory API instead of sun.misc.Unsafe memory access.",
                "https://openjdk.org/jeps/260"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(DescribedPredicate.alwaysTrue(), context))
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("sun..", "jdk.internal..", "com.sun..internal..");
    }
}

/**
 * Flags use of the legacy {@code java.util.Date} / {@code Calendar} family instead of
 * {@code java.time}, except for the standard conversion bridges between the two APIs.
 */
final class NoLegacyDateTimeRule extends AbstractArchitectureRule {

    private static final Set<String> LEGACY_TYPES =
            Set.of("java.util.Date", "java.util.Calendar", "java.sql.Date", "java.sql.Time", "java.sql.Timestamp");

    private static final Map<String, String> JAVA_TIME_BRIDGES = Map.ofEntries(
            Map.entry("java.util.Date.toInstant()", "java.time.Instant"),
            Map.entry("java.util.Date.from(java.time.Instant)", "java.util.Date"),
            Map.entry("java.util.Calendar.toInstant()", "java.time.Instant"),
            Map.entry("java.sql.Date.toLocalDate()", "java.time.LocalDate"),
            Map.entry("java.sql.Date.valueOf(java.time.LocalDate)", "java.sql.Date"),
            Map.entry("java.sql.Time.toLocalTime()", "java.time.LocalTime"),
            Map.entry("java.sql.Time.valueOf(java.time.LocalTime)", "java.sql.Time"),
            Map.entry("java.sql.Timestamp.toInstant()", "java.time.Instant"),
            Map.entry("java.sql.Timestamp.toLocalDateTime()", "java.time.LocalDateTime"),
            Map.entry("java.sql.Timestamp.from(java.time.Instant)", "java.sql.Timestamp"),
            Map.entry("java.sql.Timestamp.valueOf(java.time.LocalDateTime)", "java.sql.Timestamp"));

    NoLegacyDateTimeRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-008",
                "Classes should not use legacy date and time classes",
                ArchitectureCategory.CODING_PRACTICES,
                "INFO",
                "Detects dependencies on java.util.Date, java.util.Calendar, java.sql.Date, java.sql.Time, and"
                        + " java.sql.Timestamp, except calls and method references to their standard java.time"
                        + " conversion bridges. Legacy declarations, construction, and other operations remain findings.",
                "Prefer the java.time API (LocalDate, Instant, ZonedDateTime, ...) for clearer, immutable date/time"
                        + " handling. Convert values at legacy API boundaries with the standard java.time bridges"
                        + " rather than keeping legacy types in application fields or signatures.",
                "https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/time/package-summary.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .that(observed(DescribedPredicate.alwaysTrue(), context))
                .should(new ArchCondition<>("avoid legacy date/time dependencies except java.time conversion bridges") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                            if (LEGACY_TYPES.contains(
                                            dependency.getTargetClass().getName())
                                    && !isJavaTimeBridge(dependency)) {
                                events.add(SimpleConditionEvent.violated(dependency, dependency.getDescription()));
                            }
                        }
                    }
                });
    }

    private static boolean isJavaTimeBridge(Dependency dependency) {
        return dependency.convertTo(JavaMethodCall.class).stream().anyMatch(call -> isJavaTimeBridge(call.getTarget()))
                || dependency.convertTo(JavaMethodReference.class).stream()
                        .anyMatch(reference -> isJavaTimeBridge(reference.getTarget()));
    }

    private static boolean isJavaTimeBridge(CodeUnitAccessTarget target) {
        String returnType = target.getRawReturnType().getName();
        if (returnType.equals(JAVA_TIME_BRIDGES.get(target.getFullName()))) {
            return true;
        }
        // The bytecode owner can be a subclass, e.g. java.sql.Date.from(Instant) inherited from java.util.Date.
        return target.resolveMember()
                .filter(method -> returnType.equals(JAVA_TIME_BRIDGES.get(method.getFullName())))
                .isPresent();
    }
}

/**
 * Flags use of APIs marked {@code @Deprecated}.
 */
final class NoDeprecatedApiRule extends AbstractArchitectureRule {

    private static final String KOTLIN_DEPRECATED = "kotlin.Deprecated";

    NoDeprecatedApiRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-009",
                "Classes should not use deprecated APIs",
                ArchitectureCategory.CODING_PRACTICES,
                "INFO",
                "Detects access to members or types annotated with @Deprecated, excluding compiler-generated"
                        + " dispatch bridges and uses inside a @Deprecated class or member.",
                "Migrate to the recommended replacement API; deprecated members may be removed in future releases.",
                "https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Deprecated.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .that(observed(DescribedPredicate.alwaysTrue(), context))
                .should(
                        new ArchCondition<JavaClass>(
                                "not access @Deprecated members or depend on @Deprecated classes") {
                            @Override
                            public void check(JavaClass javaClass, ConditionEvents events) {
                                boolean classDeprecated = isInDeprecatedClassScope(javaClass);
                                for (JavaAccess<?> access : javaClass.getAccessesFromSelf()) {
                                    checkAccess(access, classDeprecated, events);
                                }
                                for (Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                                    checkDependency(javaClass, dependency, classDeprecated, events);
                                }
                            }
                        })
                .as("Classes should not use deprecated APIs");
    }

    private static void checkAccess(JavaAccess<?> access, boolean classDeprecated, ConditionEvents events) {
        if (KotlinBytecode.isGeneratedDispatchBridge(access.getOrigin())) {
            return;
        }
        JavaCodeUnit origin = KotlinBytecode.unwrapSuspendImplOrigin(access.getOrigin());
        Optional<? extends JavaMember> resolved = access.getTarget().resolveMember();
        JavaMember targetMember = resolved.orElse(null);
        if (targetMember != null && ArchitectureRuleSupport.isCompilerGenerated(targetMember)) {
            if (targetMember instanceof JavaMethod targetMethod) {
                targetMember = KotlinBytecode.defaultArgumentDispatchTarget(targetMethod)
                        .orElse(null);
            } else {
                targetMember = null;
            }
            if (targetMember == null) {
                return;
            }
        }
        CanBeAnnotated target = targetMember != null ? targetMember : access.getTarget();
        if (!isDeprecated(target)) {
            return;
        }
        if (!isDeprecatedForRemoval(target)
                && (classDeprecated || isInDeprecatedMemberScope(origin, new HashSet<>()))) {
            return;
        }
        String description = rewriteAccessDescription(
                access.getDescription(), access.getOrigin(), origin, resolved.orElse(null), targetMember);
        events.add(SimpleConditionEvent.violated(access, description));
    }

    private static void checkDependency(
            JavaClass javaClass, Dependency dependency, boolean classDeprecated, ConditionEvents events) {
        JavaClass targetClass = dependency.getTargetClass();
        if (!isDeprecated(targetClass)) {
            return;
        }
        boolean forRemoval = isDeprecatedForRemoval(targetClass);
        if (!forRemoval && classDeprecated) {
            return;
        }
        Set<JavaAccess> accesses = dependency.convertTo(JavaAccess.class);
        if (!accesses.isEmpty()) {
            String description = dependency.getDescription();
            boolean actionable = false;
            for (JavaAccess<?> access : accesses) {
                if (KotlinBytecode.isGeneratedDispatchBridge(access.getOrigin())) {
                    continue;
                }
                JavaCodeUnit origin = KotlinBytecode.unwrapSuspendImplOrigin(access.getOrigin());
                if (!forRemoval && isInDeprecatedMemberScope(origin, new HashSet<>())) {
                    continue;
                }
                Optional<? extends JavaMember> resolved = access.getTarget().resolveMember();
                JavaMember targetMember = resolved.orElse(null);
                if (targetMember != null && ArchitectureRuleSupport.isCompilerGenerated(targetMember)) {
                    if (targetMember instanceof JavaMethod targetMethod) {
                        targetMember = KotlinBytecode.defaultArgumentDispatchTarget(targetMethod)
                                .orElse(null);
                    } else {
                        targetMember = null;
                    }
                    if (targetMember == null) {
                        continue;
                    }
                }
                actionable = true;
                description = rewriteAccessDescription(
                        description, access.getOrigin(), origin, resolved.orElse(null), targetMember);
            }
            if (actionable) {
                events.add(SimpleConditionEvent.violated(dependency, description));
            }
            return;
        }
        String description = dependency.getDescription();
        for (JavaMember member : javaClass.getMembers()) {
            if (!description.contains(member.getDescription())) {
                continue;
            }
            if (member instanceof JavaMethod method) {
                Optional<JavaMethod> suspendDeclared = KotlinBytecode.suspendImplDeclaredMethod(method);
                if (suspendDeclared.isPresent()) {
                    if (dependency.getSourceCodeLocation().getLineNumber() <= 0
                            || (!forRemoval && isInDeprecatedMemberScope(suspendDeclared.get(), new HashSet<>()))) {
                        return;
                    }
                    events.add(SimpleConditionEvent.violated(
                            dependency,
                            description.replace(
                                    method.getFullName(), suspendDeclared.get().getFullName())));
                    return;
                }
            }
            if (ArchitectureRuleSupport.isCompilerGenerated(member)) {
                return;
            }
            if (!forRemoval
                    && ((member instanceof JavaCodeUnit codeUnit
                                    && isInDeprecatedMemberScope(codeUnit, new HashSet<>()))
                            || isDeprecated(member))) {
                return;
            }
        }
        events.add(SimpleConditionEvent.violated(dependency, description));
    }

    private static String rewriteAccessDescription(
            String description,
            JavaCodeUnit rawOrigin,
            JavaCodeUnit unwrappedOrigin,
            JavaMember rawTarget,
            JavaMember unwrappedTarget) {
        String updated = description;
        if (!rawOrigin.equals(unwrappedOrigin)) {
            updated = updated.replace(rawOrigin.getFullName(), unwrappedOrigin.getFullName());
        }
        if (rawTarget != null && unwrappedTarget != null && !rawTarget.equals(unwrappedTarget)) {
            updated = updated.replace(rawTarget.getFullName(), unwrappedTarget.getFullName());
        }
        return updated;
    }

    private static boolean isInDeprecatedClassScope(JavaClass javaClass) {
        Optional<JavaClass> current = Optional.of(javaClass);
        while (current.isPresent()) {
            JavaClass type = current.get();
            if (isDeprecated(type)) {
                return true;
            }
            if (type.getEnclosingCodeUnit()
                    .filter(unit -> isInDeprecatedMemberScope(unit, new HashSet<>()))
                    .isPresent()) {
                return true;
            }
            current = type.getEnclosingClass();
        }
        return false;
    }

    private static boolean isInDeprecatedMemberScope(JavaCodeUnit origin, Set<JavaMethod> visiting) {
        origin = KotlinBytecode.unwrapSuspendImplOrigin(origin);
        if (isDeprecated(origin)) {
            return true;
        }
        if (!(origin instanceof JavaMethod method)
                || !ArchitectureRuleSupport.isCompilerGenerated(method)
                || !visiting.add(method)) {
            return false;
        }
        Set<JavaCodeUnitAccess<?>> callers = new HashSet<>(method.getCallsOfSelf());
        callers.addAll(method.getReferencesToSelf());
        if (callers.isEmpty()) {
            return false;
        }
        for (JavaCodeUnitAccess<?> caller : callers) {
            if (!caller.getOriginOwner().equals(method.getOwner())
                    || !isInDeprecatedMemberScope(caller.getOrigin(), visiting)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDeprecated(CanBeAnnotated annotated) {
        return annotated.isAnnotatedWith(Deprecated.class) || annotated.isAnnotatedWith(KOTLIN_DEPRECATED);
    }

    private static boolean isDeprecatedForRemoval(CanBeAnnotated annotated) {
        if (!(annotated instanceof com.tngtech.archunit.core.domain.properties.HasAnnotations<?> hasAnnotations)) {
            return false;
        }
        return hasAnnotations
                .tryGetAnnotationOfType(Deprecated.class.getName())
                .flatMap(annotation -> annotation.get("forRemoval"))
                .filter(Boolean.TRUE::equals)
                .isPresent();
    }
}

/**
 * Flags Spring field injection ({@code @Autowired} / {@code @Value} on fields), which hampers
 * testability and hides required dependencies.
 *
 * <p>Deliberately scoped to Spring's own annotations only. ArchUnit's built-in {@code
 * NO_CLASSES_SHOULD_USE_FIELD_INJECTION} also matches the standard {@code jakarta.inject.Inject} /
 * {@code javax.inject.Inject} / {@code jakarta.annotation.Resource} annotations, which are the
 * idiomatic way to do field injection in a CDI/Quarkus application — reusing it here would make a
 * rule filed under "Spring stereotypes" fire on ordinary CDI code with no Spring on the classpath at
 * all. {@link FieldsShouldNotUseStandardInjectionAnnotationsRule} covers those standard annotations
 * as a separate, framework-neutral coding-practice rule instead.</p>
 *
 * <p>A Kotlin primary-constructor property such as {@code class Foo(@Value("\${x}") private val x: String)} is
 * constructor injection, but Kotlin also copies the annotation onto the backing field. That copy is recognised by
 * {@link KotlinBytecode#isConstructorPropertyAnnotation} and not reported.</p>
 */
final class NoFieldInjectionRule extends AbstractArchitectureRule {

    private static final List<String> SPRING_INJECTION_ANNOTATIONS =
            List.of(SpringStereotypes.AUTOWIRED, SpringStereotypes.VALUE);

    private static final ArchCondition<JavaField> BE_ANNOTATED_WITH_SPRING_INJECTION_ANNOTATION =
            ArchConditions.<JavaField>beAnnotatedWith(SpringStereotypes.AUTOWIRED)
                    .or(beAnnotatedWith(SpringStereotypes.VALUE))
                    .as("be annotated with @Autowired or @Value");

    NoFieldInjectionRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-001",
                "Classes should not use field injection",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects @Autowired or @Value on fields instead of constructor injection.",
                "Prefer constructor injection so dependencies are explicit, final, and easy to test; in Kotlin, take"
                        + " the dependency as a constructor val instead of an @Autowired lateinit var.",
                "https://docs.spring.io/spring-boot/reference/using/spring-beans-and-dependency-injection.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        // Static fields are never injected at all; ARCH-SPRING-023 reports them instead.
        return noFields()
                .that()
                .areNotStatic()
                .and(new DescribedPredicate<JavaField>("are not Kotlin constructor-property backing fields") {
                    @Override
                    public boolean test(JavaField field) {
                        return !isConstructorPropertyBackingField(field);
                    }
                })
                .and(observed(DescribedPredicate.alwaysTrue(), context))
                .should(BE_ANNOTATED_WITH_SPRING_INJECTION_ANNOTATION)
                .as("no classes should use Spring field injection");
    }

    /** Whether every Spring injection annotation on the field is Kotlin's copy of a constructor-property one. */
    private static boolean isConstructorPropertyBackingField(JavaField field) {
        boolean copied = false;
        for (String annotation : SPRING_INJECTION_ANNOTATIONS) {
            if (!field.isAnnotatedWith(annotation)) continue;
            if (!KotlinBytecode.isConstructorPropertyAnnotation(field, annotation)) return false;
            copied = true;
        }
        return copied;
    }
}

/**
 * Flags field injection through the standard JSR-330 / Jakarta / Guice injection annotations ({@code
 * @Inject}, {@code @Resource}) that CDI containers such as Quarkus' Arc use, alongside plain Guice.
 * Framework-neutral counterpart to {@link NoFieldInjectionRule}, which only covers Spring's own
 * {@code @Autowired} / {@code @Value}.
 *
 * <p>The finding is MEDIUM on Spring, matching ARCH-SPRING-001 because the Spring team advocates constructor
 * injection; on Quarkus, where package-private {@code @Inject} field injection is the idiom of the official
 * guides and Quarkus only advises against {@code private} injected fields, {@code private} injected fields are
 * reported at LOW and non-private injected fields at INFO.</p>
 */
final class FieldsShouldNotUseStandardInjectionAnnotationsRule extends AbstractArchitectureRule {

    private static final List<String> STANDARD_INJECTION_ANNOTATIONS = List.of(
            "jakarta.inject.Inject",
            "javax.inject.Inject",
            "jakarta.annotation.Resource",
            "javax.annotation.Resource",
            "com.google.inject.Inject");

    private static final ArchCondition<JavaField> BE_ANNOTATED_WITH_STANDARD_INJECTION_ANNOTATION =
            ArchConditions.<JavaField>beAnnotatedWith("jakarta.inject.Inject")
                    .or(beAnnotatedWith("javax.inject.Inject"))
                    .or(beAnnotatedWith("jakarta.annotation.Resource"))
                    .or(beAnnotatedWith("javax.annotation.Resource"))
                    .or(beAnnotatedWith("com.google.inject.Inject"))
                    .as("be annotated with a standard injection annotation");

    private static final FieldsShouldNotUseStandardInjectionAnnotationsRule QUARKUS_LOW =
            new FieldsShouldNotUseStandardInjectionAnnotationsRule("LOW", true);

    private static final FieldsShouldNotUseStandardInjectionAnnotationsRule QUARKUS_INFO =
            new FieldsShouldNotUseStandardInjectionAnnotationsRule("INFO", false);

    private final boolean onlyPrivate;

    FieldsShouldNotUseStandardInjectionAnnotationsRule() {
        this("MEDIUM", false);
    }

    private FieldsShouldNotUseStandardInjectionAnnotationsRule(String severity, boolean onlyPrivate) {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-016",
                "Classes should not use standard-annotation field injection",
                ArchitectureCategory.CODING_PRACTICES,
                severity,
                "Detects jakarta.inject.Inject, javax.inject.Inject, jakarta.annotation.Resource, "
                        + "javax.annotation.Resource, or com.google.inject.Inject on non-static fields instead of "
                        + "constructor injection. This is the CDI/Quarkus and Guice equivalent of Spring's @Autowired "
                        + "field injection. MEDIUM on Spring; on Quarkus, where package-private @Inject field injection "
                        + "is idiomatic, LOW when a private field is injected and INFO otherwise. "
                        + "Legacy javax annotations that the container ignores are reported by ARCH-SPRING-024 instead.",
                "Prefer constructor injection so dependencies are explicit, final, and easy to test; CDI containers "
                        + "such as Quarkus' Arc inject constructor parameters just as readily as fields. In Kotlin, "
                        + "take the dependency as a constructor val instead of an injected lateinit var.",
                "https://quarkus.io/guides/cdi"));
        this.onlyPrivate = onlyPrivate;
    }

    @Override
    public ArchitectureRuleResultDto evaluate(ArchitectureContext context) {
        if (context != null
                && context.platform() == ArchitecturePlatform.QUARKUS
                && this != QUARKUS_LOW
                && this != QUARKUS_INFO) {
            ArchitectureContext categoryContext =
                    context.forCategory(definition().category());
            ContainerBeans beans = new ContainerBeans(categoryContext.classes());
            return (hasPrivateStandardInjectedField(categoryContext.classes(), beans) ? QUARKUS_LOW : QUARKUS_INFO)
                    .evaluate(context);
        }
        return super.evaluate(context);
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        ContainerBeans beans = new ContainerBeans(context.classes());
        return noFields()
                .that()
                .areNotStatic()
                .and(
                        new DescribedPredicate<JavaField>(
                                "are not Kotlin constructor-property backing fields or reported by ARCH-SPRING-023/024") {
                            @Override
                            public boolean test(JavaField field) {
                                if (onlyPrivate && !field.getModifiers().contains(JavaModifier.PRIVATE)) {
                                    return false;
                                }
                                // A static field is never injected (ARCH-SPRING-023), and a legacy javax annotation
                                // on a container bean is ignored altogether (ARCH-SPRING-024): neither is field
                                // injection.
                                return !isConstructorPropertyBackingField(field)
                                        && LegacyJavaxInjection.ignoredAnnotation(field, beans)
                                                .isEmpty();
                            }
                        })
                .and(observed(DescribedPredicate.alwaysTrue(), context))
                .should(BE_ANNOTATED_WITH_STANDARD_INJECTION_ANNOTATION)
                .as("no classes should use standard-annotation field injection");
    }

    private static boolean hasPrivateStandardInjectedField(JavaClasses classes, ContainerBeans beans) {
        for (JavaClass javaClass : classes) {
            for (JavaField field : javaClass.getFields()) {
                if (field.getModifiers().contains(JavaModifier.STATIC)
                        || !field.getModifiers().contains(JavaModifier.PRIVATE)
                        || isConstructorPropertyBackingField(field)
                        || LegacyJavaxInjection.ignoredAnnotation(field, beans).isPresent()) {
                    continue;
                }
                if (STANDARD_INJECTION_ANNOTATIONS.stream().anyMatch(field::isAnnotatedWith)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isConstructorPropertyBackingField(JavaField field) {
        boolean copied = false;
        for (String annotation : STANDARD_INJECTION_ANNOTATIONS) {
            if (!field.isAnnotatedWith(annotation)) continue;
            if (!KotlinBytecode.isConstructorPropertyAnnotation(field, annotation)) return false;
            copied = true;
        }
        return copied;
    }
}

/**
 * Flags Spring controllers that depend directly on {@code @Repository} beans, skipping a service
 * layer.
 */
final class ControllersShouldNotDependOnRepositoriesRule extends AbstractArchitectureRule {

    ControllersShouldNotDependOnRepositoriesRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-002",
                "Controllers should not depend on repositories",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "LOW",
                "Detects @Controller / @RestController classes that depend directly on @Repository beans, bypassing a"
                        + " service layer. This is a layering convention, not a defect: simple CRUD and vertical-slice"
                        + " designs legitimately call repositories from controllers.",
                "When business rules, transactions, or reuse across entry points are involved, introduce a service"
                        + " layer between controllers and repositories; for thin CRUD endpoints, dismiss the rule if"
                        + " direct repository access is the intended design.",
                "https://www.archunit.org/userguide/html/000_Index.html#_layer_checks"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(SpringStereotypes.CONTROLLER_ANNOTATED, context))
                .should()
                .dependOnClassesThat(SpringStereotypes.REPOSITORY_ANNOTATED);
    }
}

/**
 * Flags {@code @Repository} beans that depend on Spring controllers, an inverted-dependency smell.
 */
final class RepositoriesShouldNotDependOnControllersRule extends AbstractArchitectureRule {

    RepositoriesShouldNotDependOnControllersRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-003",
                "Repositories should not depend on controllers",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects @Repository beans that depend on @Controller / @RestController classes, inverting the"
                        + " expected layering.",
                "Keep persistence code free of web concerns; dependencies should flow from controllers toward"
                        + " repositories, not back.",
                "https://www.archunit.org/userguide/html/000_Index.html#_layer_checks"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(SpringStereotypes.REPOSITORY_ANNOTATED, context))
                .should()
                .dependOnClassesThat(SpringStereotypes.CONTROLLER_ANNOTATED);
    }
}

/**
 * Flags Spring beans that invoke their own {@code @Transactional} / {@code @Async} /
 * {@code @Cacheable} methods directly ({@code this.method()}), which bypasses the Spring proxy so
 * the transaction, async, or caching behaviour is silently lost.
 */
final class NoSelfInvocationOfProxiedMethodsRule extends AbstractArchitectureRule {

    @FunctionalInterface
    private interface ReceiverEvidenceReader {
        ProxyReceiverEvidence read(
                JavaClass type, ArchUnitBytecodeImports.Bytecode captured, ArchitectureContext context);
    }

    private final ReceiverEvidenceReader receiverEvidence;

    NoSelfInvocationOfProxiedMethodsRule() {
        this((type, captured, context) -> ProxyReceiverEvidence.read(
                type, captured, origin -> ArchitectureRuleSupport.isObservedOrigin(origin, context.classes())));
    }

    NoSelfInvocationOfProxiedMethodsRule(
            BiFunction<JavaClass, ArchUnitBytecodeImports.Bytecode, ProxyReceiverEvidence> receiverEvidence) {
        this((type, captured, context) -> receiverEvidence.apply(type, captured));
    }

    private NoSelfInvocationOfProxiedMethodsRule(ReceiverEvidenceReader receiverEvidence) {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-004",
                "Beans should not self-invoke their own proxied methods",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "HIGH",
                "Detects direct self-invocation of methods that are proxied through @Transactional, @Async, or"
                        + " @Cacheable (declared on the method, or @Async/@Cacheable declared on the class), which"
                        + " bypasses the Spring proxy and silently disables the behaviour. A call from a method that"
                        + " already runs in a transaction to a @Transactional method that would only join it is not"
                        + " reported.",
                "Refactor so the call goes through the Spring proxy: move the proxied method to a separate bean, or,"
                        + " only if necessary, inject a @Lazy self-reference and call through it. Kotlin behaves"
                        + " identically here: marking the function open does not make a this-call go through the proxy.",
                "https://docs.spring.io/spring-framework/reference/core/aop/proxying.html"));
        this.receiverEvidence = receiverEvidence;
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        // Deliberately not ProxyRules: it only exposes the call target to its predicate, and filters origins
        // by ACC_BRIDGE alone. Kotlin needs both ends of the call examined — see bypassesProxy below.
        ContainerBeans beans = new ContainerBeans(context.classes());
        return noClasses()
                .should(
                        new ArchCondition<JavaClass>(
                                "directly call other methods declared in the same class that are proxied through"
                                        + " @Transactional, @Async, or @Cacheable on the method (or @Async/@Cacheable on"
                                        + " the declaring class)") {
                            @Override
                            public void check(JavaClass javaClass, ConditionEvents events) {
                                Map<JavaClass, ProxyReceiverEvidence> receivers = new HashMap<>();
                                for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
                                    events.add(new SimpleConditionEvent(
                                            call, bypassesProxy(context, beans, receivers, call), describe(call)));
                                }
                                for (JavaMethodReference reference : javaClass.getMethodReferencesFromSelf()) {
                                    events.add(new SimpleConditionEvent(
                                            reference,
                                            bypassesProxy(context, beans, receivers, reference),
                                            describe(reference)));
                                }
                            }
                        })
                .because("it bypasses the proxy mechanism");
    }

    /**
     * Whether this call loses the proxy behaviour, judging both ends of it.
     *
     * <p>The <strong>origin</strong> must be code the developer wrote. Kotlin routes calls through
     * generated dispatch bridges, and a bridge calling the function it exists to reach is the compiler's
     * own call: nobody can refactor it, and reporting it says a Kotlin bean self-invokes when the source
     * contains a single ordinary call. Only dispatch bridges are skipped, never every synthetic method,
     * because a lambda body is synthetic too and a self-invocation inside a lambda is a genuine bypass.
     *
     * <p>The <strong>target</strong> must be the function the developer wrote. When a call omits a default
     * argument, Kotlin compiles it into a call to the {@code $default} bridge, which carries none of the
     * annotations; following that hop is what keeps a real self-invocation reported instead of silently
     * disappearing as soon as a proxied function gains a default parameter value.
     *
     * <p>A call that only <strong>joins</strong> the caller's transaction loses nothing: a transactional origin
     * calling a target whose sole proxy behaviour is a {@code REQUIRED}, {@code SUPPORTS} or {@code MANDATORY}
     * transaction with the same manager, rollback rules, isolation and timeout. See {@link TransactionJoin}.
     */
    private boolean bypassesProxy(
            ArchitectureContext context,
            ContainerBeans beans,
            Map<JavaClass, ProxyReceiverEvidence> receivers,
            JavaCodeUnitAccess<?> access) {
        if (context.platform() != ArchitecturePlatform.SPRING
                || !access.getOriginOwner().equals(access.getTargetOwner())
                || KotlinBytecode.isGeneratedDispatchBridge(access.getOrigin())) {
            return false;
        }
        CodeUnitAccessTarget target = access.getTarget();
        context.evidence().observed();
        Optional<JavaMethod> resolved =
                target.resolveMember().filter(JavaMethod.class::isInstance).map(JavaMethod.class::cast);
        if (resolved.isEmpty()) {
            if (couldBeProxied(access.getTargetOwner(), target, beans)) {
                context.evidence().markRequiredUnknown();
            }
            return SpringStereotypes.PROXIED_METHOD_ANNOTATED.test(target);
        }
        if (ArchitectureRuleSupport.isCompilerGenerated(resolved.get())) {
            // A $default bridge stands in for a declared function, so resolve through it. Any other
            // compiler-generated target — the $suspendImpl body of an open suspend fun, a javac bridge —
            // is plumbing that merely inherits the annotation, and judging it invents a finding.
            resolved = KotlinBytecode.defaultArgumentDispatchTarget(resolved.get());
            if (resolved.isEmpty()) {
                return false;
            }
        }
        JavaMethod resolvedMethod = resolved.get();
        boolean methodAnnotated = SpringStereotypes.PROXIED_METHOD_ANNOTATED.test(resolvedMethod);
        boolean classAnnotated = SpringStereotypes.CLASS_LEVEL_PROXY_ANNOTATED.test(access.getTargetOwner());
        if (!methodAnnotated && !classAnnotated) {
            return false;
        }
        boolean interceptable = AsyncMethodsShouldHaveSupportedSignaturesRule.isInterceptable(resolvedMethod);
        if (!methodAnnotated && !interceptable) {
            return false;
        }
        if (interceptable
                && receivers
                        .computeIfAbsent(
                                access.getOriginOwner(),
                                type -> receiverEvidence.read(type, context.bytecode(), context))
                        .isProxyReceiver(access)) {
            return false;
        }
        return !(access instanceof JavaMethodCall call && TransactionJoin.joinsCallerTransaction(call, resolvedMethod));
    }

    private static boolean couldBeProxied(JavaClass owner, CodeUnitAccessTarget target, ContainerBeans beans) {
        if (owner.getModifiers().contains(JavaModifier.FINAL)
                && owner.getRawInterfaces().isEmpty()) {
            return false;
        }
        if (beans.isManaged(owner)
                || SpringStereotypes.CLASS_LEVEL_PROXY_ANNOTATED.test(owner)
                || SpringStereotypes.PROXIED_METHOD_ANNOTATED.test(owner)
                || SpringStereotypes.PROXIED_METHOD_ANNOTATED.test(target)) {
            return true;
        }
        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(owner)) {
            if (SpringStereotypes.PROXIED_METHOD_ANNOTATED.test(method)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The call, described by the function the developer wrote rather than by the {@code $default} bridge
     * or {@code $suspendImpl} helper that stands in for it. A finding naming a method that appears in no
     * source file cannot be acted on.
     */
    private static String describe(JavaCodeUnitAccess<?> access) {
        String description = access.getDescription();
        JavaCodeUnit origin = KotlinBytecode.unwrapSuspendImplOrigin(access.getOrigin());
        if (!origin.equals(access.getOrigin())) {
            description = description.replace(access.getOrigin().getFullName(), origin.getFullName());
        }
        if (!access.getOriginOwner().equals(access.getTargetOwner())) {
            return description;
        }
        Optional<JavaMethod> bridge = access.getTarget()
                .resolveMember()
                .filter(JavaMethod.class::isInstance)
                .map(JavaMethod.class::cast);
        if (bridge.isEmpty()) {
            return description;
        }
        String current = description;
        return KotlinBytecode.defaultArgumentDispatchTarget(bridge.get())
                .map(declared -> current.replace(bridge.get().getFullName(), declared.getFullName()))
                .orElse(current);
    }
}

/**
 * Flags services that depend directly on controllers.
 */
final class ServicesShouldNotDependOnControllersRule extends AbstractArchitectureRule {

    ServicesShouldNotDependOnControllersRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-006",
                "Services should not depend on controllers",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects @Service beans that depend on @Controller / @RestController classes, violating the expected"
                        + " layering.",
                "Keep service layer free of web concerns; dependencies should flow from controllers toward services,"
                        + " not back.",
                "https://www.archunit.org/userguide/html/000_Index.html#_layer_checks"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(SpringStereotypes.SERVICE_ANNOTATED, context))
                .should()
                .dependOnClassesThat(SpringStereotypes.CONTROLLER_ANNOTATED);
    }
}

/**
 * Flags exceptions that do not have an 'Exception' suffix.
 */
final class ExceptionsShouldBeNamedExceptionRule extends AbstractArchitectureRule {

    ExceptionsShouldBeNamedExceptionRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-010",
                "Exceptions should be named ending with Exception",
                ArchitectureCategory.CODING_PRACTICES,
                "INFO",
                "Detects classes extending Exception or RuntimeException that do not have names ending with"
                        + " 'Exception'. A nested variant of an exception hierarchy is exempt when an enclosing class"
                        + " carries the suffix, since it is already read as ClaimException.AlreadyAssigned at every call"
                        + " site.",
                "Rename the class to end with 'Exception' so its purpose is immediately clear, or nest it inside the"
                        + " exception type it specialises.",
                "https://docs.oracle.com/javase/tutorial/essential/exceptions/creating.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .that()
                .areAssignableTo(Exception.class)
                .should(new ArchCondition<JavaClass>("have a simple name ending with 'Exception'") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        context.evidence().observed();
                        events.add(new SimpleConditionEvent(
                                javaClass,
                                isNamedAsException(javaClass),
                                "Class " + javaClass.getName() + " does not end with 'Exception'"));
                    }
                })
                .as("Exceptions should be named ending with Exception");
    }

    /**
     * Whether the name identifies this class as an exception, reading the enclosing chain and not only the
     * simple name.
     *
     * <p>A nested variant of an exception hierarchy — the idiomatic shape of a Kotlin {@code sealed class},
     * and common enough in Java — is already named at the point of use: {@code ClaimException.AlreadyAssigned}
     * says what it is, and renaming it to {@code AlreadyAssignedException} would stutter as
     * {@code ClaimException.AlreadyAssignedException}. The rule exists so an exception's purpose is clear at
     * a glance, and here it already is.
     */
    private static boolean isNamedAsException(JavaClass javaClass) {
        Optional<JavaClass> current = Optional.of(javaClass);
        while (current.isPresent()) {
            if (current.get().getSimpleName().endsWith("Exception")) {
                return true;
            }
            current = current.get().getEnclosingClass();
        }
        return false;
    }
}

/**
 * Flags mutable or externally exposed loggers, with supported injection and abstract-base exceptions.
 *
 * <p>Container-managed injection points ({@code @Inject}/{@code @Autowired}/{@code @Resource}) are
 * exempt entirely: a field wired by the container is non-static by construction, so the idiomatic
 * Quarkus CDI pattern {@code @Inject Logger log;} is not a violation. See the Quarkus Logging guide's
 * injection section: https://quarkus.io/guides/logging#injection-of-a-configured-logger .
 *
 * <p>A {@code protected}, non-static, {@code final} logger declared in an abstract base class and
 * initialized via {@code LoggerFactory.getLogger(getClass())} is also accepted as an alternate valid
 * pattern: subclasses inherit the field and each logs under its own runtime class name, which requires
 * the field to be an instance (non-static) member. The SLF4J FAQ explicitly declines to recommend
 * static over instance loggers ("we no longer recommend one approach over the other") and documents
 * instance loggers as IOC-friendly: https://www.slf4j.org/faq.html#declared_static . This is
 * accepted alongside private final instance or static loggers. Mutable or externally exposed fields
 * still fail unless they match a supported injection or abstract-base pattern.
 */
final class LoggersShouldBePrivateStaticFinalRule extends AbstractArchitectureRule {

    private static final Set<String> CONTAINER_MANAGED_ANNOTATIONS = Set.of(
            "jakarta.inject.Inject",
            "javax.inject.Inject",
            "org.springframework.beans.factory.annotation.Autowired",
            "jakarta.annotation.Resource");

    LoggersShouldBePrivateStaticFinalRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-012",
                "Loggers should be private final or container-managed",
                ArchitectureCategory.CODING_PRACTICES,
                "LOW",
                "Detects logger fields (SLF4J, Log4j2, Commons Logging, JBoss Logging, java.util.logging, or Logback)"
                        + " that are not private and final; static is optional. Exempts container-managed injection points"
                        + " (@Inject/@Autowired/jakarta.annotation.Resource, e.g. Quarkus's `@Inject Logger log;`, and"
                        + " Quarkus @LoggerName JBoss logger fields) and a protected, non-static, final logger declared in"
                        + " an abstract base class and initialized via LoggerFactory.getLogger(getClass()) so each"
                        + " subclass logs under its own name.",
                "Make logger fields private and final; either static or instance loggers are valid. For a logger"
                        + " shared with subclasses, declare it protected, non-static, and final in an abstract base class,"
                        + " initialized with LoggerFactory.getLogger(getClass()). Container-managed logger injection"
                        + " points are exempt because the container wires them, not the class itself.",
                "https://www.slf4j.org/faq.html#declared_static"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return fields().that()
                .haveRawType("org.slf4j.Logger")
                .or()
                .haveRawType("java.util.logging.Logger")
                .or()
                .haveRawType("org.apache.logging.log4j.Logger")
                .or()
                .haveRawType("org.apache.commons.logging.Log")
                .or()
                .haveRawType("org.jboss.logging.Logger")
                .or()
                .haveRawType("ch.qos.logback.classic.Logger")
                .should(
                        new ArchCondition<JavaField>("be private and final; a container-managed injection"
                                + " point; or a protected instance logger in an abstract base class") {
                            @Override
                            public void check(JavaField field, ConditionEvents events) {
                                context.evidence().observed();
                                if (isContainerManagedInjectionPoint(field, context.platform())
                                        || isPrivateFinal(field)
                                        || isProtectedAbstractBaseClassLogger(field)) {
                                    return;
                                }
                                events.add(SimpleConditionEvent.violated(
                                        field,
                                        "Logger field " + field.getFullName()
                                                + " should be private and final, with static optional (or, for a"
                                                + " base-class logger shared with subclasses, protected, final, and"
                                                + " initialized via LoggerFactory.getLogger(getClass()) in an abstract"
                                                + " class)"));
                            }
                        })
                .allowEmptyShould(true);
    }

    private static boolean isContainerManagedInjectionPoint(JavaField field, ArchitecturePlatform platform) {
        if (platform == ArchitecturePlatform.STANDALONE) return false;
        return CONTAINER_MANAGED_ANNOTATIONS.stream().anyMatch(field::isAnnotatedWith)
                || (platform == ArchitecturePlatform.QUARKUS
                        && field.getRawType().getName().equals("org.jboss.logging.Logger")
                        && field.isAnnotatedWith("io.quarkus.logging.LoggerName")
                        && !field.isAnnotatedWith("jakarta.enterprise.inject.Produces")
                        && !field.getModifiers().contains(JavaModifier.STATIC)
                        && !field.getModifiers().contains(JavaModifier.FINAL));
    }

    private static boolean isPrivateFinal(JavaField field) {
        Set<JavaModifier> modifiers = field.getModifiers();
        return modifiers.contains(JavaModifier.PRIVATE) && modifiers.contains(JavaModifier.FINAL);
    }

    private static boolean isProtectedAbstractBaseClassLogger(JavaField field) {
        Set<JavaModifier> modifiers = field.getModifiers();
        if (!modifiers.contains(JavaModifier.PROTECTED)
                || modifiers.contains(JavaModifier.STATIC)
                || !modifiers.contains(JavaModifier.FINAL)) {
            return false;
        }
        if (!field.getOwner().getModifiers().contains(JavaModifier.ABSTRACT)) {
            return false;
        }
        return field.getAccessesToSelf().stream()
                .filter(access -> access.getAccessType() == JavaFieldAccess.AccessType.SET)
                .map(JavaFieldAccess::getOrigin)
                .anyMatch(LoggersShouldBePrivateStaticFinalRule::callsGetClass);
    }

    private static boolean callsGetClass(JavaCodeUnit origin) {
        return origin.getMethodCallsFromSelf().stream()
                .anyMatch(call -> call.getTarget().getName().equals("getClass")
                        && call.getTarget().getRawParameterTypes().isEmpty());
    }
}

/**
 * Flags accidental dependencies from application classes to test-only APIs.
 */
final class NoTestFrameworkDependenciesRule extends AbstractArchitectureRule {

    NoTestFrameworkDependenciesRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-CODE-013",
                        "Application classes should not depend on test frameworks",
                        ArchitectureCategory.CODING_PRACTICES,
                        "MEDIUM",
                        "Detects dependencies from application classes to common test-only APIs such as JUnit, TestNG,"
                                + " Mockito, MockK, AssertJ, Hamcrest, Spring Test and Mock, Spring Security Test,"
                                + " Spring Boot Test, Reactor Test, Testcontainers, Quarkus's @QuarkusTest, or RestAssured."
                                + " Classes compiled into a local test output directory (target/test-classes,"
                                + " build/classes/*/test), which are on the classpath when the application runs from its tests,"
                                + " are not judged.",
                        "Move test helpers and assertions to test sources; production code should not depend on test"
                                + " frameworks.",
                        "https://maven.apache.org/guides/introduction/introduction-to-dependency-mechanism.html#Dependency_Scope"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(new DescribedPredicate<JavaClass>("are not compiled into a local test output directory") {
                    @Override
                    public boolean test(JavaClass javaClass) {
                        return !isTestOutput(javaClass);
                    }
                })
                .and(observed(DescribedPredicate.alwaysTrue(), context))
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.junit..",
                        "org.mockito..",
                        "org.assertj..",
                        "org.hamcrest..",
                        "org.springframework.boot.test..",
                        "org.springframework.test..",
                        "org.springframework.mock..",
                        "org.springframework.security.test..",
                        "reactor.test..",
                        "org.testng..",
                        "io.mockk..",
                        "org.testcontainers..",
                        "io.quarkus.test..",
                        "io.restassured..");
    }

    /**
     * Whether the class file sits in a recognized local test output directory, for example under
     * {@code spring-boot:test-run} or Gradle's {@code bootTestRun}. Archives and unknown layouts stay judged.
     */
    static boolean isTestOutput(JavaClass javaClass) {
        return ArchitectureRuleSupport.isTestOutput(javaClass);
    }
}

/**
 * Flags repository beans that depend on service beans, which reverses the usual persistence-to-
 * domain dependency direction.
 */
final class RepositoriesShouldNotDependOnServicesRule extends AbstractArchitectureRule {

    RepositoriesShouldNotDependOnServicesRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-007",
                "Repositories should not depend on services",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects @Repository beans that depend directly on @Service beans, coupling persistence code back to"
                        + " business services.",
                "Keep repository beans focused on persistence concerns; dependencies should flow from services toward"
                        + " repositories, not back.",
                "https://www.archunit.org/userguide/html/000_Index.html#_layer_checks"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(SpringStereotypes.REPOSITORY_ANNOTATED, context))
                .should()
                .dependOnClassesThat(SpringStereotypes.SERVICE_ANNOTATED);
    }
}

/**
 * Flags service and repository beans that depend on servlet or reactive web request/response
 * infrastructure.
 */
final class ServicesAndRepositoriesShouldNotDependOnServletTypesRule extends AbstractArchitectureRule {

    ServicesAndRepositoriesShouldNotDependOnServletTypesRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-008",
                "Services and repositories should not depend on web request types",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects @Service or @Repository beans that depend on servlet or reactive Spring web request types."
                        + " Exception types in those packages, such as ResponseStatusException, are not request state"
                        + " and are not reported.",
                "Extract request data in the web layer and pass plain application values into services and"
                        + " repositories.",
                "https://www.archunit.org/userguide/html/000_Index.html#_layer_checks"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(SpringStereotypes.SERVICE_OR_REPOSITORY_ANNOTATED, context))
                .should()
                .dependOnClassesThat(JavaClass.Predicates.resideInAnyPackage(
                                "jakarta.servlet..",
                                "javax.servlet..",
                                "org.springframework.web.context.request..",
                                "org.springframework.web.reactive.function.server..",
                                "org.springframework.web.server..",
                                "org.springframework.http.server.reactive..")
                        .and(DescribedPredicate.not(JavaClass.Predicates.assignableTo(Throwable.class)))
                        .as("are web request types (excluding exceptions)"));
    }
}

/**
 * Flags transaction annotations on interfaces, which Spring recommends avoiding because behaviour
 * differs between proxy modes and can be silently ignored with AspectJ weaving. Spring Data repository
 * interfaces and their inherited fragments are exempt on Spring because repository proxies read their
 * transaction declarations.
 */
final class TransactionalAnnotationsShouldNotBeDeclaredOnInterfacesRule extends AbstractArchitectureRule {

    TransactionalAnnotationsShouldNotBeDeclaredOnInterfacesRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-009",
                        "Transactional annotations should not be declared on interfaces",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "MEDIUM",
                        "Detects @Transactional on interfaces or interface methods, excluding Spring Data repositories"
                                + " and their inherited fragments on Spring.",
                        "Declare transaction semantics on concrete implementation classes or methods so proxy and"
                                + " weaving modes behave consistently. Spring Data repository interfaces and their"
                                + " inherited fragments are supported transaction declaration sites; see"
                                + " https://docs.spring.io/spring-data/jpa/reference/jpa/transactions.html#transactional-query-methods",
                        "https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        Set<JavaClass> repositoryInterfaces = springDataRepositoryInterfaces(context);
        return classes()
                .should(new ArchCondition<JavaClass>("not declare @Transactional on interfaces") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        if (!javaClass.isInterface() || repositoryInterfaces.contains(javaClass)) {
                            return;
                        }
                        context.evidence().observed();
                        if (hasTransactionalAnnotation(javaClass)) {
                            events.add(SimpleConditionEvent.violated(
                                    javaClass,
                                    "Interface " + javaClass.getName() + " is annotated with @Transactional"));
                        }
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (hasTransactionalAnnotation(method)) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Interface method " + method.getFullName()
                                                + " is annotated with @Transactional"));
                            }
                        }
                    }
                })
                .as("Transactional annotations should not be declared on interfaces");
    }

    private static Set<JavaClass> springDataRepositoryInterfaces(ArchitectureContext context) {
        if (context.platform() != ArchitecturePlatform.SPRING) {
            return Set.of();
        }
        Set<JavaClass> repositoryInterfaces = new HashSet<>();
        for (JavaClass javaClass : context.classes()) {
            if (javaClass.isInterface() && isSpringDataRepository(javaClass)) {
                repositoryInterfaces.add(javaClass);
                repositoryInterfaces.addAll(javaClass.getAllRawInterfaces());
            }
        }
        return repositoryInterfaces;
    }

    private static boolean isSpringDataRepository(JavaClass javaClass) {
        return javaClass.isAssignableTo("org.springframework.data.repository.Repository")
                || hasRepositoryDefinition(javaClass)
                || javaClass.getAllRawInterfaces().stream()
                        .anyMatch(TransactionalAnnotationsShouldNotBeDeclaredOnInterfacesRule::hasRepositoryDefinition);
    }

    private static boolean hasRepositoryDefinition(JavaClass javaClass) {
        return javaClass.isMetaAnnotatedWith("org.springframework.data.repository.RepositoryDefinition");
    }

    private static boolean hasTransactionalAnnotation(CanBeAnnotated annotated) {
        return annotated.isAnnotatedWith(SpringStereotypes.TRANSACTIONAL)
                || annotated.isAnnotatedWith(SpringStereotypes.JAKARTA_TRANSACTIONAL);
    }
}

/**
 * Flags methods annotated with proxy-driven annotations that the runtime's proxy mechanism cannot
 * actually intercept.
 *
 * <p>Spring Boot's default class-based proxies support public, protected, and package-private
 * methods. Private, static, and final methods still cannot be intercepted. Interface-based proxies
 * remain public-only, so accepting non-public methods avoids false positives for the default while
 * the recommendation calls out that portability caveat.
 *
 * <p>Quarkus Arc additionally supports intercepted static methods and transforms final intercepted
 * methods by default, so only private methods are reported there.</p>
 */
final class ProxiedMethodsShouldNotBePrivateOrStaticRule extends AbstractArchitectureRule {

    ProxiedMethodsShouldNotBePrivateOrStaticRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-010",
                "Proxy-driven methods should be interceptable",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects proxy-driven annotations (@Transactional, @Async, Spring cache operations, @Retryable,"
                        + " @ConcurrencyLimit, or method security such as @PreAuthorize) on methods the active runtime"
                        + " cannot intercept. Spring class-based proxies cannot intercept private, static, or final"
                        + " methods. Quarkus Arc cannot intercept"
                        + " private methods, but supports static interception and transforms final intercepted methods by"
                        + " default.",
                "Use a non-private, non-static, non-final method for portable Spring proxy behaviour; keep it public"
                        + " when the application uses interface-based JDK proxies. In Kotlin, classes and members are"
                        + " final by default: mark them open, or apply the kotlin-spring compiler plugin, which opens"
                        + " Spring-annotated classes for you. On Quarkus, avoid private interceptor-bound methods.",
                "https://docs.spring.io/spring-framework/reference/core/aop/proxying.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("not declare unproxyable proxy-driven methods") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (!SpringStereotypes.PROXIED_METHOD_ANNOTATED.test(method)) continue;
                            context.evidence().observed();
                            proxyabilityProblem(method, context.platform())
                                    .ifPresent(reason -> events.add(SimpleConditionEvent.violated(
                                            method,
                                            "Method " + method.getFullName()
                                                    + " is annotated with a proxy-driven annotation but is "
                                                    + reason)));
                        }
                    }
                })
                .as("Proxy-driven methods should be publicly overridable");
    }

    /**
     * Returns the visibility/modifier problem preventing this method's proxy annotation from being
     * honoured, if any. Spring's own annotations are held to Spring's stricter "public only" bar;
     * a method annotated only with the portable {@code jakarta.transaction.Transactional} is held to
     * the more permissive bar a CDI client proxy actually supports.
     */
    private static Optional<String> proxyabilityProblem(JavaMethod method, ArchitecturePlatform platform) {
        boolean springAnnotated = method.isAnnotatedWith(SpringStereotypes.TRANSACTIONAL)
                || method.isAnnotatedWith(SpringStereotypes.ASYNC)
                || SpringStereotypes.CACHE_OPERATION_ANNOTATED.test(method)
                || SpringStereotypes.RESILIENCE_ANNOTATED.test(method)
                || SpringStereotypes.METHOD_SECURITY_ANNOTATED.test(method);
        if (springAnnotated && platform == ArchitecturePlatform.SPRING) {
            return visibilityProblem(method, false);
        }
        // Portable Jakarta interceptor bindings: Arc intercepts static methods and transforms final ones.
        if (method.isAnnotatedWith(SpringStereotypes.JAKARTA_TRANSACTIONAL)
                || method.isAnnotatedWith(SpringStereotypes.ROLES_ALLOWED)) {
            return visibilityProblem(method, platform == ArchitecturePlatform.QUARKUS);
        }
        return Optional.empty();
    }

    /**
     * @param quarkus whether Arc's static-interception and final-method transformation semantics apply
     */
    private static Optional<String> visibilityProblem(JavaMethod method, boolean quarkus) {
        Set<JavaModifier> modifiers = method.getModifiers();
        List<String> problems = new ArrayList<>();
        if (modifiers.contains(JavaModifier.PRIVATE)) {
            problems.add("private");
        }
        if (!quarkus && modifiers.contains(JavaModifier.STATIC)) {
            problems.add("static");
        }
        if (!quarkus && modifiers.contains(JavaModifier.FINAL)) {
            problems.add("final");
        }
        return problems.isEmpty() ? Optional.empty() : Optional.of(String.join(" and ", problems));
    }
}

/**
 * Flags {@code @Async} methods with unsupported return types. Spring Framework 7's
 * {@code AsyncExecutionAspectSupport.doSubmit} accepts only {@code Future} variants, {@code void}, and
 * {@code kotlin.Unit}, and throws {@code IllegalArgumentException} on every proxied invocation of anything else,
 * including a Kotlin suspending function, whose raw return type is {@code Object}.
 *
 * <p>Only methods a class-based proxy can intercept are judged: a private, static, or final method never reaches
 * the interceptor, so it cannot throw, and ARCH-SPRING-010 already reports its ignored annotation.</p>
 */
final class AsyncMethodsShouldHaveSupportedSignaturesRule extends AbstractArchitectureRule {

    AsyncMethodsShouldHaveSupportedSignaturesRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-011",
                        "Async methods should return void or Future",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "HIGH",
                        "Detects interceptable @Async methods (on the method or declaring class) that return a type"
                                + " other than void or java.util.concurrent.Future, including Kotlin suspending functions."
                                + " Spring's async interceptor throws IllegalArgumentException on every such call.",
                        "Use void for fire-and-forget async work, or return Future/CompletableFuture when callers need"
                                + " a result. In Kotlin, launch the work in a coroutine (for example"
                                + " withContext(Dispatchers.IO)) instead of annotating a suspending function with @Async.",
                        "https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/scheduling/annotation/Async.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("declare only supported @Async method signatures") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        boolean asyncClass = SpringStereotypes.ASYNC_ANNOTATED.test(javaClass);
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (!asyncClass && !SpringStereotypes.ASYNC_ANNOTATED.test(method)) {
                                continue;
                            }
                            if (!isInterceptable(method)) {
                                continue;
                            }
                            context.evidence().observed();
                            if (KotlinBytecode.isSuspendFunction(method)) {
                                // Unlike @Scheduled, Spring's async interceptor has no coroutine bridge: the raw
                                // Object return type is rejected before the continuation is ever resumed.
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Async method " + method.getFullName()
                                                + " is a Kotlin suspending function; Spring's @Async interceptor"
                                                + " throws IllegalArgumentException on every call"));
                            } else if (!returnsVoidOrFuture(method)) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Async method " + method.getFullName()
                                                + " returns "
                                                + method.getRawReturnType().getName()
                                                + " instead of void or java.util.concurrent.Future; Spring's @Async"
                                                + " interceptor throws IllegalArgumentException on every call"));
                            }
                        }
                    }
                })
                .as("Async methods should return void or Future");
    }

    static boolean returnsVoidOrFuture(JavaMethod method) {
        JavaClass returnType = method.getRawReturnType();
        return returnType.isEquivalentTo(void.class)
                || KotlinBytecode.isUnit(returnType.getName())
                || returnType.isAssignableTo(java.util.concurrent.Future.class);
    }

    static boolean isInterceptable(JavaMethod method) {
        Set<JavaModifier> modifiers = method.getModifiers();
        return !modifiers.contains(JavaModifier.PRIVATE)
                && !modifiers.contains(JavaModifier.STATIC)
                && !modifiers.contains(JavaModifier.FINAL);
    }

    static boolean isReportedByArchSpring011(JavaMethod method) {
        return isInterceptable(method) && (KotlinBytecode.isSuspendFunction(method) || !returnsVoidOrFuture(method));
    }
}

/**
 * Checks source signatures, not runtime scheduler activation or custom reactive adapter registrations.
 * Spring supports deferred reactive types and suspend functions (including value-returning ones).
 * A registered non-deferred adapter is rejected, unlike an ordinary ignored synchronous return value.
 */
final class ScheduledMethodsShouldHaveSupportedSignaturesRule extends AbstractArchitectureRule {

    private static final String SCHEDULES = "org.springframework.scheduling.annotation.Schedules";
    private static final Set<String> DEFERRED_TYPES = Set.of(
            "org.reactivestreams.Publisher",
            "java.util.concurrent.Flow$Publisher",
            "reactor.core.publisher.Mono",
            "reactor.core.publisher.Flux",
            "io.reactivex.rxjava3.core.Flowable",
            "io.reactivex.rxjava3.core.Observable",
            "io.reactivex.rxjava3.core.Single",
            "io.reactivex.rxjava3.core.Maybe",
            "io.reactivex.rxjava3.core.Completable",
            "kotlinx.coroutines.flow.Flow",
            "kotlinx.coroutines.Deferred",
            "io.smallrye.mutiny.Uni",
            "io.smallrye.mutiny.Multi");

    ScheduledMethodsShouldHaveSupportedSignaturesRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-012",
                "Scheduled methods should have supported signatures",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Reviews direct, repeated and composed @Scheduled signatures: source parameters, non-deferred"
                        + " CompletionStage returns, and non-void returns not recognized as standard reactive types."
                        + " Kotlin suspend results are supported. Runtime adapters and scheduling activation are not"
                        + " inspected.",
                "Declare scheduled methods without source parameters. Use void/Unit, a Kotlin suspend function (with"
                        + " kotlinx-coroutines-reactor), or a supported deferred reactive type. CompletionStage is not"
                        + " deferred by Spring's standard adapter; ordinary synchronous values are ignored. Verify custom"
                        + " adapters separately.",
                "https://docs.spring.io/spring-framework/reference/integration/scheduling.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("declare only supported @Scheduled method signatures") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (hasSchedule(method.getAnnotations(), new HashSet<>())) {
                                context.evidence().observed();
                                checkParameters(method, events);
                                checkReturnType(method, events);
                            }
                        }
                    }
                })
                .as("Scheduled methods should have supported signatures");
    }

    static boolean hasSchedule(Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visitedTypes) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (name.equals(SpringStereotypes.SCHEDULED)) {
                return true;
            }
            if (name.equals(SCHEDULES)) {
                Object value = annotation.get("value").orElse(null);
                if (value instanceof JavaAnnotation<?>[] schedules && schedules.length > 0) {
                    return true;
                }
            } else if (visitedTypes.add(name)
                    && hasSchedule(annotation.getRawType().getAnnotations(), visitedTypes)) {
                return true;
            }
        }
        return false;
    }

    private static void checkParameters(JavaMethod method, ConditionEvents events) {
        int sourceParameters = method.getRawParameterTypes().size() - (isSuspendFunction(method) ? 1 : 0);
        if (sourceParameters > 0) {
            events.add(SimpleConditionEvent.violated(
                    method,
                    "Scheduled method " + method.getFullName()
                            + " declares parameters, but Spring invokes @Scheduled methods without arguments"));
        }
    }

    private static void checkReturnType(JavaMethod method, ConditionEvents events) {
        if (isSuspendFunction(method)) {
            return;
        }
        JavaClass returnType = method.getRawReturnType();
        if (returnType.isEquivalentTo(void.class)
                || KotlinBytecode.isUnit(returnType.getName())
                || isKnownReactiveReturnType(returnType)) {
            return;
        }
        events.add(SimpleConditionEvent.violated(
                method,
                "Scheduled method " + method.getFullName()
                        + " returns " + returnType.getName()
                        + (returnType.isAssignableTo(java.util.concurrent.CompletionStage.class)
                                ? "; Spring's standard CompletionStage adapter is non-deferred and is rejected for"
                                        + " reactive scheduling when active; without that adapter the return value is"
                                        + " ignored"
                                : "; not recognized as a standard deferred reactive type; synchronous @Scheduled"
                                        + " return values are ignored (custom adapters are not inspected)")));
    }

    private static boolean isKnownReactiveReturnType(JavaClass returnType) {
        return DEFERRED_TYPES.stream().anyMatch(returnType::isAssignableTo);
    }

    private static boolean isSuspendFunction(JavaMethod method) {
        return KotlinBytecode.isKotlinClass(method.getOwner())
                && method.getRawReturnType().isEquivalentTo(Object.class)
                && KotlinBytecode.isSuspendFunction(method);
    }
}

/**
 * Flags {@code @Async} usage in configuration classes, which Spring explicitly does not support.
 */
final class AsyncShouldNotBeUsedInConfigurationClassesRule extends AbstractArchitectureRule {

    AsyncShouldNotBeUsedInConfigurationClassesRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-013",
                        "Async should not be used in configuration classes",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "MEDIUM",
                        "Detects @Async on @Configuration classes (including composed configuration annotations) or"
                                + " methods declared within them.",
                        "Move asynchronous work to a regular Spring bean; @Async is not supported on methods declared"
                                + " in @Configuration classes.",
                        "https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/scheduling/annotation/Async.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("not use @Async in @Configuration classes") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        if (!SpringStereotypes.CONFIGURATION_ANNOTATED.test(javaClass)
                                && !javaClass.isMetaAnnotatedWith(SpringStereotypes.CONFIGURATION)) {
                            return;
                        }
                        context.evidence().observed();
                        if (SpringStereotypes.ASYNC_ANNOTATED.test(javaClass)) {
                            events.add(SimpleConditionEvent.violated(
                                    javaClass,
                                    "Configuration class " + javaClass.getName() + " is annotated with @Async"));
                        }
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (SpringStereotypes.ASYNC_ANNOTATED.test(method)) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Configuration method " + method.getFullName() + " is annotated with @Async"));
                            }
                        }
                    }
                })
                .as("Async should not be used in configuration classes");
    }
}

/**
 * Flags use of {@code AopContext.currentProxy()}, which couples application code directly to
 * Spring AOP internals and requires exposing proxies.
 */
final class NoAopContextCurrentProxyRule extends AbstractArchitectureRule {

    NoAopContextCurrentProxyRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-014",
                "Classes should not call AopContext.currentProxy",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "LOW",
                "Detects calls to AopContext.currentProxy(), which couples code to Spring AOP proxy internals.",
                "Prefer refactoring to avoid self-invocation, or inject a self-reference when a proxy call is truly"
                        + " required.",
                "https://docs.spring.io/spring-framework/reference/core/aop/proxying.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noClasses()
                .that(observed(DescribedPredicate.alwaysTrue(), context))
                .should()
                .callMethodWhere(new DescribedPredicate<JavaMethodCall>("AopContext.currentProxy() is called") {
                    @Override
                    public boolean test(JavaMethodCall call) {
                        MethodCallTarget target = call.getTarget();
                        return target.getName().equals("currentProxy")
                                && target.getOwner().getName().equals("org.springframework.aop.framework.AopContext");
                    }
                })
                .as("Classes should not call AopContext.currentProxy()");
    }
}

/**
 * Flags {@code public static} fields that are not {@code final}, which expose shared, globally
 * reachable mutable state.
 */
final class NoPublicMutableStaticFieldsRule extends AbstractArchitectureRule {

    NoPublicMutableStaticFieldsRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-014",
                "Classes should not have public mutable static fields",
                ArchitectureCategory.CODING_PRACTICES,
                "MEDIUM",
                "Detects public static fields that are not final, which expose shared, globally reachable mutable"
                        + " state.",
                "Make the field final so it cannot be reassigned, reduce its visibility, or move the mutable state"
                        + " into a managed bean.",
                "https://www.oracle.com/java/technologies/javase/seccodeguide.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return noFields()
                .that()
                .areStatic()
                .and()
                .areNotFinal()
                .and(observed(DescribedPredicate.alwaysTrue(), context))
                .should()
                .bePublic()
                .as("Classes should not have public mutable static fields")
                .allowEmptyShould(true);
    }
}

/**
 * Flags utility classes (classes that expose only static members) that are not {@code final} or that
 * allow instantiation through a non-private constructor.
 */
final class UtilityClassesShouldBeFinalWithPrivateConstructorRule extends AbstractArchitectureRule {

    UtilityClassesShouldBeFinalWithPrivateConstructorRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-015",
                "Utility classes should be final with a private constructor",
                ArchitectureCategory.CODING_PRACTICES,
                "LOW",
                "Detects classes that expose only static members but are not final or can be instantiated through a"
                        + " non-private constructor.",
                "Make utility classes final and give them a single private constructor so they cannot be instantiated"
                        + " or subclassed.",
                "https://www.oracle.com/java/technologies/javase/seccodeguide.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(
                        new ArchCondition<JavaClass>(
                                "be final with a private constructor when only static members are exposed") {
                            @Override
                            public void check(JavaClass javaClass, ConditionEvents events) {
                                if (!isUtilityClass(javaClass, context)) {
                                    return;
                                }
                                context.evidence().observed();
                                if (!javaClass.getModifiers().contains(JavaModifier.FINAL)) {
                                    events.add(SimpleConditionEvent.violated(
                                            javaClass, "Utility class " + javaClass.getName() + " is not final"));
                                }
                                for (JavaConstructor constructor :
                                        ArchitectureRuleSupport.declaredConstructors(javaClass)) {
                                    if (!constructor.getModifiers().contains(JavaModifier.PRIVATE)) {
                                        events.add(SimpleConditionEvent.violated(
                                                constructor,
                                                "Utility class " + javaClass.getName()
                                                        + " has a non-private constructor "
                                                        + constructor.getFullName()));
                                    }
                                }
                            }
                        })
                .as("Utility classes should be final with a private constructor");
    }

    private static boolean isUtilityClass(JavaClass javaClass, ArchitectureContext context) {
        if (KotlinBytecode.isCompilerGenerated(javaClass)) {
            // Kotlin file facades (FooKt), companion holders, DefaultImpls and WhenMappings tables are
            // emitted by the compiler, so their finality and constructors are not the author's to change.
            return false;
        }
        if (javaClass.isInterface()
                || javaClass.isEnum()
                || javaClass.isRecord()
                || javaClass.isAnonymousClass()
                || javaClass.isLocalClass()
                || javaClass.getModifiers().contains(JavaModifier.ABSTRACT)) {
            return false;
        }
        if (!javaClass
                        .getRawSuperclass()
                        .map(superclass -> superclass.isEquivalentTo(Object.class))
                        .orElse(true)
                || !javaClass.getRawInterfaces().isEmpty()
                || !ArchitectureRuleSupport.observedSubclasses(javaClass, context.classes())
                        .isEmpty()) {
            return false;
        }
        if (context.platform() != ArchitecturePlatform.STANDALONE
                && (ContainerBeans.isAnnotatedBean(javaClass) || ContainerBeans.declaresFactoryMethods(javaClass))) {
            // Beans and @Bean / CDI producer holders are container infrastructure, not utility classes: the
            // container instantiates them, and @Configuration classes must stay subclassable for CGLIB.
            return false;
        }
        boolean hasStaticMethod = false;
        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
            if (method.getModifiers().contains(JavaModifier.STATIC)) {
                if (method.getName().equals("main")) {
                    return false; // application/entry-point classes are not utility classes
                }
                hasStaticMethod = true;
            } else {
                return false; // an instance method means the class is not a pure utility holder
            }
        }
        if (!hasStaticMethod) {
            return false;
        }
        for (JavaField field : ArchitectureRuleSupport.declaredFields(javaClass)) {
            if (!field.getModifiers().contains(JavaModifier.STATIC)) {
                return false; // instance state means the class is not a pure utility holder
            }
        }
        return true;
    }
}

/**
 * Flags {@code @ConfigurationProperties} classes whose instance fields are not {@code final}, which
 * makes their bound configuration mutable. Spring Boot favours immutable configuration through
 * records or constructor binding.
 */
final class ConfigurationPropertiesShouldBeImmutableRule extends AbstractArchitectureRule {

    ConfigurationPropertiesShouldBeImmutableRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-015",
                        "Configuration properties classes should be immutable",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "INFO",
                        "Detects @ConfigurationProperties classes with non-final instance fields instead of immutable"
                                + " constructor binding or records.",
                        "Bind configuration through a record or constructor with final fields so configuration state"
                                + " is immutable; Spring Boot favours immutable @ConfigurationProperties.",
                        "https://docs.spring.io/spring-boot/reference/features/external-config.html#features.external-config.typesafe-configuration-properties.constructor-binding"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return fields().that()
                .areDeclaredInClassesThat(SpringStereotypes.CONFIGURATION_PROPERTIES_ANNOTATED)
                .and()
                .areNotStatic()
                .and(observed(DescribedPredicate.alwaysTrue(), context))
                .should()
                .beFinal()
                .as("Configuration properties classes should be immutable")
                .allowEmptyShould(true);
    }
}

/**
 * Flags direct calls between {@code @Bean} methods declared in the same class when that class is not
 * a full {@code @Configuration(proxyBeanMethods=true)}. In lite mode such a call is a plain method
 * invocation, so the Spring container does not intercept it. Calling a sibling factory method creates
 * a new instance rather than resolving the container-managed bean; whether that is a duplicate singleton
 * or another unmanaged object depends on the factory method's scope and implementation.
 */
final class LiteModeBeanMethodsShouldNotCallSiblingBeanMethodsRule extends AbstractArchitectureRule {

    LiteModeBeanMethodsShouldNotCallSiblingBeanMethodsRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-017",
                        "Lite-mode @Bean methods should not call sibling @Bean methods",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "HIGH",
                        "Detects direct calls between @Bean methods declared in the same class when that class is not"
                                + " a full @Configuration(proxyBeanMethods=true) (including @AutoConfiguration and"
                                + " composed proxyBeanMethods=false annotations), or when the target sibling @Bean"
                                + " method is static (which CGLIB cannot intercept). The call is a plain Java"
                                + " invocation that bypasses the container, so it creates whatever the factory method"
                                + " returns instead of resolving the managed bean.",
                        "Declare the class as @Configuration (the default proxyBeanMethods=true) with non-static @Bean"
                                + " methods, or pass the dependency as a @Bean method parameter instead of calling the"
                                + " sibling @Bean method directly.",
                        "https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/context/annotation/Bean.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("not call sibling @Bean methods from lite-mode @Bean methods") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        Set<JavaMethod> beanMethods = new HashSet<>();
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (SpringStereotypes.BEAN_ANNOTATED.test(method)) {
                                beanMethods.add(method);
                            }
                        }
                        if (beanMethods.isEmpty()) {
                            return;
                        }
                        boolean fullConfiguration = isFullConfiguration(javaClass);
                        if (fullConfiguration
                                && beanMethods.stream()
                                        .noneMatch(
                                                method -> method.getModifiers().contains(JavaModifier.STATIC))) {
                            return;
                        }
                        context.evidence().observed();
                        for (JavaMethod beanMethod : beanMethods) {
                            for (JavaMethodCall call : beanMethod.getMethodCallsFromSelf()) {
                                if (!call.getOriginOwner().equals(call.getTargetOwner())) {
                                    continue;
                                }
                                Optional<JavaMethod> target = call.getTarget().resolveMember();
                                if (target.isEmpty()) {
                                    context.evidence().markRequiredUnknown();
                                    continue;
                                }
                                JavaMethod targetMethod = target.get();
                                if (ArchitectureRuleSupport.isCompilerGenerated(targetMethod)) {
                                    targetMethod = KotlinBytecode.defaultArgumentDispatchTarget(targetMethod)
                                            .orElse(null);
                                    if (targetMethod == null) {
                                        continue;
                                    }
                                }
                                if (targetMethod.equals(beanMethod) || !beanMethods.contains(targetMethod)) {
                                    continue;
                                }
                                if (fullConfiguration
                                        && !targetMethod.getModifiers().contains(JavaModifier.STATIC)) {
                                    continue;
                                }
                                events.add(SimpleConditionEvent.violated(
                                        call,
                                        "@Bean method " + beanMethod.getFullName()
                                                + " directly calls sibling @Bean method " + targetMethod.getFullName()
                                                + (fullConfiguration
                                                        ? " (declared static, which CGLIB cannot intercept)"
                                                        : " in lite mode")
                                                + ", bypassing the Spring container"));
                            }
                        }
                    }
                })
                .as("Lite-mode @Bean methods should not call sibling @Bean methods");
    }

    private static boolean isFullConfiguration(JavaClass javaClass) {
        boolean configuration = javaClass.isAnnotatedWith(SpringStereotypes.CONFIGURATION)
                || javaClass.isMetaAnnotatedWith(SpringStereotypes.CONFIGURATION);
        return configuration && !proxyBeanMethodsExplicitlyDisabled(javaClass);
    }

    private static boolean proxyBeanMethodsExplicitlyDisabled(JavaClass javaClass) {
        return hasProxyBeanMethodsDisabled(javaClass.getAnnotations(), new HashSet<>());
    }

    private static boolean hasProxyBeanMethodsDisabled(
            Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            JavaClass rawType = annotation.getRawType();
            String type = rawType.getName();
            if (type.equals(SpringStereotypes.AUTO_CONFIGURATION)) {
                return true;
            }
            if (type.equals(SpringStereotypes.CONFIGURATION)
                    || type.equals(SpringStereotypes.SPRING_BOOT_APPLICATION)
                    || type.equals(SpringStereotypes.SPRING_BOOT_CONFIGURATION)) {
                Object value = annotation.get("proxyBeanMethods").orElse(Boolean.TRUE);
                if (Boolean.FALSE.equals(value)) {
                    return true;
                }
            } else if (Boolean.FALSE.equals(annotation.get("proxyBeanMethods").orElse(null))) {
                return true;
            }
            if (visited.add(type) && hasProxyBeanMethodsDisabled(rawType.getAnnotations(), visited)) {
                return true;
            }
        }
        return false;
    }
}

/**
 * Flags {@code @PostConstruct} / {@code @PreDestroy} lifecycle callbacks that are also annotated with
 * a proxy-driven annotation ({@code @Transactional}, {@code @Async}, or a Spring cache operation).
 * Spring
 * invokes lifecycle callbacks before the bean is wrapped in its proxy (and after it is unwrapped at
 * destruction), so the proxy behaviour never applies.
 */
final class LifecycleCallbacksShouldNotBeProxyDrivenRule extends AbstractArchitectureRule {

    LifecycleCallbacksShouldNotBeProxyDrivenRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-018",
                "Lifecycle callbacks should not be proxy-driven",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "HIGH",
                "Detects @PostConstruct or @PreDestroy methods that are also annotated with @Transactional, @Async,"
                        + " @Cacheable, @CachePut, @CacheEvict, or @Caching. The proxy is not active during bean"
                        + " initialization or destruction, so the transactional, asynchronous, or caching behaviour is"
                        + " silently lost.",
                "Move the transactional, asynchronous, or cached work to a separate proxied bean method and invoke it"
                        + " after initialization rather than annotating the lifecycle callback itself.",
                "https://docs.spring.io/spring-framework/reference/core/aop/proxying.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("not annotate lifecycle callbacks with proxy-driven annotations") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (SpringStereotypes.LIFECYCLE_CALLBACK_ANNOTATED.test(method)) {
                                context.evidence().observed();
                                if (!SpringStereotypes.PROXIED_METHOD_ANNOTATED.test(method)) continue;
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Lifecycle callback " + method.getFullName()
                                                + " is annotated with a proxy-driven annotation"
                                                + " (@Transactional, @Async, or a Spring cache operation),"
                                                + " which does not apply during initialization or"
                                                + " destruction"));
                            }
                        }
                    }
                })
                .as("Lifecycle callbacks should not be proxy-driven");
    }
}

/**
 * Flags methods annotated with both {@code @Async} and {@code @Transactional}. The transaction runs
 * on the async worker thread, so the caller's transaction and security context do not propagate and
 * the returned {@code Future} completes outside the transaction boundary; the combination is usually
 * unintended.
 *
 * <p>A transactional event listener that runs after the publishing transaction completed is the
 * exception: {@code @Async} plus {@code @Transactional(propagation = REQUIRES_NEW)} plus
 * {@code @TransactionalEventListener} is exactly what Spring Modulith's
 * {@code @ApplicationModuleListener} composes, and not joining the publisher's transaction is the
 * point of that shape — by the time the listener runs there is no transaction left to join. Such
 * methods are not reported. A {@code BEFORE_COMMIT} listener still is: there the publishing
 * transaction is genuinely still open while the listener runs on another thread.</p>
 */
final class AsyncAndTransactionalShouldNotBeCombinedRule extends AbstractArchitectureRule {

    private static final String BEFORE_COMMIT_PHASE = "BEFORE_COMMIT";

    // The default phase of @TransactionalEventListener, and the phase @ApplicationModuleListener fixes.
    private static final String AFTER_COMMIT_PHASE = "AFTER_COMMIT";

    AsyncAndTransactionalShouldNotBeCombinedRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-019",
                        "Async and transactional semantics on one method should be reviewed",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "MEDIUM",
                        "Detects methods annotated with both @Async and @Transactional. The transaction runs on the"
                                + " async worker thread, so the caller's transaction and security context do not"
                                + " propagate. Transactional event listeners that run after the publishing transaction"
                                + " completed are excluded, including Spring Modulith's @ApplicationModuleListener,"
                                + " because a separate transaction is the intended shape there; a BEFORE_COMMIT listener"
                                + " is still reported.",
                        "Review the design: usually the transactional work belongs in a separate bean method that the"
                                + " @Async method calls, so the transaction is scoped correctly on the async thread. For"
                                + " an asynchronous BEFORE_COMMIT listener, move to the AFTER_COMMIT phase (or drop"
                                + " @Async) so the listener no longer runs beside the transaction it observes.",
                        "https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("not combine @Async and @Transactional on one method") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (!SpringStereotypes.ASYNC_ANNOTATED.test(method)
                                    || !SpringStereotypes.TRANSACTIONAL_ANNOTATED.test(method)) {
                                continue;
                            }
                            context.evidence().observed();
                            Optional<String> phase = transactionalEventListenerPhase(method);
                            if (phase.isEmpty()) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Method " + method.getFullName()
                                                + " combines @Async and @Transactional; the transaction runs"
                                                + " on the async thread and the caller's context does not"
                                                + " propagate"));
                            } else if (BEFORE_COMMIT_PHASE.equals(phase.get())) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Asynchronous transactional event listener " + method.getFullName()
                                                + " listens in the BEFORE_COMMIT phase; it runs on the async"
                                                + " thread while the publishing transaction is still open, so"
                                                + " its own transaction observes state that transaction has"
                                                + " not committed"));
                            }
                        }
                    }
                })
                .as("Async and transactional semantics on one method should be reviewed");
    }

    /**
     * Returns the transaction phase of the transactional event listener annotation on the method, or
     * empty when the method is not a transactional event listener. The annotation is recognised both
     * directly and through a composed annotation such as Spring Modulith's
     * {@code @ApplicationModuleListener}, which is additionally matched by name so the exemption holds
     * even when that annotation type cannot be resolved from the classpath.
     */
    private static Optional<String> transactionalEventListenerPhase(JavaMethod method) {
        Optional<String> direct = method.tryGetAnnotationOfType(SpringStereotypes.TRANSACTIONAL_EVENT_LISTENER)
                .map(AsyncAndTransactionalShouldNotBeCombinedRule::phaseOf);
        if (direct.isPresent()) {
            return direct;
        }
        for (JavaAnnotation<?> annotation : method.getAnnotations()) {
            JavaClass annotationType = annotation.getRawType();
            if (SpringStereotypes.APPLICATION_MODULE_LISTENER.equals(annotationType.getName())
                    || SpringStereotypes.LEGACY_APPLICATION_MODULE_LISTENER.equals(annotationType.getName())) {
                return Optional.of(AFTER_COMMIT_PHASE);
            }
            Optional<String> composed = annotationType
                    .tryGetAnnotationOfType(SpringStereotypes.TRANSACTIONAL_EVENT_LISTENER)
                    .map(AsyncAndTransactionalShouldNotBeCombinedRule::phaseOf);
            if (composed.isPresent()) {
                return composed;
            }
            if (annotationType.isMetaAnnotatedWith(SpringStereotypes.TRANSACTIONAL_EVENT_LISTENER)) {
                return Optional.of(AFTER_COMMIT_PHASE);
            }
        }
        return Optional.empty();
    }

    // An unset or unresolvable phase means the annotation's own default, AFTER_COMMIT.
    private static String phaseOf(JavaAnnotation<?> annotation) {
        Object phase = annotation.get("phase").orElse(null);
        if (phase instanceof JavaEnumConstant enumConstant) {
            return enumConstant.name();
        }
        return phase == null ? AFTER_COMMIT_PHASE : String.valueOf(phase);
    }
}

/**
 * Flags asynchronous event listeners that declare a return value. Spring explicitly supports
 * {@code @Async} on {@code @EventListener}, but its contract states that an asynchronous listener
 * cannot publish a follow-up event by returning a value.
 */
final class AsyncEventListenersShouldReturnVoidRule extends AbstractArchitectureRule {

    AsyncEventListenersShouldReturnVoidRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-020",
                        "Async event listeners should return void",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "MEDIUM",
                        "Detects @EventListener methods (including composed listener annotations) that run through"
                                + " @Async (on the method or declaring class) and"
                                + " return a Future (or a non-void value not already reported by ARCH-SPRING-011)."
                                + " Spring cannot publish that value as a follow-up event for an asynchronous"
                                + " listener.",
                        "Return void from the asynchronous listener. To publish a follow-up event, inject"
                                + " ApplicationEventPublisher and publish it explicitly.",
                        "https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/context/event/EventListener.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("declare void-returning asynchronous event listeners") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        boolean classLevelAsync = SpringStereotypes.ASYNC_ANNOTATED.test(javaClass);
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            boolean eventListener = method.isAnnotatedWith(SpringStereotypes.EVENT_LISTENER)
                                    || method.isMetaAnnotatedWith(SpringStereotypes.EVENT_LISTENER);
                            if (eventListener && (classLevelAsync || SpringStereotypes.ASYNC_ANNOTATED.test(method))) {
                                if (AsyncMethodsShouldHaveSupportedSignaturesRule.isReportedByArchSpring011(method)) {
                                    continue;
                                }
                                context.evidence().observed();
                                JavaClass returnType = method.getRawReturnType();
                                if (returnType.isEquivalentTo(void.class)
                                        || KotlinBytecode.isUnit(returnType.getName())) {
                                    continue;
                                }
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Asynchronous event listener " + method.getFullName()
                                                + " returns "
                                                + returnType.getName()
                                                + "; Spring cannot publish return values from asynchronous listeners"));
                            }
                        }
                    }
                })
                .as("Async event listeners should return void");
    }
}

/**
 * Flags the legacy Java EE transaction annotation, which is ignored on the Spring Framework 7 /
 * Jakarta EE 11 baseline used by Spring Boot 4 and on Quarkus 3's Jakarta-only CDI container.
 */
final class LegacyJavaxTransactionalShouldBeMigratedRule extends AbstractArchitectureRule {

    LegacyJavaxTransactionalShouldBeMigratedRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-022",
                        "Legacy javax.transaction.Transactional should be migrated",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "HIGH",
                        "Detects javax.transaction.Transactional on classes or methods. Spring Framework 7 and Quarkus 3"
                                + " only recognize the Jakarta EE annotations, so the intended transaction boundary is"
                                + " ignored.",
                        "Replace javax.transaction.Transactional with"
                                + " org.springframework.transaction.annotation.Transactional or"
                                + " jakarta.transaction.Transactional and use the corresponding Jakarta-era dependency.",
                        "https://github.com/spring-projects/spring-framework/blob/v7.0.8/spring-tx/src/main/java/org/springframework/transaction/annotation/AnnotationTransactionAttributeSource.java"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("not use legacy javax.transaction.Transactional") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        context.evidence().observed();
                        if (javaClass.isAnnotatedWith(SpringStereotypes.JAVAX_TRANSACTIONAL)) {
                            events.add(SimpleConditionEvent.violated(
                                    javaClass,
                                    "Class " + javaClass.getName()
                                            + " uses legacy javax.transaction.Transactional, which Spring"
                                            + " Framework 7 and Quarkus 3 ignore"));
                        }
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (method.isAnnotatedWith(SpringStereotypes.JAVAX_TRANSACTIONAL)) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Method " + method.getFullName()
                                                + " uses legacy javax.transaction.Transactional, which Spring"
                                                + " Framework 7 and Quarkus 3 ignore"));
                            }
                        }
                    }
                })
                .as("Legacy javax.transaction.Transactional should be migrated");
    }
}

/**
 * Flags non-static {@code @Bean} methods that return a {@code BeanFactoryPostProcessor} or
 * {@code BeanPostProcessor}. A non-static post-processor factory method forces its configuration
 * class to be instantiated very early, before bean post-processing is fully set up, which can
 * disable post-processing of other beans and trigger autowiring warnings.
 */
final class BeanPostProcessorFactoryMethodsShouldBeStaticRule extends AbstractArchitectureRule {

    BeanPostProcessorFactoryMethodsShouldBeStaticRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-021",
                        "BeanPostProcessor and BeanFactoryPostProcessor @Bean methods should be static",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "MEDIUM",
                        "Detects non-static @Bean methods that return a BeanPostProcessor or BeanFactoryPostProcessor,"
                                + " which forces the configuration class to be instantiated before post-processing is set"
                                + " up and can disable post-processing of other beans.",
                        "Declare these @Bean methods static so the post-processor can be created without instantiating"
                                + " the surrounding configuration class.",
                        "https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/context/annotation/Bean.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(
                        new ArchCondition<JavaClass>(
                                "declare BeanPostProcessor/BeanFactoryPostProcessor @Bean methods static") {
                            @Override
                            public void check(JavaClass javaClass, ConditionEvents events) {
                                for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                                    if (!SpringStereotypes.BEAN_ANNOTATED.test(method)) {
                                        continue;
                                    }
                                    JavaClass returnType = method.getRawReturnType();
                                    if (returnType.isAssignableTo(SpringStereotypes.BEAN_FACTORY_POST_PROCESSOR)
                                            || returnType.isAssignableTo(SpringStereotypes.BEAN_POST_PROCESSOR)) {
                                        context.evidence().observed();
                                        if (method.getModifiers().contains(JavaModifier.STATIC)) continue;
                                        events.add(SimpleConditionEvent.violated(
                                                method,
                                                "@Bean method " + method.getFullName() + " returns "
                                                        + returnType.getName()
                                                        + " but is not static; post-processor factory methods"
                                                        + " should be static"));
                                    }
                                }
                            }
                        })
                .as("BeanPostProcessor and BeanFactoryPostProcessor @Bean methods should be static");
    }
}

/**
 * Flags dependencies that reach into another module's {@code internal} package (for example
 * {@code base.order} accessing {@code base.inventory.internal}). The literal {@code internal} segment
 * marks an encapsulation boundary; only code within the owning module (the packages above its
 * {@code internal} subpackage) may depend on it.
 */
final class InternalPackagesShouldNotBeAccessedExternallyRule extends AbstractArchitectureRule {

    InternalPackagesShouldNotBeAccessedExternallyRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-MOD-001",
                "Internal packages should not be accessed from other modules",
                ArchitectureCategory.PACKAGE_STRUCTURE,
                "HIGH",
                "Detects dependencies that reach into another module's 'internal' package, e.g. base.order accessing"
                        + " base.inventory.internal. Reaching across an internal boundary couples modules to each other's"
                        + " implementation details.",
                "Depend only on a module's public API (the packages outside its 'internal' subpackage), or move the"
                        + " shared type into a published package.",
                "https://docs.spring.io/spring-modulith/reference/verification.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        List<String> basePackages = context.basePackages();
        return classes()
                .should(new ArchCondition<JavaClass>("not access internal packages of other modules") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        String originPackage = javaClass.getPackageName();
                        for (Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                            JavaClass target = dependency.getTargetClass();
                            if (target.equals(javaClass)) {
                                continue;
                            }
                            String targetPackage = target.getPackageName();
                            if (!isUnderBasePackages(targetPackage, basePackages)) {
                                continue;
                            }
                            String modulePrefix = owningModulePrefix(targetPackage, basePackages);
                            if (modulePrefix == null) {
                                continue;
                            }
                            context.evidence().observed();
                            if (originPackage.equals(modulePrefix) || originPackage.startsWith(modulePrefix + ".")) {
                                continue;
                            }
                            // One event per dependency, carrying its own description and source line, rather than
                            // the same class-level text repeated once per access.
                            events.add(SimpleConditionEvent.violated(
                                    dependency,
                                    "Internal package " + targetPackage + " of another module is accessed: "
                                            + dependency.getDescription()));
                        }
                    }
                })
                .as("Internal packages should not be accessed from other modules");
    }

    private static boolean isUnderBasePackages(String packageName, List<String> basePackages) {
        if (basePackages.isEmpty()) {
            return true;
        }
        for (String base : basePackages) {
            if (packageName.equals(base) || packageName.startsWith(base + ".")) {
                return true;
            }
        }
        return false;
    }

    private static String owningModulePrefix(String packageName, List<String> basePackages) {
        String matchedBase = longestMatchingBasePackage(packageName, basePackages);
        if (!basePackages.isEmpty() && matchedBase == null) {
            return null;
        }
        if (matchedBase != null && !matchedBase.isEmpty()) {
            if (!packageName.startsWith(matchedBase + ".")) {
                return null;
            }
            String relative = packageName.substring(matchedBase.length() + 1);
            String[] segments = relative.split("\\.");
            for (int i = 0; i < segments.length; i++) {
                if (segments[i].equals("internal")) {
                    StringBuilder prefix = new StringBuilder(matchedBase);
                    for (int j = 0; j < i; j++) {
                        prefix.append('.').append(segments[j]);
                    }
                    return prefix.toString();
                }
            }
            return null;
        }
        String[] segments = packageName.split("\\.");
        for (int i = 1; i < segments.length; i++) {
            if (segments[i].equals("internal")) {
                StringBuilder prefix = new StringBuilder();
                for (int j = 0; j < i; j++) {
                    if (j > 0) {
                        prefix.append('.');
                    }
                    prefix.append(segments[j]);
                }
                return prefix.toString();
            }
        }
        return null;
    }

    private static String longestMatchingBasePackage(String packageName, List<String> basePackages) {
        String longest = null;
        for (String base : basePackages) {
            if (packageName.equals(base) || packageName.startsWith(base + ".")) {
                if (longest == null || base.length() > longest.length()) {
                    longest = base;
                }
            }
        }
        return longest;
    }
}

/**
 * Flags direct {@code new Thread(...)} construction (including instantiating a class that extends
 * {@code Thread}) from application code.
 *
 * <p>An unmanaged thread bypasses pool sizing, naming, and uncaught-exception handling, and sits
 * outside both frameworks' managed-concurrency story: Spring's {@code TaskExecutor} / {@code @Async}
 * (and {@code spring.threads.virtual.enabled} on Java 21+), or Quarkus's {@code ManagedExecutor} /
 * {@code @RunOnVirtualThread}. This mirrors Effective Java Item 80, "Prefer executors, tasks, and
 * streams to threads", and the JDK {@code java.util.concurrent.Executor} Javadoc. See the Quarkus
 * context-propagation guide: https://quarkus.io/guides/context-propagation .
 */
final class NoDirectThreadInstantiationRule extends AbstractArchitectureRule {

    NoDirectThreadInstantiationRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-CODE-017",
                        "Classes should not directly instantiate Thread",
                        ArchitectureCategory.CODING_PRACTICES,
                        "MEDIUM",
                        "Reviews new Thread(...) construction, including Thread subclasses, outside an actual"
                                + " ThreadFactory.newThread(Runnable) implementation or verified ThreadFactory lambda."
                                + " Direct construction can bypass"
                                + " executor lifecycle and context management; this check does not prove the thread is"
                                + " started.",
                        "Prefer Spring's TaskExecutor/@Async or Quarkus's ManagedExecutor, or an application-owned"
                                + " ExecutorService with explicit shutdown. ThreadFactory implementations may construct"
                                + " threads for an executor; plain Executors factories are not automatically"
                                + " container-managed.",
                        "https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/concurrent/ThreadFactory.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        ThreadFactoryLambdaAnalysis threadFactories = new ThreadFactoryLambdaAnalysis(context.classes());
        return classes()
                .that(observed(DescribedPredicate.alwaysTrue(), context))
                .should(new ArchCondition<>("not directly instantiate Thread outside a ThreadFactory") {
                    @Override
                    public void check(JavaClass type, ConditionEvents events) {
                        for (JavaConstructorCall call : threadFactories.violations(type)) {
                            events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                        }
                    }
                })
                .as("Classes should not directly instantiate Thread");
    }
}

/**
 * Flags injection annotations on static fields and static methods. Spring Framework 7's
 * {@code AutowiredAnnotationBeanPostProcessor} logs "Autowired annotation is not supported on static fields" at INFO
 * and skips {@code @Autowired}, {@code @Value}, and {@code jakarta.inject.Inject} on static members; Quarkus Arc warns
 * "An injection field must be non-static" and ignores a static {@code @Inject}. The member is never populated by the
 * container, so it keeps whatever value it had, usually {@code null}.
 *
 * <p>Spring's own {@code @Autowired} and {@code @Value} are reported on any class. The standard
 * {@code jakarta.inject.Inject} is reported only on recognized Spring or CDI beans, because Guice can legitimately
 * inject static members it was asked to. {@code @Resource} is excluded: Spring rejects it on static members at
 * startup, so the problem is already visible. A non-static setter that assigns a static field is the supported
 * workaround and is not reported.</p>
 */
final class StaticInjectionPointsAreIgnoredRule extends AbstractArchitectureRule {

    StaticInjectionPointsAreIgnoredRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-023",
                        "Injection annotations on static members are ignored",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "HIGH",
                        "Detects @Autowired, @Value, or (on Spring or CDI beans) jakarta.inject.Inject on static fields or"
                                + " static methods. Spring skips them with an INFO log and Quarkus Arc ignores them with a"
                                + " warning, so the container never populates the member.",
                        "Inject into an instance field, or preferably a constructor parameter. If a static holder is truly"
                                + " required, assign it from a non-static setter or @PostConstruct method of a managed bean.",
                        "https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/beans/factory/annotation/Autowired.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        ContainerBeans beans = new ContainerBeans(context.classes());
        return classes()
                .should(new ArchCondition<JavaClass>("not declare injection annotations on static members") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        context.evidence().observed();
                        boolean managed = beans.isManaged(javaClass);
                        for (JavaField field : ArchitectureRuleSupport.declaredFields(javaClass)) {
                            if (field.getModifiers().contains(JavaModifier.STATIC)) {
                                check(field, managed, events);
                            }
                        }
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (method.getModifiers().contains(JavaModifier.STATIC)) {
                                check(method, managed, events);
                            }
                        }
                    }

                    private void check(JavaMember member, boolean managed, ConditionEvents events) {
                        Optional<String> annotation = injectionAnnotation(member, managed);
                        if (annotation.isEmpty()) return;
                        events.add(SimpleConditionEvent.violated(
                                member,
                                "Static " + (member instanceof JavaField ? "field " : "method ")
                                        + member.getFullName() + " is annotated with @" + annotation.get()
                                        + ", which the container ignores on static members"));
                    }
                })
                .as("Injection annotations on static members are ignored");
    }

    private static Optional<String> injectionAnnotation(JavaMember member, boolean managed) {
        if (member.isAnnotatedWith(SpringStereotypes.AUTOWIRED)) return Optional.of("Autowired");
        if (member.isAnnotatedWith(SpringStereotypes.VALUE)) return Optional.of("Value");
        if (managed && member.isAnnotatedWith(SpringStereotypes.JAKARTA_INJECT)) return Optional.of("Inject");
        return Optional.empty();
    }
}

/**
 * Flags the legacy Java EE {@code javax.annotation} lifecycle and resource annotations and {@code javax.inject.Inject}.
 * Spring Framework 7 registers only {@code jakarta.annotation.PostConstruct}, {@code PreDestroy}, and
 * {@code Resource} in {@code CommonAnnotationBeanPostProcessor}, and only {@code jakarta.inject.Inject} beside
 * {@code @Autowired} and {@code @Value}; Quarkus 3's Arc is Jakarta-only too. The callback silently never runs and the
 * injection point is never populated. See {@link LegacyJavaxInjection} for the exemptions.
 *
 * <p>Kept separate from ARCH-SPRING-022 ({@code javax.transaction.Transactional}) so that rule's meaning and any
 * existing dismissal of it stay unchanged.</p>
 */
final class LegacyJavaxInjectionAnnotationsShouldBeMigratedRule extends AbstractArchitectureRule {

    LegacyJavaxInjectionAnnotationsShouldBeMigratedRule() {
        super(
                new ArchitectureRuleDefinition(
                        "ARCH-SPRING-024",
                        "Legacy javax injection and lifecycle annotations should be migrated",
                        ArchitectureCategory.SPRING_STEREOTYPES,
                        "HIGH",
                        "Detects javax.annotation.PostConstruct and PreDestroy on any class, and javax.inject.Inject or"
                                + " javax.annotation.Resource on Spring or CDI beans. Spring Framework 7 and Quarkus 3 only"
                                + " recognize the jakarta.* annotations, so the callback never runs and the injection point is"
                                + " never populated. Members that also carry the Jakarta annotation, and a sole constructor"
                                + " the container injects implicitly, are not reported.",
                        "Switch the imports to jakarta.annotation.* and jakarta.inject.*, and depend on the Jakarta APIs"
                                + " (jakarta.annotation-api, jakarta.inject-api). If Dagger or Guice deliberately owns this"
                                + " class's javax.inject wiring, dismiss the finding.",
                        "https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-context/src/main/java/org/springframework/context/annotation/CommonAnnotationBeanPostProcessor.java"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        ContainerBeans beans = new ContainerBeans(context.classes());
        return classes()
                .should(new ArchCondition<JavaClass>("not use legacy javax injection or lifecycle annotations") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        context.evidence().observed();
                        List<JavaMember> members = new ArrayList<>(ArchitectureRuleSupport.declaredFields(javaClass));
                        members.addAll(ArchitectureRuleSupport.declaredMethods(javaClass));
                        members.addAll(ArchitectureRuleSupport.declaredConstructors(javaClass));
                        for (JavaMember member : members) {
                            Optional<String> annotation = LegacyJavaxInjection.ignoredAnnotation(member, beans);
                            if (annotation.isEmpty()) continue;
                            events.add(SimpleConditionEvent.violated(
                                    member,
                                    member.getFullName() + " uses legacy " + annotation.get()
                                            + ", which Spring Framework 7 and Quarkus 3 do not recognize"));
                        }
                    }
                })
                .as("Legacy javax injection and lifecycle annotations should be migrated");
    }
}

/**
 * Flags HTTP clients built from Spring Framework's static factories, {@code RestClient.builder(..)} /
 * {@code RestClient.create(..)} and {@code WebClient.builder()} / {@code WebClient.create(..)}, while Spring Boot's
 * auto-configured builder is available.
 *
 * <p>Spring Boot exposes prototype {@code RestClient.Builder} and {@code WebClient.Builder} beans that carry the
 * context's message converters or codecs, the {@code ObservationRegistry} ({@code http.client.requests} metrics and
 * trace propagation), and every {@code RestClientCustomizer} / {@code WebClientCustomizer}. A client built from the
 * static factory works but skips all of that, including BootUI's own REST client trace interceptor.</p>
 *
 * <p>Each client family is checked only when its Spring Boot module ({@code spring-boot-restclient} or
 * {@code spring-boot-webclient}) is on the classpath, since without it there is no auto-configured builder to inject.
 * Classes positively identified as generated, such as an OpenAPI Generator {@code ApiClient} whose default
 * constructor calls {@code RestClient.builder()}, are not reported. {@code new RestTemplate(..)} is deliberately out
 * of scope: some APIs still require a {@code RestOperations}, and SPRING-WIRING-007 already reviews RestTemplate.</p>
 */
final class HttpClientsShouldUseBootBuildersRule extends AbstractArchitectureRule {

    static final String REST_CLIENT = "org.springframework.web.client.RestClient";
    static final String WEB_CLIENT = "org.springframework.web.reactive.function.client.WebClient";
    static final String REST_CLIENT_MODULE_MARKER = "org.springframework.boot.restclient.RestClientCustomizer";
    static final String WEB_CLIENT_MODULE_MARKER = "org.springframework.boot.webclient.WebClientCustomizer";

    private static final Set<String> FACTORY_METHODS = Set.of("builder", "create");
    private static final Set<String> REST_CLIENT_BUILDER_CONFIGURERS = Set.of(
            "org.springframework.boot.restclient.autoconfigure.RestClientBuilderConfigurer",
            "org.springframework.boot.autoconfigure.web.client.RestClientBuilderConfigurer");

    private final java.util.function.Predicate<String> classPresent;

    HttpClientsShouldUseBootBuildersRule() {
        this(HttpClientsShouldUseBootBuildersRule::isClassPresent);
    }

    HttpClientsShouldUseBootBuildersRule(java.util.function.Predicate<String> classPresent) {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-025",
                "HTTP clients should be built from Spring Boot's auto-configured builder",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "LOW",
                "Detects calls to RestClient.builder(..), RestClient.create(..), WebClient.builder(), or"
                        + " WebClient.create(..) when Spring Boot's matching builder is available. Clients built"
                        + " this way skip the context's message converters, the ObservationRegistry"
                        + " (http.client.requests metrics and trace propagation), and every RestClientCustomizer"
                        + " or WebClientCustomizer, so their calls are invisible to metrics, traces, and BootUI.",
                "Inject Spring Boot's RestClient.Builder or WebClient.Builder and build from it. The builder bean"
                        + " is a prototype; call clone() before building several clients from one instance. To"
                        + " start from Boot's defaults on a fresh builder, use RestClientBuilderConfigurer.",
                "https://docs.spring.io/spring-boot/reference/io/rest-client.html"));
        this.classPresent = classPresent;
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        if (context.platform() != ArchitecturePlatform.SPRING) {
            return null;
        }
        Set<String> owners = new HashSet<>();
        if (classPresent.test(REST_CLIENT_MODULE_MARKER)) owners.add(REST_CLIENT);
        if (classPresent.test(WEB_CLIENT_MODULE_MARKER)) owners.add(WEB_CLIENT);
        if (owners.isEmpty()) {
            return null;
        }
        JavaClasses handwritten = context.codingClasses();
        DescribedPredicate<JavaClass> handwrittenClasses =
                new DescribedPredicate<>("are not positively identified as generated") {
                    @Override
                    public boolean test(JavaClass type) {
                        return handwritten.contain(type.getName());
                    }
                };
        return classes()
                .that(observed(handwrittenClasses, context))
                .should(new ArchCondition<JavaClass>("not build HTTP clients from static factories") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        Set<JavaMethodCall> consumedConfigurers = new HashSet<>();
                        for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
                            report(call, call.getTarget(), consumedConfigurers, events);
                        }
                        for (JavaMethodReference reference : javaClass.getMethodReferencesFromSelf()) {
                            report(reference, reference.getTarget(), consumedConfigurers, events);
                        }
                    }

                    private void report(
                            JavaCodeUnitAccess<?> access,
                            CodeUnitAccessTarget target,
                            Set<JavaMethodCall> consumedConfigurers,
                            ConditionEvents events) {
                        String owner = target.getOwner().getName();
                        if (!owners.contains(owner) || !FACTORY_METHODS.contains(target.getName())) return;
                        if (access instanceof JavaMethodCall call
                                && REST_CLIENT.equals(owner)
                                && target.getName().equals("builder")
                                && target.getRawParameterTypes().isEmpty()
                                && isConfiguredByRestClientBuilderConfigurer(call, consumedConfigurers)) {
                            return;
                        }
                        JavaCodeUnit origin = KotlinBytecode.unwrapSuspendImplOrigin(access.getOrigin());
                        String client = owner.substring(owner.lastIndexOf('.') + 1);
                        events.add(SimpleConditionEvent.violated(
                                access,
                                origin.getFullName() + " builds a " + client + " with " + client + "."
                                        + target.getName() + "(..) instead of Spring Boot's auto-configured " + client
                                        + ".Builder " + access.getSourceCodeLocation()));
                    }
                })
                .as("HTTP clients should be built from Spring Boot's auto-configured builder");
    }

    private static boolean isConfiguredByRestClientBuilderConfigurer(
            JavaMethodCall builderCall, Set<JavaMethodCall> consumedConfigurers) {
        int builderLine = builderCall.getLineNumber();
        if (builderLine <= 0) {
            return false;
        }
        for (JavaMethodCall call : builderCall.getOrigin().getMethodCallsFromSelf()) {
            if (call.getLineNumber() == builderLine
                    && isRestClientConfigurerConfigureTarget(call.getTarget())
                    && consumedConfigurers.add(call)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRestClientConfigurerConfigureTarget(CodeUnitAccessTarget target) {
        if (!target.getName().equals("configure")) {
            return false;
        }
        String ownerName = target.getOwner().getName();
        return REST_CLIENT_BUILDER_CONFIGURERS.contains(ownerName)
                || ownerName.endsWith(".RestClientBuilderConfigurer")
                || ownerName.endsWith("$RestClientBuilderConfigurer");
    }

    private static boolean isClassPresent(String name) {
        ClassLoader[] loaders = {
            HttpClientsShouldUseBootBuildersRule.class.getClassLoader(),
            Thread.currentThread().getContextClassLoader()
        };
        for (ClassLoader loader : loaders) {
            if (loader == null) continue;
            try {
                Class.forName(name, false, loader);
                return true;
            } catch (ClassNotFoundException | LinkageError ex) {
                // Absent from this loader; try the next one.
            }
        }
        return false;
    }
}

/**
 * Flags {@code @Cacheable}, {@code @CachePut}, and {@code @Caching(cacheable/put)} methods on Spring, plus
 * Kotlin {@code Unit}-returning {@code io.quarkus.cache.CacheResult} methods, that return {@code void},
 * {@code java.lang.Void}, or {@code kotlin.Unit}. Caching a void method caches {@code null} (or
 * {@code Unit.INSTANCE}) and skips subsequent executions on {@code @Cacheable}.
 */
final class CacheableAndCachePutMethodsShouldNotReturnVoidRule extends AbstractArchitectureRule {

    private static final String QUARKUS_CACHE_RESULT = "io.quarkus.cache.CacheResult";
    private static final String BOXED_VOID = "java.lang.Void";

    CacheableAndCachePutMethodsShouldNotReturnVoidRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-027",
                "@Cacheable and @CachePut methods should not return void",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "HIGH",
                "Detects @Cacheable, @CachePut, and @Caching(cacheable/put) methods on Spring, plus Kotlin"
                        + " Unit-returning io.quarkus.cache.CacheResult methods, whose effective return type"
                        + " (unwrapping Kotlin suspend Continuation<? super T>) is void, java.lang.Void, or"
                        + " kotlin.Unit. Caching a void method stores null (or Unit.INSTANCE) and causes @Cacheable to"
                        + " skip subsequent executions.",
                "Return the computed value so the cache stores a meaningful entry, or replace @Cacheable/@CachePut with"
                        + " @CacheEvict (or @CacheInvalidate/@CacheInvalidateAll on Quarkus) when the method only"
                        + " invalidates cached state.",
                "https://docs.spring.io/spring-framework/reference/integration/cache/annotations.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("not declare void-returning cache-populating methods") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        boolean springPlatform = context.platform() == ArchitecturePlatform.SPRING;
                        boolean classLevelSpringCachePopulating = springPlatform
                                && hasSpringCachePopulatingAnnotation(javaClass.getAnnotations(), new HashSet<>());
                        boolean kotlinClass = KotlinBytecode.isKotlinClass(javaClass);
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            boolean methodSpringAnnotated = springPlatform
                                    && hasSpringCachePopulatingAnnotation(method.getAnnotations(), new HashSet<>());
                            boolean inheritedClassSpringAnnotated = springPlatform
                                    && !methodSpringAnnotated
                                    && classLevelSpringCachePopulating
                                    && !SpringStereotypes.LIFECYCLE_CALLBACK_ANNOTATED.test(method)
                                    && !hasAnySpringCacheOperationAnnotation(method.getAnnotations(), new HashSet<>());
                            boolean springCachePopulating = (methodSpringAnnotated || inheritedClassSpringAnnotated)
                                    && AsyncMethodsShouldHaveSupportedSignaturesRule.isInterceptable(method);
                            boolean quarkusCacheResult =
                                    hasAnnotation(method.getAnnotations(), QUARKUS_CACHE_RESULT, new HashSet<>());
                            if (!springCachePopulating && !quarkusCacheResult) {
                                continue;
                            }
                            context.evidence().observed();
                            Optional<String> effectiveReturn = effectiveReturnTypeName(method, kotlinClass);
                            if (effectiveReturn.isEmpty()) {
                                context.evidence().markRequiredUnknown();
                                continue;
                            }
                            String returnType = effectiveReturn.get();
                            boolean invalid = springCachePopulating
                                    ? isVoidOrUnit(returnType)
                                    : (KotlinBytecode.isUnit(returnType)
                                            || BOXED_VOID.equals(returnType)
                                            || (kotlinClass && "void".equals(returnType)));
                            if (invalid) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Cache-populating method " + method.getFullName() + " returns " + returnType
                                                + "; caching a void/Unit method stores no meaningful value and skips"
                                                + " subsequent cached executions"));
                            }
                        }
                    }
                })
                .as("@Cacheable and @CachePut methods should not return void");
    }

    private static Optional<String> effectiveReturnTypeName(JavaMethod method, boolean kotlinClass) {
        if (kotlinClass
                && method.getRawReturnType().isEquivalentTo(Object.class)
                && KotlinBytecode.isSuspendFunction(method)) {
            return KotlinBytecode.suspendResultType(method)
                    .map(type -> type.toErasure().getName());
        }
        return Optional.of(method.getRawReturnType().getName());
    }

    private static boolean isVoidOrUnit(String typeName) {
        return "void".equals(typeName) || BOXED_VOID.equals(typeName) || KotlinBytecode.isUnit(typeName);
    }

    private static boolean hasSpringCachePopulatingAnnotation(
            Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (name.equals(SpringStereotypes.CACHEABLE) || name.equals(SpringStereotypes.CACHE_PUT)) {
                return true;
            }
            if (name.equals(SpringStereotypes.CACHING)
                    && (hasNonEmptyAnnotationArray(annotation, "cacheable")
                            || hasNonEmptyAnnotationArray(annotation, "put"))) {
                return true;
            }
            if (visited.add(name)
                    && hasSpringCachePopulatingAnnotation(
                            annotation.getRawType().getAnnotations(), visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnySpringCacheOperationAnnotation(
            Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (name.equals(SpringStereotypes.CACHEABLE)
                    || name.equals(SpringStereotypes.CACHE_PUT)
                    || name.equals(SpringStereotypes.CACHE_EVICT)
                    || name.equals(SpringStereotypes.CACHING)) {
                return true;
            }
            if (visited.add(name)
                    && hasAnySpringCacheOperationAnnotation(
                            annotation.getRawType().getAnnotations(), visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnnotation(
            Iterable<? extends JavaAnnotation<?>> annotations, String targetName, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (name.equals(targetName)) {
                return true;
            }
            if (visited.add(name) && hasAnnotation(annotation.getRawType().getAnnotations(), targetName, visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNonEmptyAnnotationArray(JavaAnnotation<?> annotation, String attribute) {
        Object value = annotation.get(attribute).orElse(null);
        return value instanceof Object[] array && array.length > 0;
    }
}

/**
 * Flags concrete top-level classes on Spring that declare {@code @Scheduled}, {@code @Schedules},
 * {@code @EventListener}, or {@code @TransactionalEventListener} methods without being registered as a
 * Spring container bean ({@code @Component} stereotype, {@code @Bean} factory method, or {@code @Import}).
 */
final class ScheduledAndEventListenerMethodsShouldBeOnManagedBeansRule extends AbstractArchitectureRule {

    private static final String IMPORT = "org.springframework.context.annotation.Import";
    private static final String ENABLE_CONFIGURATION_PROPERTIES =
            "org.springframework.boot.context.properties.EnableConfigurationProperties";
    private static final String CONFIGURATION_PROPERTIES_SCAN =
            "org.springframework.boot.context.properties.ConfigurationPropertiesScan";
    private static final String JAKARTA_NAMED = "jakarta.inject.Named";

    ScheduledAndEventListenerMethodsShouldBeOnManagedBeansRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-031",
                "Scheduled and event-listener methods should be declared on container-managed beans",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects concrete top-level classes on Spring that declare @Scheduled, @Schedules, @EventListener, or"
                        + " @TransactionalEventListener methods without being registered as a container bean"
                        + " (@Component stereotype, @Bean factory method, or @Import). Spring silently ignores"
                        + " scheduled tasks and event listeners on unmanaged classes.",
                "Annotate the class with @Component or @Service, expose it from a @Configuration @Bean factory method,"
                        + " or register it via @Import so Spring's post-processors discover and invoke the methods.",
                "https://docs.spring.io/spring-framework/reference/integration/scheduling.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        if (context.platform() != ArchitecturePlatform.SPRING) {
            return null;
        }
        Set<String> explicitlyRegisteredTypes = new HashSet<>();
        boolean configurationPropertiesScanEnabled =
                collectFactoryAndImportedTypes(context.classes(), explicitlyRegisteredTypes);
        return classes()
                .should(
                        new ArchCondition<JavaClass>(
                                "be registered as a container bean when declaring @Scheduled or @EventListener methods") {
                            @Override
                            public void check(JavaClass javaClass, ConditionEvents events) {
                                if (!isConcreteTopLevelLeafClass(javaClass, context.classes())) {
                                    return;
                                }
                                List<JavaMethod> triggered = new ArrayList<>();
                                for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                                    if (isScheduledOrEventListenerMethod(method)) {
                                        triggered.add(method);
                                    }
                                }
                                if (triggered.isEmpty()) {
                                    return;
                                }
                                context.evidence().observed();
                                if (isManagedSpringBean(
                                        javaClass, explicitlyRegisteredTypes, configurationPropertiesScanEnabled)) {
                                    return;
                                }
                                events.add(SimpleConditionEvent.violated(
                                        javaClass,
                                        "Class " + javaClass.getName()
                                                + " declares scheduled or event-listener method "
                                                + triggered.get(0).getFullName()
                                                + " but is not registered as a Spring bean (@Component, @Bean, or"
                                                + " @Import), so Spring will never invoke it"));
                            }
                        })
                .as("Scheduled and event-listener methods should be declared on container-managed beans");
    }

    private static boolean isConcreteTopLevelLeafClass(JavaClass javaClass, JavaClasses view) {
        return javaClass.isTopLevelClass()
                && !javaClass.isInterface()
                && !javaClass.isAnnotation()
                && !javaClass.isEnum()
                && !javaClass.getModifiers().contains(JavaModifier.ABSTRACT)
                && !KotlinBytecode.isCompilerGenerated(javaClass)
                && ArchitectureRuleSupport.observedSubclasses(javaClass, view).isEmpty();
    }

    private static boolean isScheduledOrEventListenerMethod(JavaMethod method) {
        return ScheduledMethodsShouldHaveSupportedSignaturesRule.hasSchedule(method.getAnnotations(), new HashSet<>())
                || hasEventListenerAnnotation(method.getAnnotations(), new HashSet<>());
    }

    private static boolean hasEventListenerAnnotation(
            Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (name.equals(SpringStereotypes.EVENT_LISTENER)
                    || name.equals(SpringStereotypes.TRANSACTIONAL_EVENT_LISTENER)
                    || name.equals(SpringStereotypes.APPLICATION_MODULE_LISTENER)
                    || name.equals(SpringStereotypes.LEGACY_APPLICATION_MODULE_LISTENER)) {
                return true;
            }
            if (visited.add(name)
                    && hasEventListenerAnnotation(annotation.getRawType().getAnnotations(), visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isManagedSpringBean(
            JavaClass javaClass, Set<String> explicitlyRegisteredTypes, boolean configurationPropertiesScanEnabled) {
        return javaClass.isAnnotatedWith(SpringStereotypes.COMPONENT)
                || javaClass.isMetaAnnotatedWith(SpringStereotypes.COMPONENT)
                || javaClass.isAnnotatedWith(JAKARTA_NAMED)
                || javaClass.isMetaAnnotatedWith(JAKARTA_NAMED)
                || explicitlyRegisteredTypes.contains(javaClass.getName())
                || (configurationPropertiesScanEnabled
                        && (javaClass.isAnnotatedWith(SpringStereotypes.CONFIGURATION_PROPERTIES)
                                || javaClass.isMetaAnnotatedWith(SpringStereotypes.CONFIGURATION_PROPERTIES)));
    }

    private static boolean collectFactoryAndImportedTypes(JavaClasses classes, Set<String> explicitlyRegisteredTypes) {
        boolean configurationPropertiesScanEnabled = false;
        for (JavaClass javaClass : classes) {
            if (collectImportedClasses(javaClass.getAnnotations(), explicitlyRegisteredTypes, new HashSet<>())) {
                configurationPropertiesScanEnabled = true;
            }
            for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                if (!SpringStereotypes.BEAN_ANNOTATED.test(method)) {
                    continue;
                }
                JavaClass returnType = method.getRawReturnType();
                if (!returnType.isPrimitive() && !returnType.isEquivalentTo(Object.class)) {
                    explicitlyRegisteredTypes.add(returnType.getName());
                    for (JavaConstructorCall call : method.getConstructorCallsFromSelf()) {
                        JavaClass constructed = call.getTargetOwner();
                        if (constructed.isAssignableTo(returnType.getName())) {
                            explicitlyRegisteredTypes.add(constructed.getName());
                        }
                    }
                }
            }
        }
        return configurationPropertiesScanEnabled;
    }

    private static boolean collectImportedClasses(
            Iterable<? extends JavaAnnotation<?>> annotations, Set<String> target, Set<String> visited) {
        boolean configPropsScan = false;
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (IMPORT.equals(name) || ENABLE_CONFIGURATION_PROPERTIES.equals(name)) {
                collectClassArrayAttribute(annotation, "value", target);
            }
            if (CONFIGURATION_PROPERTIES_SCAN.equals(name)) {
                configPropsScan = true;
            }
            if (visited.add(name)
                    && collectImportedClasses(annotation.getRawType().getAnnotations(), target, visited)) {
                configPropsScan = true;
            }
        }
        return configPropsScan;
    }

    private static void collectClassArrayAttribute(JavaAnnotation<?> annotation, String attribute, Set<String> target) {
        Object value = annotation.get(attribute).orElse(null);
        if (value instanceof Object[] array) {
            for (Object element : array) {
                if (element instanceof JavaClass javaClass) {
                    target.add(javaClass.getName());
                }
            }
        } else if (value instanceof JavaClass javaClass) {
            target.add(javaClass.getName());
        }
    }
}

/**
 * Flags stateful JDK processors stored in {@code static} fields or in instance fields of shared-scope
 * Spring or CDI beans, including positively identified subtypes.
 */
final class NoSharedStatefulJdkFormattersAndParsersRule extends AbstractArchitectureRule {

    private static final Set<String> UNSAFE_SHARED_FIELD_TYPES = Set.of(
            "java.text.SimpleDateFormat",
            "java.text.DateFormat",
            "java.text.DecimalFormat",
            "java.text.NumberFormat",
            "java.text.MessageFormat",
            "javax.xml.parsers.DocumentBuilder",
            "javax.xml.parsers.SAXParser",
            "javax.xml.transform.Transformer",
            "javax.xml.validation.Validator",
            "java.security.MessageDigest",
            "javax.crypto.Cipher",
            "javax.crypto.Mac",
            "java.security.Signature",
            "java.util.regex.Matcher");

    private static final Set<String> NON_SHARED_SCOPE_ANNOTATIONS = Set.of(
            "jakarta.enterprise.context.RequestScoped",
            "jakarta.enterprise.context.SessionScoped",
            "jakarta.enterprise.context.ConversationScoped",
            "jakarta.enterprise.context.Dependent",
            "org.springframework.web.context.annotation.RequestScope",
            "org.springframework.web.context.annotation.SessionScope",
            "org.springframework.batch.core.configuration.annotation.StepScope",
            "org.springframework.batch.core.configuration.annotation.JobScope");

    private static final Set<String> NON_SHARED_SPRING_SCOPE_NAMES =
            Set.of("prototype", "request", "session", "websocket", "step", "job", "thread");

    private static final Set<String> SHARED_CDI_SCOPE_ANNOTATIONS =
            Set.of("jakarta.enterprise.context.ApplicationScoped", "jakarta.inject.Singleton");

    private static final String SPRING_SCOPE = "org.springframework.context.annotation.Scope";
    private static final String PRODUCES = "jakarta.enterprise.inject.Produces";
    private static final String JAX_RS_PATH = "jakarta.ws.rs.Path";
    private static final String JAX_RS_PROVIDER = "jakarta.ws.rs.ext.Provider";

    NoSharedStatefulJdkFormattersAndParsersRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-019",
                "Classes should not store stateful JDK processors in static or shared-bean fields",
                ArchitectureCategory.CODING_PRACTICES,
                "MEDIUM",
                "Detects shared JDK formatters, XML processors, cryptographic engines, and regex matchers (SimpleDateFormat, DateFormat,"
                        + " DecimalFormat, NumberFormat, MessageFormat, DocumentBuilder, SAXParser, Transformer, or"
                        + " javax.xml.validation.Validator; MessageDigest, Cipher, Mac, Signature, Matcher), including"
                        + " known subtypes. Static fields and instance fields on shared-scope Spring or CDI beans"
                        + " can share mutable operation state. A subtype or provider does not establish safe concurrent use.",
                "Use java.time.format.DateTimeFormatter for dates and times, share Pattern rather than Matcher,"
                        + " create a fresh processor per operation, isolate instances with ThreadLocal, or synchronize"
                        + " the entire operation. Field declarations alone do not prove synchronization.",
                "https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/text/SimpleDateFormat.html"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        boolean checkBeans = context.platform() != ArchitecturePlatform.STANDALONE;
        Set<String> sharedProducedTypes = checkBeans ? sharedProducedTypes(context.classes()) : Set.of();
        Map<String, Optional<String>> jdkSuperclasses = new HashMap<>();
        return fields().that(
                        new DescribedPredicate<JavaField>("are static or declared on a shared-scope container bean") {
                            @Override
                            public boolean test(JavaField field) {
                                return !ArchitectureRuleSupport.isCompilerGenerated(field)
                                        && (field.getModifiers().contains(JavaModifier.STATIC)
                                                || checkBeans
                                                        && isSharedScopeBeanOrInheritedByOne(
                                                                field.getOwner(),
                                                                sharedProducedTypes,
                                                                context.platform(),
                                                                context.classes()));
                            }
                        })
                .and(observed(DescribedPredicate.alwaysTrue(), context))
                .should(new ArchCondition<JavaField>("not share mutable JDK processor state") {
                    @Override
                    public void check(JavaField field, ConditionEvents events) {
                        String typeName = field.getRawType().getName();
                        if (!isStatefulType(field.getRawType(), context, jdkSuperclasses)) {
                            return;
                        }
                        boolean isStatic = field.getModifiers().contains(JavaModifier.STATIC);
                        events.add(
                                SimpleConditionEvent.violated(
                                        field,
                                        (isStatic ? "Static field " : "Shared-bean field ")
                                                + field.getFullName()
                                                + " stores stateful JDK processor type "
                                                + typeName
                                                + "; review per-call or ThreadLocal isolation, or whole-operation synchronization"));
                    }
                })
                .as("Classes should not store stateful JDK processors in static or shared-bean fields")
                .allowEmptyShould(true);
    }

    private static boolean isStatefulType(
            JavaClass type, ArchitectureContext context, Map<String, Optional<String>> jdkSuperclasses) {
        Set<String> visited = new HashSet<>();
        while (!type.isPrimitive() && !type.isArray() && !type.isEquivalentTo(Object.class)) {
            if (!visited.add(type.getName())) {
                context.evidence().markRequiredUnknown();
                return false;
            }
            if (UNSAFE_SHARED_FIELD_TYPES.contains(type.getName())) {
                return true;
            }
            if (!type.isFullyImported()) {
                String name = type.getName();
                while (!name.equals(Object.class.getName())) {
                    if (UNSAFE_SHARED_FIELD_TYPES.contains(name)) {
                        return true;
                    }
                    Optional<String> parent = jdkSuperclasses.computeIfAbsent(
                            name, NoSharedStatefulJdkFormattersAndParsersRule::jdkSuperclass);
                    if (parent.isEmpty() || !visited.add(parent.get())) {
                        context.evidence().markRequiredUnknown();
                        return false;
                    }
                    name = parent.get();
                }
                return false;
            }
            Optional<JavaClass> parent = type.getRawSuperclass();
            if (parent.isEmpty()) {
                return false;
            }
            type = parent.get();
        }
        return false;
    }

    private static Optional<String> jdkSuperclass(String name) {
        // Only the platform loader may fill JDK stubs; never resolve or load application/provider classes.
        try (var input = ClassLoader.getPlatformClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (input == null) {
                return Optional.empty();
            }
            ClassReader reader;
            try {
                reader = new ClassReader(input);
            } catch (IllegalArgumentException ex) {
                // A future JDK class version can exceed the bundled ASM's supported versions.
                return Optional.empty();
            }
            if (!reader.getClassName().replace('/', '.').equals(name)) {
                throw new IllegalStateException("JDK processor hierarchy bytecode does not match the requested class");
            }
            return Optional.ofNullable(reader.getSuperName()).map(parent -> parent.replace('/', '.'));
        } catch (IOException ex) {
            throw new IllegalStateException("JDK processor hierarchy bytecode could not be read", ex);
        }
    }

    private static Set<String> sharedProducedTypes(Iterable<JavaClass> classes) {
        Set<String> produced = new HashSet<>();
        for (JavaClass javaClass : classes) {
            for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                boolean springSharedBean = method.isAnnotatedWith(SpringStereotypes.BEAN)
                        && !hasNonSharedScope(method.getAnnotations(), new HashSet<>());
                boolean cdiSharedProducer = method.isAnnotatedWith(PRODUCES)
                        && hasExplicitSharedCdiScope(method.getAnnotations(), new HashSet<>());
                if (!springSharedBean && !cdiSharedProducer) {
                    continue;
                }
                JavaClass returnType = method.getRawReturnType();
                if (returnType.isPrimitive() || returnType.isEquivalentTo(Object.class)) {
                    continue;
                }
                produced.add(returnType.getName());
                for (JavaConstructorCall call : method.getConstructorCallsFromSelf()) {
                    JavaClass constructed = call.getTargetOwner();
                    if (constructed.isAssignableTo(returnType.getName())) {
                        produced.add(constructed.getName());
                    }
                }
            }
        }
        return produced;
    }

    private static boolean isSharedScopeBeanOrInheritedByOne(
            JavaClass javaClass, Set<String> sharedProducedTypes, ArchitecturePlatform platform, JavaClasses view) {
        if (isDirectSharedScopeBean(javaClass, sharedProducedTypes, platform)) {
            return true;
        }
        for (JavaClass subclass : ArchitectureRuleSupport.observedSubclasses(javaClass, view)) {
            if (isDirectSharedScopeBean(subclass, sharedProducedTypes, platform)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDirectSharedScopeBean(
            JavaClass javaClass, Set<String> sharedProducedTypes, ArchitecturePlatform platform) {
        if (hasNonSharedScope(javaClass.getAnnotations(), new HashSet<>())) {
            return false;
        }
        if (sharedProducedTypes.contains(javaClass.getName())) {
            return true;
        }
        if (platform == ArchitecturePlatform.SPRING
                && (javaClass.isAnnotatedWith(JAX_RS_PATH) || javaClass.isAnnotatedWith(JAX_RS_PROVIDER))
                && !javaClass.isAnnotatedWith(SpringStereotypes.COMPONENT)
                && !javaClass.isMetaAnnotatedWith(SpringStereotypes.COMPONENT)
                && !hasExplicitSharedCdiScope(javaClass.getAnnotations(), new HashSet<>())) {
            return false;
        }
        return ContainerBeans.isAnnotatedBean(javaClass);
    }

    private static boolean hasExplicitSharedCdiScope(
            Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (NON_SHARED_SCOPE_ANNOTATIONS.contains(name)) {
                return false;
            }
            if (SHARED_CDI_SCOPE_ANNOTATIONS.contains(name)) {
                return true;
            }
            if (visited.add(name)
                    && hasExplicitSharedCdiScope(annotation.getRawType().getAnnotations(), visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNonSharedScope(Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (NON_SHARED_SCOPE_ANNOTATIONS.contains(name)) {
                return true;
            }
            if (SPRING_SCOPE.equals(name) && isNonSharedSpringScope(annotation)) {
                return true;
            }
            if (visited.add(name) && hasNonSharedScope(annotation.getRawType().getAnnotations(), visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNonSharedSpringScope(JavaAnnotation<?> scopeAnnotation) {
        for (String attribute : List.of("value", "scopeName")) {
            Object raw = scopeAnnotation.get(attribute).orElse(null);
            if (raw instanceof String scopeName && !scopeName.isBlank()) {
                return NON_SHARED_SPRING_SCOPE_NAMES.contains(scopeName);
            }
        }
        return false;
    }
}

/**
 * Flags asynchronous CDI observer methods ({@code @ObservesAsync}) that return reactive types
 * ({@code Uni}, {@code Multi}, {@code Mono}, {@code Flux}) or {@code CompletionStage} /
 * {@code CompletableFuture}. In CDI and Quarkus ArC, {@code @ObservesAsync} ignores the observer
 * method's return value: a returned {@code Uni} or {@code Mono} is never subscribed to (silently
 * dropping all work), and a returned {@code CompletionStage} is never awaited by {@code fireAsync()}.
 */
final class AsyncCdiObserversShouldNotReturnReactiveTypesRule extends AbstractArchitectureRule {

    private static final String OBSERVES_ASYNC = "jakarta.enterprise.event.ObservesAsync";

    private static final Set<String> UNSUPPORTED_RETURN_TYPES = Set.of(
            "io.smallrye.mutiny.Uni",
            "io.smallrye.mutiny.Multi",
            "reactor.core.publisher.Mono",
            "reactor.core.publisher.Flux",
            "java.util.concurrent.CompletionStage",
            "java.util.concurrent.CompletableFuture");

    AsyncCdiObserversShouldNotReturnReactiveTypesRule() {
        super(new ArchitectureRuleDefinition(
                "ARCH-CODE-020",
                "Asynchronous CDI observers should not return reactive types",
                ArchitectureCategory.CODING_PRACTICES,
                "MEDIUM",
                "Detects methods with a @jakarta.enterprise.event.ObservesAsync parameter whose return type is"
                        + " Mutiny Uni/Multi, Reactor Mono/Flux, or CompletionStage/CompletableFuture. CDI and"
                        + " Quarkus ArC ignore the return value of @ObservesAsync methods, so reactive pipelines"
                        + " are never subscribed to and returned stages are never awaited.",
                "Declare @ObservesAsync observer methods with a void return type and perform the work inside the"
                        + " observer body, or use Quarkus @ConsumeEvent on the Vert.x event bus when reactive Uni"
                        + " handling is intended.",
                "https://quarkus.io/guides/cdi-reference#events-and-observers"));
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        return classes()
                .should(new ArchCondition<JavaClass>("declare void-returning @ObservesAsync observer methods") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                            if (!hasObservesAsyncParameter(method)) {
                                continue;
                            }
                            context.evidence().observed();
                            JavaClass returnType = declaredReturnType(method);
                            if (isUnsupportedAsyncObserverReturnType(returnType)) {
                                events.add(SimpleConditionEvent.violated(
                                        method,
                                        "Asynchronous CDI observer " + method.getFullName()
                                                + " returns " + returnType.getName()
                                                + "; @ObservesAsync ignores reactive and CompletionStage return"
                                                + " values, so return void instead"));
                            }
                        }
                    }
                })
                .as("Asynchronous CDI observers should not return reactive types");
    }

    private static boolean hasObservesAsyncParameter(JavaMethod method) {
        for (JavaParameter parameter : KotlinBytecode.declaredParameters(method)) {
            if (parameter.isAnnotatedWith(OBSERVES_ASYNC) || parameter.isMetaAnnotatedWith(OBSERVES_ASYNC)) {
                return true;
            }
        }
        return false;
    }

    private static JavaClass declaredReturnType(JavaMethod method) {
        if (KotlinBytecode.isSuspendFunction(method)) {
            return KotlinBytecode.suspendResultType(method)
                    .map(JavaType::toErasure)
                    .orElseGet(method::getRawReturnType);
        }
        return method.getRawReturnType();
    }

    private static boolean isUnsupportedAsyncObserverReturnType(JavaClass returnType) {
        return UNSUPPORTED_RETURN_TYPES.contains(returnType.getName())
                || UNSUPPORTED_RETURN_TYPES.stream().anyMatch(returnType::isAssignableTo);
    }
}

/**
 * Flags {@code @Bean} factory methods in Spring {@code @Configuration} or stereotype classes that
 * return legacy Jackson 2 {@code com.fasterxml.jackson.databind.ObjectMapper} or
 * {@code Jackson2ObjectMapperBuilderCustomizer} on Spring Boot 4 without an explicit Jackson 2
 * opt-in or intentional dual-mapper configuration.
 */
final class LegacyJackson2ObjectMapperBeanRule extends AbstractArchitectureRule {

    static final String SPRING_BOOT_4_JACKSON_MARKER =
            "org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer";
    static final String SPRING_BOOT_4_JACKSON2_MARKER =
            "org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration";
    static final String JACKSON_2_OBJECT_MAPPER = "com.fasterxml.jackson.databind.ObjectMapper";
    static final String JACKSON_2_JSON_MAPPER = "com.fasterxml.jackson.databind.json.JsonMapper";
    static final String BOOT_3_JACKSON_2_CUSTOMIZER =
            "org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer";
    static final String BOOT_4_JACKSON_2_CUSTOMIZER =
            "org.springframework.boot.jackson2.autoconfigure.Jackson2ObjectMapperBuilderCustomizer";

    private static final String JACKSON_3_JSON_MAPPER = "tools.jackson.databind.json.JsonMapper";
    private static final String JACKSON_3_OBJECT_MAPPER = "tools.jackson.databind.ObjectMapper";
    private static final String JACKSON_2_BUILDER =
            "org.springframework.http.converter.json.Jackson2ObjectMapperBuilder";
    private static final String JACKSON_2_HTTP_CONVERTER =
            "org.springframework.http.converter.json.MappingJackson2HttpMessageConverter";
    private static final String JACKSON_2_JSON_ENCODER = "org.springframework.http.codec.json.Jackson2JsonEncoder";
    private static final String JACKSON_2_JSON_DECODER = "org.springframework.http.codec.json.Jackson2JsonDecoder";
    private static final String IMPORT = "org.springframework.context.annotation.Import";
    private static final String KOTLIN_DEPRECATED = "kotlin.Deprecated";

    private static final Set<String> SPRING_STEREOTYPE_NAMES = Set.of(
            SpringStereotypes.COMPONENT,
            SpringStereotypes.SERVICE,
            SpringStereotypes.REPOSITORY,
            SpringStereotypes.CONTROLLER,
            SpringStereotypes.REST_CONTROLLER,
            SpringStereotypes.CONFIGURATION,
            SpringStereotypes.SPRING_BOOT_APPLICATION,
            SpringStereotypes.SPRING_BOOT_CONFIGURATION,
            SpringStereotypes.AUTO_CONFIGURATION);

    private final Predicate<String> classPresent;

    LegacyJackson2ObjectMapperBeanRule() {
        this(LegacyJackson2ObjectMapperBeanRule::isClassPresent);
    }

    LegacyJackson2ObjectMapperBeanRule(Predicate<String> classPresent) {
        super(new ArchitectureRuleDefinition(
                "ARCH-SPRING-033",
                "Legacy Jackson 2 ObjectMapper @Bean does not configure Spring Boot 4's Jackson 3 JsonMapper",
                ArchitectureCategory.SPRING_STEREOTYPES,
                "MEDIUM",
                "Detects @Bean factory methods in @Configuration or stereotype classes returning legacy Jackson 2"
                        + " com.fasterxml.jackson.databind.ObjectMapper or Jackson2ObjectMapperBuilderCustomizer"
                        + " when Spring Boot 4's Jackson 3 JsonMapper auto-configuration is active and no explicit"
                        + " Jackson 2 opt-in or companion Jackson 3 JsonMapper/JsonMapperBuilderCustomizer @Bean is"
                        + " present.",
                "Migrate JSON customization to Spring Boot 4's Jackson 3 JsonMapperBuilderCustomizer or"
                        + " tools.jackson.databind.json.JsonMapper @Bean (or mark transitional legacy Jackson 2"
                        + " @Bean methods @Deprecated alongside the primary JsonMapper @Bean).",
                "https://docs.spring.io/spring-boot/reference/features/json.html"));
        this.classPresent = classPresent;
    }

    @Override
    ArchRule rule(ArchitectureContext context) {
        if (context.platform() != ArchitecturePlatform.SPRING || !classPresent.test(SPRING_BOOT_4_JACKSON_MARKER)) {
            return null;
        }
        JacksonWiringSummary wiring =
                inspectWiring(context.classes(), classPresent.test(SPRING_BOOT_4_JACKSON2_MARKER));
        return classes()
                .should(
                        new ArchCondition<JavaClass>(
                                "configure Spring Boot 4's Jackson 3 JsonMapper rather than an orphaned Jackson 2 @Bean") {
                            @Override
                            public void check(JavaClass javaClass, ConditionEvents events) {
                                if (!isSpringConfigurationOrStereotype(javaClass)) {
                                    return;
                                }
                                boolean classDeprecated = isDeprecated(javaClass);
                                for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                                    if (!isBeanMethod(method)) {
                                        continue;
                                    }
                                    context.evidence().observed();
                                    if (classDeprecated || isDeprecated(method)) {
                                        continue;
                                    }
                                    JavaClass returnType = method.getRawReturnType();
                                    String returnTypeName = returnType.getName();
                                    if (JACKSON_2_OBJECT_MAPPER.equals(returnTypeName)
                                            || JACKSON_2_JSON_MAPPER.equals(returnTypeName)) {
                                        if (wiring.hasJackson3Bean() || wiring.hasExplicitJackson2OptIn()) {
                                            continue;
                                        }
                                        events.add(
                                                SimpleConditionEvent.violated(
                                                        method,
                                                        "@Bean method " + method.getFullName()
                                                                + " returns legacy Jackson 2 " + returnTypeName
                                                                + ", which does not configure Spring Boot 4's auto-configured"
                                                                + " Jackson 3 JsonMapper (tools.jackson.databind.json.JsonMapper)"));
                                    } else if (BOOT_3_JACKSON_2_CUSTOMIZER.equals(returnTypeName)
                                            || returnType.isAssignableTo(BOOT_3_JACKSON_2_CUSTOMIZER)) {
                                        if (wiring.jackson2BuilderBeanPresent()) {
                                            continue;
                                        }
                                        events.add(SimpleConditionEvent.violated(
                                                method,
                                                "@Bean method " + method.getFullName()
                                                        + " returns legacy " + returnTypeName
                                                        + ", which Spring Boot 4 does not apply to its Jackson 3"
                                                        + " JsonMapper; use JsonMapperBuilderCustomizer instead"));
                                    } else if (BOOT_4_JACKSON_2_CUSTOMIZER.equals(returnTypeName)
                                            || returnType.isAssignableTo(BOOT_4_JACKSON_2_CUSTOMIZER)) {
                                        if (wiring.hasExplicitJackson2OptIn()) {
                                            continue;
                                        }
                                        events.add(SimpleConditionEvent.violated(
                                                method,
                                                "@Bean method " + method.getFullName()
                                                        + " returns " + returnTypeName
                                                        + " without Jackson 2 auto-configuration opt-in, so Spring"
                                                        + " Boot 4's Jackson 3 JsonMapper ignores it; use"
                                                        + " JsonMapperBuilderCustomizer instead"));
                                    }
                                }
                            }
                        })
                .as("Legacy Jackson 2 ObjectMapper @Bean does not configure Spring Boot 4's Jackson 3 JsonMapper");
    }

    private record JacksonWiringSummary(
            boolean hasJackson3Bean, boolean hasExplicitJackson2OptIn, boolean jackson2BuilderBeanPresent) {}

    private static JacksonWiringSummary inspectWiring(JavaClasses classes, boolean jackson2AutoConfigPresent) {
        boolean hasJackson3Bean = false;
        boolean jackson2AutoConfigImported = jackson2AutoConfigPresent;
        boolean jackson2BuilderBeanPresent = false;
        boolean jackson2TransportWired = false;

        for (JavaClass javaClass : classes) {
            if (!jackson2AutoConfigImported
                    && importsJackson2AutoConfiguration(javaClass.getAnnotations(), new HashSet<>())) {
                jackson2AutoConfigImported = true;
            }
            for (JavaConstructorCall call : javaClass.getConstructorCallsFromSelf()) {
                JavaClass constructed = call.getTargetOwner();
                if (isJackson2TransportType(constructed)) {
                    jackson2TransportWired = true;
                }
            }
            for (JavaMethod method : ArchitectureRuleSupport.declaredMethods(javaClass)) {
                if (!isBeanMethod(method)) {
                    continue;
                }
                JavaClass returnType = method.getRawReturnType();
                String name = returnType.getName();
                if (JACKSON_3_JSON_MAPPER.equals(name)
                        || JACKSON_3_OBJECT_MAPPER.equals(name)
                        || SPRING_BOOT_4_JACKSON_MARKER.equals(name)
                        || returnType.isAssignableTo(JACKSON_3_OBJECT_MAPPER)
                        || returnType.isAssignableTo(SPRING_BOOT_4_JACKSON_MARKER)) {
                    hasJackson3Bean = true;
                }
                if (JACKSON_2_BUILDER.equals(name) || returnType.isAssignableTo(JACKSON_2_BUILDER)) {
                    jackson2BuilderBeanPresent = true;
                }
                if (isJackson2TransportType(returnType)) {
                    jackson2TransportWired = true;
                }
            }
        }
        return new JacksonWiringSummary(
                hasJackson3Bean,
                jackson2AutoConfigImported || jackson2BuilderBeanPresent || jackson2TransportWired,
                jackson2BuilderBeanPresent);
    }

    private static boolean isJackson2TransportType(JavaClass type) {
        String name = type.getName();
        return JACKSON_2_HTTP_CONVERTER.equals(name)
                || JACKSON_2_JSON_ENCODER.equals(name)
                || JACKSON_2_JSON_DECODER.equals(name)
                || type.isAssignableTo(JACKSON_2_HTTP_CONVERTER)
                || type.isAssignableTo(JACKSON_2_JSON_ENCODER)
                || type.isAssignableTo(JACKSON_2_JSON_DECODER);
    }

    private static boolean importsJackson2AutoConfiguration(
            Iterable<? extends JavaAnnotation<?>> annotations, Set<String> visited) {
        for (JavaAnnotation<?> annotation : annotations) {
            String name = annotation.getRawType().getName();
            if (IMPORT.equals(name)) {
                Object value = annotation.get("value").orElse(null);
                if (value instanceof Object[] array) {
                    for (Object element : array) {
                        if (element instanceof JavaClass imported
                                && SPRING_BOOT_4_JACKSON2_MARKER.equals(imported.getName())) {
                            return true;
                        }
                    }
                } else if (value instanceof JavaClass imported
                        && SPRING_BOOT_4_JACKSON2_MARKER.equals(imported.getName())) {
                    return true;
                }
            }
            if (visited.add(name)
                    && importsJackson2AutoConfiguration(annotation.getRawType().getAnnotations(), visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSpringConfigurationOrStereotype(JavaClass javaClass) {
        if (SPRING_STEREOTYPE_NAMES.stream().anyMatch(javaClass::isAnnotatedWith)
                || javaClass.isMetaAnnotatedWith(SpringStereotypes.COMPONENT)
                || javaClass.isMetaAnnotatedWith(SpringStereotypes.CONFIGURATION)) {
            return true;
        }
        for (JavaAnnotation<?> annotation : javaClass.getAnnotations()) {
            if (SPRING_STEREOTYPE_NAMES.contains(annotation.getRawType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBeanMethod(JavaMethod method) {
        return SpringStereotypes.BEAN_ANNOTATED.test(method) || method.isMetaAnnotatedWith(SpringStereotypes.BEAN);
    }

    private static boolean isDeprecated(CanBeAnnotated annotated) {
        return annotated.isAnnotatedWith(Deprecated.class) || annotated.isAnnotatedWith(KOTLIN_DEPRECATED);
    }

    private static boolean isClassPresent(String name) {
        ClassLoader[] loaders = {
            LegacyJackson2ObjectMapperBeanRule.class.getClassLoader(),
            Thread.currentThread().getContextClassLoader()
        };
        for (ClassLoader loader : loaders) {
            if (loader == null) continue;
            try {
                Class.forName(name, false, loader);
                return true;
            } catch (ClassNotFoundException | LinkageError ex) {
                // Absent from this loader; try the next one.
            }
        }
        return false;
    }
}
