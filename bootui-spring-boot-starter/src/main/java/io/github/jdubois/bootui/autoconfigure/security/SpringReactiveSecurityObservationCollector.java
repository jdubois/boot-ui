package io.github.jdubois.bootui.autoconfigure.security;

import io.github.jdubois.bootui.autoconfigure.config.BootUiContributedProperties;
import io.github.jdubois.bootui.engine.reactivesecurity.CorsConfigObservation;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityEnvironmentSnapshot;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityObservation;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityObservation.PasswordEncoderObservation;
import io.github.jdubois.bootui.engine.reactivesecurity.WebFilterChainObservation;
import io.github.jdubois.bootui.engine.reactivesecurity.WebFilterChainObservation.CspObservation;
import io.github.jdubois.bootui.engine.security.CspPolicy;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.aot.BeanInstanceSupplier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.FactoryBeanRegistrySupport;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authorization.ReactiveAuthorizationManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.server.MatcherSecurityWebFilterChain;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.csrf.CsrfWebFilter;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.server.WebFilter;
import org.springframework.web.util.pattern.PathPattern;

/**
 * Passive, bounded inspection of already-instantiated reactive security chains. Custom matchers,
 * converters, writers, CORS sources, bean factories and reactive publishers are never executed.
 * Unsupported metadata remains incomplete rather than proving a missing security control.
 */
public final class SpringReactiveSecurityObservationCollector {

    private static final String BOOT_UI_CHAIN_BEAN_NAME = "bootUiReactiveSecurityWebFilterChain";
    private static final String SECURITY = "org.springframework.security.web.server.";
    private static final String HEADERS = SECURITY + "header.";
    private static final String MATCHERS = SECURITY + "util.matcher.";
    private static final String CORS = "org.springframework.web.cors.reactive.";
    private static final String OAUTH = "org.springframework.security.oauth2.";
    private static final String OIDC_LOGIN_FILTER =
            "org.springframework.security.config.web.server.ServerHttpSecurity$OAuth2LoginSpec$OidcSessionRegistryAuthenticationWebFilter";
    private static final int MAX_CHAINS = 128;
    private static final int MAX_ITEMS = 256;
    private static final int MAX_PROPERTIES = 4096;
    private static final int MAX_TEXT = 4096;
    private static final int MAX_DEPTH = 8;
    private static final Pattern SECRET_KEY = Pattern.compile(
            "(?i)(?:^|.*[.\\[\\]-])(?:password|passwd|secret|secret-key|token|api-key|apikey|client-secret|private-key)$");
    private static final Pattern NON_SECRET_VALUE_KEY_SUFFIX = Pattern.compile(
            "(?i).*[.-](?:expiration|expiry|expires|ttl|timeout|duration|validity|max-age|maxage|refresh-interval)$");
    private static final Pattern NUMERIC_LITERAL = Pattern.compile("[-+]?\\d+(?:\\.\\d+)?");
    private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z0-9_.\\[\\]-]{1,200}");
    private static final List<String> FILTER_TYPES = List.of(
            SECURITY + "authorization.AuthorizationWebFilter",
            SECURITY + "csrf.CsrfWebFilter",
            HEADERS + "ContentSecurityPolicyNonceGeneratingWebFilter",
            HEADERS + "HttpHeaderWriterWebFilter",
            SECURITY + "transport.HttpsRedirectWebFilter",
            SECURITY + "authentication.AuthenticationWebFilter",
            SECURITY + "authentication.AnonymousAuthenticationWebFilter",
            SECURITY + "authentication.logout.LogoutWebFilter",
            SECURITY + "context.SecurityContextServerWebExchangeWebFilter",
            OAUTH + "client.web.server.authentication.OAuth2LoginAuthenticationWebFilter",
            OIDC_LOGIN_FILTER,
            OAUTH + "client.web.server.OAuth2AuthorizationCodeGrantWebFilter");

    private final ObjectProvider<ListableBeanFactory> beanFactories;
    private final Environment environment;

    public SpringReactiveSecurityObservationCollector(
            ObjectProvider<SecurityWebFilterChain> filterChainProvider,
            ObjectProvider<ListableBeanFactory> beanFactories,
            Environment environment) {
        // The provider's orderedStream creates lazy/factory beans. Discover singleton metadata instead.
        this.beanFactories = beanFactories;
        this.environment = environment;
    }

    public ReactiveSecurityObservation collect() {
        List<String> messages = new ArrayList<>();
        ListableBeanFactory factory = beanFactories.getIfAvailable();
        if (factory instanceof ConfigurableApplicationContext context) {
            factory = context.getBeanFactory();
        }
        List<ChainBean> beans = applicationOwnedChains(factory, messages);
        List<WebFilterChainObservation> chains = new ArrayList<>();
        List<CorsConfigObservation> cors = new ArrayList<>();
        CorsState corsState = new CorsState();
        AuthState authState = new AuthState();
        for (int i = 0; i < beans.size(); i++) {
            ChainBean bean = beans.get(i);
            try {
                chains.add(observeChain(i, bean.chain(), bean.orderKnown(), cors, corsState, authState, messages));
            } catch (RuntimeException | LinkageError ex) {
                messages.add("Chain " + i + ": metadata inspection failed ("
                        + ex.getClass().getName() + ").");
                chains.add(new WebFilterChainObservation(
                        i,
                        "(failed chain)",
                        List.of(),
                        null,
                        false,
                        List.of(),
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        null,
                        List.of(),
                        false,
                        ex.getClass().getName(),
                        true,
                        null,
                        null,
                        false));
                corsState.complete = false;
            }
        }
        discoverGlobalCors(factory, cors, corsState, messages);
        MethodSecurityState methodState = discoverMethodSecurity(factory, messages);
        boolean generatedUserDetailsServicePresent =
                discoverGeneratedReactiveUserDetailsServicePresent(factory, authState.visitedUserDetailsServices);
        ReactiveSecurityEnvironmentSnapshot snapshot =
                new EnvironmentObservation(environment).environmentSnapshot(messages);
        return new ReactiveSecurityObservation(
                chains,
                cors,
                corsState.present,
                authState.reactiveJwtDecoderTypes,
                List.of(),
                List.of(),
                snapshot,
                messages,
                corsState.complete,
                authState.passwordEncoders,
                authState.passwordEncodersObserved,
                methodState.enabledFamilies,
                methodState.usedFamilies,
                methodState.complete,
                generatedUserDetailsServicePresent);
    }

    /** Inspect supported chain metadata without invoking matchers or authorization callbacks. */
    public Map<
                    io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation,
                    io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication>
            exposureAuthentication(List<io.github.jdubois.bootui.core.dto.MappingDto> routes) {
        ListableBeanFactory factory = beanFactories.getIfAvailable();
        if (factory instanceof ConfigurableApplicationContext context) {
            factory = context.getBeanFactory();
        }
        String basePath = SecurityEnvironmentSnapshot.capture(environment).getProperty("spring.webflux.base-path");
        if (basePath != null && !basePath.isBlank() && !"/".equals(basePath)) return Map.of();
        List<String> messages = new ArrayList<>();
        return SpringReactiveApiExposureObserver.observe(
                applicationOwnedChains(factory, messages, true), discoverMethodSecurity(factory, messages), routes);
    }

    record ChainBean(SecurityWebFilterChain chain, int order, boolean orderKnown) {}

    private record BeanCandidate(String name, Object instance) {}

    private record BeanInventory(List<BeanCandidate> candidates, boolean complete) {}

    private static BeanInventory beanInventory(ListableBeanFactory factory, Class<?> expectedType) {
        if (!(factory instanceof SingletonBeanRegistry singletons)) {
            return new BeanInventory(List.of(), false);
        }
        Set<String> names = new LinkedHashSet<>();
        boolean complete = true;
        String[] definitions = factory instanceof ConfigurableListableBeanFactory configurable
                ? configurable.getBeanDefinitionNames()
                : new String[0];
        for (String[] inventory : List.of(definitions, singletons.getSingletonNames())) {
            for (int index = 0; index < inventory.length && index < MAX_PROPERTIES; index++) {
                if (names.size() >= MAX_PROPERTIES && !names.contains(inventory[index])) {
                    complete = false;
                    break;
                }
                names.add(inventory[index]);
            }
            complete &= inventory.length <= MAX_PROPERTIES;
        }
        List<BeanCandidate> candidates = new ArrayList<>();
        for (String name : names) {
            Object instance = singletons.containsSingleton(name) ? singletons.getSingleton(name) : null;
            BeanDefinition definition = factory instanceof ConfigurableListableBeanFactory configurable
                            && configurable.containsBeanDefinition(name)
                    ? configurable.getBeanDefinition(name)
                    : null;
            if (definition != null && definition.isAbstract()) {
                continue;
            }
            Object cachedProduct = instance instanceof FactoryBean<?> ? cachedFactoryProduct(singletons, name) : null;
            if (cachedProduct != null) {
                if (expectedType.isInstance(cachedProduct)) {
                    candidates.add(new BeanCandidate(name, cachedProduct));
                }
                continue;
            }
            if (instance != null && !(instance instanceof FactoryBean<?>)) {
                if (expectedType.isInstance(instance)) {
                    candidates.add(new BeanCandidate(name, instance));
                }
                continue;
            }
            ResolvableType type = instance instanceof FactoryBean<?>
                    ? ResolvableType.forClass(instance.getClass())
                    : declaredType(definition);
            Class<?> resolved = type.resolve();
            if (resolved != null && FactoryBean.class.isAssignableFrom(resolved)) {
                Object productType =
                        definition == null ? null : definition.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE);
                type = productType instanceof Class<?> product
                        ? ResolvableType.forClass(product)
                        : productType instanceof ResolvableType product
                                ? product
                                : type.as(FactoryBean.class).getGeneric(0);
                resolved = type.resolve();
            }
            if (resolved == null || resolved == Object.class) {
                complete = false;
            } else if (expectedType.isAssignableFrom(resolved)) {
                // A matching uncached product remains unavailable; never invoke the application FactoryBean.
                candidates.add(new BeanCandidate(name, null));
            }
        }
        return new BeanInventory(List.copyOf(candidates), complete);
    }

    private static ResolvableType declaredType(BeanDefinition definition) {
        if (definition == null) {
            return ResolvableType.NONE;
        }
        ResolvableType type = definition.getResolvableType();
        if (type.resolve() != null) {
            return type;
        }
        String className =
                definition instanceof AnnotatedBeanDefinition annotated && annotated.getFactoryMethodMetadata() != null
                        ? annotated.getFactoryMethodMetadata().getReturnTypeName()
                        : definition.getBeanClassName();
        if (className == null) {
            return ResolvableType.NONE;
        }
        try {
            return ResolvableType.forClass(
                    Class.forName(className, false, SpringReactiveSecurityObservationCollector.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError ex) {
            return ResolvableType.NONE;
        }
    }

    private List<ChainBean> applicationOwnedChains(ListableBeanFactory factory, List<String> messages) {
        return applicationOwnedChains(factory, messages, false);
    }

    private List<ChainBean> applicationOwnedChains(
            ListableBeanFactory factory, List<String> messages, boolean includeBootUiChain) {
        if (!(factory instanceof SingletonBeanRegistry)) {
            messages.add("Already-instantiated chain inventory is unavailable; bean providers were not invoked.");
            return List.of();
        }
        List<ChainBean> result = new ArrayList<>();
        BeanInventory inventory = beanInventory(factory, SecurityWebFilterChain.class);
        for (int i = 0; i < inventory.candidates().size() && i < MAX_CHAINS; i++) {
            BeanCandidate candidate = inventory.candidates().get(i);
            String name = candidate.name();
            if (!includeBootUiChain && BOOT_UI_CHAIN_BEAN_NAME.equals(name)) {
                continue;
            }
            Object singleton = candidate.instance();
            Integer order = declaredOrder(factory, name, singleton);
            if (singleton instanceof SecurityWebFilterChain chain) {
                result.add(new ChainBean(chain, order == null ? Integer.MAX_VALUE : order, order != null));
            } else {
                // Keep the unknown chain in its declared position, without invoking a lazy or FactoryBean.
                result.add(new ChainBean(null, order == null ? Integer.MAX_VALUE : order, order != null));
                messages.add("A chain definition is not an instantiated singleton; it was not initialized.");
            }
        }
        if (inventory.candidates().size() > MAX_CHAINS) {
            messages.add("Chain inventory limit reached; remaining chain order is unknown.");
            result.replaceAll(bean -> new ChainBean(bean.chain(), bean.order(), false));
        }
        if (!inventory.complete()) {
            ChainBean unknown = new ChainBean(null, Integer.MAX_VALUE, false);
            if (result.size() == MAX_CHAINS) {
                result.set(MAX_CHAINS - 1, unknown);
            } else {
                result.add(unknown);
            }
            messages.add("Bean type inventory is incomplete; FactoryBean product callbacks were not invoked.");
        }
        result.sort(Comparator.comparingInt(ChainBean::order));
        if (result.stream().anyMatch(bean -> !bean.orderKnown())) {
            result.replaceAll(bean -> new ChainBean(bean.chain(), bean.order(), false));
            messages.add("Custom chain ordering is unsupported; catch-all ordering is inconclusive.");
        }
        return result;
    }

    private static Integer declaredOrder(ListableBeanFactory factory, String name, Object singleton) {
        if (singleton instanceof org.springframework.core.Ordered) {
            return null;
        }
        if (factory instanceof ConfigurableListableBeanFactory configurable
                && configurable.containsBeanDefinition(name)) {
            BeanDefinition definition = configurable.getBeanDefinition(name);
            if (definition instanceof AnnotatedBeanDefinition annotated
                    && annotated.getFactoryMethodMetadata() != null) {
                Map<String, Object> values =
                        annotated.getFactoryMethodMetadata().getAnnotationAttributes(Order.class.getName());
                if (values != null && values.get("value") instanceof Integer order) {
                    return order;
                }
            }
            if (definition instanceof RootBeanDefinition root && root.getResolvedFactoryMethod() != null) {
                Order order = root.getResolvedFactoryMethod().getAnnotation(Order.class);
                if (order != null) {
                    return order.value();
                }
            }
        }
        if (singleton != null) {
            Order annotation = singleton.getClass().getAnnotation(Order.class);
            if (annotation != null) {
                return annotation.value();
            }
        }
        return Integer.MAX_VALUE;
    }

    private static WebFilterChainObservation unknownChain(int index) {
        return new WebFilterChainObservation(
                index,
                "(unobserved chain)",
                List.of(),
                null,
                false,
                List.of(),
                null,
                null,
                null,
                null,
                false,
                false,
                false,
                false,
                null,
                List.of(),
                false);
    }

    private static WebFilterChainObservation observeChain(
            int index,
            SecurityWebFilterChain chain,
            boolean orderKnown,
            List<CorsConfigObservation> cors,
            CorsState corsState,
            AuthState authState,
            List<String> messages) {
        if (chain == null || chain.getClass() != MatcherSecurityWebFilterChain.class) {
            messages.add(
                    "Chain " + index + ": custom/uninstantiated chain is unsupported; its publisher was not invoked.");
            corsState.complete = false;
            return unknownChain(index);
        }
        Object matcher = readField(chain, "matcher");
        Boolean unconditional = orderKnown ? unconditionalMatcher(matcher) : null;
        Object rawFilters = readField(chain, "filters");
        if (!(rawFilters instanceof List<?> filters)) {
            messages.add("Chain " + index + ": filter metadata is unavailable.");
            return unknownChain(index);
        }
        boolean filtersComplete = filters.size() <= MAX_ITEMS;
        List<String> names = new ArrayList<>();
        List<Object> headerFilters = new ArrayList<>();
        List<Object> authorizationFilters = new ArrayList<>();
        boolean basic = false;
        boolean form = false;
        boolean bearer = false;
        boolean authComplete = true;
        boolean csrfMatcherObserved = true;
        boolean redirect = false;
        boolean expandsNonceTemplate = false;
        for (int i = 0; i < filters.size() && i < MAX_ITEMS; i++) {
            Object filter = filters.get(i);
            if (!(filter instanceof WebFilter)) {
                filtersComplete = false;
                continue;
            }
            String recognized = FILTER_TYPES.stream()
                    .filter(type -> exact(filter, type))
                    .findFirst()
                    .orElse(null);
            if (recognized == null && FILTER_TYPES.stream().anyMatch(type -> hasSuperclass(filter, type))) {
                filtersComplete = false;
            }
            names.add(
                    recognized == null
                            ? "custom:" + filter.getClass().getName()
                            : filter.getClass().getSimpleName());
            expandsNonceTemplate |= exact(filter, HEADERS + "ContentSecurityPolicyNonceGeneratingWebFilter");
            if (exact(filter, HEADERS + "HttpHeaderWriterWebFilter")) {
                headerFilters.add(filter);
            }
            if (exact(filter, SECURITY + "authorization.AuthorizationWebFilter")) {
                authorizationFilters.add(filter);
            }
            if (exact(filter, SECURITY + "csrf.CsrfWebFilter")) {
                // Only the held native default proves the supported unsafe-method scope; never match a request.
                csrfMatcherObserved &= filter.getClass() == CsrfWebFilter.class
                        && readField(filter, "requireCsrfProtectionMatcher") == CsrfWebFilter.DEFAULT_CSRF_MATCHER;
            }
            if (exact(filter, SECURITY + "authentication.AuthenticationWebFilter")) {
                Object converter = readField(filter, "authenticationConverter");
                boolean isBasic = exact(converter, SECURITY + "authentication.ServerHttpBasicAuthenticationConverter");
                // One-time-token login is an interactive browser login with the same session and CSRF exposure.
                boolean isForm = exact(converter, SECURITY + "authentication.ServerFormLoginAuthenticationConverter")
                        || exact(converter, SECURITY + "authentication.ott.ServerOneTimeTokenAuthenticationConverter");
                boolean isBearer = exact(
                        converter,
                        OAUTH + "server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter");
                basic |= isBasic;
                form |= isForm;
                bearer |= isBearer;
                authComplete &= isBasic || isForm || isBearer;
                inspectAuthenticationWebFilterManager(filter, isBasic || isForm, isBearer, authState);
            } else if (hasSuperclass(filter, SECURITY + "authentication.AuthenticationWebFilter")
                    && !exact(filter, OAUTH + "client.web.server.authentication.OAuth2LoginAuthenticationWebFilter")
                    && !exact(filter, OIDC_LOGIN_FILTER)) {
                authComplete = false;
            }
            if (exact(filter, SECURITY + "transport.HttpsRedirectWebFilter")) {
                redirect |= Boolean.TRUE.equals(unconditionalMatcher(readField(filter, "requiresHttpsRedirectMatcher")))
                        && exact(readField(filter, "portMapper"), "org.springframework.security.web.PortMapperImpl")
                        && exact(readField(filter, "redirectStrategy"), SECURITY + "DefaultServerRedirectStrategy");
            }
            if (hasSuperclass(filter, CORS + "CorsWebFilter")) {
                discoverCors(filter, cors, corsState, messages);
            }
        }
        if (!filtersComplete) {
            messages.add(
                    "Chain " + index + ": filter inventory limit or unsupported entry; missing controls are unknown.");
            corsState.complete = false;
        }
        if (!authComplete) {
            messages.add("Chain " + index + ": custom authentication converter/filter metadata is unsupported.");
        }
        HeaderInfo headers = headerInfo(headerFilters, index, messages, expandsNonceTemplate);
        CspObservation legacy = headers.policies.size() == 1 ? headers.policies.get(0) : null;
        AuthorizationShadowInfo shadow = !filtersComplete || authorizationFilters.isEmpty()
                ? AuthorizationShadowInfo.NONE
                : authorizationFilters.size() == 1
                        ? inspectAuthorizationShadow(authorizationFilters.get(0), filters)
                        : AuthorizationShadowInfo.UNKNOWN;
        return new WebFilterChainObservation(
                index,
                describeMatcher(matcher),
                names,
                filtersComplete ? !names.contains("AuthorizationWebFilter") : null,
                bearer,
                headers.names,
                headers.hstsMaxAge,
                headers.hstsSubdomains,
                legacy == null ? null : legacy.policy(),
                legacy == null ? null : legacy.reportOnly(),
                filtersComplete && headers.complete,
                form,
                basic,
                filtersComplete && authComplete,
                unconditional,
                headers.policies,
                redirect,
                null,
                filtersComplete && csrfMatcherObserved,
                shadow.shadowed(),
                shadow.decision(),
                shadow.permissive());
    }

    private record AuthorizationShadowInfo(Boolean shadowed, String decision, boolean permissive) {
        static final AuthorizationShadowInfo NONE = new AuthorizationShadowInfo(null, null, false);
        static final AuthorizationShadowInfo UNKNOWN = new AuthorizationShadowInfo(null, null, false);
        static final AuthorizationShadowInfo NOT_SHADOWED = new AuthorizationShadowInfo(Boolean.FALSE, null, false);
    }

    private enum ReactiveGrantState {
        PERMIT_ALL,
        RESTRICTED_NON_ANONYMOUS,
        DENY_ALL,
        UNKNOWN
    }

    private static AuthorizationShadowInfo inspectAuthorizationShadow(
            Object authorizationWebFilter, List<?> chainFilters) {
        Object manager = unwrapMethodAuthorizationManager(readField(authorizationWebFilter, "authorizationManager"));
        if (manager == null) {
            return AuthorizationShadowInfo.UNKNOWN;
        }
        ReactiveGrantState direct = reactiveGrantState(manager, defaultReactiveAnonymousAuthorities(chainFilters));
        if (direct != ReactiveGrantState.UNKNOWN) {
            return AuthorizationShadowInfo.NOT_SHADOWED;
        }
        if (!exact(manager, SECURITY + "authorization.DelegatingReactiveAuthorizationManager")) {
            return AuthorizationShadowInfo.UNKNOWN;
        }
        Object rawMappings = readField(manager, "mappings");
        if (!(rawMappings instanceof List<?> mappings) || mappings.size() > MAX_ITEMS) {
            return AuthorizationShadowInfo.UNKNOWN;
        }
        if (mappings.isEmpty()) {
            return AuthorizationShadowInfo.NOT_SHADOWED;
        }
        boolean defaultAnonymous = defaultReactiveAnonymousAuthorities(chainFilters);
        List<Boolean> unconditionalFlags = new ArrayList<>(mappings.size());
        List<ReactiveGrantState> grants = new ArrayList<>(mappings.size());
        for (Object item : mappings) {
            if (!exact(item, MATCHERS + "ServerWebExchangeMatcherEntry")) {
                return AuthorizationShadowInfo.UNKNOWN;
            }
            Object entryMatcher = readField(item, "matcher");
            unconditionalFlags.add(reactiveEntryMatcherUnconditional(entryMatcher, 0));
            grants.add(reactiveGrantState(readField(item, "entry"), defaultAnonymous));
        }
        if (mappings.size() < 2) {
            return unconditionalFlags.get(0) == null
                    ? AuthorizationShadowInfo.UNKNOWN
                    : AuthorizationShadowInfo.NOT_SHADOWED;
        }
        boolean anyUnknown = false;
        for (int i = 0; i < mappings.size() - 1; i++) {
            Boolean uncond = unconditionalFlags.get(i);
            if (uncond == null) {
                anyUnknown = true;
                continue;
            }
            if (uncond) {
                ReactiveGrantState state = grants.get(i);
                String decision =
                        switch (state) {
                            case PERMIT_ALL -> "an unconditional grant";
                            case DENY_ALL -> "an unconditional denial";
                            case RESTRICTED_NON_ANONYMOUS -> "an authenticated or authority restriction";
                            case UNKNOWN -> "an unknown decision";
                        };
                boolean permissive = state == ReactiveGrantState.PERMIT_ALL
                        && grants.subList(i + 1, grants.size()).stream()
                                .anyMatch(later -> later == ReactiveGrantState.DENY_ALL
                                        || later == ReactiveGrantState.RESTRICTED_NON_ANONYMOUS);
                return new AuthorizationShadowInfo(Boolean.TRUE, decision, permissive);
            }
        }
        if (anyUnknown || unconditionalFlags.get(mappings.size() - 1) == null) {
            return AuthorizationShadowInfo.UNKNOWN;
        }
        return AuthorizationShadowInfo.NOT_SHADOWED;
    }

    private static Boolean reactiveEntryMatcherUnconditional(Object matcher, int depth) {
        if (matcher == null || depth > MAX_DEPTH) {
            return null;
        }
        if (matcher.getClass() == ServerWebExchangeMatchers.anyExchange().getClass()) {
            return true;
        }
        if (exact(matcher, MATCHERS + "PathPatternParserServerWebExchangeMatcher")
                && readField(matcher, "pattern") instanceof PathPattern pattern
                && pattern.getClass() == PathPattern.class
                && Boolean.TRUE.equals(readField(pattern, "caseSensitive"))
                && readField(pattern, "pathOptions") == org.springframework.http.server.PathContainer.Options.HTTP_PATH
                && pattern.getPatternString().length() <= MAX_TEXT) {
            return readField(matcher, "method") == null && "/**".equals(pattern.getPatternString());
        }
        if (exact(matcher, MATCHERS + "OrServerWebExchangeMatcher")) {
            if (!(readField(matcher, "matchers") instanceof List<?> children)
                    || children.isEmpty()
                    || children.size() > MAX_ITEMS) {
                return null;
            }
            boolean anyUnconditional = false;
            for (Object child : children) {
                Boolean childResult = reactiveEntryMatcherUnconditional(child, depth + 1);
                if (childResult == null) {
                    return null;
                }
                anyUnconditional |= childResult;
            }
            return anyUnconditional;
        }
        if (exact(matcher, MATCHERS + "AndServerWebExchangeMatcher")) {
            if (!(readField(matcher, "matchers") instanceof List<?> children)
                    || children.isEmpty()
                    || children.size() > MAX_ITEMS) {
                return null;
            }
            boolean allUnconditional = true;
            for (Object child : children) {
                Boolean childResult = reactiveEntryMatcherUnconditional(child, depth + 1);
                if (childResult == null) {
                    return null;
                }
                allUnconditional &= childResult;
            }
            return allUnconditional;
        }
        if (exact(matcher, MATCHERS + "NegatedServerWebExchangeMatcher")) {
            Boolean childResult = reactiveEntryMatcherUnconditional(readField(matcher, "matcher"), depth + 1);
            return childResult == null ? null : false;
        }
        return null;
    }

    private static boolean defaultReactiveAnonymousAuthorities(List<?> filters) {
        for (Object filter : filters) {
            if (!exact(filter, SECURITY + "authentication.AnonymousAuthenticationWebFilter")) {
                continue;
            }
            if (!(readField(filter, "authorities") instanceof List<?> authorities)
                    || authorities.isEmpty()
                    || authorities.size() > 16) {
                return false;
            }
            for (Object authority : authorities) {
                if (!exact(authority, "org.springframework.security.core.authority.SimpleGrantedAuthority")
                        || !"ROLE_ANONYMOUS".equals(readField(authority, "role"))) {
                    return false;
                }
            }
        }
        return true;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ReactiveGrantState reactiveGrantState(Object manager, boolean defaultAnonymous) {
        Object unwrapped = unwrapMethodAuthorizationManager(manager);
        if (unwrapped == null) {
            return ReactiveGrantState.UNKNOWN;
        }
        if (unwrapped.getClass().isSynthetic()
                && unwrapped
                        .getClass()
                        .getName()
                        .startsWith(
                                "org.springframework.security.config.web.server.ServerHttpSecurity$AuthorizeExchangeSpec$Access$$")
                && unwrapped.getClass().getDeclaredFields().length == 0
                && unwrapped instanceof ReactiveAuthorizationManager reactiveManager) {
            try {
                Object mono = reactiveManager.authorize(null, null);
                if (exact(mono, "reactor.core.publisher.MonoJust")) {
                    Object value = readField(mono, "value");
                    if (exact(value, "org.springframework.security.authorization.AuthorizationDecision")
                            && readField(value, "granted") instanceof Boolean granted) {
                        return granted ? ReactiveGrantState.PERMIT_ALL : ReactiveGrantState.DENY_ALL;
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                return ReactiveGrantState.UNKNOWN;
            }
            return ReactiveGrantState.UNKNOWN;
        }
        if (exact(unwrapped, "org.springframework.security.authorization.SingleResultAuthorizationManager")) {
            Object result = readField(unwrapped, "result");
            if (exact(result, "org.springframework.security.authorization.AuthorizationDecision")
                    && readField(result, "granted") instanceof Boolean granted) {
                return granted ? ReactiveGrantState.PERMIT_ALL : ReactiveGrantState.DENY_ALL;
            }
            return ReactiveGrantState.UNKNOWN;
        }
        if (exact(unwrapped, "org.springframework.security.authorization.AuthenticatedReactiveAuthorizationManager")) {
            Object trustResolver = readField(unwrapped, "authTrustResolver");
            if (exact(trustResolver, "org.springframework.security.authentication.AuthenticationTrustResolverImpl")
                    && readField(trustResolver, "anonymousClass") instanceof Class<?> anonymousClass
                    && "org.springframework.security.authentication.AnonymousAuthenticationToken"
                            .equals(anonymousClass.getName())
                    && readField(trustResolver, "rememberMeClass") instanceof Class<?> rememberMeClass
                    && "org.springframework.security.authentication.RememberMeAuthenticationToken"
                            .equals(rememberMeClass.getName())) {
                return ReactiveGrantState.RESTRICTED_NON_ANONYMOUS;
            }
            return ReactiveGrantState.UNKNOWN;
        }
        if (exact(unwrapped, "org.springframework.security.authorization.AuthorityReactiveAuthorizationManager")) {
            if (defaultAnonymous
                    && readField(unwrapped, "authorities") instanceof List<?> authorities
                    && !authorities.isEmpty()
                    && authorities.size() <= MAX_ITEMS
                    && authorities.stream()
                            .allMatch(authority -> exact(
                                            authority,
                                            "org.springframework.security.core.authority.SimpleGrantedAuthority")
                                    && readField(authority, "role") instanceof String role
                                    && !role.isBlank()
                                    && !"ROLE_ANONYMOUS".equalsIgnoreCase(role.trim()))) {
                return ReactiveGrantState.RESTRICTED_NON_ANONYMOUS;
            }
            return ReactiveGrantState.UNKNOWN;
        }
        if (exact(unwrapped, "org.springframework.security.authorization.AllAuthoritiesReactiveAuthorizationManager")) {
            if (defaultAnonymous
                    && exact(
                            readField(unwrapped, "roleHierarchy"),
                            "org.springframework.security.access.hierarchicalroles.NullRoleHierarchy")
                    && readField(unwrapped, "requiredAuthorities") instanceof List<?> authorities
                    && !authorities.isEmpty()
                    && authorities.size() <= MAX_ITEMS
                    && authorities.stream()
                            .allMatch(authority -> authority instanceof String role
                                    && !role.isBlank()
                                    && !"ROLE_ANONYMOUS".equalsIgnoreCase(role.trim()))) {
                return ReactiveGrantState.RESTRICTED_NON_ANONYMOUS;
            }
            return ReactiveGrantState.UNKNOWN;
        }
        return ReactiveGrantState.UNKNOWN;
    }

    private static Boolean unconditionalMatcher(Object matcher) {
        if (matcher == null) {
            return null;
        }
        if (matcher.getClass() == ServerWebExchangeMatchers.anyExchange().getClass()) {
            return true;
        }
        if (exact(matcher, MATCHERS + "PathPatternParserServerWebExchangeMatcher")
                && readField(matcher, "pattern") instanceof PathPattern pattern) {
            return readField(matcher, "method") == null && "/**".equals(pattern.getPatternString());
        }
        // Custom/composite/negated matchers are not unconditional merely because their text contains /**.
        return null;
    }

    private static String describeMatcher(Object matcher) {
        if (matcher == null) {
            return "(unknown matcher)";
        }
        if (matcher.getClass() == ServerWebExchangeMatchers.anyExchange().getClass()) {
            return "any request";
        }
        if (exact(matcher, MATCHERS + "PathPatternParserServerWebExchangeMatcher")
                && readField(matcher, "pattern") instanceof PathPattern pattern) {
            Object method = readField(matcher, "method");
            String path = pattern.getPatternString();
            return (method instanceof org.springframework.http.HttpMethod http ? http.name() + " " : "")
                    + (path.length() <= MAX_TEXT ? path : "(path exceeds limit)");
        }
        return "(custom matcher: " + matcher.getClass().getName() + ")";
    }

    private static final class HeaderInfo {
        final List<String> names = new ArrayList<>();
        final List<CspObservation> policies = new ArrayList<>();
        final Map<String, Integer> occurrences = new LinkedHashMap<>();
        Long hstsMaxAge;
        Boolean hstsSubdomains;
        boolean complete = true;
        int count;
    }

    private static HeaderInfo headerInfo(
            List<Object> filters, int index, List<String> messages, boolean expandsNonceTemplate) {
        HeaderInfo info = new HeaderInfo();
        for (Object filter : filters) {
            inspectWriter(readField(filter, "writer"), 0, info, expandsNonceTemplate);
        }
        if (info.occurrences.values().stream().anyMatch(count -> count > 1)) {
            info.complete = false;
            // Multiple same-header writers are not a policy union and do not have scalar last-writer semantics.
            if (info.occurrences.getOrDefault("strict-transport-security", 0) > 1) {
                info.hstsMaxAge = null;
            }
        }
        if (!info.complete) {
            messages.add("Chain " + index
                    + ": header scope, policy composition, or writer inventory is unsupported/incomplete.");
        }
        return info;
    }

    private static void inspectWriter(Object writer, int depth, HeaderInfo info, boolean expandsNonceTemplate) {
        if (writer == null || depth >= MAX_DEPTH || ++info.count > MAX_ITEMS) {
            info.complete = false;
            return;
        }
        if (exact(writer, HEADERS + "CompositeServerHttpHeadersWriter")) {
            if (!(readField(writer, "writers") instanceof List<?> writers)) {
                info.complete = false;
                return;
            }
            for (int i = 0; i < writers.size() && i < MAX_ITEMS; i++) {
                inspectWriter(writers.get(i), depth + 1, info, expandsNonceTemplate);
            }
            info.complete &= writers.size() <= MAX_ITEMS;
            return;
        }
        String name = writer.getClass().getName();
        if (exact(writer, HEADERS + "StaticServerHttpHeadersWriter")) {
            inspectStaticHeaders(writer, info);
        } else if (exact(writer, HEADERS + "StrictTransportSecurityServerHttpHeadersWriter")) {
            info.names.add("StrictTransportSecurityServerHttpHeadersWriter");
            noteHeader(info, "strict-transport-security");
            info.hstsMaxAge = parseMaxAge(readField(writer, "maxAge"));
            Object subdomain = readField(writer, "subdomain");
            info.hstsSubdomains = subdomain instanceof String value ? value.contains("includeSubDomains") : null;
            info.complete &= info.hstsMaxAge != null;
        } else if (exact(writer, HEADERS + "ContentSecurityPolicyServerHttpHeadersWriter")) {
            Object policy = readField(writer, "policyDirectives");
            Object report = readField(writer, "reportOnly");
            // Spring installs this writer by default with no policy; it emits no CSP header.
            if (policy == null && report instanceof Boolean && observedNullField(writer, "policyDirectives")) {
                return;
            }
            info.names.add("ContentSecurityPolicyServerHttpHeadersWriter");
            if (policy instanceof String text && report instanceof Boolean reportOnly) {
                Object matcher = readField(writer, "exchangeMatcher");
                if (declaresField(writer, "exchangeMatcher") && !Boolean.TRUE.equals(unconditionalMatcher(matcher))) {
                    info.complete = false;
                    return;
                }
                if (expandsNonceTemplate) {
                    text = CspPolicy.expandVerifiedNonceTemplate(text);
                }
                info.policies.add(new CspObservation(text.length() <= MAX_TEXT ? text : null, reportOnly));
                noteHeader(info, reportOnly ? "content-security-policy-report-only" : "content-security-policy");
                info.complete &=
                        text.length() <= MAX_TEXT && CspPolicy.analyze(text).complete();
            } else {
                info.complete = false;
            }
        } else if (exact(writer, HEADERS + "XFrameOptionsServerHttpHeadersWriter")) {
            info.names.add("XFrameOptionsServerHttpHeadersWriter");
            noteHeader(info, "x-frame-options");
        } else if (exact(writer, HEADERS + "ContentTypeOptionsServerHttpHeadersWriter")) {
            info.names.add("ContentTypeOptionsServerHttpHeadersWriter");
            noteHeader(info, "x-content-type-options");
        } else if (Set.of(
                        HEADERS + "CacheControlServerHttpHeadersWriter",
                        HEADERS + "XXssProtectionServerHttpHeadersWriter",
                        HEADERS + "ReferrerPolicyServerHttpHeadersWriter",
                        HEADERS + "PermissionsPolicyServerHttpHeadersWriter",
                        HEADERS + "FeaturePolicyServerHttpHeadersWriter",
                        HEADERS + "CrossOriginEmbedderPolicyServerHttpHeadersWriter",
                        HEADERS + "CrossOriginOpenerPolicyServerHttpHeadersWriter",
                        HEADERS + "CrossOriginResourcePolicyServerHttpHeadersWriter")
                .contains(name)) {
            info.names.add(writer.getClass().getSimpleName());
        } else {
            info.names.add("custom:" + name);
            info.complete = false;
        }
    }

    private static void inspectStaticHeaders(Object writer, HeaderInfo info) {
        info.names.add("StaticServerHttpHeadersWriter");
        Object value = readField(writer, "headersToAdd");
        if (!(value instanceof HttpHeaders headers)
                || value.getClass() != HttpHeaders.class
                || headers.size() > MAX_ITEMS) {
            info.complete = false;
            return;
        }
        // StaticServerHttpHeadersWriter skips its entire map if any configured header already exists.
        // A multi-header map therefore has conditional scope that cannot prove individual presence.
        if (headers.size() != 1) {
            info.complete = false;
            return;
        }
        headers.forEach((name, values) -> {
            if (values.size() != 1 || values.get(0) == null || values.get(0).length() > MAX_TEXT) {
                info.complete = false;
                return;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            String text = values.get(0);
            noteHeader(info, lower);
            switch (lower) {
                case "content-security-policy", "content-security-policy-report-only" -> {
                    info.policies.add(new CspObservation(text, lower.endsWith("-report-only")));
                    info.complete &= CspPolicy.analyze(text).complete();
                }
                case "x-frame-options" -> {
                    if ("DENY".equalsIgnoreCase(text) || "SAMEORIGIN".equalsIgnoreCase(text)) {
                        info.names.add("XFrameOptionsServerHttpHeadersWriter");
                    }
                }
                case "x-content-type-options" -> {
                    if ("nosniff".equalsIgnoreCase(text)) {
                        info.names.add("ContentTypeOptionsServerHttpHeadersWriter");
                    }
                }
                case "strict-transport-security" -> {
                    info.names.add("StrictTransportSecurityServerHttpHeadersWriter");
                    String[] directives = text.split(";");
                    info.hstsMaxAge = parseMaxAge(directives[0].trim());
                    info.complete &= info.hstsMaxAge != null;
                }
                default -> {}
            }
        });
    }

    private static void noteHeader(HeaderInfo info, String name) {
        info.occurrences.merge(name, 1, Integer::sum);
    }

    private static Long parseMaxAge(Object raw) {
        if (!(raw instanceof String text) || !text.matches("(?i)max-age=[0-9]{1,18}")) {
            return null;
        }
        return Long.parseLong(text.substring(text.indexOf('=') + 1));
    }

    private static final class CorsState {
        boolean present;
        boolean complete = true;
        final Set<Object> observedFilters = Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static void discoverGlobalCors(
            ListableBeanFactory factory, List<CorsConfigObservation> result, CorsState state, List<String> messages) {
        BeanInventory inventory = beanInventory(factory, WebFilter.class);
        if (!inventory.complete()) {
            state.complete = false;
            messages.add("Global WebFilter type inventory is incomplete; FactoryBean callbacks were not invoked.");
        }
        for (int index = 0; index < inventory.candidates().size() && index < MAX_ITEMS; index++) {
            Object filter = inventory.candidates().get(index).instance();
            if (filter == null) {
                state.complete = false;
                messages.add("A WebFilter definition is not instantiated; CORS inventory may be incomplete.");
            } else if (hasSuperclass(filter, CORS + "CorsWebFilter")) {
                discoverCors(filter, result, state, messages);
            }
        }
        if (inventory.candidates().size() > MAX_ITEMS) {
            state.complete = false;
            messages.add("Global WebFilter inventory limit reached.");
        }
    }

    private static void discoverCors(
            Object filter, List<CorsConfigObservation> result, CorsState state, List<String> messages) {
        if (!state.observedFilters.add(filter)) {
            return;
        }
        state.present = true;
        Object source = readField(filter, "configSource");
        Object processor = readField(filter, "processor");
        if (!exact(filter, CORS + "CorsWebFilter")
                || !exact(source, CORS + "UrlBasedCorsConfigurationSource")
                || !exact(processor, CORS + "DefaultCorsProcessor")
                || !(readField(source, "corsConfigurations") instanceof Map<?, ?> configurations)) {
            state.complete = false;
            messages.add("Installed CORS filter/source/processor is unsupported; no application callback was invoked.");
            return;
        }
        int count = 0;
        for (Map.Entry<?, ?> entry : configurations.entrySet()) {
            if (++count > MAX_ITEMS || result.size() >= MAX_ITEMS) {
                state.complete = false;
                break;
            }
            if (!(entry.getKey() instanceof PathPattern path)
                    || !(entry.getValue() instanceof CorsConfiguration config)
                    || config.getClass() != CorsConfiguration.class
                    || path.getPatternString().length() > MAX_TEXT
                    || !bounded(config.getAllowedOrigins())
                    || !bounded(config.getAllowedOriginPatterns())
                    || !bounded(config.getAllowedMethods())
                    || !bounded(config.getAllowedHeaders())) {
                state.complete = false;
                continue;
            }
            result.add(new CorsConfigObservation(
                    path.getPatternString(),
                    config.getAllowedOrigins(),
                    config.getAllowedOriginPatterns(),
                    config.getAllowedMethods(),
                    config.getAllowedHeaders(),
                    config.getAllowCredentials()));
        }
        if (!state.complete) {
            messages.add("Installed CORS configuration inventory is incomplete or exceeds its bound.");
        }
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

    private static final class AuthState {
        final Set<Object> visitedUserDetailsManagers = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Object> visitedUserDetailsServices = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Object> visitedJwtDecoders = Collections.newSetFromMap(new IdentityHashMap<>());
        final List<PasswordEncoderObservation> passwordEncoders = new ArrayList<>();
        final List<String> reactiveJwtDecoderTypes = new ArrayList<>();
        boolean passwordEncodersObserved = true;
    }

    private static void inspectAuthenticationWebFilterManager(
            Object filter, boolean isBasicOrForm, boolean isBearer, AuthState state) {
        Object resolver = readField(filter, "authenticationManagerResolver");
        boolean recognized = false;
        if (resolver != null
                && resolver.getClass().isSynthetic()
                && resolver.getClass().getName().startsWith(SECURITY + "authentication.AuthenticationWebFilter$$Lambda")
                && resolver.getClass().getDeclaredFields().length == 1) {
            recognized = inspectReactiveAuthenticationManager(readField(resolver, "arg$1"), 0, state);
        }
        if (!recognized) {
            if (isBasicOrForm) {
                state.passwordEncodersObserved = false;
            }
            if (isBearer) {
                state.reactiveJwtDecoderTypes.add("Unknown");
            }
        }
    }

    private static boolean inspectReactiveAuthenticationManager(Object manager, int depth, AuthState state) {
        if (manager == null || depth >= MAX_DEPTH) {
            return false;
        }
        if (exact(manager, "org.springframework.security.authentication.ObservationReactiveAuthenticationManager")) {
            return inspectReactiveAuthenticationManager(readField(manager, "delegate"), depth + 1, state);
        }
        if (exact(manager, "org.springframework.security.authentication.DelegatingReactiveAuthenticationManager")) {
            Object delegates = readField(manager, "delegates");
            if (!(delegates instanceof List<?> list) || list.isEmpty() || list.size() > MAX_ITEMS) {
                return false;
            }
            boolean allRecognized = true;
            for (Object delegate : list) {
                allRecognized &= inspectReactiveAuthenticationManager(delegate, depth + 1, state);
            }
            return allRecognized;
        }
        if (exact(
                manager,
                "org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager")) {
            inspectUserDetailsAuthenticationManager(manager, state);
            return true;
        }
        if (hasSuperclass(
                manager,
                "org.springframework.security.authentication.AbstractUserDetailsReactiveAuthenticationManager")) {
            state.passwordEncoders.add(
                    new PasswordEncoderObservation("Unknown active reactive password encoder", null));
            state.passwordEncodersObserved = false;
            return false;
        }
        if (exact(manager, OAUTH + "server.resource.authentication.JwtReactiveAuthenticationManager")) {
            recordJwtDecoder(readField(manager, "jwtDecoder"), state);
            return true;
        }
        return exact(manager, OAUTH + "server.resource.authentication.OpaqueTokenReactiveAuthenticationManager");
    }

    private static void inspectUserDetailsAuthenticationManager(Object manager, AuthState state) {
        if (!state.visitedUserDetailsManagers.add(manager)) {
            return;
        }
        Object userDetailsService = readField(manager, "userDetailsService");
        if (userDetailsService != null) {
            state.visitedUserDetailsServices.add(userDetailsService);
        }
        Object encoder = readField(manager, "passwordEncoder");
        for (int depth = 0;
                depth < MAX_DEPTH
                        && exact(encoder, "org.springframework.security.crypto.password.DelegatingPasswordEncoder");
                depth++) {
            encoder = readField(encoder, "passwordEncoderForEncode");
        }
        if (encoder instanceof PasswordEncoder
                && KNOWN_ENCODERS.contains(encoder.getClass().getName())) {
            Integer strength = null;
            if (exact(encoder, "org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder")) {
                Object rawStrength = readField(encoder, "strength");
                strength = rawStrength instanceof Integer value ? value : null;
            }
            state.passwordEncoders.add(
                    new PasswordEncoderObservation(encoder.getClass().getName(), strength));
        } else {
            state.passwordEncoders.add(
                    new PasswordEncoderObservation("Unknown active reactive password encoder", null));
            state.passwordEncodersObserved = false;
        }
    }

    private static void recordJwtDecoder(Object decoder, AuthState state) {
        if (decoder == null) {
            state.reactiveJwtDecoderTypes.add("Unknown");
            return;
        }
        if (state.visitedJwtDecoders.add(decoder)) {
            state.reactiveJwtDecoderTypes.add(decoder.getClass().getName());
        }
    }

    private static boolean discoverGeneratedReactiveUserDetailsServicePresent(
            ListableBeanFactory beanFactory, Set<Object> activeServices) {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory configurable)) {
            return false;
        }
        String beanName = "reactiveUserDetailsService";
        String declaringClass =
                "org.springframework.boot.security.autoconfigure.ReactiveUserDetailsServiceAutoConfiguration";
        try {
            if (!configurable.containsSingleton(beanName) || !configurable.containsBeanDefinition(beanName)) {
                return false;
            }
            Object userService = configurable.getSingleton(beanName);
            if (userService == null || !activeServices.contains(userService)) {
                return false;
            }
            BeanDefinition definition = configurable.getBeanDefinition(beanName);
            if (definition instanceof AnnotatedBeanDefinition annotated
                    && annotated.getFactoryMethodMetadata() != null) {
                return declaringClass.equals(
                                annotated.getFactoryMethodMetadata().getDeclaringClassName())
                        && beanName.equals(annotated.getFactoryMethodMetadata().getMethodName());
            }
            String factoryName = definition.getFactoryBeanName();
            if (factoryName != null && beanName.equals(definition.getFactoryMethodName())) {
                if (declaringClass.equals(factoryName)) {
                    return true;
                }
                Object factoryInstance =
                        configurable.containsSingleton(factoryName) ? configurable.getSingleton(factoryName) : null;
                if (factoryInstance != null
                        && declaringClass.equals(factoryInstance.getClass().getName())) {
                    return true;
                }
                if (configurable.containsBeanDefinition(factoryName)
                        && declaringClass.equals(
                                configurable.getBeanDefinition(factoryName).getBeanClassName())) {
                    return true;
                }
            }
            if (definition instanceof RootBeanDefinition root
                    && root.getInstanceSupplier() instanceof BeanInstanceSupplier<?> supplier) {
                Method method = supplier.getFactoryMethod();
                return method != null
                        && declaringClass.equals(method.getDeclaringClass().getName())
                        && beanName.equals(method.getName());
            }
            return false;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    record MethodSecurityState(Set<String> enabledFamilies, Set<String> usedFamilies, boolean complete) {}

    private static MethodSecurityState discoverMethodSecurity(ListableBeanFactory factory, List<String> messages) {
        if (!(factory instanceof SingletonBeanRegistry singletons)) {
            return new MethodSecurityState(Set.of(), Set.of(), false);
        }
        Set<String> enabled = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
        boolean complete = true;
        Set<String> names = new LinkedHashSet<>();
        String[] definitions = factory instanceof ConfigurableListableBeanFactory configurable
                ? configurable.getBeanDefinitionNames()
                : new String[0];
        for (String[] inventory : List.of(definitions, singletons.getSingletonNames())) {
            for (int index = 0; index < inventory.length && index < MAX_PROPERTIES; index++) {
                if (names.size() >= MAX_PROPERTIES && !names.contains(inventory[index])) {
                    complete = false;
                    break;
                }
                names.add(inventory[index]);
            }
            complete &= inventory.length <= MAX_PROPERTIES;
        }
        for (String name : names) {
            BeanDefinition definition = factory instanceof ConfigurableListableBeanFactory configurable
                            && configurable.containsBeanDefinition(name)
                    ? configurable.getBeanDefinition(name)
                    : null;
            if (definition != null && definition.isAbstract()) {
                continue;
            }
            Object singleton = singletons.containsSingleton(name) ? singletons.getSingleton(name) : null;
            if (definition != null) {
                String factoryBeanName = definition.getFactoryBeanName();
                String className = definition.getBeanClassName();
                String configuration = factoryBeanName != null ? factoryBeanName : className;
                recordMethodSecurityConfiguration(configuration, enabled);
            }
            if (singleton != null) {
                recordMethodSecurityConfiguration(singleton.getClass().getName(), enabled);
            }
            Class<?> type = declaredType(definition).resolve();
            if (singleton instanceof FactoryBean<?> factoryBean) {
                type = factoryBean.getClass();
                complete &= collectMethodFamilies(type, used, new HashSet<>(), 0);
                Object product = cachedFactoryProduct(singletons, name);
                if (product == null) {
                    Class<?> productType = factoryProductType(definition, type);
                    complete &= productType != null && frameworkType(productType);
                    continue;
                }
                singleton = product;
                type = product.getClass();
            } else if (type != null && FactoryBean.class.isAssignableFrom(type)) {
                Class<?> productType = factoryProductType(definition, type);
                complete &= productType != null && frameworkType(productType);
                continue;
            } else if (type == null && singleton != null) {
                type = singleton.getClass();
            }
            if (type == null) {
                complete = false;
                continue;
            }
            if (hasEnableReactiveMethodSecurity(type, new HashSet<>(), 0)) {
                enabled.add("pre-post");
            }
            String typeName = type.getName();
            if (typeName.startsWith("org.springframework.")
                    || typeName.startsWith("java.")
                    || typeName.startsWith("jakarta.")
                    || typeName.startsWith("reactor.")) {
                continue;
            }
            complete &= collectMethodFamilies(type, used, new HashSet<>(), 0);
            if (singleton != null && singleton.getClass() != type) {
                complete &= collectMethodFamilies(singleton.getClass(), used, new HashSet<>(), 0);
            }
        }
        if (factory instanceof ConfigurableListableBeanFactory configurable
                && configurable.getParentBeanFactory() != null) {
            complete = false;
        }
        Class<?> advisorType = classForName("org.springframework.security.authorization.method.AuthorizationAdvisor");
        if (advisorType != null) {
            BeanInventory advisors = beanInventory(factory, advisorType);
            complete &= advisors.complete();
            complete &= advisors.candidates().size() <= MAX_ITEMS;
            for (int index = 0; index < advisors.candidates().size() && index < MAX_ITEMS; index++) {
                Object advisor = advisors.candidates().get(index).instance();
                if (advisor == null) {
                    complete = false;
                    continue;
                }
                String type = advisor.getClass().getName();
                if (type.equals(
                                "org.springframework.security.authorization.method.AuthorizationManagerBeforeReactiveMethodInterceptor")
                        || type.equals(
                                "org.springframework.security.authorization.method.AuthorizationManagerAfterReactiveMethodInterceptor")) {
                    Object manager = unwrapMethodAuthorizationManager(readField(advisor, "authorizationManager"));
                    if (manager == null) {
                        complete = false;
                        continue;
                    }
                    String managerName = manager.getClass().getName();
                    if (managerName.equals(
                                    "org.springframework.security.authorization.method.PreAuthorizeReactiveAuthorizationManager")
                            || managerName.equals(
                                    "org.springframework.security.authorization.method.PostAuthorizeReactiveAuthorizationManager")) {
                        enabled.add("pre-post");
                    } else {
                        complete = false;
                    }
                } else if (type.equals(
                                "org.springframework.security.authorization.method.PreFilterAuthorizationReactiveMethodInterceptor")
                        || type.equals(
                                "org.springframework.security.authorization.method.PostFilterAuthorizationReactiveMethodInterceptor")
                        || type.equals(
                                "org.springframework.security.access.prepost.PrePostAdviceReactiveMethodInterceptor")
                        || type.equals(
                                "org.springframework.security.access.intercept.aopalliance.MethodSecurityMetadataSourceAdvisor")) {
                    enabled.add("pre-post");
                } else if (!type.equals(
                                "org.springframework.security.authorization.method.AuthorizeReturnObjectMethodInterceptor")
                        && !type.equals(
                                "org.springframework.security.config.annotation.method.configuration.DeferringMethodInterceptor")) {
                    complete = false;
                }
            }
        }
        return new MethodSecurityState(Set.copyOf(enabled), Set.copyOf(used), complete);
    }

    private static Object cachedFactoryProduct(SingletonBeanRegistry registry, String name) {
        if (!(registry instanceof FactoryBeanRegistrySupport)) {
            return null;
        }
        Object cache = readField(registry, "factoryBeanObjectCache");
        return cache != null && cache.getClass() == ConcurrentHashMap.class ? ((Map<?, ?>) cache).get(name) : null;
    }

    private static Class<?> factoryProductType(BeanDefinition definition, Class<?> factoryType) {
        if (definition != null) {
            Object attribute = definition.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE);
            ResolvableType product = attribute instanceof Class<?> type
                    ? ResolvableType.forClass(type)
                    : attribute instanceof ResolvableType type ? type : ResolvableType.NONE;
            if (product.resolve() != null) {
                return product.resolve();
            }
        }
        return ResolvableType.forClass(factoryType)
                .as(FactoryBean.class)
                .getGeneric(0)
                .resolve();
    }

    private static boolean frameworkType(Class<?> type) {
        String name = type.getName();
        return name.startsWith("org.springframework.")
                || name.startsWith("java.")
                || name.startsWith("jakarta.")
                || name.startsWith("reactor.");
    }

    private static void recordMethodSecurityConfiguration(String configuration, Set<String> enabled) {
        if (configuration == null) {
            return;
        }
        String prefix = "org.springframework.security.config.annotation.method.configuration.";
        if (configuration.equals(prefix + "ReactiveMethodSecurityConfiguration")
                || configuration.equals(prefix + "ReactiveAuthorizationManagerMethodSecurityConfiguration")) {
            enabled.add("pre-post");
        }
    }

    private static Object unwrapMethodAuthorizationManager(Object manager) {
        Object current = manager;
        for (int depth = 0;
                depth < MAX_DEPTH
                        && current != null
                        && exact(
                                current,
                                "org.springframework.security.authorization.ObservationReactiveAuthorizationManager");
                depth++) {
            Object delegate = readField(current, "delegate");
            if (delegate == null || delegate == current) {
                return null;
            }
            current = delegate;
        }
        return current;
    }

    private static boolean hasEnableReactiveMethodSecurity(AnnotatedElement element, Set<Class<?>> visited, int depth) {
        if (element == null || depth > MAX_DEPTH || visited.size() > 128) {
            return false;
        }
        try {
            var annotations = element.getDeclaredAnnotations();
            for (var annotation : annotations) {
                Class<?> type = annotation.annotationType();
                if ("org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity"
                        .equals(type.getName())) {
                    return true;
                }
                if (!type.getName().startsWith("java.lang.annotation.")
                        && visited.add(type)
                        && hasEnableReactiveMethodSecurity(type, visited, depth + 1)) {
                    return true;
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
        return false;
    }

    private static boolean collectMethodFamilies(
            Class<?> type, Set<String> families, Set<Class<?>> visited, int depth) {
        if (type == null || type == Object.class || !visited.add(type)) {
            return true;
        }
        if (depth > MAX_DEPTH || visited.size() > 128) {
            return false;
        }
        try {
            boolean complete = collectAnnotationFamilies(type, families, 0, new HashSet<>());
            Method[] methods = type.getDeclaredMethods();
            if (methods.length > 2000) {
                return false;
            }
            for (Method method : methods) {
                complete &= collectAnnotationFamilies(method, families, 0, new HashSet<>());
            }
            for (Class<?> contract : type.getInterfaces()) {
                complete &= collectMethodFamilies(contract, families, visited, depth + 1);
            }
            return collectMethodFamilies(type.getSuperclass(), families, visited, depth + 1) && complete;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean collectAnnotationFamilies(
            AnnotatedElement element, Set<String> families, int depth, Set<Class<?>> visited) {
        if (depth > MAX_DEPTH || visited.size() > 128) {
            return false;
        }
        var annotations = element.getDeclaredAnnotations();
        if (annotations.length > 128) {
            return false;
        }
        boolean complete = true;
        for (var annotation : annotations) {
            Class<?> type = annotation.annotationType();
            for (var family : METHOD_ANNOTATIONS.entrySet()) {
                if (family.getValue().contains(type.getName())) {
                    families.add(family.getKey());
                }
            }
            if (!type.getName().startsWith("java.lang.annotation.") && visited.add(type)) {
                complete &= collectAnnotationFamilies(type, families, depth + 1, visited);
            }
        }
        return complete;
    }

    private static Class<?> classForName(String name) {
        try {
            return Class.forName(name, false, SpringReactiveSecurityObservationCollector.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError ex) {
            return null;
        }
    }

    private static boolean bounded(List<String> values) {
        return values == null
                || (values.size() <= MAX_ITEMS
                        && values.stream().allMatch(value -> value != null && value.length() <= MAX_TEXT));
    }

    private static boolean exact(Object object, String type) {
        return object != null && object.getClass().getName().equals(type);
    }

    private static boolean hasSuperclass(Object object, String type) {
        for (Class<?> current = object == null ? null : object.getClass();
                current != null;
                current = current.getSuperclass()) {
            if (current.getName().equals(type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean observedNullField(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            return field.trySetAccessible() && field.get(target) == null;
        } catch (NoSuchFieldException ex) {
            return false;
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Framework metadata is inaccessible", ex);
        }
    }

    private static boolean declaresField(Object target, String name) {
        try {
            target.getClass().getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException ex) {
            return false;
        }
    }

    private static Object readField(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                return field.trySetAccessible() ? field.get(target) : null;
            } catch (NoSuchFieldException ex) {
                // A supported superclass may own this metadata field.
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException("Framework metadata is inaccessible", ex);
            }
        }
        return null;
    }

    private static final class EnvironmentObservation {
        private final Environment environment;

        private EnvironmentObservation(Environment environment) {
            this.environment = SecurityEnvironmentSnapshot.capture(environment);
        }

        private ReactiveSecurityEnvironmentSnapshot environmentSnapshot(List<String> messages) {
            Map<String, String> failures = new LinkedHashMap<>();
            Set<String> incomplete = new LinkedHashSet<>();
            String issuer = observe(
                    () -> property("spring.security.oauth2.resourceserver.jwt.issuer-uri"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-OAUTH2-002",
                    "SEC-RXF-OAUTH2-003");
            String jwks = observe(
                    () -> property("spring.security.oauth2.resourceserver.jwt.jwk-set-uri"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-OAUTH2-002",
                    "SEC-RXF-OAUTH2-003");
            String staticKey = observe(
                    () -> property("spring.security.oauth2.resourceserver.jwt.public-key-location"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-OAUTH2-002");
            String introspection = observe(
                    () -> property("spring.security.oauth2.resourceserver.opaquetoken.introspection-uri"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-OAUTH2-004");
            Boolean tls = observe(
                    this::directTlsConfigured,
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-CONFIG-002",
                    "SEC-RXF-HEAD-001",
                    "SEC-RXF-SESSION-002");
            String logging =
                    observe(() -> securityLoggingLevel(messages), null, failures, incomplete, "SEC-RXF-CONFIG-004");
            int beforeSecrets = messages.size();
            Set<String> secrets =
                    observe(() -> suspectedSecrets(messages), Set.of(), failures, incomplete, "SEC-RXF-CONFIG-003");
            if (messages.size() > beforeSecrets) {
                incomplete.add("SEC-RXF-CONFIG-003");
            }
            List<String> profiles = observe(
                    this::activeProfiles,
                    List.of(),
                    failures,
                    incomplete,
                    "SEC-RXF-AUTH-005",
                    "SEC-RXF-CONFIG-002",
                    "SEC-RXF-CONFIG-004",
                    "SEC-RXF-OAUTH2-003",
                    "SEC-RXF-OAUTH2-004",
                    "SEC-RXF-SESSION-002");
            // Effective Actuator selection is supplied by the security-only Spring helper.
            SecurityActuatorObservation.Snapshot exposure = observe(
                    () -> {
                        return SecurityActuatorObservation.observe(environment);
                    },
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-ACT-001",
                    "SEC-RXF-ACT-002",
                    "SEC-RXF-ACT-003",
                    "SEC-RXF-ACT-004",
                    "SEC-RXF-ACT-005");
            if (exposure != null) {
                messages.addAll(exposure.errors());
                if (!exposure.complete() && exposure.errors().isEmpty()) {
                    messages.add("Actuator configuration inventory is incomplete or unsupported.");
                    incomplete.addAll(List.of(
                            "SEC-RXF-ACT-001",
                            "SEC-RXF-ACT-002",
                            "SEC-RXF-ACT-003",
                            "SEC-RXF-ACT-004",
                            "SEC-RXF-ACT-005"));
                }
                if (!exposure.errors().isEmpty()) {
                    for (String rule : List.of(
                            "SEC-RXF-ACT-001",
                            "SEC-RXF-ACT-002",
                            "SEC-RXF-ACT-003",
                            "SEC-RXF-ACT-004",
                            "SEC-RXF-ACT-005")) {
                        failures.put(rule, "Invalid or conflicting Actuator configuration.");
                    }
                }
            }
            String envValues = observe(
                    () -> hostProperty("management.endpoint.env.show-values"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-ACT-005");
            String configValues = observe(
                    () -> hostProperty("management.endpoint.configprops.show-values"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-ACT-005");
            OAuth2ClientEndpoints.Result clientEndpoints = observe(
                    () -> OAuth2ClientEndpoints.observe(environment),
                    new OAuth2ClientEndpoints.Result(List.of(), false, false),
                    failures,
                    incomplete,
                    "SEC-RXF-OAUTH2-005");
            if (!clientEndpoints.complete()) {
                incomplete.add("SEC-RXF-OAUTH2-005");
            }
            Boolean audiences = observe(
                    () -> !SecurityActuatorObservation.tokens(
                                    environment, "spring.security.oauth2.resourceserver.jwt.audiences")
                            .isEmpty(),
                    false,
                    failures,
                    incomplete,
                    "SEC-RXF-OAUTH2-006");
            Boolean userPasswordConfigured = observe(
                    () -> property("spring.security.user.password") != null,
                    false,
                    failures,
                    incomplete,
                    "SEC-RXF-AUTH-004",
                    "SEC-RXF-AUTH-005");
            Boolean sessionCookieSecure = observe(
                    () -> optionalBooleanProperty("server.reactive.session.cookie.secure"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-SESSION-002",
                    "SEC-RXF-SESSION-004");
            Boolean sessionCookieHttpOnly = observe(
                    () -> optionalBooleanProperty("server.reactive.session.cookie.http-only"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-SESSION-003");
            String sessionCookieSameSite = observe(
                    () -> property("server.reactive.session.cookie.same-site"),
                    null,
                    failures,
                    incomplete,
                    "SEC-RXF-SESSION-004");
            String forwardedHeadersStrategy =
                    observe(this::forwardedHeadersStrategy, null, failures, incomplete, "SEC-RXF-PROXY-001");
            Boolean trustedProxiesMatchAll =
                    observe(this::trustedProxiesMatchAllIps, false, failures, incomplete, "SEC-RXF-PROXY-001");
            return new ReactiveSecurityEnvironmentSnapshot(
                    Boolean.TRUE.equals(tls),
                    exposure == null
                            ? null
                            : exposure.wildcardIncluded() ? "*" : String.join(",", exposure.exposedEndpoints()),
                    null,
                    exposure != null && exposure.separateManagementPort(),
                    profiles,
                    false,
                    staticKey != null && issuer == null && jwks == null && !incomplete.contains("SEC-RXF-OAUTH2-002"),
                    plainHttp(issuer),
                    plainHttp(jwks),
                    logging,
                    secrets,
                    plainHttp(introspection),
                    "always".equalsIgnoreCase(envValues),
                    "always".equalsIgnoreCase(configValues),
                    exposure != null && exposure.exposedEndpoints().contains("env"),
                    exposure != null && exposure.exposedEndpoints().contains("configprops"),
                    exposure == null ? Set.of() : exposure.exposedEndpoints(),
                    exposure != null && exposure.complete(),
                    failures,
                    incomplete,
                    tls != null,
                    Set.copyOf(clientEndpoints.plainHttpKeys()),
                    Boolean.TRUE.equals(audiences),
                    Boolean.TRUE.equals(userPasswordConfigured),
                    sessionCookieSecure,
                    sessionCookieHttpOnly,
                    sessionCookieSameSite,
                    forwardedHeadersStrategy,
                    Boolean.TRUE.equals(trustedProxiesMatchAll));
        }

        private static <T> T observe(
                Supplier<T> source,
                T unavailable,
                Map<String, String> failures,
                Set<String> incomplete,
                String... ruleIds) {
            try {
                return source.get();
            } catch (UnsupportedObservation | SecurityActuatorObservation.ObservationLimitException ex) {
                incomplete.addAll(List.of(ruleIds));
                return unavailable;
            } catch (RuntimeException | LinkageError ex) {
                for (String rule : ruleIds) {
                    failures.put(rule, ex.getClass().getName());
                }
                return unavailable;
            }
        }

        private static final class UnsupportedObservation extends RuntimeException {}

        private boolean directTlsConfigured() {
            String enabled = property("server.ssl.enabled");
            if ("false".equalsIgnoreCase(enabled)) {
                return false;
            }
            if (enabled != null && !"true".equalsIgnoreCase(enabled)) {
                throw new IllegalArgumentException("Invalid SSL enabled flag");
            }
            return "true".equalsIgnoreCase(enabled)
                    || property("server.ssl.key-store") != null
                    || property("server.ssl.bundle") != null
                    || property("server.ssl.certificate") != null;
        }

        private String property(String key) {
            String value = environment.getProperty(key);
            if (value != null && value.length() > MAX_TEXT) {
                throw new UnsupportedObservation();
            }
            return value == null || value.isBlank() ? null : value.trim();
        }

        private List<String> activeProfiles() {
            Object raw = readField(environment, "activeProfiles");
            if (raw instanceof Set<?> profiles
                    && !profiles.isEmpty()
                    && profiles.size() <= MAX_ITEMS
                    && profiles.stream()
                            .allMatch(profile -> profile instanceof String text && text.length() <= MAX_TEXT)) {
                return profiles.stream().map(String.class::cast).toList();
            }
            String configured = property("spring.profiles.active");
            if (configured == null) {
                return List.of();
            }
            String[] profiles = configured.split(",");
            if (profiles.length > MAX_ITEMS) {
                throw new UnsupportedObservation();
            }
            return java.util.Arrays.stream(profiles).map(String::trim).toList();
        }

        private String hostProperty(String key) {
            return SecurityEnvironmentSnapshot.supportedText(
                    BootUiContributedProperties.firstHostProperty(environment, key));
        }

        private Boolean optionalBooleanProperty(String key) {
            String value = property(key);
            if (value == null) {
                return null;
            }
            String normalized = value.toLowerCase(Locale.ROOT);
            if (Set.of("true", "on", "yes", "1").contains(normalized)) {
                return Boolean.TRUE;
            }
            if (Set.of("false", "off", "no", "0").contains(normalized)) {
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Invalid boolean flag");
        }

        private String forwardedHeadersStrategy() {
            String raw = hostProperty("server.request.header.forwarded.strategy");
            if (raw == null || raw.isBlank()) {
                raw = hostProperty("server.forward-headers-strategy");
            }
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
            if ("webserver".equals(normalized)) {
                normalized = "web-server";
            }
            return Set.of("framework", "web-server", "native").contains(normalized) ? normalized : null;
        }

        private boolean trustedProxiesMatchAllIps() {
            return SecurityContext.matchesAllIps(hostProperty("server.tomcat.remoteip.internal-proxies"))
                    || SecurityContext.matchesAllIps(hostProperty("server.tomcat.remoteip.trusted-proxies"));
        }

        private static boolean plainHttp(String value) {
            return value != null && value.trim().toLowerCase(Locale.ROOT).startsWith("http://");
        }

        private String securityLoggingLevel(List<String> messages) {
            if (environment instanceof ConfigurableEnvironment configurable) {
                int count = 0;
                int sources = 0;
                boolean incomplete = false;
                for (PropertySource<?> source : configurable.getPropertySources()) {
                    if (++sources > MAX_ITEMS) {
                        throw new UnsupportedObservation();
                    }
                    Map<?, ?> values = safeMap(source);
                    if (values == null) {
                        incomplete |= SecurityEnvironmentSnapshot.incompleteInventory(source, "logging.level.");
                        continue;
                    }
                    for (Object raw : values.keySet()) {
                        if (++count > MAX_PROPERTIES) {
                            messages.add("Security logger override inventory limit reached.");
                            throw new UnsupportedObservation();
                        }
                        if (raw instanceof String key
                                && (key.equals("logging.level.org.springframework.security")
                                        || key.startsWith("logging.level.org.springframework.security."))
                                && SAFE_KEY.matcher(key).matches()) {
                            try {
                                String configured = property(key);
                                if (verbose(configured)) {
                                    return configured;
                                }
                            } catch (UnsupportedObservation
                                    | SecurityActuatorObservation.ObservationLimitException ex) {
                                incomplete = true;
                            }
                        }
                    }
                }
                if (incomplete) {
                    throw new UnsupportedObservation();
                }
            }
            for (String key : List.of(
                    "logging.level.org.springframework.security",
                    "logging.level.org.springframework",
                    "logging.level.org",
                    "logging.level.root")) {
                String inherited = property(key);
                if (inherited != null) {
                    return inherited;
                }
            }
            return null;
        }

        private static boolean verbose(String level) {
            return "DEBUG".equalsIgnoreCase(level) || "TRACE".equalsIgnoreCase(level);
        }

        private Set<String> suspectedSecrets(List<String> messages) {
            if (!(environment instanceof ConfigurableEnvironment configurable)) {
                messages.add("Local secret provenance is unavailable.");
                return Set.of();
            }
            Set<String> result = new LinkedHashSet<>();
            Set<String> shadowed = new LinkedHashSet<>();
            boolean incomplete = false;
            int count = 0;
            int sources = 0;
            for (PropertySource<?> source : configurable.getPropertySources()) {
                if (++sources > MAX_ITEMS) {
                    messages.add("Property source inventory limit reached.");
                    return result;
                }
                if (SecurityEnvironmentSnapshot.generatedValues(source)
                        || SecurityEnvironmentSnapshot.isDevToolsDefaults(environment, source)) {
                    continue;
                }
                Map<?, ?> values = safeMap(source);
                if (values == null) {
                    Set<String> keys = SecurityEnvironmentSnapshot.incompleteKeys(source);
                    if (keys != null) {
                        for (String key : keys) {
                            shadowed.add(key.toLowerCase(Locale.ROOT).replaceAll("[_.-]", ""));
                        }
                        if (keys.stream()
                                .noneMatch(key -> SECRET_KEY.matcher(key).matches()
                                        && !NON_SECRET_VALUE_KEY_SUFFIX
                                                .matcher(key)
                                                .matches())) {
                            continue;
                        }
                    }
                    if (!incomplete) {
                        messages.add(
                                "Unsupported property source provenance; literal-secret classification is incomplete.");
                        incomplete = true;
                    }
                    continue;
                }
                boolean local = knownLocalApplicationSource(source);
                for (Map.Entry<?, ?> entry : values.entrySet()) {
                    if (++count > MAX_PROPERTIES || result.size() >= MAX_ITEMS) {
                        messages.add("Local credential-key inventory limit reached.");
                        return result;
                    }
                    Object rawValue = entry.getValue();
                    if (rawValue instanceof OriginTrackedValue tracked
                            && rawValue.getClass()
                                    .getName()
                                    .startsWith("org.springframework.boot.origin.OriginTrackedValue")) {
                        rawValue = tracked.getValue();
                    }
                    if (!(entry.getKey() instanceof String key)
                            || !shadowed.add(key.toLowerCase(Locale.ROOT).replaceAll("[_.-]", ""))
                            || !local
                            || !SAFE_KEY.matcher(key).matches()
                            || key.toLowerCase(Locale.ROOT).startsWith("bootui.")
                            || !SECRET_KEY.matcher(key).matches()
                            || NON_SECRET_VALUE_KEY_SUFFIX.matcher(key).matches()
                            || !(rawValue instanceof String text)
                            || text.isBlank()
                            || text.contains("${")
                            || text.length() > MAX_TEXT
                            || "true".equalsIgnoreCase(text.trim())
                            || "false".equalsIgnoreCase(text.trim())
                            || text.contains("://")
                            || NUMERIC_LITERAL.matcher(text.trim()).matches()) {
                        continue;
                    }
                    try {
                        if (!text.trim().equals(property(key))) {
                            continue;
                        }
                    } catch (UnsupportedObservation | SecurityActuatorObservation.ObservationLimitException ex) {
                        if (!incomplete) {
                            messages.add(
                                    "Unsupported property source provenance; literal-secret classification is incomplete.");
                            incomplete = true;
                        }
                        continue;
                    }
                    result.add(key);
                }
            }
            return result;
        }

        private static Map<?, ?> safeMap(PropertySource<?> source) {
            String name = source.getClass().getName();
            if (Set.of(
                                    "org.springframework.core.env.MapPropertySource",
                                    "org.springframework.core.env.PropertiesPropertySource",
                                    "org.springframework.core.env.SystemEnvironmentPropertySource",
                                    "org.springframework.boot.env.OriginTrackedMapPropertySource",
                                    "org.springframework.boot.env.DefaultPropertiesPropertySource",
                                    "org.springframework.mock.env.MockPropertySource")
                            .contains(name)
                    && source instanceof MapPropertySource map) {
                return map.getSource();
            }
            return null;
        }

        private static boolean knownLocalApplicationSource(PropertySource<?> source) {
            if (!exact(source, "org.springframework.boot.env.OriginTrackedMapPropertySource")) {
                return false;
            }
            String name = source.getName();
            return name.startsWith("Config resource 'class path resource [")
                    || name.startsWith("Config resource 'file [")
                    || name.startsWith("Config resource 'file:");
        }
    }
}
