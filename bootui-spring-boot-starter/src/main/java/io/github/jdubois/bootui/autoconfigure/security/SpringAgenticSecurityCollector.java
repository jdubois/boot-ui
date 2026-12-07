package io.github.jdubois.bootui.autoconfigure.security;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.engine.insights.RuntimeInsightsService;
import io.github.jdubois.bootui.engine.security.AgenticSecurityObservation;
import io.github.jdubois.bootui.engine.security.AgenticSecurityObservation.ExposedAiRoute;
import io.github.jdubois.bootui.engine.security.AgenticSecurityObservation.UnprotectedTool;
import io.github.jdubois.bootui.engine.telemetry.AiFrameworkDetector;
import io.github.jdubois.bootui.spi.MappingProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;

/**
 * Passive Spring collector for {@link AgenticSecurityObservation}. Uses held singletons only (never
 * {@code getBeanNamesForType(..., false, false)}) so lazy {@code FactoryBean} callbacks never run.
 */
public final class SpringAgenticSecurityCollector {

    private static final int MAX_SINGLETONS = 4096;
    private static final int MAX_PROPERTY_SOURCES = 128;
    private static final int MAX_PROPERTY_NAMES = 4096;

    private static final Set<String> TOOL_ANNOTATIONS =
            Set.of("org.springframework.ai.tool.annotation.Tool", "dev.langchain4j.agent.tool.Tool");

    private static final Set<String> METHOD_AUTHZ_ANNOTATIONS = Set.of(
            "org.springframework.security.access.prepost.PreAuthorize",
            "org.springframework.security.access.annotation.Secured",
            "jakarta.annotation.security.RolesAllowed",
            "javax.annotation.security.RolesAllowed");

    private final ApplicationContext applicationContext;
    private final BootUiProperties properties;

    public SpringAgenticSecurityCollector(ApplicationContext applicationContext, BootUiProperties properties) {
        this.applicationContext = applicationContext;
        this.properties = properties;
    }

    public AgenticSecurityObservation collect() {
        try {
            boolean springAi = AiFrameworkDetector.isSpringAiPresent();
            boolean langChain4j = AiFrameworkDetector.isLangChain4jPresent();
            boolean complete = true;

            List<ExposedAiRoute> publicRoutes = new ArrayList<>();
            RouteScan routeScan = collectPublicAiRoutes(publicRoutes);

            List<UnprotectedTool> unprotectedTools = new ArrayList<>();
            ToolScan toolScan = collectUnprotectedTools(unprotectedTools);
            complete &= toolScan.complete();

            List<String> unboundedConfigs = new ArrayList<>();
            boolean configsComplete = true;
            if (springAi || langChain4j) {
                configsComplete = collectUnboundedModelConfigs(applicationContext.getEnvironment(), unboundedConfigs);
                complete &= configsComplete;
            }

            RuntimeInsightsService insights = applicationContext
                    .getBeanProvider(RuntimeInsightsService.class)
                    .getIfAvailable();
            List<String> anonymousToolRoutes = collectAnonymousRuntimeToolRoutes(insights);

            boolean aiSurface = springAi
                    || langChain4j
                    || routeScan.hasAiRoutes()
                    || toolScan.toolsFound()
                    || !anonymousToolRoutes.isEmpty();
            if (!aiSurface) {
                return AgenticSecurityObservation.notApplicable();
            }
            return new AgenticSecurityObservation(
                    true,
                    publicRoutes,
                    unprotectedTools,
                    unboundedConfigs,
                    anonymousToolRoutes,
                    complete && routeScan.allAuthKnown(),
                    false,
                    routeScan.assessed(),
                    toolScan.assessed(),
                    (springAi || langChain4j) && configsComplete,
                    insights != null);
        } catch (RuntimeException | LinkageError ex) {
            return new AgenticSecurityObservation(
                    true, List.of(), List.of(), List.of(), List.of(), false, true, false, false, false, false);
        }
    }

    private record RouteScan(boolean hasAiRoutes, boolean allAuthKnown, boolean assessed) {}

    private RouteScan collectPublicAiRoutes(List<ExposedAiRoute> out) {
        MappingProvider mappingProvider =
                applicationContext.getBeanProvider(MappingProvider.class).getIfAvailable();
        if (mappingProvider == null || !mappingProvider.available()) {
            return new RouteScan(false, true, false);
        }
        List<MappingDto> mappings = mappingProvider.mappings();
        List<MappingDto> aiCandidates = new ArrayList<>();
        String bootUiPrefix = properties == null ? "/bootui" : properties.getPath();
        String bootUiApi = properties == null ? null : properties.getApiPath();
        for (MappingDto mapping : mappings) {
            String pattern = mapping.pattern();
            if (pattern == null || isBootUiRoute(pattern, bootUiPrefix, bootUiApi)) {
                continue;
            }
            String kind = classifyAiRoute(pattern);
            if (kind != null) {
                aiCandidates.add(mapping);
            }
        }
        if (aiCandidates.isEmpty()) {
            return new RouteScan(false, true, true);
        }
        RestApiExposureProvider exposure = new io.github.jdubois.bootui.autoconfigure.restapi.SpringApiExposureProvider(
                applicationContext instanceof ConfigurableApplicationContext cfg ? cfg.getBeanFactory() : null);
        Map<Operation, Authentication> authMap = exposure.observe(aiCandidates).authentication();
        boolean allAuthKnown = true;
        Set<String> seen = new LinkedHashSet<>();
        for (MappingDto candidate : aiCandidates) {
            Authentication auth = authMap.get(new Operation(candidate.method(), candidate.pattern()));
            if (auth == null || auth == Authentication.UNKNOWN) {
                allAuthKnown = false;
            } else if (auth == Authentication.PUBLIC) {
                String method = candidate.method() == null || candidate.method().isBlank() ? "ANY" : candidate.method();
                String key = method + " " + candidate.pattern();
                if (seen.add(key)) {
                    out.add(new ExposedAiRoute(method, candidate.pattern(), classifyAiRoute(candidate.pattern())));
                }
            }
        }
        return new RouteScan(true, allAuthKnown, allAuthKnown);
    }

    static String classifyAiRoute(String pattern) {
        String lower = pattern.toLowerCase(Locale.ROOT);
        if (lower.equals("/mcp") || lower.startsWith("/mcp/") || lower.endsWith("/mcp")) {
            return "MCP";
        }
        if (lower.startsWith("/ai/")
                || lower.equals("/ai")
                || lower.startsWith("/api/ai/")
                || lower.equals("/api/ai")
                || lower.startsWith("/chat/")
                || lower.equals("/chat")
                || lower.startsWith("/api/chat/")
                || lower.equals("/api/chat")
                || lower.startsWith("/assistant/")
                || lower.equals("/assistant")) {
            return "AI chat";
        }
        return null;
    }

    private static boolean isBootUiRoute(String pattern, String uiPath, String apiPath) {
        if (pattern.equals("/bootui") || pattern.startsWith("/bootui/")) {
            return true;
        }
        if (uiPath != null && !uiPath.isBlank() && (pattern.equals(uiPath) || pattern.startsWith(uiPath + "/"))) {
            return true;
        }
        return apiPath != null && !apiPath.isBlank() && (pattern.equals(apiPath) || pattern.startsWith(apiPath + "/"));
    }

    private record ToolScan(boolean toolsFound, boolean complete, boolean assessed) {}

    private ToolScan collectUnprotectedTools(List<UnprotectedTool> out) {
        if (!(applicationContext instanceof ConfigurableApplicationContext configurable)) {
            return new ToolScan(false, true, false);
        }
        ConfigurableListableBeanFactory factory = configurable.getBeanFactory();
        String[] names = factory.getSingletonNames();
        if (names.length > MAX_SINGLETONS) {
            return new ToolScan(false, false, false);
        }
        boolean foundAnyTool = false;
        Set<String> seenSignatures = new LinkedHashSet<>();
        for (String name : names) {
            if (!factory.containsSingleton(name) || name.startsWith("bootUi")) {
                continue;
            }
            Object bean;
            try {
                bean = factory.getSingleton(name);
            } catch (RuntimeException ex) {
                continue;
            }
            if (bean == null) {
                continue;
            }
            Class<?> targetClass = AopUtils.getTargetClass(bean);
            String pkg = targetClass.getPackageName();
            if (pkg.startsWith("org.springframework.")
                    || pkg.startsWith("io.github.jdubois.bootui.")
                    || pkg.startsWith("java.")
                    || pkg.startsWith("jakarta.")) {
                continue;
            }
            boolean classAuthorized = hasAuthzAnnotation(targetClass.getAnnotations());
            String classSideEffects = detectClassSideEffects(targetClass);
            for (Method method : targetClass.getDeclaredMethods()) {
                if (!hasToolAnnotation(method.getAnnotations())) {
                    continue;
                }
                foundAnyTool = true;
                if (classAuthorized || hasAuthzAnnotation(method.getAnnotations())) {
                    continue;
                }
                if (classSideEffects != null) {
                    String sig = targetClass.getName() + "#" + method.getName();
                    if (seenSignatures.add(sig)) {
                        out.add(new UnprotectedTool(sig, classSideEffects));
                    }
                }
            }
        }
        return new ToolScan(foundAnyTool, true, true);
    }

    private static boolean hasToolAnnotation(Annotation[] annotations) {
        for (Annotation ann : annotations) {
            if (TOOL_ANNOTATIONS.contains(ann.annotationType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAuthzAnnotation(Annotation[] annotations) {
        for (Annotation ann : annotations) {
            if (METHOD_AUTHZ_ANNOTATIONS.contains(ann.annotationType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static String detectClassSideEffects(Class<?> targetClass) {
        List<String> effects = new ArrayList<>();
        for (Field field : targetClass.getDeclaredFields()) {
            String typeName = field.getType().getName();
            if (typeName.contains("JdbcTemplate")
                    || typeName.contains("JdbcClient")
                    || typeName.contains("EntityManager")
                    || typeName.contains("Repository")
                    || typeName.contains("DSLContext")) {
                addUnique(effects, "database persistence");
            } else if (typeName.contains("RestClient")
                    || typeName.contains("WebClient")
                    || typeName.contains("RestTemplate")
                    || typeName.equals("java.net.http.HttpClient")) {
                addUnique(effects, "outbound HTTP client");
            } else if (typeName.contains("MailSender")) {
                addUnique(effects, "email delivery");
            }
        }
        return effects.isEmpty() ? null : String.join(", ", effects);
    }

    private static void addUnique(List<String> list, String item) {
        if (!list.contains(item)) {
            list.add(item);
        }
    }

    private static boolean collectUnboundedModelConfigs(Environment env, List<String> out) {
        if (!(env instanceof ConfigurableEnvironment configurable)) {
            return true;
        }
        Set<String> configuredProviders = new LinkedHashSet<>();
        Set<String> boundedProviders = new LinkedHashSet<>();
        int sources = 0;
        int keys = 0;
        for (PropertySource<?> source : configurable.getPropertySources()) {
            if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            if (++sources > MAX_PROPERTY_SOURCES) {
                return false;
            }
            for (String key : enumerable.getPropertyNames()) {
                if (++keys > MAX_PROPERTY_NAMES) {
                    return false;
                }
                String lower = key.toLowerCase(Locale.ROOT);
                if (lower.startsWith("spring.ai.") && lower.contains(".chat.")) {
                    String prefix = extractSpringAiProvider(lower);
                    if (prefix != null) {
                        configuredProviders.add(prefix);
                        if (isTokenLimitProperty(lower)) {
                            String val = env.getProperty(key);
                            if (val != null && !val.isBlank()) {
                                boundedProviders.add(prefix);
                            }
                        }
                    }
                }
            }
        }
        for (String provider : configuredProviders) {
            if (!boundedProviders.contains(provider)) {
                out.add(provider);
            }
        }
        return true;
    }

    private static final Set<String> NON_PROVIDER_AI_SEGMENTS = Set.of(
            "chat",
            "model",
            "models",
            "retry",
            "vectorstore",
            "mcp",
            "advisor",
            "advisors",
            "observation",
            "observations",
            "image",
            "audio",
            "embedding");

    private static boolean isTokenLimitProperty(String lower) {
        return lower.endsWith(".max-tokens")
                || lower.endsWith(".maxtokens")
                || lower.endsWith(".max-completion-tokens")
                || lower.endsWith(".maxcompletiontokens")
                || lower.endsWith(".max-output-tokens")
                || lower.endsWith(".maxoutputtokens")
                || lower.endsWith(".num-predict")
                || lower.endsWith(".numpredict");
    }

    private static String extractSpringAiProvider(String lowerKey) {
        // e.g. spring.ai.openai.chat.options.model -> spring.ai.openai.chat
        int start = "spring.ai.".length();
        int thirdDot = lowerKey.indexOf('.', start);
        if (thirdDot <= start) {
            return null;
        }
        String segment = lowerKey.substring(start, thirdDot);
        if (NON_PROVIDER_AI_SEGMENTS.contains(segment)) {
            return null;
        }
        String rest = lowerKey.substring(thirdDot);
        if (!rest.startsWith(".chat.")) {
            return null;
        }
        return "spring.ai." + segment + ".chat";
    }

    private static List<String> collectAnonymousRuntimeToolRoutes(RuntimeInsightsService insights) {
        if (insights == null) {
            return List.of();
        }
        List<String> routes = new ArrayList<>();
        try {
            var report = insights.report();
            for (var item : report.observations()) {
                if ("ai-usage-by-route".equals(item.kind())
                        && item.sentence() != null
                        && (item.sentence().contains("truncated")
                                || item.sentence().contains("tool"))
                        && item.subject() != null
                        && item.subject().contains("anonymous")) {
                    routes.add(item.subject());
                }
            }
        } catch (RuntimeException ignored) {
            // Optional runtime cross-check only.
        }
        return routes;
    }
}
