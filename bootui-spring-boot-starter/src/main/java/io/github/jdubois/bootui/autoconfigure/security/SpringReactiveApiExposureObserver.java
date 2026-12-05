package io.github.jdubois.bootui.autoconfigure.security;

import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.AuthorizationMapping;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.GrantState;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.MatcherFacts;
import io.github.jdubois.bootui.autoconfigure.security.SpringReactiveSecurityObservationCollector.ChainBean;
import io.github.jdubois.bootui.autoconfigure.security.SpringReactiveSecurityObservationCollector.MethodSecurityState;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.MatcherSecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.util.pattern.PathPattern;

/** Interprets native reactive security metadata without subscribing to application callbacks. */
final class SpringReactiveApiExposureObserver {
    private static final Object UNREADABLE = new Object();
    private static final String SECURITY = "org.springframework.security.web.server.";
    private static final String MATCHERS = SECURITY + "util.matcher.";
    private static final Set<String> FILTERS = Set.of(
            SECURITY + "authorization.AuthorizationWebFilter",
            SECURITY + "authorization.ExceptionTranslationWebFilter",
            SECURITY + "csrf.CsrfWebFilter",
            SECURITY + "header.HttpHeaderWriterWebFilter",
            SECURITY + "header.ContentSecurityPolicyNonceGeneratingWebFilter",
            SECURITY + "transport.HttpsRedirectWebFilter",
            SECURITY + "authentication.AuthenticationWebFilter",
            SECURITY + "authentication.AnonymousAuthenticationWebFilter",
            SECURITY + "authentication.logout.LogoutWebFilter",
            SECURITY + "context.SecurityContextServerWebExchangeWebFilter",
            SECURITY + "context.ServerWebExchangeReactorContextWebFilter",
            SECURITY + "context.ReactorContextWebFilter",
            SECURITY + "savedrequest.ServerRequestCacheWebFilter",
            "org.springframework.security.config.web.server.ServerHttpSecurity$ServerWebExchangeReactorContextWebFilter",
            "org.springframework.web.cors.reactive.CorsWebFilter");
    private static final Set<String> AUTHENTICATION_CONVERTERS = Set.of(
            SECURITY + "authentication.ServerHttpBasicAuthenticationConverter",
            SECURITY + "authentication.ServerFormLoginAuthenticationConverter",
            "org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter");

    private SpringReactiveApiExposureObserver() {}

    static Map<Operation, Authentication> observe(
            List<ChainBean> chains, MethodSecurityState methodSecurity, List<MappingDto> routes) {
        if (chains.isEmpty()) return Map.of();
        Class<?> permit = nativeDecisionType(true);
        Class<?> deny = nativeDecisionType(false);
        if (permit == deny) {
            permit = null;
            deny = null;
        }
        List<Chain> observed = new ArrayList<>();
        for (ChainBean bean : chains) observed.add(chain(bean, permit, deny));
        boolean methodSecurityAbsent =
                methodSecurity.complete() && methodSecurity.enabledFamilies().isEmpty();
        Map<Operation, Authentication> result = new LinkedHashMap<>();
        for (MappingDto route : routes) {
            if (route.method() == null || route.pattern() == null) continue;
            String method = route.method().toUpperCase(Locale.ROOT);
            Operation key = new Operation(method, route.pattern());
            for (Chain chain : observed) {
                Boolean matches = chain.matcher().matches(method, route.pattern());
                if (matches == null) break;
                if (!matches) continue;
                if (chain.mappings() == null) break;
                Boolean grant = SecurityScanner.grantFor(chain.mappings(), method, route.pattern());
                if (Boolean.FALSE.equals(grant)) result.put(key, Authentication.RESTRICTED);
                else if (Boolean.TRUE.equals(grant) && methodSecurityAbsent) result.put(key, Authentication.PUBLIC);
                break;
            }
        }
        return Map.copyOf(result);
    }

    private static Chain chain(ChainBean bean, Class<?> permit, Class<?> deny) {
        if (!bean.orderKnown()
                || bean.chain() == null
                || bean.chain().getClass() != MatcherSecurityWebFilterChain.class) {
            return new Chain(unknown(), null);
        }
        Object rawChain = bean.chain();
        MatcherFacts matcher = matcher(field(rawChain, "matcher"), 0, new int[] {256});
        Object raw = field(rawChain, "filters");
        if (!(raw instanceof List<?> filters) || filters.size() > 256) return new Chain(matcher, null);
        Object manager = null;
        for (Object filter : filters) {
            if (filter == null || !FILTERS.contains(filter.getClass().getName())) return new Chain(matcher, null);
            if (filter.getClass().getName().equals(SECURITY + "authentication.AuthenticationWebFilter")) {
                Object converter = field(filter, "authenticationConverter");
                if (converter == null
                        || converter == UNREADABLE
                        || !AUTHENTICATION_CONVERTERS.contains(
                                converter.getClass().getName())) {
                    return new Chain(matcher, null);
                }
            }
            if (filter.getClass().getName().equals(SECURITY + "authorization.AuthorizationWebFilter")) {
                if (manager != null) return new Chain(matcher, null);
                manager = field(filter, "authorizationManager");
            }
        }
        return new Chain(matcher, mappings(manager, permit, deny));
    }

    private static List<AuthorizationMapping> mappings(Object manager, Class<?> permit, Class<?> deny) {
        manager = unwrap(manager);
        if (manager == null || manager == UNREADABLE) return null;
        if (!manager.getClass().getName().equals(SECURITY + "authorization.DelegatingReactiveAuthorizationManager")) {
            GrantState direct = grant(manager, permit, deny);
            return direct == GrantState.UNKNOWN
                    ? null
                    : List.of(new AuthorizationMapping(new MatcherFacts("any", null, null, List.of()), direct));
        }
        Object raw = field(manager, "mappings");
        if (!(raw instanceof List<?> entries) || entries.size() > 256) return null;
        List<AuthorizationMapping> result = new ArrayList<>();
        for (Object entry : entries) {
            if (entry == null || !entry.getClass().getName().equals(MATCHERS + "ServerWebExchangeMatcherEntry")) {
                return null;
            }
            result.add(new AuthorizationMapping(
                    matcher(field(entry, "matcher"), 0, new int[] {256}),
                    grant(unwrap(field(entry, "entry")), permit, deny)));
        }
        return List.copyOf(result);
    }

    private static Object unwrap(Object manager) {
        for (int i = 0; i < 8 && manager != null && manager != UNREADABLE; i++) {
            if (!manager.getClass()
                    .getName()
                    .equals("org.springframework.security.authorization.ObservationReactiveAuthorizationManager"))
                return manager;
            manager = field(manager, "delegate");
        }
        return null;
    }

    private static GrantState grant(Object manager, Class<?> permit, Class<?> deny) {
        if (manager == null || manager == UNREADABLE) return GrantState.UNKNOWN;
        if (permit != null && manager.getClass() == permit) return GrantState.PERMIT_ALL;
        if (deny != null && manager.getClass() == deny) return GrantState.DENY_ALL;
        if (manager.getClass()
                .getName()
                .equals("org.springframework.security.authorization.AuthenticatedReactiveAuthorizationManager")) {
            Object resolver = field(manager, "authTrustResolver");
            if (resolver != null
                    && resolver != UNREADABLE
                    && resolver.getClass()
                            .getName()
                            .equals("org.springframework.security.authentication.AuthenticationTrustResolverImpl")
                    && field(resolver, "anonymousClass") instanceof Class<?> anonymous
                    && anonymous
                            .getName()
                            .equals("org.springframework.security.authentication.AnonymousAuthenticationToken")
                    && field(resolver, "rememberMeClass") instanceof Class<?> rememberMe
                    && rememberMe
                            .getName()
                            .equals("org.springframework.security.authentication.RememberMeAuthenticationToken")) {
                return GrantState.RESTRICTED_NON_ANONYMOUS;
            }
        }
        return GrantState.UNKNOWN;
    }

    private static MatcherFacts matcher(Object value, int depth, int[] remaining) {
        if (value == null || value == UNREADABLE || depth > 8 || --remaining[0] < 0) return unknown();
        if (value.getClass() == ServerWebExchangeMatchers.anyExchange().getClass()) {
            return new MatcherFacts("any", null, null, List.of());
        }
        String type = value.getClass().getName();
        if (type.equals(MATCHERS + "PathPatternParserServerWebExchangeMatcher")) {
            Object rawPattern = field(value, "pattern");
            Object rawMethod = field(value, "method");
            if (!(rawPattern instanceof PathPattern pattern)
                    || rawPattern.getClass() != PathPattern.class
                    || !Boolean.TRUE.equals(field(pattern, "caseSensitive"))
                    || field(pattern, "pathOptions") != PathContainer.Options.HTTP_PATH
                    || rawMethod == UNREADABLE
                    || rawMethod != null && !(rawMethod instanceof HttpMethod)
                    || pattern.getPatternString().length() > 2048) return unknown();
            return new MatcherFacts(
                    "path",
                    rawMethod == null ? null : ((HttpMethod) rawMethod).name(),
                    pattern.getPatternString(),
                    List.of());
        }
        String kind = type.equals(MATCHERS + "OrServerWebExchangeMatcher")
                ? "or"
                : type.equals(MATCHERS + "AndServerWebExchangeMatcher") ? "and" : null;
        if (kind != null && field(value, "matchers") instanceof List<?> children && children.size() <= 128) {
            return new MatcherFacts(
                    kind,
                    null,
                    null,
                    children.stream()
                            .map(child -> matcher(child, depth + 1, remaining))
                            .toList());
        }
        if (type.equals(MATCHERS + "NegatedServerWebExchangeMatcher")) {
            return new MatcherFacts("not", null, null, List.of(matcher(field(value, "matcher"), depth + 1, remaining)));
        }
        return unknown();
    }

    private static MatcherFacts unknown() {
        return new MatcherFacts("unknown", null, null, List.of());
    }

    /** Compare native, stateless DSL lambda types rather than calling an authorization manager. */
    private static Class<?> nativeDecisionType(boolean permitted) {
        try {
            ServerHttpSecurity http = ServerHttpSecurity.http();
            http.authorizeExchange(spec -> {
                if (permitted) spec.anyExchange().permitAll();
                else spec.anyExchange().denyAll();
            });
            Object spec = field(http, "authorizeExchange");
            Object builder = field(spec, "managerBldr");
            Object raw = field(builder, "mappings");
            if (!(raw instanceof List<?> entries) || entries.size() != 1) return null;
            Object manager = field(entries.get(0), "entry");
            if (manager == null || manager == UNREADABLE || !manager.getClass().isHidden()) return null;
            for (Field declared : manager.getClass().getDeclaredFields()) {
                if (!Modifier.isStatic(declared.getModifiers())) return null;
            }
            return manager.getClass();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static Object field(Object target, String name) {
        if (target == null || target == UNREADABLE) return UNREADABLE;
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                return field.trySetAccessible() ? field.get(target) : UNREADABLE;
            } catch (NoSuchFieldException ex) {
                // Continue through native framework superclasses.
            } catch (IllegalAccessException | RuntimeException | LinkageError ex) {
                return UNREADABLE;
            }
        }
        return UNREADABLE;
    }

    private record Chain(MatcherFacts matcher, List<AuthorizationMapping> mappings) {}
}
