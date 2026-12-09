package io.github.jdubois.bootui.quarkus4.security;

import io.github.jdubois.bootui.engine.security.AgenticSecurityObservation;
import io.github.jdubois.bootui.engine.security.AgenticSecurityObservation.ExposedAiRoute;
import io.github.jdubois.bootui.engine.telemetry.AiFrameworkDetector;
import io.github.jdubois.bootui.spi.QuarkusSecurityEndpoint;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import org.eclipse.microprofile.config.Config;

/** Passive Quarkus 4 collector for {@link AgenticSecurityObservation}. */
public final class QuarkusAgenticSecurityCollector {

    private static final int MAX_CONFIG_KEYS = 4096;

    private final Config config;
    private final Supplier<QuarkusSecuritySnapshot> securitySnapshot;

    public QuarkusAgenticSecurityCollector(Config config, Supplier<QuarkusSecuritySnapshot> securitySnapshot) {
        this.config = config;
        this.securitySnapshot = securitySnapshot;
    }

    public AgenticSecurityObservation collect() {
        try {
            boolean langChain4j = AiFrameworkDetector.isLangChain4jPresent();
            QuarkusSecuritySnapshot snap = securitySnapshot.get();
            String uiPath = config.getOptionalValue("bootui.path", String.class).orElse("/bootui");
            String apiPath =
                    config.getOptionalValue("bootui.api-path", String.class).orElse(null);

            List<ExposedAiRoute> publicRoutes = new ArrayList<>();
            boolean hasAiRoutes = false;
            if (snap != null && snap.evidence() != null) {
                List<io.github.jdubois.bootui.core.dto.MappingDto> candidates = new ArrayList<>();
                for (QuarkusSecurityEndpoint ep : snap.evidence().endpoints()) {
                    if (ep.path() == null || isBootUiRoute(ep.path(), uiPath, apiPath)) {
                        continue;
                    }
                    if (classifyAiRoute(ep.path()) != null) {
                        hasAiRoutes = true;
                        candidates.add(new io.github.jdubois.bootui.core.dto.MappingDto(
                                ep.method(), ep.path(), null, null, null));
                    }
                }
                if (!candidates.isEmpty()) {
                    var authMap = io.github.jdubois.bootui.engine.quarkussecurity.QuarkusApiExposure.authentication(
                            snap, candidates);
                    for (var c : candidates) {
                        var op = new io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation(
                                c.method(), c.pattern());
                        if (authMap.get(op)
                                == io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication.PUBLIC) {
                            publicRoutes.add(new ExposedAiRoute(c.method(), c.pattern(), classifyAiRoute(c.pattern())));
                        }
                    }
                }
            }

            List<String> unboundedConfigs = new ArrayList<>();
            boolean complete = true;
            if (langChain4j) {
                complete = collectUnboundedLangChainConfigs(unboundedConfigs);
            }

            if (!langChain4j && !hasAiRoutes) {
                return AgenticSecurityObservation.notApplicable();
            }
            return new AgenticSecurityObservation(
                    true,
                    publicRoutes,
                    List.of(),
                    unboundedConfigs,
                    List.of(),
                    complete,
                    false,
                    hasAiRoutes,
                    false,
                    langChain4j && complete,
                    false);
        } catch (RuntimeException | LinkageError ex) {
            return new AgenticSecurityObservation(true, List.of(), List.of(), List.of(), List.of(), false, true);
        }
    }

    private boolean collectUnboundedLangChainConfigs(List<String> out) {
        Set<String> chatConfigs = new LinkedHashSet<>();
        Set<String> boundedConfigs = new LinkedHashSet<>();
        int seen = 0;
        for (String name : config.getPropertyNames()) {
            if (++seen > MAX_CONFIG_KEYS) {
                return false;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.startsWith("quarkus.langchain4j.") && lower.contains(".chat-model.")) {
                int idx = lower.indexOf(".chat-model.");
                String prefix = lower.substring(0, idx + ".chat-model".length());
                chatConfigs.add(prefix);
                if (lower.endsWith(".max-tokens") || lower.endsWith(".max-completion-tokens")) {
                    if (config.getOptionalValue(name, String.class)
                            .filter(v -> !v.isBlank())
                            .isPresent()) {
                        boundedConfigs.add(prefix);
                    }
                }
            }
        }
        for (String prefix : chatConfigs) {
            if (!boundedConfigs.contains(prefix)) {
                out.add(prefix);
            }
        }
        return true;
    }

    private static String classifyAiRoute(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.equals("/mcp") || lower.startsWith("/mcp/") || lower.endsWith("/mcp")) {
            return "MCP";
        }
        if (lower.equals("/ai")
                || lower.startsWith("/ai/")
                || lower.equals("/api/ai")
                || lower.startsWith("/api/ai/")
                || lower.equals("/chat")
                || lower.startsWith("/chat/")
                || lower.equals("/api/chat")
                || lower.startsWith("/api/chat/")
                || lower.equals("/assistant")
                || lower.startsWith("/assistant/")) {
            return "AI chat";
        }
        return null;
    }

    private static boolean isBootUiRoute(String path, String uiPath, String apiPath) {
        if (path.equals("/bootui") || path.startsWith("/bootui/")) {
            return true;
        }
        if (uiPath != null && !uiPath.isBlank() && (path.equals(uiPath) || path.startsWith(uiPath + "/"))) {
            return true;
        }
        return apiPath != null && !apiPath.isBlank() && (path.equals(apiPath) || path.startsWith(apiPath + "/"));
    }
}
