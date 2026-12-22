package io.github.jdubois.bootui.autoconfigure.security;

import static io.github.jdubois.bootui.autoconfigure.security.SecurityRuntimeHints.FRAMEWORK_TYPES;

import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.AuthorizationMapping;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.ChainDetails;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.CorsConfigModel;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.FilterChainModel;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.GrantState;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.MatcherFacts;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.PasswordEncoderModel;
import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.core.dto.SecurityScanStatusDto;
import io.github.jdubois.bootui.core.dto.SecuritySeverityCountDto;
import io.github.jdubois.bootui.engine.action.ActionOperations;
import io.github.jdubois.bootui.engine.action.SingleFlightAction;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import io.github.jdubois.bootui.engine.security.CspPolicy;
import io.github.jdubois.bootui.engine.security.TlsGroupObservation;
import io.github.jdubois.bootui.engine.security.TlsGroupRule;
import io.github.jdubois.bootui.engine.security.WebSocketOriginObservation;
import io.github.jdubois.bootui.engine.security.WebSocketOriginRule;
import io.github.jdubois.bootui.engine.staticsecurity.SpotBugsAnalyzerVersionRule;
import io.github.jdubois.bootui.engine.staticsecurity.StaticSecurityAdvisorService;
import io.github.jdubois.bootui.engine.staticsecurity.StaticSecurityAnalysisDetector;
import io.github.jdubois.bootui.engine.staticsecurity.StaticSecurityAnalysisRule;
import io.github.jdubois.bootui.engine.support.SeverityOrder;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.springframework.aop.ClassFilter;
import org.springframework.aop.MethodMatcher;
import org.springframework.aop.Pointcut;
import org.springframework.aop.SpringProxy;
import org.springframework.aop.framework.AdvisedSupport;
import org.springframework.aop.framework.autoproxy.AbstractAdvisorAutoProxyCreator;
import org.springframework.aop.framework.autoproxy.AbstractAutoProxyCreator;
import org.springframework.aop.framework.autoproxy.BeanFactoryAdvisorRetrievalHelper;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.aop.framework.autoproxy.InfrastructureAdvisorAutoProxyCreator;
import org.springframework.aop.support.AbstractBeanFactoryPointcutAdvisor;
import org.springframework.aop.support.AbstractGenericPointcutAdvisor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.ComposablePointcut;
import org.springframework.aop.support.DefaultBeanFactoryPointcutAdvisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationClassFilter;
import org.springframework.aop.support.annotation.AnnotationMethodMatcher;
import org.springframework.aop.target.SingletonTargetSource;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.annotation.AnnotatedGenericBeanDefinition;
import org.springframework.beans.factory.aot.BeanInstanceSupplier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.AbstractBeanFactory;
import org.springframework.beans.factory.support.FactoryBeanRegistrySupport;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.ScannedGenericBeanDefinition;
import org.springframework.core.NativeDetector;
import org.springframework.core.env.Environment;
import org.springframework.core.type.StandardMethodMetadata;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.SingleResultAuthorizationManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.access.intercept.RequestMatcherDelegatingAuthorizationManager;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.debug.DebugFilter;
import org.springframework.security.web.firewall.DefaultHttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.security.web.session.SessionManagementFilter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcherEntry;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

/**
 * Bounded, on-demand Spring Security advisor.
 *
 * <p>The scanner reads the registered {@code SecurityFilterChain} beans and related security beans,
 * builds a read-only model, and runs a curated registry of static best-practice checks. It never
 * executes application authorization, matcher, credential or endpoint callbacks, and never surfaces
 * credentials, keys, or session identifiers. Unsupported structures remain unknown.</p>
 */
final class SecurityScanner {

    static final Set<String> RETIRED_RULE_IDS = SecurityRuleRegistry.RETIRED_RULE_IDS;
    private static final String ANALYZER = "BootUI Spring Security Advisor";
    private static final String NO_FILTER_CHAIN_PROXY_ERROR = "No Spring Security FilterChainProxy is available.";
    private static final String DISCLAIMER =
            "Heuristic Spring Security rules run against the host application's registered filter chains "
                    + "and security beans only. These checks are review prompts, not verdicts, and should be "
                    + "validated against the application's threat model.";
    private static final List<String> SEVERITIES = List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO");
    private static final int MAX_BEAN_SCAN = 5000;
    private static final String SPRING_SECURITY_FILTER_CHAIN_BEAN_NAME = "springSecurityFilterChain";
    private static final String OBSERVATION_AUTHORIZATION_MANAGER_CLASS_NAME =
            "org.springframework.security.authorization.ObservationAuthorizationManager";

    private static final Comparator<SecurityRuleResultDto> IMPORTANCE_ORDER = Comparator.comparingInt(
                    (SecurityRuleResultDto result) -> severityRank(result.severity()))
            .thenComparing(Comparator.comparingInt(SecurityRuleResultDto::violationCount)
                    .reversed())
            .thenComparing(SecurityRuleResultDto::id);

    private final Supplier<SecurityDiscovery> discoverySupplier;
    private final Supplier<Path> projectRootSupplier;
    private final StaticSecurityAnalysisDetector staticSecurityDetector = new StaticSecurityAnalysisDetector();
    private final Clock clock;
    private Supplier<WebSocketOriginObservation> webSocketOrigins = WebSocketOriginObservation::unavailable;
    private Supplier<TlsGroupObservation> tlsGroups = () -> TlsGroupObservation.UNKNOWN;
    private Supplier<io.github.jdubois.bootui.engine.security.AgenticSecurityObservation> agenticSecurity =
            io.github.jdubois.bootui.engine.security.AgenticSecurityObservation::notApplicable;
    private Supplier<io.github.jdubois.bootui.core.dto.PentestingReport> hygieneScan = null;

    void setTlsGroupsSupplier(Supplier<TlsGroupObservation> supplier) {
        this.tlsGroups = java.util.Objects.requireNonNull(supplier);
    }

    void setWebSocketOriginsSupplier(Supplier<WebSocketOriginObservation> supplier) {
        this.webSocketOrigins = java.util.Objects.requireNonNull(supplier);
    }

    void setAgenticSecuritySupplier(
            Supplier<io.github.jdubois.bootui.engine.security.AgenticSecurityObservation> supplier) {
        this.agenticSecurity = java.util.Objects.requireNonNull(supplier);
    }

    void setPentestingHygieneSupplier(Supplier<io.github.jdubois.bootui.core.dto.PentestingReport> supplier) {
        this.hygieneScan = supplier;
    }

    private final SingleFlightAction singleFlight = new SingleFlightAction();
    private final AdvisorScanState<SecurityReport> scanState =
            new AdvisorScanState<>(SecurityReport::withViolationDetails, SecurityScanner::ruleCatalog);

    SecurityScanner(
            ObjectProvider<FilterChainProxy> filterChainProxies,
            ObjectProvider<ListableBeanFactory> beanFactories,
            Environment environment,
            Clock clock) {
        this(() -> discover(filterChainProxies, beanFactories, environment), clock, () -> null);
    }

    SecurityScanner(
            ObjectProvider<FilterChainProxy> filterChainProxies,
            ObjectProvider<ListableBeanFactory> beanFactories,
            Environment environment,
            Clock clock,
            Supplier<Path> projectRootSupplier) {
        this(() -> discover(filterChainProxies, beanFactories, environment), clock, projectRootSupplier);
    }

    SecurityScanner(ListableBeanFactory beanFactory, Environment environment, Clock clock) {
        this(() -> discover(beanFactory, environment), clock, () -> null);
    }

    SecurityScanner(SecurityContext context, Clock clock) {
        this(() -> new SecurityDiscovery(context, List.of()), clock, () -> null);
    }

    SecurityScanner(SecurityContext context, Clock clock, Supplier<Path> projectRootSupplier) {
        this(() -> new SecurityDiscovery(context, List.of()), clock, projectRootSupplier);
    }

    private SecurityScanner(Supplier<SecurityDiscovery> discoverySupplier, Clock clock) {
        this(discoverySupplier, clock, () -> null);
    }

    private SecurityScanner(
            Supplier<SecurityDiscovery> discoverySupplier, Clock clock, Supplier<Path> projectRootSupplier) {
        this.discoverySupplier = discoverySupplier;
        this.projectRootSupplier = projectRootSupplier;
        this.clock = clock;
    }

    SecurityReport initialReport() {
        return report(
                "NOT_SCANNED",
                "Security Advisor has not run yet. Run security checks in the panel, or call security_scan"
                        + " (bootui security scan), to inspect the filter chains.",
                null,
                0,
                0,
                List.of());
    }

    SecurityReport scan() {
        return singleFlight.run(ActionOperations.SECURITY_SCAN, () -> {
            AdvisorViolationCollector collector = scanState.collector();
            SecurityReport withWs = WebSocketOriginRule.append(doScan(collector), webSocketOrigins, collector);
            SecurityReport withAi = io.github.jdubois.bootui.engine.security.AgenticSecurityRules.append(
                    withWs, agenticSecurity, collector);
            SecurityReport withHygiene = io.github.jdubois.bootui.engine.security.PentestingHygieneRules.append(
                    withAi, hygieneScan, collector);
            return scanState.publish(TlsGroupRule.append(withHygiene, tlsGroups.get(), collector), collector);
        });
    }

    SecurityReport lastReport() {
        return scanState.currentReport(this::initialReport);
    }

    AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        return scanState.ruleViolations(ruleId, scanId, offset, limit);
    }

    void setViolationRetentionLimit(IntSupplier limit) {
        scanState.setRetentionLimit(limit);
    }

    Map<Operation, Authentication> exposureAuthentication(List<MappingDto> routes) {
        SecurityDiscovery discovery = discoverySupplier.get();
        SecurityContext context = discovery == null ? null : discovery.context();
        if (context == null || context.chains().isEmpty()) return Map.of();
        String servletPath = context.environment().getProperty("spring.mvc.servlet.path");
        if (servletPath != null && !servletPath.isBlank() && !"/".equals(servletPath)) return Map.of();
        Map<Operation, Authentication> result = new LinkedHashMap<>();
        for (var route : routes) {
            var key = new Operation(route.method(), route.pattern());
            for (FilterChainModel chain : context.chains()) {
                var details = chain.details();
                if (!details.chainSupported() || details.matcher() == null) break;
                Boolean matches = details.matcher().matches(route.method(), route.pattern());
                if (matches == null) break;
                if (!matches) continue;
                if (!details.filtersKnown()) break;
                Boolean grant = grantFor(details.mappings(), route.method(), route.pattern());
                if (Boolean.FALSE.equals(grant)) {
                    result.put(key, Authentication.RESTRICTED);
                } else if (Boolean.TRUE.equals(grant)
                        && context.evidence().methodFamiliesKnown()
                        && context.evidence().enabledMethodFamilies().isEmpty()
                        && !context.globalMethodSecurityLegacyPresent()) {
                    result.put(key, Authentication.PUBLIC);
                }
                break;
            }
        }
        return Map.copyOf(result);
    }

    private SecurityReport doScan(AdvisorViolationCollector collector) {
        SecurityDiscovery discovery = safeDiscovery();
        SecurityContext context = discovery.context();
        if (context == null) {
            StaticSecurityAnalysisDetector.Inspection inspection = inspectStaticSecurity();
            boolean proxyUnavailable =
                    discovery.errors().isEmpty() || discovery.errors().equals(List.of(NO_FILTER_CHAIN_PROXY_ERROR));
            boolean staticOnly = proxyUnavailable;
            String analyzer = staticOnly ? StaticSecurityAdvisorService.ANALYZER : ANALYZER;
            String disclaimer = staticOnly ? StaticSecurityAdvisorService.DISCLAIMER : DISCLAIMER;
            String message = proxyUnavailable
                    ? "No Spring Security FilterChainProxy was found to inspect."
                    : "Spring Security configuration could not be read: " + String.join("; ", discovery.errors());
            if (inspection.state() == StaticSecurityAnalysisDetector.State.NOT_APPLICABLE) {
                return report(
                        analyzer,
                        disclaimer,
                        "DISABLED",
                        message,
                        clock.millis(),
                        0,
                        0,
                        List.of(),
                        AdvisorEvidenceDto.unknown());
            }
            List<SecurityRuleResultDto> staticFindings = StaticSecurityAnalysisRule.evaluate(inspection, collector);
            String staticMessage;
            if (inspection.state() == StaticSecurityAnalysisDetector.State.CONFIGURED) {
                staticMessage = inspection.spotBugsCompatibility().isPresent()
                        ? "A recognized static analyzer is declared locally, but the declared SpotBugs version cannot "
                                + "analyze this Java release. No Spring Security filter chain was found to inspect."
                        : "A recognized static analyzer is declared locally, but no Spring Security filter "
                                + "chain was found to inspect. BootUI does not verify analyzer execution.";
            } else if (inspection.state() == StaticSecurityAnalysisDetector.State.NOT_CONFIGURED) {
                staticMessage = "No Spring Security filter chain was found to inspect. No local static analyzer "
                        + "declaration was found.";
            } else {
                staticMessage = "No Spring Security filter chain was found to inspect, and local static analyzer "
                        + "declarations could not be assessed.";
            }
            message = proxyUnavailable ? staticMessage : message + " " + staticMessage;
            AdvisorEvidenceDto evidence = AdvisorEvidenceDto.unknown();
            if (inspection.state() == StaticSecurityAnalysisDetector.State.INDETERMINATE) {
                evidence = StaticSecurityAnalysisRule.addAssessmentLimitation(evidence);
            }
            return report(
                    analyzer,
                    disclaimer,
                    "PARTIAL",
                    message,
                    clock.millis(),
                    0,
                    inspection.rulesEvaluated(),
                    staticFindings,
                    evidence);
        }

        SecurityContext evaluationContext = context.withViolationCollector(collector);
        context.evidence().evaluation().reset();
        List<SecurityRuleResultDto> results = new ArrayList<>(SecurityRuleRegistry.activeRules().stream()
                .map(rule -> rule.evaluate(evaluationContext))
                .toList());
        for (SecurityRuleResultDto result : results) {
            if ("PASS".equals(result.status()) || "VIOLATION".equals(result.status())) {
                collector.markConcluded(result.id(), AdvisorViolationCollector.ALL_SCOPES);
            }
        }
        int chains = context.chains().size();
        AdvisorEvidenceDto evidence = evidence(discovery);
        StaticSecurityAnalysisDetector.Inspection inspection = inspectStaticSecurity();
        results.addAll(StaticSecurityAnalysisRule.evaluate(inspection, collector));
        if (inspection.state() == StaticSecurityAnalysisDetector.State.INDETERMINATE) {
            evidence = StaticSecurityAnalysisRule.addAssessmentLimitation(evidence);
        }
        boolean incomplete = !evidence.coverageComplete();
        String status = incomplete ? "PARTIAL" : "SCANNED";
        String message = "Security Advisor completed against " + chains + " filter chain" + (chains == 1 ? "." : "s.");
        if (!discovery.errors().isEmpty()) {
            message += " Some configuration remains unobserved: " + String.join("; ", discovery.errors());
        }
        if (incomplete) {
            message += " Unsupported or incomplete evidence remains unknown; skipped checks are not security passes.";
        }
        if (inspection.state() == StaticSecurityAnalysisDetector.State.INDETERMINATE) {
            message += " Static analyzer configuration could not be assessed.";
        }
        int rulesEvaluated = SecurityRuleRegistry.activeRules().size() + inspection.rulesEvaluated();
        return report(status, message, clock.millis(), chains, rulesEvaluated, results, evidence);
    }

    private StaticSecurityAnalysisDetector.Inspection inspectStaticSecurity() {
        try {
            return staticSecurityDetector.inspect(projectRootSupplier == null ? null : projectRootSupplier.get());
        } catch (RuntimeException | LinkageError ex) {
            return new StaticSecurityAnalysisDetector.Inspection(StaticSecurityAnalysisDetector.State.INDETERMINATE);
        }
    }

    private static List<String> ruleCatalog() {
        List<String> ids = new ArrayList<>(AdvisorScanState.ruleIds(
                SecurityRuleRegistry.activeRules(), rule -> rule.definition().id()));
        ids.add(StaticSecurityAnalysisDetector.RULE_ID);
        ids.add(SpotBugsAnalyzerVersionRule.RULE_ID);
        ids.add(WebSocketOriginRule.ID);
        ids.add(TlsGroupRule.ID);
        ids.addAll(io.github.jdubois.bootui.engine.security.AgenticSecurityRules.RULE_IDS);
        ids.addAll(io.github.jdubois.bootui.engine.security.PentestingHygieneRules.ruleIds());
        return List.copyOf(ids);
    }

    private static AdvisorEvidenceDto evidence(SecurityDiscovery discovery) {
        return discovery.context().evidence().evaluation().evidence(discovery.errors());
    }

    private SecurityReport report(
            String status,
            String message,
            Long scannedAt,
            int filterChainsAnalyzed,
            int rulesEvaluated,
            List<SecurityRuleResultDto> results) {
        return report(
                status,
                message,
                scannedAt,
                filterChainsAnalyzed,
                rulesEvaluated,
                results,
                AdvisorEvidenceDto.unknown());
    }

    private SecurityReport report(
            String status,
            String message,
            Long scannedAt,
            int filterChainsAnalyzed,
            int rulesEvaluated,
            List<SecurityRuleResultDto> results,
            AdvisorEvidenceDto evidence) {
        return report(
                ANALYZER,
                DISCLAIMER,
                status,
                message,
                scannedAt,
                filterChainsAnalyzed,
                rulesEvaluated,
                results,
                evidence);
    }

    private SecurityReport report(
            String analyzer,
            String disclaimer,
            String status,
            String message,
            Long scannedAt,
            int filterChainsAnalyzed,
            int rulesEvaluated,
            List<SecurityRuleResultDto> results,
            AdvisorEvidenceDto evidence) {
        List<SecurityRuleResultDto> violations = violationResults(results);
        int violationsFound = violations.size();
        SecurityScanStatusDto scan = new SecurityScanStatusDto(
                analyzer, status, message, scannedAt, rulesEvaluated, filterChainsAnalyzed, violationsFound);
        return new SecurityReport(
                true,
                disclaimer,
                chainDescriptions(scannedAt == null ? null : lastContext),
                filterChainsAnalyzed,
                rulesEvaluated,
                violationsFound,
                severityCounts(violations),
                scan,
                violations,
                analysisErrors(results),
                evidence);
    }

    // The most recent context, captured so the report can list chain matchers.
    private volatile SecurityContext lastContext;

    SecurityReport applyDismissals(SecurityReport report, Set<String> dismissedIds) {
        if (report == null || dismissedIds == null || dismissedIds.isEmpty()) {
            return report;
        }
        List<SecurityRuleResultDto> marked = report.results().stream()
                .map(result -> result.withDismissed(dismissedIds.contains(result.id())))
                .toList();
        List<SecurityRuleResultDto> active =
                marked.stream().filter(result -> !result.dismissed()).toList();
        int violationsFound = active.size();
        SecurityScanStatusDto scan = report.scan();
        SecurityScanStatusDto updatedScan = new SecurityScanStatusDto(
                scan.analyzer(),
                scan.status(),
                scan.message(),
                scan.scannedAt(),
                scan.rulesEvaluated(),
                scan.filterChainsAnalyzed(),
                violationsFound);
        return new SecurityReport(
                        report.localOnly(),
                        report.disclaimer(),
                        report.filterChains(),
                        report.filterChainsAnalyzed(),
                        report.rulesEvaluated(),
                        violationsFound,
                        severityCounts(active),
                        updatedScan,
                        marked,
                        report.analysisErrors(),
                        report.evidence())
                .withViolationDetails(report.violationDetails());
    }

    static List<SecurityRuleResultDto> analysisErrors(List<SecurityRuleResultDto> results) {
        return results.stream()
                .filter(result -> SecurityRuleSupport.ERROR.equals(result.status()))
                .sorted(Comparator.comparing(SecurityRuleResultDto::id))
                .toList();
    }

    private SecurityDiscovery safeDiscovery() {
        lastContext = null;
        try {
            SecurityDiscovery discovery = discoverySupplier.get();
            if (discovery == null) {
                return SecurityDiscovery.empty(NO_FILTER_CHAIN_PROXY_ERROR);
            }
            lastContext = discovery.context();
            return discovery;
        } catch (RuntimeException | LinkageError ex) {
            return SecurityDiscovery.empty(safeMessage(ex));
        }
    }

    private static List<String> chainDescriptions(SecurityContext context) {
        if (context == null) {
            return List.of();
        }
        return context.chains().stream().map(FilterChainModel::matcher).toList();
    }

    // ── Discovery ──────────────────────────────────────────────────────────────

    private static SecurityDiscovery discover(
            ObjectProvider<FilterChainProxy> filterChainProxies,
            ObjectProvider<ListableBeanFactory> beanFactories,
            Environment environment) {
        ListableBeanFactory beanFactory;
        try {
            beanFactory = beanFactories.getIfAvailable();
        } catch (RuntimeException | LinkageError ex) {
            return SecurityDiscovery.empty(safeMessage(ex));
        }
        return discover(beanFactory, environment);
    }

    private static SecurityDiscovery discover(ListableBeanFactory beanFactory, Environment environment) {
        environment = SecurityEnvironmentSnapshot.capture(environment);
        FilterChainProxy proxy = null;
        boolean securityDebugFilterPresent = false;
        if (beanFactory instanceof SingletonBeanRegistry singletons) {
            Object securityFilter = registeredSingleton(singletons, SPRING_SECURITY_FILTER_CHAIN_BEAN_NAME);
            if (securityFilter instanceof FilterChainProxy filterChainProxy) {
                proxy = nativeFilterChainProxy(filterChainProxy);
            } else if (securityFilter instanceof DebugFilter debugFilter) {
                Object wrapped = readField(debugFilter, "filterChainProxy");
                if (wrapped instanceof FilterChainProxy filterChainProxy)
                    proxy = nativeFilterChainProxy(filterChainProxy);
                securityDebugFilterPresent = true;
            }
            if (proxy == null) {
                for (Object singleton : existingSingletons(beanFactory, FilterChainProxy.class)) {
                    proxy = nativeFilterChainProxy((FilterChainProxy) singleton);
                    if (proxy != null) break;
                }
            }
        }
        if (proxy == null) {
            return SecurityDiscovery.empty(NO_FILTER_CHAIN_PROXY_ERROR);
        }

        List<String> errors = new ArrayList<>();
        if (beanFactory instanceof SingletonBeanRegistry registry
                && registry.getSingletonNames().length > MAX_BEAN_SCAN) {
            errors.add("Singleton inventory limit reached.");
        }
        List<FilterChainModel> chains = new ArrayList<>();
        List<Filter> activeFilters = new ArrayList<>();
        Map<Integer, List<Filter>> chainFilters = new java.util.LinkedHashMap<>();
        try {
            Object rawChains = readField(proxy, "filterChains");
            if (!(rawChains instanceof List<?> securityChains)) {
                throw new IllegalStateException();
            }
            if (securityChains.size() > MAX_BEAN_SCAN) errors.add("Chain inventory limit reached.");
            for (int i = 0; i < Math.min(securityChains.size(), MAX_BEAN_SCAN); i++) {
                try {
                    Object candidate = securityChains.get(i);
                    if (isBootUiChain(beanFactory, candidate)) continue;
                    if (!(candidate instanceof DefaultSecurityFilterChain)
                            || candidate.getClass() != DefaultSecurityFilterChain.class) {
                        chains.add(unknownChain(i));
                        errors.add("Chain " + i + ": unsupported chain implementation.");
                        continue;
                    }
                    SecurityFilterChain chain = (SecurityFilterChain) candidate;
                    List<Filter> filters = safeFilters(chain);
                    activeFilters.addAll(filters);
                    chainFilters.put(i, filters);
                    FilterChainModel model = toChainModel(i, chain);
                    chains.add(model);
                    if (!model.details().filtersKnown()) errors.add("Chain " + i + ": custom or unsupported filters.");
                    if (!model.details().headersKnown())
                        errors.add("Chain " + i + ": unsupported header-writer policy.");
                    if (model.details().matcher() == null
                            || !model.details().matcher().complete())
                        errors.add("Chain " + i + ": unsupported request-matcher structure.");
                    if (model.hasAuthorizationFilter() && model.permitsAllAnonymous() == null)
                        errors.add("Chain " + i + ": authorization is not a supported constant grant or denial.");
                } catch (RuntimeException | LinkageError ex) {
                    chains.add(unknownChain(i));
                    errors.add("Chain " + i + ": " + safeMessage(ex));
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            errors.add("Filter chains: " + safeMessage(ex));
        }

        List<Object> providers = activeProviders(activeFilters);
        if (providers.size() >= 512) errors.add("Authentication provider inventory limit reached.");
        List<PasswordEncoderModel> passwordEncoders = discoverPasswordEncoders(providers);
        List<String> jwtDecoderTypes = providers.stream()
                .filter(
                        provider -> provider.getClass()
                                .getName()
                                .equals(
                                        "org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider"))
                .map(provider -> readField(provider, "jwtDecoder"))
                .filter(java.util.Objects::nonNull)
                .map(decoder -> decoder.getClass().getName())
                .toList();
        List<String> oauth2TokenValidatorTypes =
                beanTypeNames(beanFactory, "org.springframework.security.oauth2.core.OAuth2TokenValidator");
        List<CorsConfigModel> corsConfigs = new ArrayList<>();
        CorsDiscoveryResult corsDiscovery = discoverAttachedCors(chains, chainFilters, corsConfigs, errors);
        LegacyMethodConfiguration legacyMethodConfiguration = legacyMethodConfiguration(beanFactory);
        boolean methodSecurityAnnotations = false;
        Object activeFirewall = readField(proxy, "firewall");
        boolean defaultHttpFirewallWired =
                activeFirewall != null && activeFirewall.getClass() == DefaultHttpFirewall.class;
        Boolean strictHttpFirewallWeakened =
                defaultHttpFirewallWired ? Boolean.FALSE : firewallWeakened(activeFirewall);
        boolean defaultHttpFirewallBeanPresent = defaultHttpFirewallWired || hasDefaultHttpFirewallBean(beanFactory);
        boolean hideUserNotFoundExceptionsDisabled = providers.stream()
                .anyMatch(provider -> provider.getClass()
                                .getName()
                                .equals("org.springframework.security.authentication.dao.DaoAuthenticationProvider")
                        && Boolean.FALSE.equals(readField(provider, "hideUserNotFoundExceptions")));
        List<String> opaqueTokenIntrospectorTypes = providers.stream()
                .filter(
                        provider -> provider.getClass()
                                .getName()
                                .equals(
                                        "org.springframework.security.oauth2.server.resource.authentication.OpaqueTokenAuthenticationProvider"))
                .map(provider -> readField(provider, "introspector"))
                .filter(java.util.Objects::nonNull)
                .map(introspector -> introspector.getClass().getName())
                .toList();
        boolean generatedUserDetailsManagerPresent = discoverGeneratedUserDetailsManagerPresent(beanFactory, providers);

        SecurityContext.Evidence discoveredEvidence =
                discoverEvidence(beanFactory, providers, environment, errors, legacyMethodConfiguration);
        SecurityContext.Evidence evidence = new SecurityContext.Evidence(
                discoveredEvidence.operations(),
                discoveredEvidence.operationsKnown(),
                discoveredEvidence.bootManagedJwt(),
                discoveredEvidence.enabledMethodFamilies(),
                discoveredEvidence.usedMethodFamilies(),
                discoveredEvidence.methodFamiliesKnown(),
                discoveredEvidence.legacyMethodConfigurationKnown(),
                defaultHttpFirewallWired,
                defaultHttpFirewallBeanPresent,
                discoveredEvidence.evaluation());
        SecurityContext context = new SecurityContext(
                chains,
                passwordEncoders,
                corsConfigs,
                corsDiscovery.sourcePresent(),
                jwtDecoderTypes,
                !evidence.enabledMethodFamilies().isEmpty(),
                legacyMethodConfiguration.present(),
                methodSecurityAnnotations,
                corsDiscovery.customSourcePresent(),
                oauth2TokenValidatorTypes,
                strictHttpFirewallWeakened,
                hideUserNotFoundExceptionsDisabled,
                opaqueTokenIntrospectorTypes,
                generatedUserDetailsManagerPresent,
                securityDebugFilterPresent,
                environment,
                evidence);
        return new SecurityDiscovery(context, errors);
    }

    private static FilterChainModel toChainModel(int index, SecurityFilterChain chain) {
        List<Filter> filters = safeFilters(chain);
        List<String> filterNames =
                filters.stream().map(SecurityScanner::frameworkTypeName).toList();
        String matcher = matcherDescription(chain);
        MatcherFacts matcherFacts = matcherFacts(readField(chain, "requestMatcher"), 0);
        AuthorizationManager<HttpServletRequest> authorizationManager = authorizationManager(filters);
        List<AuthorizationMapping> mappings =
                authorizationMappings(authorizationManager, defaultAnonymousAuthorities(filters));
        Boolean permitsAllAnonymous = blanketGrant(mappings);
        SessionFixationFacts sessionFixation = detectSessionFixation(filters);
        Boolean sessionFixationDisabled = sessionFixation.disabled();
        HeaderWriterInfo headerWriters = detectHeaderWriters(filters);
        Boolean authorizationRuleShadowed = detectAuthorizationRuleShadowed(authorizationManager);
        Integer rememberMeKeyLength = detectRememberMeKeyLength(filters);
        Boolean statelessSecurityContext = detectStatelessSecurityContext(filters);
        return new FilterChainModel(
                index,
                matcher,
                filterNames,
                permitsAllAnonymous,
                sessionFixationDisabled,
                headerWriters.names(),
                headerWriters.hstsMaxAgeSeconds(),
                headerWriters.hstsIncludeSubdomains(),
                headerWriters.cspPolicyDirectives(),
                headerWriters.cspReportOnly(),
                authorizationRuleShadowed,
                rememberMeKeyLength,
                statelessSecurityContext,
                null,
                null,
                new ChainDetails(
                        filterMetadataKnown(filters),
                        headerWriters.known(),
                        matcherFacts.unconditional(),
                        matcherFacts,
                        mappings,
                        bearerSavesSession(filters),
                        unconditionalHttpsRedirect(filters),
                        csrfMetadataKnown(filters),
                        sessionFixation.passkeyDefault()));
    }

    private static String matcherDescription(SecurityFilterChain chain) {
        return matcherDescription(matcherFacts(readField(chain, "requestMatcher"), 0));
    }

    private static String matcherDescription(MatcherFacts facts) {
        String description = facts.unconditional()
                ? "any request"
                : "path".equals(facts.kind())
                        ? (facts.method() == null ? "" : facts.method() + " ") + facts.path()
                        : facts.children().isEmpty()
                                ? "(" + facts.kind() + " matcher)"
                                : "(" + facts.kind() + ": "
                                        + String.join(
                                                ", ",
                                                facts.children().stream()
                                                        .limit(8)
                                                        .map(SecurityScanner::matcherDescription)
                                                        .toList())
                                        + (facts.children().size() > 8 ? ", ..." : "") + ")";
        return description.length() > 512 ? description.substring(0, 509) + "..." : description;
    }

    private static AuthorizationManager<HttpServletRequest> authorizationManager(List<Filter> filters) {
        for (Filter filter : filters) {
            if (filter.getClass() == AuthorizationFilter.class) {
                Object manager = readField(filter, "authorizationManager");
                if (manager instanceof AuthorizationManager<?> authorizationManager) {
                    @SuppressWarnings("unchecked")
                    AuthorizationManager<HttpServletRequest> typed =
                            (AuthorizationManager<HttpServletRequest>) authorizationManager;
                    return typed;
                }
            }
        }
        return null;
    }

    /**
     * {@code null} when the chain's {@code AuthorizationManager} could not be introspected, {@code
     * true} when an earlier, broader {@code authorizeHttpRequests} matcher shadows a later, narrower
     * one, or {@code false} when no such shadowing was detected. Only an unconditional,
     * method-agnostic catch-all matcher is treated as shadowing.
     */
    private static Boolean detectAuthorizationRuleShadowed(AuthorizationManager<HttpServletRequest> manager) {
        AuthorizationManager<HttpServletRequest> unwrappedManager = unwrapObservationAuthorizationManager(manager);
        if (!(unwrappedManager instanceof RequestMatcherDelegatingAuthorizationManager)) {
            return null;
        }
        Object mappingsField = readField(unwrappedManager, "mappings");
        if (!(mappingsField instanceof List<?> mappings)) {
            return null;
        }
        if (mappings.size() < 2) {
            return false;
        }
        // The last entry is allowed to be a catch-all (it is the final fallback rule and shadows
        // nothing after it), so only entries before it are checked.
        for (int i = 0; i < mappings.size() - 1; i++) {
            if (!(mappings.get(i) instanceof RequestMatcherEntry<?> matcherEntry)) {
                return null;
            }
            if (isUnconditionalCatchAllMatcher(matcherEntry.getRequestMatcher())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUnconditionalCatchAllMatcher(RequestMatcher matcher) {
        return matcherFacts(matcher, 0).unconditional();
    }

    /**
     * The length of the signing key configured on this chain's {@code RememberMeAuthenticationFilter}
     * (via its {@code AbstractRememberMeServices}), or {@code null} when no remember-me filter is
     * present or its key could not be read. Only the length is retained -- never the key itself --
     * so a short/predictable key can be flagged without the key value ever leaving this process.
     */
    private static Integer detectRememberMeKeyLength(List<Filter> filters) {
        for (Filter filter : filters) {
            if (filter instanceof RememberMeAuthenticationFilter rememberMeFilter) {
                try {
                    Object services = readField(rememberMeFilter, "rememberMeServices");
                    if (services != null
                            && services.getClass()
                                    .getName()
                                    .equals(
                                            "org.springframework.security.web.authentication.rememberme.TokenBasedRememberMeServices")) {
                        Object key = readField(services, "key");
                        return key instanceof String text ? text.length() : null;
                    }
                } catch (RuntimeException | LinkageError ex) {
                    return null;
                }
                return null;
            }
        }
        return null;
    }

    /**
     * {@code TRUE} when the chain never persists its {@code SecurityContext} in an HTTP session --
     * what {@code sessionManagement().sessionCreationPolicy(STATELESS)} configures -- {@code FALSE}
     * when an {@code HttpSessionSecurityContextRepository} takes part in it, and {@code null} when the
     * repository is custom, absent, or could not be introspected.
     *
     * <p>The repository is the only reliable statelessness signal on a built chain: {@code
     * SessionManagementFilter} is installed for every {@code sessionManagement} block, stateless
     * included, so its presence says nothing about the policy. Under {@code STATELESS} Spring
     * Security swaps the shared repository for a {@code RequestAttributeSecurityContextRepository}
     * (and gives {@code SessionManagementFilter} a {@code NullSecurityContextRepository}), whereas
     * every session-backed chain keeps an {@code HttpSessionSecurityContextRepository}. Only
     * repository types are inspected -- no session identifier or security context is ever read.</p>
     */
    private static Boolean detectStatelessSecurityContext(List<Filter> filters) {
        for (Filter filter : filters) {
            if (FilterChainModel.INTERACTIVE_LOGIN_FILTERS.contains(frameworkTypeName(filter))) {
                Object repository = readField(filter, "securityContextRepository");
                return repository instanceof SecurityContextRepository typed ? statelessVerdict(typed, 0) : null;
            }
        }
        return statelessVerdict(securityContextRepository(filters), 0);
    }

    /**
     * The chain's {@code SecurityContextRepository}, preferring the one held by {@code
     * SecurityContextHolderFilter} (the chain-wide repository) and falling back to {@code
     * SessionManagementFilter}'s own, which mirrors the same policy.
     */
    private static SecurityContextRepository securityContextRepository(List<Filter> filters) {
        SecurityContextRepository fallback = null;
        for (Filter filter : filters) {
            if (filter instanceof SecurityContextHolderFilter) {
                if (readField(filter, "securityContextRepository") instanceof SecurityContextRepository repository) {
                    return repository;
                }
            } else if (filter instanceof SessionManagementFilter && fallback == null) {
                if (readField(filter, "securityContextRepository") instanceof SecurityContextRepository repository) {
                    fallback = repository;
                }
            }
        }
        return fallback;
    }

    private static Boolean statelessVerdict(SecurityContextRepository repository, int depth) {
        if (repository == null || depth > 4) {
            return null;
        }
        if (repository.getClass() == HttpSessionSecurityContextRepository.class) {
            return Boolean.FALSE;
        }
        if (repository.getClass() == RequestAttributeSecurityContextRepository.class
                || repository.getClass() == NullSecurityContextRepository.class) {
            return Boolean.TRUE;
        }
        if (repository.getClass() != DelegatingSecurityContextRepository.class) {
            return null;
        }
        if (!(readField(repository, "delegates") instanceof Iterable<?> delegates)) {
            return null;
        }
        boolean anyDelegate = false;
        boolean anyUnknown = false;
        int count = 0;
        for (Object delegate : delegates) {
            if (++count > 128) return null;
            anyDelegate = true;
            Boolean verdict =
                    delegate instanceof SecurityContextRepository nested ? statelessVerdict(nested, depth + 1) : null;
            if (Boolean.FALSE.equals(verdict)) {
                return Boolean.FALSE;
            }
            anyUnknown |= verdict == null;
        }
        return anyDelegate && !anyUnknown ? Boolean.TRUE : null;
    }

    /**
     * Whether recognized login filters or session management skip session-fixation protection.
     * {@code passkeyDefault} marks the Spring Security 7.1 {@code webAuthn()} default: its configurer
     * does not apply the shared session-authentication strategy, so a session-backed passkey login keeps
     * {@code NullAuthenticatedSessionStrategy} without any application opt-out.
     */
    record SessionFixationFacts(Boolean disabled, boolean passkeyDefault) {}

    private static SessionFixationFacts detectSessionFixation(List<Filter> filters) {
        boolean protectionObserved = false;
        boolean unknown = false;
        Boolean disabled = null;
        boolean passkeyDefault = false;
        for (Filter filter : filters) {
            String name = frameworkTypeName(filter);
            boolean sessionManagement = "SessionManagementFilter".equals(name);
            if (!sessionManagement && !FilterChainModel.INTERACTIVE_LOGIN_FILTERS.contains(name)) {
                continue;
            }
            if ("WebAuthnAuthenticationFilter".equals(name)) {
                Boolean stateless =
                        readField(filter, "securityContextRepository") instanceof SecurityContextRepository repository
                                ? statelessVerdict(repository, 0)
                                : null;
                if (Boolean.TRUE.equals(stateless)) {
                    continue; // No HTTP-session login to fix.
                }
                if (stateless == null) {
                    unknown = true;
                    continue;
                }
            }
            Object strategy =
                    readField(filter, sessionManagement ? "sessionAuthenticationStrategy" : "sessionStrategy");
            if (strategy == null) {
                unknown = true;
                continue;
            }
            List<String> strategyNames = new ArrayList<>();
            collectStrategyNames(strategy, strategyNames, 0);
            if (strategyNames.contains("Unknown")) {
                unknown = true;
                continue;
            }
            boolean hasFixationProtection = strategyNames.stream()
                    .anyMatch(strategyName -> strategyName.contains("SessionFixationProtectionStrategy")
                            || strategyName.contains("ChangeSessionIdAuthenticationStrategy"));
            boolean hasNullStrategy = strategyNames.stream()
                    .anyMatch(strategyName -> strategyName.contains("NullAuthenticatedSessionStrategy"));
            if (hasFixationProtection) {
                protectionObserved = true;
                continue;
            }
            if (hasNullStrategy) {
                disabled = Boolean.TRUE;
                passkeyDefault |= "WebAuthnAuthenticationFilter".equals(name);
                continue;
            }
            unknown = true;
        }
        if (disabled != null) {
            return new SessionFixationFacts(disabled, passkeyDefault);
        }
        return new SessionFixationFacts(protectionObserved && !unknown ? Boolean.FALSE : null, false);
    }

    private static void collectStrategyNames(Object strategy, List<String> names, int depth) {
        if (strategy == null || depth > 4) {
            names.add("Unknown");
            return;
        }
        names.add(frameworkTypeName(strategy));
        Object delegates = readField(strategy, "delegateStrategies");
        if (delegates instanceof Iterable<?> iterable) {
            int count = 0;
            for (Object delegate : iterable) {
                if (++count > 128) {
                    names.add("Unknown");
                    return;
                }
                collectStrategyNames(delegate, names, depth + 1);
            }
        }
    }

    /**
     * Simple class names of the installed {@code HeaderWriter}s, plus the HSTS max-age/
     * includeSubDomains and CSP policyDirectives fields when those specific writers are present (read
     * via the same reflection helper used for {@link #bcryptStrength(Object)}).
     */
    private record HeaderWriterInfo(
            List<String> names,
            Long hstsMaxAgeSeconds,
            Boolean hstsIncludeSubdomains,
            String cspPolicyDirectives,
            Boolean cspReportOnly,
            boolean known) {}

    private static final HeaderWriterInfo NO_HEADER_WRITERS =
            new HeaderWriterInfo(List.of(), null, null, null, null, true);

    private static HeaderWriterInfo detectHeaderWriters(List<Filter> filters) {
        boolean expandsNonceTemplate = filters.stream()
                .anyMatch(filter -> "ContentSecurityPolicyNonceGeneratingFilter".equals(frameworkTypeName(filter)));
        for (Filter filter : filters) {
            if (!"HeaderWriterFilter".equals(frameworkTypeName(filter))) {
                continue;
            }
            Object writers = readField(filter, "headerWriters");
            List<String> names = new ArrayList<>();
            Long hstsMaxAgeSeconds = null;
            Boolean hstsIncludeSubdomains = null;
            String cspPolicyDirectives = null;
            Boolean cspReportOnly = null;
            boolean known = writers instanceof List<?>;
            int policies = 0;
            int hstsWriters = 0;
            if (writers instanceof Iterable<?> iterable) {
                int count = 0;
                for (Object writer : iterable) {
                    if (++count > 128) {
                        known = false;
                        break;
                    }
                    if (writer == null) {
                        continue;
                    }
                    String simpleName = frameworkTypeName(writer);
                    if (simpleName.equals("Unknown")
                            || simpleName.contains("Delegating")
                            || simpleName.contains("Static")
                            || simpleName.contains("Composite")) known = false;
                    names.add(simpleName);
                    if (simpleName.contains("Hsts")) {
                        hstsWriters++;
                        Object condition = readField(writer, "requestMatcher");
                        if (condition == null
                                || !condition
                                        .getClass()
                                        .getName()
                                        .equals(
                                                "org.springframework.security.web.header.writers.HstsHeaderWriter$SecureRequestMatcher")) {
                            known = false;
                            continue;
                        }
                        if (readField(writer, "maxAgeInSeconds") instanceof Long maxAge) {
                            hstsMaxAgeSeconds = maxAge;
                        }
                        if (readField(writer, "includeSubDomains") instanceof Boolean includeSubDomains) {
                            hstsIncludeSubdomains = includeSubDomains;
                        }
                    } else if (simpleName.contains("ContentSecurityPolicy")) {
                        Object condition = readField(writer, "requestMatcher");
                        if (condition != null && !matcherFacts(condition, 0).unconditional()) {
                            known = false;
                            continue;
                        }
                        if (!(readField(writer, "policyDirectives") instanceof String directives)) {
                            known = false;
                            continue;
                        }
                        if (expandsNonceTemplate) {
                            directives = CspPolicy.expandVerifiedNonceTemplate(directives);
                        }
                        if (readField(writer, "reportOnly") instanceof Boolean reportOnly) {
                            if (reportOnly && Boolean.FALSE.equals(cspReportOnly)) continue;
                            if (!reportOnly && Boolean.FALSE.equals(cspReportOnly)) policies++;
                            cspPolicyDirectives = directives;
                            cspReportOnly = reportOnly;
                            if (!reportOnly
                                    && !io.github.jdubois.bootui.engine.security.CspPolicy.analyze(directives)
                                            .complete()) known = false;
                        } else known = false;
                    }
                }
            }
            if (policies > 0) {
                cspPolicyDirectives = null;
                known = false;
            }
            if (hstsWriters > 1) {
                hstsMaxAgeSeconds = null;
                known = false;
            }
            return new HeaderWriterInfo(
                    names, hstsMaxAgeSeconds, hstsIncludeSubdomains, cspPolicyDirectives, cspReportOnly, known);
        }
        return NO_HEADER_WRITERS;
    }

    /**
     * Whether at least one {@code CorsConfigurationSource} bean was found ({@code sourcePresent}),
     * and whether at least one of those beans is a type other than {@code
     * UrlBasedCorsConfigurationSource} ({@code customSourcePresent}) -- the only source type this
     * scanner can actually introspect the per-path {@code CorsConfiguration} entries of. A custom
     * source means the CORS-related rules cannot see the real configuration and should render
     * indeterminate rather than silently passing.
     */
    private record CorsDiscoveryResult(boolean sourcePresent, boolean customSourcePresent) {}

    /**
     * Default tokens a {@code StrictHttpFirewall} blocks in its {@code encodedUrlBlocklist} unless a
     * setter such as {@code setAllowUrlEncodedSlash(true)} explicitly relaxes it. Used to detect when
     * a custom {@code StrictHttpFirewall} bean has weakened Spring Security's default URL validation
     * (e.g. re-enabling the encoded-slash / backslash / semicolon path-confusion vectors historically
     * exploited to bypass authorization rules).
     */
    private static final List<String> FIREWALL_DEFAULT_BLOCKED_TOKENS = List.of("%2f", "%5c", ";", "%2f%2f");

    /**
     * {@code true} when Spring Boot's own auto-configured {@code InMemoryUserDetailsManager} bean is
     * present -- the single generated-password "user" account {@code
     * UserDetailsServiceAutoConfiguration} creates only when no other {@code UserDetailsService},
     * {@code AuthenticationManager}, or {@code AuthenticationProvider} bean exists. Matched by the
     * native factory identity and method, with the resulting service attached to an active provider.
     */
    private static boolean discoverGeneratedUserDetailsManagerPresent(
            ListableBeanFactory beanFactory, List<Object> providers) {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory configurable)) {
            return false;
        }
        try {
            if (!configurable.containsSingleton("inMemoryUserDetailsManager")
                    || !configurable.containsBeanDefinition("inMemoryUserDetailsManager")) return false;
            var definition = configurable.getBeanDefinition("inMemoryUserDetailsManager");
            String factory = definition.getFactoryBeanName();
            Object userService = registeredSingleton(configurable, "inMemoryUserDetailsManager");
            Object factoryBean = registeredSingleton(configurable, factory);
            return factoryBean != null
                    && factoryBean
                            .getClass()
                            .getName()
                            .equals(
                                    "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration")
                    && "inMemoryUserDetailsManager".equals(definition.getFactoryMethodName())
                    && providers.stream()
                            .anyMatch(provider -> readField(provider, "userDetailsService") == userService);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    // ── Reflection / proxy helpers ───────────────────────────────────────────────

    private static Object readField(Object target, String fieldName) {
        if (target == null) return null;
        Class<?> current = target.getClass();
        while (current != null && current != Object.class) {
            try {
                Field field = current.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ex) {
                current = current.getSuperclass();
            } catch (RuntimeException | LinkageError | IllegalAccessException ex) {
                return null;
            }
        }
        return null;
    }

    private static Object readField(Class<?> owner, Object target, String fieldName) {
        if (target == null || !owner.isInstance(target)) return null;
        try {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static AuthorizationManager<HttpServletRequest> unwrapObservationAuthorizationManager(
            AuthorizationManager<HttpServletRequest> manager) {
        AuthorizationManager<?> current = manager;
        for (int depth = 0;
                depth < 8
                        && current != null
                        && OBSERVATION_AUTHORIZATION_MANAGER_CLASS_NAME.equals(
                                current.getClass().getName());
                depth++) {
            Object delegate = readField(current, "delegate");
            if (!(delegate instanceof AuthorizationManager<?> authorizationManager) || delegate == current) {
                return null;
            }
            current = authorizationManager;
        }
        if (current == null
                || OBSERVATION_AUTHORIZATION_MANAGER_CLASS_NAME.equals(
                        current.getClass().getName())) {
            return null;
        }
        return (AuthorizationManager<HttpServletRequest>) current;
    }

    private static Integer bcryptStrength(Object encoder) {
        if (!encoder.getClass().getName().contains("BCryptPasswordEncoder")) {
            return null;
        }
        Object value = readField(encoder, "strength");
        return (value instanceof Integer strength) ? strength : null;
    }

    private static List<String> beanTypeNames(ListableBeanFactory beanFactory, String className) {
        if (beanFactory == null) {
            return List.of();
        }
        Class<?> type = classForName(className);
        if (type == null) {
            return List.of();
        }
        try {
            List<String> result = new ArrayList<>();
            for (Object singleton : existingSingletons(beanFactory, type)) {
                result.add(singleton.getClass().getName());
            }
            return result;
        } catch (RuntimeException | LinkageError ex) {
            return List.of();
        }
    }

    private static Class<?> classForName(String name) {
        try {
            return Class.forName(name, false, SecurityScanner.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError ex) {
            return null;
        }
    }

    private static String safeMessage(Throwable ex) {
        return "Framework metadata could not be read (" + (ex instanceof LinkageError ? "linkage" : "runtime") + ").";
    }

    private static FilterChainProxy nativeFilterChainProxy(FilterChainProxy candidate) {
        // Native composites keep their real inventory in a delegate, not the inherited empty list.
        for (int depth = 0; candidate != null && depth < 8; depth++) {
            if (candidate.getClass() == FilterChainProxy.class) return candidate;
            String name = candidate.getClass().getName();
            if (!name.equals(
                            "org.springframework.security.config.annotation.web.configuration.WebSecurityConfiguration$CompositeFilterChainProxy")
                    && !name.equals(
                            "org.springframework.security.config.annotation.web.configuration.WebMvcSecurityConfiguration$CompositeFilterChainProxy"))
                return null;
            Object delegate = readField(candidate, "springSecurityFilterChain");
            if (!(delegate instanceof FilterChainProxy nested) || nested == candidate) return null;
            candidate = nested;
        }
        return null;
    }

    private static List<Filter> safeFilters(SecurityFilterChain chain) {
        if (!(readField(chain, "filters") instanceof List<?> filters) || filters.size() > 512) {
            throw new IllegalStateException();
        }

        List<Filter> result = new ArrayList<>();
        for (Object value : filters) {
            if (!(value instanceof Filter filter)) throw new IllegalStateException();
            result.add(filter);
        }
        return result;
    }

    private static boolean isBootUiChain(ListableBeanFactory beanFactory, Object chain) {
        String name = "bootUiSecurityFilterChain";
        if (!(beanFactory instanceof ConfigurableListableBeanFactory configurable)
                || !configurable.containsBeanDefinition(name)
                || registeredSingleton(configurable, name) != chain) return false;
        var definition = configurable.getBeanDefinition(name);
        String configuration = "io.github.jdubois.bootui.autoconfigure.BootUiSpringSecurityAutoConfiguration";
        if (!configuration.equals(definition.getFactoryBeanName())) return false;
        if (name.equals(definition.getFactoryMethodName())) return true;
        // AOT keeps the factory method in its native BeanInstanceSupplier rather than the
        // definition's factoryMethodName. Inspect only that final framework implementation;
        // getResolvedFactoryMethod() could dispatch to a custom InstanceSupplier callback.
        if (definition instanceof RootBeanDefinition root
                && root.getInstanceSupplier() instanceof BeanInstanceSupplier<?> supplier) {
            Method method = supplier.getFactoryMethod();
            return method != null
                    && configuration.equals(method.getDeclaringClass().getName())
                    && name.equals(method.getName());
        }
        return false;
    }

    private static FilterChainModel unknownChain(int index) {
        return new FilterChainModel(
                index,
                "(unsupported chain)",
                List.of(),
                null,
                null,
                List.of(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                new ChainDetails(false, false, false, false, unknownMatcher(), List.of(), null, false, false, false));
    }

    private static String frameworkTypeName(Object value) {
        if (value == null) return "Unknown";
        String name = value.getClass().getName();
        return FRAMEWORK_TYPES.contains(name) || value.getClass() == CorsFilter.class
                ? value.getClass().getSimpleName()
                : "Unknown";
    }

    private static MatcherFacts unknownMatcher() {
        return new MatcherFacts("unknown", null, null, List.of());
    }

    private static MatcherFacts matcherFacts(Object matcher, int depth) {
        return matcherFacts(matcher, depth, new int[] {512});
    }

    private static MatcherFacts matcherFacts(Object matcher, int depth, int[] remaining) {
        if (matcher == null || depth > 8 || --remaining[0] < 0) return unknownMatcher();
        String name = matcher.getClass().getName();
        if (matcher.getClass() == AnyRequestMatcher.class) return new MatcherFacts("any", null, null, List.of());
        if (name.equals("org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher")) {
            Object pattern = readField(matcher, "pattern");
            Object method = readField(matcher, "method");
            String methodName = null;
            if (method != AnyRequestMatcher.INSTANCE) {
                if (method == null
                        || !method.getClass()
                                .getName()
                                .equals(
                                        "org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher$HttpMethodRequestMatcher")) {
                    return unknownMatcher();
                }
                Object httpMethod = readField(method, "method");
                if (!(httpMethod instanceof org.springframework.http.HttpMethod typed)) return unknownMatcher();
                methodName = typed.name();
            }
            if (pattern != null && pattern.getClass() == org.springframework.web.util.pattern.PathPattern.class) {
                var typed = (org.springframework.web.util.pattern.PathPattern) pattern;
                if (!Boolean.TRUE.equals(readField(typed, "caseSensitive"))
                        || readField(typed, "pathOptions")
                                != org.springframework.http.server.PathContainer.Options.HTTP_PATH) {
                    return unknownMatcher();
                }
                if (typed.getPatternString().length() > 2048) return unknownMatcher();
                return new MatcherFacts("path", methodName, typed.getPatternString(), List.of());
            }
        }
        String kind = name.equals("org.springframework.security.web.util.matcher.OrRequestMatcher")
                ? "or"
                : name.equals("org.springframework.security.web.util.matcher.AndRequestMatcher") ? "and" : null;
        if (kind != null
                && readField(matcher, "requestMatchers") instanceof List<?> children
                && children.size() <= 128) {
            return new MatcherFacts(
                    kind,
                    null,
                    null,
                    children.stream()
                            .map(child -> matcherFacts(child, depth + 1, remaining))
                            .toList());
        }
        if (name.equals("org.springframework.security.web.util.matcher.NegatedRequestMatcher")) {
            return new MatcherFacts(
                    "not",
                    null,
                    null,
                    List.of(matcherFacts(readField(matcher, "requestMatcher"), depth + 1, remaining)));
        }
        return unknownMatcher();
    }

    private static List<AuthorizationMapping> authorizationMappings(
            AuthorizationManager<HttpServletRequest> manager, boolean defaultAnonymousAuthorities) {
        Object unwrapped = unwrapObservationAuthorizationManager(manager);
        if (unwrapped == null) return List.of();
        GrantState direct = grantState(unwrapped, defaultAnonymousAuthorities);
        if (direct != GrantState.UNKNOWN) {
            return List.of(new AuthorizationMapping(new MatcherFacts("any", null, null, List.of()), direct));
        }
        if (unwrapped.getClass() != RequestMatcherDelegatingAuthorizationManager.class
                || !(readField(unwrapped, "mappings") instanceof List<?> mappings)
                || mappings.size() > 512) return List.of();
        List<AuthorizationMapping> result = new ArrayList<>();
        for (Object value : mappings) {
            if (!(value instanceof RequestMatcherEntry<?> entry)) return List.of();
            result.add(new AuthorizationMapping(
                    matcherFacts(entry.getRequestMatcher(), 0),
                    grantState(entry.getEntry(), defaultAnonymousAuthorities)));
        }
        return List.copyOf(result);
    }

    private static boolean defaultAnonymousAuthorities(List<Filter> filters) {
        for (Filter filter : filters) {
            if (filter == null
                    || !filter.getClass()
                            .getName()
                            .equals("org.springframework.security.web.authentication.AnonymousAuthenticationFilter")) {
                continue;
            }
            if (!(readField(filter, "authorities") instanceof List<?> authorities)
                    || authorities.isEmpty()
                    || authorities.size() > 16) {
                return false;
            }
            for (Object authority : authorities) {
                if (authority == null
                        || !authority
                                .getClass()
                                .getName()
                                .equals("org.springframework.security.core.authority.SimpleGrantedAuthority")
                        || !"ROLE_ANONYMOUS".equals(readField(authority, "role"))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static GrantState grantState(Object manager) {
        return grantState(manager, true);
    }

    private static GrantState grantState(Object manager, boolean defaultAnonymousAuthorities) {
        if (manager instanceof AuthorizationManager<?> typed) {
            @SuppressWarnings("unchecked")
            AuthorizationManager<HttpServletRequest> unwrapped =
                    unwrapObservationAuthorizationManager((AuthorizationManager<HttpServletRequest>) typed);
            manager = unwrapped;
        }
        if (manager == null) return GrantState.UNKNOWN;
        String type = manager.getClass().getName();
        if (manager.getClass() == SingleResultAuthorizationManager.class) {
            Object result = readField(manager, "result");
            if (result == null
                    || result.getClass() != org.springframework.security.authorization.AuthorizationDecision.class) {
                return GrantState.UNKNOWN;
            }
            Object granted = readField(result, "granted");
            if (granted instanceof Boolean decision) {
                return decision ? GrantState.PERMIT_ALL : GrantState.DENY_ALL;
            }
            return GrantState.UNKNOWN;
        }
        if (type.equals("org.springframework.security.authorization.AuthenticatedAuthorizationManager")) {
            Object strategy = readField(manager, "authorizationStrategy");
            if (strategy != null
                    && Set.of(
                                    "org.springframework.security.authorization.AuthenticatedAuthorizationManager$AuthenticatedAuthorizationStrategy",
                                    "org.springframework.security.authorization.AuthenticatedAuthorizationManager$FullyAuthenticatedAuthorizationStrategy",
                                    "org.springframework.security.authorization.AuthenticatedAuthorizationManager$RememberMeAuthorizationStrategy")
                            .contains(strategy.getClass().getName())) {
                Object trustResolver = readField(strategy, "trustResolver");
                if (trustResolver != null
                        && trustResolver
                                .getClass()
                                .getName()
                                .equals("org.springframework.security.authentication.AuthenticationTrustResolverImpl")
                        && readField(trustResolver, "anonymousClass") instanceof Class<?> anonymousClass
                        && anonymousClass
                                .getName()
                                .equals("org.springframework.security.authentication.AnonymousAuthenticationToken")
                        && readField(trustResolver, "rememberMeClass") instanceof Class<?> rememberMeClass
                        && rememberMeClass
                                .getName()
                                .equals("org.springframework.security.authentication.RememberMeAuthenticationToken")) {
                    return GrantState.RESTRICTED_NON_ANONYMOUS;
                }
            }
            return GrantState.UNKNOWN;
        }
        if (type.equals("org.springframework.security.authorization.AuthorityAuthorizationManager")) {
            Object delegate = readField(manager, "delegate");
            Object roleHierarchy = delegate != null
                            && delegate.getClass()
                                    .getName()
                                    .equals(
                                            "org.springframework.security.authorization.AuthoritiesAuthorizationManager")
                    ? readField(delegate, "roleHierarchy")
                    : null;
            if (defaultAnonymousAuthorities
                    && isNullRoleHierarchy(roleHierarchy)
                    && readField(manager, "authorities") instanceof Set<?> authorities
                    && !authorities.isEmpty()
                    && authorities.size() <= 128
                    && authorities.stream()
                            .allMatch(authority -> authority instanceof String name
                                    && !name.isBlank()
                                    && !"ROLE_ANONYMOUS".equalsIgnoreCase(name.trim()))) {
                return GrantState.RESTRICTED_NON_ANONYMOUS;
            }
            return GrantState.UNKNOWN;
        }
        if (type.equals("org.springframework.security.authorization.AllAuthoritiesAuthorizationManager")) {
            if (defaultAnonymousAuthorities
                    && isNullRoleHierarchy(readField(manager, "roleHierarchy"))
                    && readField(manager, "requiredAuthorities") instanceof java.util.Collection<?> authorities
                    && !authorities.isEmpty()
                    && authorities.size() <= 128
                    && authorities.stream()
                            .allMatch(authority -> authority instanceof String name
                                    && !name.isBlank()
                                    && !"ROLE_ANONYMOUS".equalsIgnoreCase(name.trim()))) {
                return GrantState.RESTRICTED_NON_ANONYMOUS;
            }
            return GrantState.UNKNOWN;
        }
        return GrantState.UNKNOWN;
    }

    private static boolean isNullRoleHierarchy(Object roleHierarchy) {
        return roleHierarchy != null
                && roleHierarchy
                        .getClass()
                        .getName()
                        .equals("org.springframework.security.access.hierarchicalroles.NullRoleHierarchy");
    }

    private static Boolean constantGrant(Object manager) {
        return grantState(manager).grant();
    }

    private static Boolean blanketGrant(List<AuthorizationMapping> mappings) {
        for (AuthorizationMapping mapping : mappings) {
            if (mapping.grant() == null || !mapping.matcher().complete()) return null;
            if (!mapping.grant()) return false;
            if (mapping.matcher().unconditional()) return true;
        }
        return null;
    }

    static Boolean grantFor(List<AuthorizationMapping> mappings, String method, String path) {
        for (AuthorizationMapping mapping : mappings) {
            Boolean matches = mapping.matcher().matches(method, path);
            if (matches == null) return null;
            if (matches) return mapping.grant();
        }
        return null;
    }

    private static Boolean bearerSavesSession(List<Filter> filters) {
        for (Filter filter : filters) {
            if ("BearerTokenAuthenticationFilter".equals(frameworkTypeName(filter))) {
                Object repository = readField(filter, "securityContextRepository");
                Boolean stateless =
                        repository instanceof SecurityContextRepository typed ? statelessVerdict(typed, 0) : null;
                return stateless == null ? null : !stateless;
            }
        }
        return null;
    }

    private static List<Object> existingSingletons(ListableBeanFactory beanFactory, Class<?> type) {
        if (!(beanFactory instanceof SingletonBeanRegistry registry)) return List.of();
        List<Object> result = new ArrayList<>();
        String[] names = registry.getSingletonNames();
        for (int i = 0; i < Math.min(names.length, MAX_BEAN_SCAN); i++) {
            Object bean = registeredSingleton(registry, names[i]);
            if (type.isInstance(bean)) result.add(bean);
        }
        return result;
    }

    private static Object registeredSingleton(SingletonBeanRegistry registry, String name) {
        return name != null && registry.containsSingleton(name) ? registry.getSingleton(name) : null;
    }

    private static List<Object> activeProviders(List<Filter> filters) {
        List<Object> result = new ArrayList<>();
        for (Filter filter : filters) {
            if ("Unknown".equals(frameworkTypeName(filter))) continue;
            collectProviders(readField(filter, "authenticationManager"), result, 0);
            Object resolver = readField(filter, "authenticationManagerResolver");
            if (resolver != null
                    && resolver.getClass().isSynthetic()
                    && (resolver.getClass()
                                    .getName()
                                    .startsWith(
                                            "org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter$$Lambda")
                            || resolver.getClass()
                                    .getName()
                                    .startsWith(
                                            "org.springframework.security.config.annotation.web.configurers.oauth2.server.resource.OAuth2ResourceServerConfigurer$$Lambda"))
                    && resolver.getClass().getDeclaredFields().length == 1) {
                collectProviders(readField(resolver, "arg$1"), result, 0);
            }
        }
        return result;
    }

    private static void collectProviders(Object manager, List<Object> providers, int depth) {
        if (manager != null
                && manager.getClass()
                        .getName()
                        .equals("org.springframework.security.authentication.ObservationAuthenticationManager")
                && depth <= 8) {
            collectProviders(readField(manager, "delegate"), providers, depth + 1);
            return;
        }
        if (manager == null || manager.getClass() != ProviderManager.class || depth > 8 || providers.size() > 512)
            return;
        if (readField(manager, "providers") instanceof List<?> list && list.size() <= 128) {
            for (Object provider : list)
                if (providers.stream().noneMatch(existing -> existing == provider)) providers.add(provider);
        }
        collectProviders(readField(manager, "parent"), providers, depth + 1);
    }

    private static List<PasswordEncoderModel> discoverPasswordEncoders(List<Object> providers) {
        List<PasswordEncoderModel> result = new ArrayList<>();
        for (Object provider : providers) {
            if (!provider.getClass()
                    .getName()
                    .equals("org.springframework.security.authentication.dao.DaoAuthenticationProvider")) continue;
            Object supplier = readField(provider, "passwordEncoder");
            Object encoder = readField(supplier, "singletonInstance");
            Object defaultSupplier = readField(supplier, "instanceSupplier");
            if (encoder == null
                    && supplier != null
                    && supplier.getClass().getName().equals("org.springframework.util.function.SingletonSupplier")
                    && defaultSupplier != null
                    && defaultSupplier.getClass().isSynthetic()
                    && defaultSupplier
                            .getClass()
                            .getName()
                            .startsWith(
                                    "org.springframework.security.authentication.dao.DaoAuthenticationProvider$$Lambda")
                    && defaultSupplier.getClass().getDeclaredFields().length == 0) {
                result.add(new PasswordEncoderModel(
                        "org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder", 10));
                continue;
            }
            if (!(encoder instanceof PasswordEncoder)
                    && supplier != null
                    && supplier.getClass().isSynthetic()
                    && supplier.getClass()
                            .getName()
                            .startsWith(
                                    "org.springframework.security.authentication.dao.DaoAuthenticationProvider$$Lambda")) {
                encoder = readField(supplier, "arg$1");
            }
            if (encoder != null
                    && encoder.getClass()
                            .getName()
                            .equals("org.springframework.security.crypto.password.DelegatingPasswordEncoder")) {
                encoder = readField(encoder, "passwordEncoderForEncode");
            }
            if (encoder instanceof PasswordEncoder
                    && KNOWN_ENCODERS.contains(encoder.getClass().getName())) {
                result.add(new PasswordEncoderModel(encoder.getClass().getName(), bcryptStrength(encoder)));
            } else {
                result.add(new PasswordEncoderModel("Unknown active provider encoder", null));
            }
        }
        return List.copyOf(result);
    }

    private static final Set<String> KNOWN_ENCODERS = Set.of(
            "org.springframework.security.crypto.password.NoOpPasswordEncoder",
            "org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder",
            "org.springframework.security.crypto.argon2.Argon2PasswordEncoder",
            "org.springframework.security.crypto.password.Pbkdf2PasswordEncoder",
            "org.springframework.security.crypto.scrypt.SCryptPasswordEncoder",
            "org.springframework.security.crypto.password.StandardPasswordEncoder",
            "org.springframework.security.crypto.password.MessageDigestPasswordEncoder",
            "org.springframework.security.crypto.password.Md4PasswordEncoder",
            "org.springframework.security.crypto.password.LdapShaPasswordEncoder");

    private static Boolean firewallWeakened(Object firewall) {
        if (firewall == null || firewall.getClass() != StrictHttpFirewall.class) return null;
        Object blocklist = readField(firewall, "encodedUrlBlocklist");
        if (!(blocklist instanceof Set<?> blocked) || blocklist.getClass() != java.util.HashSet.class) return null;
        return FIREWALL_DEFAULT_BLOCKED_TOKENS.stream().anyMatch(token -> !blocked.contains(token));
    }

    private static boolean hasDefaultHttpFirewallBean(ListableBeanFactory beanFactory) {
        if (beanFactory == null) return false;
        for (Object singleton : existingSingletons(beanFactory, DefaultHttpFirewall.class)) {
            if (singleton.getClass() == DefaultHttpFirewall.class) return true;
        }
        if (beanFactory instanceof ConfigurableListableBeanFactory configurable) {
            String[] names = configurable.getBeanDefinitionNames();
            for (int i = 0; i < Math.min(names.length, MAX_BEAN_SCAN); i++) {
                BeanDefinition def = configurable.getBeanDefinition(names[i]);
                if (!(def instanceof AbstractBeanDefinition nativeDef)
                        || !(nativeMethodDefinition(def)
                                || (def.getClass().getClassLoader() == RootBeanDefinition.class.getClassLoader()
                                        && def.getClass()
                                                .getName()
                                                .equals(
                                                        "org.springframework.context.support.GenericApplicationContext$ClassDerivedBeanDefinition")))
                        || nativeDef.isAbstract()) {
                    continue;
                }
                if (declaredBeanClass(configurable, nativeDef) == DefaultHttpFirewall.class) {
                    return true;
                }
                if (nativeDef instanceof AnnotatedBeanDefinition annotated
                        && annotated.getFactoryMethodMetadata() instanceof StandardMethodMetadata metadata
                        && metadata.getClass() == StandardMethodMetadata.class
                        && metadata.getIntrospectedMethod().getReturnType() == DefaultHttpFirewall.class) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean unconditionalHttpsRedirect(List<Filter> filters) {
        for (Filter filter : filters) {
            if (!filter.getClass().getName().equals("org.springframework.security.web.transport.HttpsRedirectFilter"))
                continue;
            Object mapper = readField(filter, "portMapper");
            Object redirect = readField(filter, "redirectStrategy");
            if (mapper != null
                    && mapper.getClass().getName().equals("org.springframework.security.web.PortMapperImpl")
                    && Map.of(80, 443, 8080, 8443).equals(readField(mapper, "httpsPortMappings"))
                    && redirect != null
                    && redirect.getClass().getName().equals("org.springframework.security.web.DefaultRedirectStrategy")
                    && Boolean.FALSE.equals(readField(redirect, "contextRelative"))
                    && readField(redirect, "statusCode") instanceof org.springframework.http.HttpStatus status
                    && Set.of(
                                    org.springframework.http.HttpStatus.MOVED_PERMANENTLY,
                                    org.springframework.http.HttpStatus.FOUND,
                                    org.springframework.http.HttpStatus.SEE_OTHER,
                                    org.springframework.http.HttpStatus.TEMPORARY_REDIRECT,
                                    org.springframework.http.HttpStatus.PERMANENT_REDIRECT)
                            .contains(status)
                    && matcherFacts(readField(filter, "requestMatcher"), 0).unconditional()) return true;
        }

        return false;
    }

    private static boolean filterMetadataKnown(List<Filter> filters) {
        for (Filter filter : filters) {
            String name = frameworkTypeName(filter);
            if ("Unknown".equals(name)) {
                return false;
            }
            if ("PreFlightRequestFilter".equals(name)) {
                Object handler = readField(filter, "handler");
                if (handler == null
                        || !handler.getClass()
                                .getName()
                                .equals("org.springframework.web.servlet.handler.DefaultPreFlightRequestHandler")) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean csrfMetadataKnown(List<Filter> filters) {
        for (Filter filter : filters) {
            String name = frameworkTypeName(filter);
            if (name.equals("CsrfFilter")) {
                Object matcher = readField(filter, "requireCsrfProtectionMatcher");
                if (matcher == null
                        || !matcher.getClass()
                                .getName()
                                .equals("org.springframework.security.web.csrf.CsrfFilter$DefaultRequiresCsrfMatcher"))
                    return false;
            }
        }
        return true;
    }

    private static SecurityContext.Evidence discoverEvidence(
            ListableBeanFactory beanFactory, List<Object> providers, Environment environment, List<String> errors) {
        return discoverEvidence(beanFactory, providers, environment, errors, legacyMethodConfiguration(beanFactory));
    }

    private static SecurityContext.Evidence discoverEvidence(
            ListableBeanFactory beanFactory,
            List<Object> providers,
            Environment environment,
            List<String> errors,
            LegacyMethodConfiguration legacyMethodConfiguration) {
        List<SecurityContext.Operation> operations = new ArrayList<>();
        boolean operationsKnown = false;
        boolean operationInventoryFound = false;
        Set<String> enabled = new java.util.LinkedHashSet<>();
        Set<String> used = new java.util.LinkedHashSet<>();
        Class<?> advisorType = classForName("org.springframework.security.authorization.method.AuthorizationAdvisor");
        MethodAdvisorInventory methodAdvisors = eligibleMethodAdvisors(beanFactory, advisorType);
        Set<Object> eligibleAdvisors = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        methodAdvisors.advisors().forEach(candidate -> eligibleAdvisors.add(candidate.advisor()));
        boolean methodKnown = methodAdvisors.complete();
        boolean bootJwt = false;
        if (beanFactory instanceof ConfigurableListableBeanFactory configurable) {
            String[] definitions = configurable.getBeanDefinitionNames();
            if (definitions.length > MAX_BEAN_SCAN) {
                methodKnown = false;
                errors.add("Bean metadata inventory limit reached.");
            }
            if (configurable.getSingletonCount() > MAX_BEAN_SCAN) methodKnown = false;
            for (int index = 0; index < Math.min(definitions.length, MAX_BEAN_SCAN); index++) {
                String name = definitions[index];
                var definition = configurable.getBeanDefinition(name);
                if (!(definition instanceof AbstractBeanDefinition nativeDefinition)
                        || !nativeMethodDefinition(definition)) {
                    methodKnown = false;
                    Object singleton = registeredSingleton(configurable, name);
                    if (singleton != null && !(singleton instanceof FactoryBean<?>)) {
                        collectMethodFamilies(singleton.getClass(), used, new java.util.HashSet<>(), 0);
                    }
                    continue;
                }
                String factory = definition.getFactoryBeanName();
                if (configurable.containsSingleton(name)) {
                    Object singleton = registeredSingleton(configurable, name);
                    Object factoryBean = registeredSingleton(configurable, factory);
                    String factoryMethod = definition.getFactoryMethodName();
                    if (singleton != null
                            && (singleton
                                            .getClass()
                                            .getName()
                                            .equals("org.springframework.security.oauth2.jwt.NimbusJwtDecoder")
                                    || singleton
                                            .getClass()
                                            .getName()
                                            .equals("org.springframework.security.oauth2.jwt.SupplierJwtDecoder"))
                            && factoryBean != null
                            && factoryBean
                                    .getClass()
                                    .getName()
                                    .equals(
                                            "org.springframework.boot.security.oauth2.server.resource.autoconfigure.JwtDecoderConfiguration")
                            && factoryMethod != null
                            && Set.of("jwtDecoderByPublicKeyValue", "jwtDecoderByJwkKeySetUri", "jwtDecoderByIssuerUri")
                                    .contains(factoryMethod)
                            && providers.stream().anyMatch(provider -> readField(provider, "jwtDecoder") == singleton))
                        bootJwt = true;
                }
                if (definition.isAbstract() && !configurable.containsSingleton(name)) continue;
                Set<Class<?>> types = new java.util.LinkedHashSet<>();
                methodKnown &= collectBeanMethodTypes(configurable, name, nativeDefinition, types, eligibleAdvisors);
                for (Class<?> type : types) {
                    if (type.getName().startsWith("org.springframework.")) continue;
                    methodKnown &= collectMethodFamilies(type, used, new java.util.HashSet<>(), 0);
                }
            }
        } else methodKnown = false;
        if (readField(AbstractBeanFactory.class, beanFactory, "parentBeanFactory") != null) methodKnown = false;
        if (advisorType != null) {
            for (NamedMethodAdvisor candidate : methodAdvisors.advisors()) {
                Object advisor = candidate.authorizationAdvice();
                if (advisor.getClass().getClassLoader() != advisorType.getClassLoader()) {
                    methodKnown = false;
                    continue;
                }
                String type = advisor.getClass().getName();
                if (type.equals(
                                "org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor")
                        || type.equals(
                                "org.springframework.security.authorization.method.AuthorizationManagerAfterMethodInterceptor")) {
                    Object manager = readField(advisor, "authorizationManager");
                    if (manager == null) {
                        methodKnown = false;
                        continue;
                    }
                    if (manager.getClass().getClassLoader() != advisorType.getClassLoader()) {
                        methodKnown = false;
                        continue;
                    }
                    String name = manager.getClass().getName();
                    Object pointcut = readField(advisor, "pointcut");
                    if (name.equals("org.springframework.security.authorization.method.SecuredAuthorizationManager")
                            && annotationPointcut(pointcut, "org.springframework.security.access.annotation.Secured"))
                        enabled.add("secured");
                    else if (name.equals("org.springframework.security.authorization.method.Jsr250AuthorizationManager")
                            && pointcut == Pointcut.TRUE) enabled.add("jsr250");
                    else if (name.equals(
                                            "org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager")
                                    && annotationPointcut(
                                            pointcut, "org.springframework.security.access.prepost.PreAuthorize")
                            || name.equals(
                                            "org.springframework.security.authorization.method.PostAuthorizeAuthorizationManager")
                                    && annotationPointcut(
                                            pointcut, "org.springframework.security.access.prepost.PostAuthorize"))
                        enabled.add("pre-post");
                    else methodKnown = false;
                } else if (type.equals(
                                "org.springframework.security.authorization.method.PreFilterAuthorizationMethodInterceptor")
                        || type.equals(
                                "org.springframework.security.authorization.method.PostFilterAuthorizationMethodInterceptor")) {
                    String annotation = type.endsWith(".PreFilterAuthorizationMethodInterceptor")
                            ? "org.springframework.security.access.prepost.PreFilter"
                            : "org.springframework.security.access.prepost.PostFilter";
                    if (annotationPointcut(readField(advisor, "pointcut"), annotation)) enabled.add("pre-post");
                    else methodKnown = false;
                } else if (type.equals(
                        "org.springframework.security.config.annotation.method.configuration.DeferringMethodInterceptor")) {
                    String family = deferredMethodFamily(beanFactory, candidate);
                    if (family == null) methodKnown = false;
                    else enabled.add(family);
                } else if (!type.equals(
                        "org.springframework.security.authorization.method.AuthorizeReturnObjectMethodInterceptor")) {
                    methodKnown = false;
                }
            }
        }
        try {
            String servletPath = environment.getProperty("spring.mvc.servlet.path");
            if (!SecurityActuatorObservation.observe(environment).separateManagementPort()
                    && (servletPath == null || servletPath.isBlank() || servletPath.equals("/"))) {
                for (Object singleton : existingSingletons(beanFactory, Object.class)) {
                    if (!singleton
                            .getClass()
                            .getName()
                            .equals(
                                    "org.springframework.boot.webmvc.actuate.endpoint.web.WebMvcEndpointHandlerMapping"))
                        continue;
                    operationInventoryFound = true;
                    Object endpointMapping = readField(singleton, "endpointMapping");
                    Object prefix = readField(endpointMapping, "path");
                    Object endpoints = readField(singleton, "endpoints");
                    if (!(prefix instanceof String base)
                            || !(endpoints instanceof java.util.Collection<?> inventory)
                            || inventory.size() > 256) {
                        errors.add("Actuator operation inventory is unsupported.");
                        continue;
                    }
                    operationsKnown = true;
                    for (Object endpoint : inventory) {
                        if (endpoint == null
                                || !endpoint.getClass()
                                        .getName()
                                        .equals(
                                                "org.springframework.boot.actuate.endpoint.web.annotation.DiscoveredWebEndpoint")) {
                            operationsKnown = false;
                            continue;
                        }
                        Object id = readField(readField(endpoint, "id"), "value");
                        Object defaultAccess = readField(endpoint, "defaultAccess");
                        Object raw = readField(endpoint, "operations");
                        if (!(id instanceof String endpointId)
                                || !(raw instanceof List<?> endpointOperations)
                                || endpointOperations.size() > 256) {
                            operationsKnown = false;
                            continue;
                        }
                        for (Object operation : endpointOperations) {
                            if (operations.size() >= 1024
                                    || operation == null
                                    || !operation
                                            .getClass()
                                            .getName()
                                            .equals(
                                                    "org.springframework.boot.actuate.endpoint.web.annotation.DiscoveredWebOperation")) {
                                operationsKnown = false;
                                continue;
                            }
                            Object predicate = readField(operation, "requestPredicate");
                            Object path = readField(predicate, "path");
                            Object method = readField(predicate, "httpMethod");
                            if (!(path instanceof String operationPath) || !(method instanceof Enum<?> httpMethod)) {
                                operationsKnown = false;
                                continue;
                            }
                            if (hasUnsupportedOperationPath(base, operationPath)) {
                                operationsKnown = false;
                                continue;
                            }
                            if (!(defaultAccess instanceof Enum<?> access)) {
                                operationsKnown = false;
                                continue;
                            }
                            operations.add(new SecurityContext.Operation(
                                    endpointId,
                                    httpMethod.name(),
                                    (base.endsWith("/") ? base.substring(0, base.length() - 1) : base)
                                            + (operationPath.startsWith("/") || operationPath.isEmpty() ? "" : "/")
                                            + operationPath,
                                    access.name()));
                        }
                    }
                }
            }
        } catch (SecurityActuatorObservation.ObservationLimitException ex) {
            operationsKnown = false;
            errors.add("Actuator configuration evidence is incomplete.");
        }
        if (operationInventoryFound && !operationsKnown) {
            errors.add("Actuator operation inventory includes unsupported or parameterized operations.");
        }
        return new SecurityContext.Evidence(
                operations, operationsKnown, bootJwt, enabled, used, methodKnown, legacyMethodConfiguration.known());
    }

    private record LegacyMethodConfiguration(boolean present, boolean known) {}

    private record NamedMethodAdvisor(String name, Object advisor, Object authorizationAdvice) {}

    private record MethodAdviceObservation(Object authorizationAdvice, boolean complete) {}

    private record MethodAdvisorEligibility(boolean infrastructureOnly, String prefix, Set<String> names) {}

    private record MethodAdvisorInventory(List<NamedMethodAdvisor> advisors, boolean complete) {}

    private static MethodAdvisorInventory eligibleMethodAdvisors(
            ListableBeanFactory beanFactory, Class<?> advisorType) {
        if (advisorType == null) return new MethodAdvisorInventory(List.of(), false);
        MethodAdvisorEligibility eligibility = methodAdvisorEligibility(beanFactory);
        List<NamedMethodAdvisor> result = new ArrayList<>();
        boolean complete = eligibility != null;
        if (eligibility != null && beanFactory instanceof SingletonBeanRegistry registry) {
            for (String name : eligibility.names()) {
                Boolean eligible = methodAdvisorEligible(beanFactory, name, eligibility);
                if (eligible == null) complete = false;
                else if (eligible) {
                    Object singleton = registeredSingleton(registry, name);
                    Object held =
                            singleton instanceof FactoryBean<?> ? cachedFactoryProduct(registry, name) : singleton;
                    if (held == null) complete = false;
                }
            }
        }
        for (NamedMethodAdvisor candidate : existingMethodAdvisors(beanFactory, advisorType)) {
            Boolean eligible = methodAdvisorEligible(beanFactory, candidate.name(), eligibility);
            if (eligible == null) complete = false;
            else if (eligible) {
                MethodAdviceObservation advice = methodAdvice(candidate.advisor(), advisorType);
                complete &= advice.complete();
                if (advice.authorizationAdvice() != null) {
                    result.add(new NamedMethodAdvisor(
                            candidate.name(), candidate.advisor(), advice.authorizationAdvice()));
                }
            }
        }
        return new MethodAdvisorInventory(result, complete);
    }

    private static List<NamedMethodAdvisor> existingMethodAdvisors(
            ListableBeanFactory beanFactory, Class<?> advisorType) {
        if (!(beanFactory instanceof SingletonBeanRegistry registry)) return List.of();
        List<NamedMethodAdvisor> result = new ArrayList<>();
        String[] names = registry.getSingletonNames();
        for (int index = 0; index < Math.min(names.length, MAX_BEAN_SCAN); index++) {
            Object singleton = registeredSingleton(registry, names[index]);
            if (advisorType.isInstance(singleton)
                    || nativeMethodAdvisorWrapper(singleton)
                    || singleton instanceof DefaultPointcutAdvisor
                    || singleton instanceof DefaultBeanFactoryPointcutAdvisor) {
                result.add(new NamedMethodAdvisor(names[index], singleton, null));
            }
            if (singleton instanceof FactoryBean<?>) {
                Object product = cachedFactoryProduct(registry, names[index]);
                if (advisorType.isInstance(product)
                        || nativeMethodAdvisorWrapper(product)
                        || product instanceof DefaultPointcutAdvisor
                        || product instanceof DefaultBeanFactoryPointcutAdvisor) {
                    result.add(new NamedMethodAdvisor(names[index], product, null));
                }
            }
        }
        return result;
    }

    private static MethodAdviceObservation methodAdvice(Object advisor, Class<?> advisorType) {
        if (advisor == null || advisorType == null) return new MethodAdviceObservation(null, false);
        if (advisorType.isInstance(advisor)) return new MethodAdviceObservation(advisor, true);
        if (nativeMethodAdvisorWrapper(advisor)) {
            Object nested = readField(advisor, "advisor");
            return advisorType.isInstance(nested)
                    ? new MethodAdviceObservation(nested, true)
                    : new MethodAdviceObservation(null, false);
        }
        Object advice;
        Object pointcut;
        if (advisor instanceof DefaultPointcutAdvisor) {
            if (advisor.getClass() != DefaultPointcutAdvisor.class) return new MethodAdviceObservation(null, false);
            advice = readField(AbstractGenericPointcutAdvisor.class, advisor, "advice");
            pointcut = readField(DefaultPointcutAdvisor.class, advisor, "pointcut");
        } else if (advisor instanceof DefaultBeanFactoryPointcutAdvisor) {
            if (advisor.getClass() != DefaultBeanFactoryPointcutAdvisor.class)
                return new MethodAdviceObservation(null, false);
            advice = readField(AbstractBeanFactoryPointcutAdvisor.class, advisor, "advice");
            pointcut = readField(DefaultBeanFactoryPointcutAdvisor.class, advisor, "pointcut");
        } else return new MethodAdviceObservation(null, true);
        if (advice == null) return new MethodAdviceObservation(null, false);
        if (!advisorType.isInstance(advice)) return new MethodAdviceObservation(null, true);
        return pointcut == Pointcut.TRUE
                ? new MethodAdviceObservation(advice, true)
                : new MethodAdviceObservation(null, false);
    }

    private static boolean nativeMethodAdvisorWrapper(Object value) {
        return value != null
                && value.getClass()
                        == classForName(
                                "org.springframework.security.config.annotation.method.configuration.MethodSecurityAdvisorRegistrar$AdvisorWrapper");
    }

    private static boolean annotationPointcut(Object pointcut, String annotationName) {
        if (pointcut == Pointcut.TRUE) return true;
        if (pointcut == null || pointcut.getClass() != ComposablePointcut.class) return false;
        Object filter = readField(pointcut, "classFilter");
        Object matcher = readField(pointcut, "methodMatcher");
        if (filter == null
                || filter.getClass() != classForName("org.springframework.aop.support.ClassFilters$UnionClassFilter")
                || matcher == null
                || matcher.getClass()
                        != classForName(
                                "org.springframework.aop.support.MethodMatchers$ClassFilterAwareUnionMethodMatcher"))
            return false;
        Object values = readField(filter, "filters");
        if (!(values instanceof ClassFilter[] filters) || filters.length != 2) return false;
        Object first = readField(matcher, "cf1");
        Object second = readField(matcher, "cf2");
        Object methods = readField(matcher, "mm1");
        if (first == null
                || first.getClass()
                        != classForName(
                                "org.springframework.aop.support.annotation.AnnotationMatchingPointcut$AnnotationCandidateClassFilter")
                || second == null
                || second.getClass() != AnnotationClassFilter.class
                || filters[0] != first
                || filters[1] != second
                || methods == null
                || methods.getClass() != AnnotationMethodMatcher.class
                || readField(matcher, "mm2") != MethodMatcher.TRUE) return false;
        Class<?> annotation = classForName(annotationName);
        return annotation != null
                && readField(first, "annotationType") == annotation
                && readField(second, "annotationType") == annotation
                && Boolean.TRUE.equals(readField(second, "checkInherited"))
                && readField(methods, "annotationType") == annotation
                && Boolean.TRUE.equals(readField(methods, "checkInherited"));
    }

    private static MethodAdvisorEligibility methodAdvisorEligibility(ListableBeanFactory beanFactory) {
        Object value = readField(AbstractBeanFactory.class, beanFactory, "beanPostProcessors");
        if (!(value instanceof List<?> processors)
                || !(value.getClass() == CopyOnWriteArrayList.class
                        || value.getClass()
                                == classForName(
                                        "org.springframework.beans.factory.support.AbstractBeanFactory$BeanPostProcessorCacheAwareList"))
                || processors.size() > MAX_BEAN_SCAN) return null;
        Object creator = null;
        for (Object processor : processors) {
            if (!(processor instanceof AbstractAutoProxyCreator)) continue;
            if (creator != null && creator != processor) return null;
            creator = processor;
        }
        if (creator == null) {
            return existingSingletons(beanFactory, AbstractAutoProxyCreator.class)
                            .isEmpty()
                    ? new MethodAdvisorEligibility(false, null, Set.of())
                    : null;
        }
        if (readField(AbstractAutoProxyCreator.class, creator, "beanFactory") != beanFactory) return null;
        Object retrieval = readField(AbstractAdvisorAutoProxyCreator.class, creator, "advisorRetrievalHelper");
        if (retrieval == null
                || retrieval.getClass()
                        != classForName(
                                "org.springframework.aop.framework.autoproxy.AbstractAdvisorAutoProxyCreator$BeanFactoryAdvisorRetrievalHelperAdapter")
                || readField(BeanFactoryAdvisorRetrievalHelper.class, retrieval, "beanFactory") != beanFactory
                || readField(retrieval, "this$0") != creator) return null;
        Object snapshot = readField(BeanFactoryAdvisorRetrievalHelper.class, retrieval, "cachedAdvisorBeanNames");
        if (!(snapshot instanceof String[] names) || names.length > MAX_BEAN_SCAN) return null;
        Set<String> advisorNames = new java.util.HashSet<>();
        for (String name : names.clone()) {
            if (name == null) return null;
            advisorNames.add(name);
        }
        if (creator.getClass() == InfrastructureAdvisorAutoProxyCreator.class) {
            return readField(InfrastructureAdvisorAutoProxyCreator.class, creator, "beanFactory") == beanFactory
                    ? new MethodAdvisorEligibility(true, null, advisorNames)
                    : null;
        }
        if (creator.getClass() != DefaultAdvisorAutoProxyCreator.class) return null;
        Object usePrefix = readField(DefaultAdvisorAutoProxyCreator.class, creator, "usePrefix");
        if (Boolean.FALSE.equals(usePrefix)) return new MethodAdvisorEligibility(false, null, advisorNames);
        Object prefix = readField(DefaultAdvisorAutoProxyCreator.class, creator, "advisorBeanNamePrefix");
        return Boolean.TRUE.equals(usePrefix) && prefix instanceof String text && text.length() <= 2048
                ? new MethodAdvisorEligibility(false, text, advisorNames)
                : null;
    }

    private static Boolean methodAdvisorEligible(
            ListableBeanFactory beanFactory, String name, MethodAdvisorEligibility eligibility) {
        if (eligibility == null) return null;
        if (!eligibility.names().contains(name)) return false;
        if (!eligibility.infrastructureOnly())
            return eligibility.prefix() == null || name.startsWith(eligibility.prefix());
        if (!(beanFactory instanceof ConfigurableListableBeanFactory configurable)) return null;
        if (!configurable.containsBeanDefinition(name)) return false;
        BeanDefinition definition = configurable.getBeanDefinition(name);
        return nativeMethodDefinition(definition) ? definition.getRole() == BeanDefinition.ROLE_INFRASTRUCTURE : null;
    }

    private static String deferredMethodFamily(ListableBeanFactory beanFactory, NamedMethodAdvisor candidate) {
        if (candidate.advisor() != candidate.authorizationAdvice()) {
            if (!nativeMethodAdvisorWrapper(candidate.advisor())
                    || readField(candidate.advisor(), "advisor") != candidate.authorizationAdvice()
                    || !(beanFactory instanceof SingletonBeanRegistry registry)) return null;
            String[] names = registry.getSingletonNames();
            for (int index = 0; index < Math.min(names.length, MAX_BEAN_SCAN); index++) {
                if (registeredSingleton(registry, names[index]) == candidate.authorizationAdvice()) {
                    String family = deferredMethodFamily(
                            beanFactory,
                            new NamedMethodAdvisor(
                                    names[index], candidate.authorizationAdvice(), candidate.authorizationAdvice()));
                    if (family != null) return family;
                }
            }
            return null;
        }
        if (!(beanFactory instanceof ConfigurableListableBeanFactory configurable)
                || !configurable.containsBeanDefinition(candidate.name())
                || candidate.advisor() != candidate.authorizationAdvice()
                || registeredSingleton(configurable, candidate.name()) != candidate.advisor()) return null;
        BeanDefinition definition = configurable.getBeanDefinition(candidate.name());
        if (!(definition instanceof AbstractBeanDefinition nativeDefinition)
                || !nativeMethodDefinition(definition)
                || definition.getParentName() != null
                || nativeDefinition.getInstanceSupplier() != null) return null;
        String factory = definition.getFactoryBeanName();
        Object owner = registeredSingleton(configurable, factory);
        Class<?> ownerType = factory == null
                ? declaredBeanClass(configurable, nativeDefinition)
                : owner == null ? null : owner.getClass();
        if (ownerType == null) return null;
        String prefix = "org.springframework.security.config.annotation.method.configuration.";
        String method = definition.getFactoryMethodName();
        if (method == null) return null;
        if (ownerType == classForName(prefix + "PrePostMethodSecurityConfiguration")
                && Set.of(
                                "preAuthorizeAuthorizationMethodInterceptor",
                                "postAuthorizeAuthorizationMethodInterceptor",
                                "preFilterAuthorizationMethodInterceptor",
                                "postFilterAuthorizationMethodInterceptor")
                        .contains(method)) {
            return "pre-post";
        }
        if (ownerType == classForName(prefix + "SecuredMethodSecurityConfiguration")
                && "securedAuthorizationMethodInterceptor".equals(method)) return "secured";
        if (ownerType == classForName(prefix + "Jsr250MethodSecurityConfiguration")
                && "jsr250AuthorizationMethodInterceptor".equals(method)) return "jsr250";
        return null;
    }

    private static Object cachedFactoryProduct(SingletonBeanRegistry registry, String name) {
        Object cache = readField(FactoryBeanRegistrySupport.class, registry, "factoryBeanObjectCache");
        return cache != null && cache.getClass() == ConcurrentHashMap.class ? ((Map<?, ?>) cache).get(name) : null;
    }

    private static LegacyMethodConfiguration legacyMethodConfiguration(ListableBeanFactory beanFactory) {
        Class<?> legacyType = classForName(
                "org.springframework.security.config.annotation.method.configuration.GlobalMethodSecurityConfiguration");
        if (legacyType == null || !(beanFactory instanceof ConfigurableListableBeanFactory configurable)) {
            return new LegacyMethodConfiguration(false, false);
        }
        boolean present = !existingSingletons(beanFactory, legacyType).isEmpty();
        String[] names = configurable.getBeanDefinitionNames();
        boolean known = names.length <= MAX_BEAN_SCAN && configurable.getSingletonCount() <= MAX_BEAN_SCAN;
        for (int index = 0; index < Math.min(names.length, MAX_BEAN_SCAN); index++) {
            BeanDefinition definition = configurable.getBeanDefinition(names[index]);
            if (!(definition instanceof AbstractBeanDefinition nativeDefinition)
                    || !nativeMethodDefinition(definition)) {
                known = false;
                continue;
            }
            // @Bean products are not configuration-class candidates processed for @EnableGlobalMethodSecurity.
            if (definition.getFactoryMethodName() != null || definition.isAbstract()) continue;
            Class<?> type = declaredBeanClass(configurable, nativeDefinition);
            if (type == null) {
                Object singleton = registeredSingleton(configurable, names[index]);
                type = singleton == null ? null : singleton.getClass();
            }
            if (type == null) known = false;
            else present |= legacyType.isAssignableFrom(type);
        }
        return new LegacyMethodConfiguration(present, known);
    }

    private static boolean nativeMethodDefinition(BeanDefinition definition) {
        Class<?> type = definition.getClass();
        return type == RootBeanDefinition.class
                || type == GenericBeanDefinition.class
                || type == AnnotatedGenericBeanDefinition.class
                || type == ScannedGenericBeanDefinition.class
                || (type.getClassLoader() == AnnotatedGenericBeanDefinition.class.getClassLoader()
                        && type.getName()
                                .equals(
                                        "org.springframework.context.annotation.ConfigurationClassBeanDefinitionReader$ConfigurationClassBeanDefinition"));
    }

    private static boolean collectBeanMethodTypes(
            ConfigurableListableBeanFactory factory,
            String name,
            AbstractBeanDefinition definition,
            Set<Class<?>> types,
            Set<Object> eligibleAdvisors) {
        Object singleton = registeredSingleton(factory, name);
        if (singleton != null) {
            if (singleton instanceof FactoryBean<?>) {
                boolean producerKnown = collectSingletonMethodTypes(singleton, types, eligibleAdvisors);
                Object product = cachedFactoryProduct(factory, name);
                return collectSingletonMethodTypes(product, types, eligibleAdvisors) && producerKnown;
            }
            return collectSingletonMethodTypes(singleton, types, eligibleAdvisors);
        }
        if (definition.getParentName() != null || definition.getInstanceSupplier() != null) return false;
        Class<?> type;
        if (definition.getFactoryMethodName() != null || definition.getFactoryBeanName() != null) {
            type = declaredMethodProduct(factory, definition);
        } else {
            type = declaredBeanClass(factory, definition);
            if (type != null
                    && (type.isInterface()
                            || Modifier.isAbstract(type.getModifiers())
                            || type.isArray()
                            || type.isPrimitive()
                            || FactoryBean.class.isAssignableFrom(type))) return false;
        }
        if (type == null) return false;
        types.add(type);
        return true;
    }

    private static boolean collectSingletonMethodTypes(
            Object singleton, Set<Class<?>> types, Set<Object> eligibleAdvisors) {
        Set<Object> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        boolean complete = true;
        for (int depth = 0; depth < 8 && singleton != null && visited.add(singleton); depth++) {
            Class<?> type = singleton.getClass();
            if (NativeDetector.inNativeImage() && AopUtils.isCglibProxy(singleton)) return false;
            types.add(type);
            Object interceptor;
            if (Proxy.isProxyClass(type)) {
                interceptor = Proxy.getInvocationHandler(singleton);
                if (interceptor.getClass() != classForName("org.springframework.aop.framework.JdkDynamicAopProxy"))
                    return false;
            } else if (AopUtils.isCglibProxy(singleton)) {
                interceptor = readField(singleton, "CGLIB$CALLBACK_0");
                if (interceptor == null
                        || interceptor.getClass()
                                != classForName(
                                        "org.springframework.aop.framework.CglibAopProxy$DynamicAdvisedInterceptor"))
                    return false;
            } else {
                return complete && !(singleton instanceof SpringProxy);
            }
            Object advised = readField(interceptor, "advised");
            Object value = readField(AdvisedSupport.class, advised, "advisors");
            if (value != null && value.getClass() == ArrayList.class && ((List<?>) value).size() <= 512) {
                Class<?> advisorType =
                        classForName("org.springframework.security.authorization.method.AuthorizationAdvisor");
                for (Object advisor : ((List<?>) value).toArray()) {
                    if (advisor instanceof DefaultPointcutAdvisor
                            || advisor instanceof DefaultBeanFactoryPointcutAdvisor) {
                        complete = false;
                    }
                    MethodAdviceObservation observation = methodAdvice(advisor, advisorType);
                    complete &= observation.complete();
                    if (observation.authorizationAdvice() != null && !eligibleAdvisors.contains(advisor))
                        complete = false;
                }
            } else complete = false;
            Object source = readField(AdvisedSupport.class, advised, "targetSource");
            if (source == null || source.getClass() != SingletonTargetSource.class) return false;
            Object target = readField(SingletonTargetSource.class, source, "target");
            if (AopUtils.isCglibProxy(singleton) && !classProxyDispatchMatches(singleton, advised, target))
                return false;
            singleton = target;
        }
        return false;
    }

    private static boolean classProxyDispatchMatches(Object proxy, Object advised, Object target) {
        if (target == null) return false;
        try {
            Field[] fields = proxy.getClass().getDeclaredFields();
            if (fields.length > 4096) return false;
            int callbacks = 0;
            for (Field field : fields) {
                String name = field.getName();
                String prefix = "CGLIB$CALLBACK_";
                if (!name.startsWith(prefix)) continue;
                String suffix = name.substring(prefix.length());
                if (suffix.isEmpty() || suffix.charAt(0) < '0' || suffix.charAt(0) > '9') continue;
                if (suffix.length() != 1 || suffix.charAt(0) > '6') return false;
                callbacks++;
            }
            if (callbacks != 7) return false;
            Object unadvised = readField(proxy, "CGLIB$CALLBACK_1");
            Object dispatcher = readField(proxy, "CGLIB$CALLBACK_3");
            Object metadata = readField(proxy, "CGLIB$CALLBACK_4");
            return unadvised != null
                    && (unadvised.getClass()
                                    == classForName(
                                            "org.springframework.aop.framework.CglibAopProxy$StaticUnadvisedInterceptor")
                            || unadvised.getClass()
                                    == classForName(
                                            "org.springframework.aop.framework.CglibAopProxy$StaticUnadvisedExposedInterceptor"))
                    && readField(unadvised, "target") == target
                    && dispatcher != null
                    && dispatcher.getClass()
                            == classForName("org.springframework.aop.framework.CglibAopProxy$StaticDispatcher")
                    && readField(dispatcher, "target") == target
                    && metadata != null
                    && metadata.getClass()
                            == classForName("org.springframework.aop.framework.CglibAopProxy$AdvisedDispatcher")
                    && readField(metadata, "advised") == advised;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static Class<?> declaredBeanClass(
            ConfigurableListableBeanFactory factory, AbstractBeanDefinition definition) {
        if (definition.hasBeanClass()) return definition.getBeanClass();
        String name = definition.getBeanClassName();
        if (name == null) return null;
        try {
            return Class.forName(name, false, factory.getBeanClassLoader());
        } catch (ClassNotFoundException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static Class<?> declaredMethodProduct(
            ConfigurableListableBeanFactory factory, AbstractBeanDefinition definition) {
        if (!(definition instanceof AnnotatedBeanDefinition annotated)
                || !(annotated.getFactoryMethodMetadata() instanceof StandardMethodMetadata metadata)
                || metadata.getClass() != StandardMethodMetadata.class) return null;
        Method method = metadata.getIntrospectedMethod();
        if (!method.getName().equals(definition.getFactoryMethodName()) || method.isBridge() || method.isSynthetic())
            return null;
        String factoryName = definition.getFactoryBeanName();
        Class<?> owner;
        if (Modifier.isStatic(method.getModifiers())) {
            if (factoryName != null) return null;
            owner = declaredBeanClass(factory, definition);
        } else {
            if (factoryName == null) return null;
            Object instance = registeredSingleton(factory, factoryName);
            if (instance == null || instance instanceof FactoryBean<?>) return null;
            owner = instance.getClass();
        }
        if (owner != method.getDeclaringClass()) return null;
        try {
            if (!unambiguousFactoryMethod(owner, method, new java.util.HashSet<>(), 0)) return null;
            Class<?> product = method.getReturnType();
            return Modifier.isFinal(product.getModifiers())
                            && !Modifier.isAbstract(product.getModifiers())
                            && !product.isArray()
                            && !product.isPrimitive()
                            && !product.isInterface()
                            && product != Object.class
                            && !FactoryBean.class.isAssignableFrom(product)
                    ? product
                    : null;
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static boolean unambiguousFactoryMethod(Class<?> type, Method expected, Set<Class<?>> visited, int depth) {
        if (type == null || !visited.add(type)) return true;
        if (depth > 8 || visited.size() > 128) return false;
        Method[] methods = type.getDeclaredMethods();
        if (methods.length > 2000) return false;
        for (Method method : methods) {
            if (method.getName().equals(expected.getName()) && !method.equals(expected)) return false;
        }
        for (Class<?> contract : type.getInterfaces()) {
            if (!unambiguousFactoryMethod(contract, expected, visited, depth + 1)) return false;
        }
        return unambiguousFactoryMethod(type.getSuperclass(), expected, visited, depth + 1);
    }

    private static boolean hasUnsupportedOperationPath(String base, String operationPath) {
        if (base == null
                || operationPath == null
                || base.contains("{")
                || base.contains("}")
                || base.contains("*")
                || base.contains("?")
                || operationPath.contains("?")) {
            return true;
        }
        int depth = 0;
        for (int i = 0; i < operationPath.length(); i++) {
            char ch = operationPath.charAt(i);
            if (ch == '{') {
                if (depth > 0) return true;
                depth = 1;
            } else if (ch == '}') {
                if (depth != 1) return true;
                depth = 0;
            } else if (ch == '*') {
                if (depth != 1 || i == 0 || operationPath.charAt(i - 1) != '{') {
                    return true;
                }
            }
        }
        return depth != 0;
    }

    private static final Map<String, List<String>> METHOD_ANNOTATIONS = Map.of(
            "pre-post",
                    List.of(
                            "org.springframework.security.access.prepost.PreAuthorize",
                            "org.springframework.security.access.prepost.PostAuthorize",
                            "org.springframework.security.access.prepost.PreFilter",
                            "org.springframework.security.access.prepost.PostFilter"),
            "secured", List.of("org.springframework.security.access.annotation.Secured"),
            "jsr250",
                    List.of(
                            "jakarta.annotation.security.RolesAllowed",
                            "jakarta.annotation.security.DenyAll",
                            "jakarta.annotation.security.PermitAll"));

    private static boolean collectMethodFamilies(
            Class<?> type, Set<String> families, Set<Class<?>> visited, int depth) {
        if (type == null || type == Object.class || !visited.add(type)) return true;
        if (depth > 8 || visited.size() > 128) return false;
        try {
            boolean complete = collectAnnotationFamilies(type, families, 0);
            Method[] methods = type.getDeclaredMethods();
            if (methods.length > 2000) return false;
            for (Method method : methods) complete &= collectAnnotationFamilies(method, families, 0);
            for (Class<?> contract : type.getInterfaces())
                complete &= collectMethodFamilies(contract, families, visited, depth + 1);
            return collectMethodFamilies(type.getSuperclass(), families, visited, depth + 1) && complete;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean collectAnnotationFamilies(
            java.lang.reflect.AnnotatedElement element, Set<String> families, int depth) {
        return collectAnnotationFamilies(element, families, depth, new java.util.HashSet<>());
    }

    private static boolean collectAnnotationFamilies(
            java.lang.reflect.AnnotatedElement element, Set<String> families, int depth, Set<Class<?>> visited) {
        if (depth > 8 || visited.size() > 128) return false;
        var annotations = element.getDeclaredAnnotations();
        if (annotations.length > 128) return false;
        boolean complete = true;
        for (var annotation : annotations) {
            Class<?> type = annotation.annotationType();
            for (var family : METHOD_ANNOTATIONS.entrySet()) {
                if (family.getValue().contains(type.getName())) families.add(family.getKey());
            }
            if (!type.getName().startsWith("java.lang.annotation.") && visited.add(type)) {
                complete &= collectAnnotationFamilies(type, families, depth + 1, visited);
            }
        }
        return complete;
    }

    private static CorsDiscoveryResult discoverAttachedCors(
            List<FilterChainModel> chains,
            Map<Integer, List<Filter>> chainFilters,
            List<CorsConfigModel> configs,
            List<String> errors) {
        boolean present = false;
        boolean unknown = false;
        List<MatcherFacts> earlierChains = new ArrayList<>();
        for (FilterChainModel owner : chains) {
            List<Filter> filters = chainFilters.getOrDefault(owner.index(), List.of());
            for (Filter filter : filters) {
                if (filter.getClass() != CorsFilter.class) continue;
                present = true;
                if (filters.stream().filter(CorsFilter.class::isInstance).count() != 1
                        || !owner.details().filtersKnown()) {
                    unknown = true;
                    continue;
                }
                Object source = readField(filter, "configSource");
                if (source == null || source.getClass() != UrlBasedCorsConfigurationSource.class) {
                    unknown = true;
                    continue;
                }
                Object processor = readField(filter, "processor");
                if (processor == null
                        || processor.getClass() != org.springframework.web.cors.DefaultCorsProcessor.class
                        || readField(source, "pathMatcher") != readField(source, "defaultPathMatcher")
                        || readField(source, "urlPathHelper")
                                != org.springframework.web.util.UrlPathHelper.defaultInstance
                        || !Boolean.TRUE.equals(readField(source, "allowInitLookupPath"))) {
                    unknown = true;
                    continue;
                }
                Object mappings = readField(source, "corsConfigurations");
                if (!(mappings instanceof java.util.LinkedHashMap<?, ?> map)
                        || map.getClass() != java.util.LinkedHashMap.class
                        || map.size() > 512) {
                    unknown = true;
                    continue;
                }
                List<MatcherFacts> earlierMappings = new ArrayList<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (configs.size() >= 512) {
                        unknown = true;
                        break;
                    }
                    MatcherFacts mapping = corsMatcher(entry.getKey());
                    Boolean applicable =
                            corsApplicable(owner.details().matcher(), mapping, earlierChains, earlierMappings);
                    earlierMappings.add(mapping);
                    if (Boolean.FALSE.equals(applicable)) continue;
                    if (applicable == null) {
                        unknown = true;
                        continue;
                    }
                    if (entry.getValue() == null || entry.getValue().getClass() != CorsConfiguration.class) {
                        unknown = true;
                        continue;
                    }
                    CorsConfiguration config = (CorsConfiguration) entry.getValue();
                    if (!boundedCorsValues(config.getAllowedOrigins())
                            || !boundedCorsValues(config.getAllowedOriginPatterns())
                            || !boundedCorsValues(config.getAllowedMethods())
                            || !boundedCorsValues(config.getAllowedHeaders())) {
                        unknown = true;
                        continue;
                    }
                    configs.add(new CorsConfigModel(
                            mapping.path(),
                            config.getAllowedOrigins(),
                            config.getAllowedOriginPatterns(),
                            config.getAllowedMethods(),
                            config.getAllowedHeaders(),
                            config.getAllowCredentials(),
                            owner.index()));
                }
            }
            earlierChains.add(owner.details().matcher());
        }
        if (unknown) errors.add("Attached CORS metadata is unsupported.");
        return new CorsDiscoveryResult(present, unknown);
    }

    private static MatcherFacts corsMatcher(Object key) {
        if (key != null
                && key.getClass() == org.springframework.web.util.pattern.PathPattern.class
                && Boolean.TRUE.equals(readField(key, "caseSensitive"))
                && readField(key, "pathOptions") == org.springframework.http.server.PathContainer.Options.HTTP_PATH) {
            String path = ((org.springframework.web.util.pattern.PathPattern) key).getPatternString();
            if (path.length() <= 2048) return new MatcherFacts("path", null, path, List.of());
        }
        return unknownMatcher();
    }

    private static Boolean corsApplicable(
            MatcherFacts owner,
            MatcherFacts mapping,
            List<MatcherFacts> earlierChains,
            List<MatcherFacts> earlierMappings) {
        PathRegion chainRegion = PathRegion.of(owner);
        PathRegion mappingRegion = PathRegion.of(mapping);
        if (chainRegion == null || mappingRegion == null) return null;
        PathRegion intersection = chainRegion.intersect(mappingRegion);
        if (intersection == null) return false;
        List<MatcherFacts> earlier = new ArrayList<>(earlierChains);
        earlier.addAll(earlierMappings);
        String ownerMethod = singleMatcher(owner).method();
        for (MatcherFacts prior : earlier) {
            PathRegion region = PathRegion.of(prior);
            MatcherFacts effectivePrior = singleMatcher(prior);
            if (region != null
                    && region.covers(intersection)
                    && (effectivePrior.method() == null
                            || effectivePrior.method().equals(ownerMethod))
                    && Boolean.TRUE.equals(
                            prior.matches(ownerMethod == null ? "GET" : ownerMethod, intersection.path()))) {
                return false;
            }
        }
        boolean unknown = false;
        int candidates = intersection.prefix() ? earlier.size() + 2 : 1;
        List<String> methods = ownerMethod == null
                ? List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                : List.of(ownerMethod);
        for (String method : methods) {
            for (int index = 0; index < candidates; index++) {
                String path = index == 0 ? intersection.path() : intersection.path() + "/__bootui_observation_" + index;
                Boolean owned = owner.matches(method, path);
                if (!Boolean.TRUE.equals(owned)) {
                    unknown |= owned == null;
                    continue;
                }
                boolean reachable = true;
                for (MatcherFacts prior : earlier) {
                    Boolean matches = prior == null ? null : prior.matches(method, path);
                    if (matches == null) unknown = true;
                    if (!Boolean.FALSE.equals(matches)) {
                        reachable = false;
                        break;
                    }
                }
                if (reachable) return true;
            }
        }
        // A finite set of method witnesses cannot exhaust a method-agnostic chain's domain.
        return unknown || intersection.prefix() || ownerMethod == null ? null : false;
    }

    private static MatcherFacts singleMatcher(MatcherFacts matcher) {
        while (matcher != null
                && matcher.children().size() == 1
                && ("and".equals(matcher.kind()) || "or".equals(matcher.kind()))) {
            matcher = matcher.children().get(0);
        }
        return matcher;
    }

    private record PathRegion(String path, boolean prefix) {
        static PathRegion of(MatcherFacts matcher) {
            if (matcher == null) return null;
            if (("or".equals(matcher.kind()) || "and".equals(matcher.kind()))
                    && matcher.children().size() == 1) {
                return of(matcher.children().get(0));
            }
            if (matcher.unconditional()) return new PathRegion("", true);
            if (!"path".equals(matcher.kind()) || !matcher.complete()) return null;
            String path = matcher.path();
            return path.endsWith("/**")
                    ? new PathRegion(path.substring(0, path.length() - 3), true)
                    : new PathRegion(path, false);
        }

        boolean covers(PathRegion other) {
            return prefix
                    ? path.isEmpty()
                            || path.equals(other.path())
                            || other.path().startsWith(path + "/")
                    : !other.prefix() && path.equals(other.path());
        }

        PathRegion intersect(PathRegion other) {
            if (covers(other)) return other;
            if (other.covers(this)) return this;
            return null;
        }
    }

    private static boolean boundedCorsValues(List<String> values) {
        return values == null
                || values.size() <= 512 && values.stream().allMatch(value -> value != null && value.length() <= 4096);
    }

    // ── Aggregation ──────────────────────────────────────────────────────────────

    private List<SecuritySeverityCountDto> severityCounts(List<SecurityRuleResultDto> results) {
        Map<String, Integer> counts = SeverityOrder.occurrenceCounts(
                SEVERITIES,
                results,
                SecurityScanner::isViolation,
                SecurityRuleResultDto::severity,
                SecurityRuleResultDto::violationCount);
        return counts.entrySet().stream()
                .map(entry -> new SecuritySeverityCountDto(entry.getKey(), entry.getValue()))
                .toList();
    }

    private List<SecurityRuleResultDto> violationResults(List<SecurityRuleResultDto> results) {
        return results.stream()
                .filter(SecurityScanner::isViolation)
                .sorted(IMPORTANCE_ORDER)
                .toList();
    }

    private static int severityRank(String severity) {
        int index = SEVERITIES.indexOf(severity);
        return index >= 0 ? index : SEVERITIES.size();
    }

    private static boolean isViolation(SecurityRuleResultDto result) {
        return SecurityRuleSupport.VIOLATION.equals(result.status());
    }

    private record SecurityDiscovery(SecurityContext context, List<String> errors) {

        SecurityDiscovery {
            if (errors.size() > 20) {
                List<String> bounded = new ArrayList<>(errors.subList(0, 20));
                bounded.add("Additional incomplete observations omitted.");
                errors = List.copyOf(bounded);
            } else errors = List.copyOf(errors);
        }

        static SecurityDiscovery empty(String reason) {
            return new SecurityDiscovery(null, List.of(reason == null ? "Unavailable." : reason));
        }
    }
}
