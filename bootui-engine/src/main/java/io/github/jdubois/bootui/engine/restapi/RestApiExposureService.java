package io.github.jdubois.bootui.engine.restapi;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.core.dto.RestApiExposureDto;
import io.github.jdubois.bootui.core.dto.RestApiExposureEndpointDto;
import io.github.jdubois.bootui.engine.support.UriMasking;
import io.github.jdubois.bootui.spi.MappingProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Observation;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Joins route, OpenAPI and security observations without turning missing evidence into findings. */
public final class RestApiExposureService {
    private static final int MAX_ROUTES = 1000;
    private static final int MAX_INSPECTED = 10000;
    private static final int MAX_PATH_LENGTH = 2048;
    private static final Set<String> METHODS =
            Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "ANY");
    private static final Set<String> MUTATING = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final Supplier<MappingProvider> mappings;
    private final RestApiExposureProvider evidence;
    private final String source;

    public RestApiExposureService(MappingProvider mappings, RestApiExposureProvider evidence, String source) {
        this(() -> mappings, evidence, source);
    }

    public RestApiExposureService(Supplier<MappingProvider> mappings, RestApiExposureProvider evidence, String source) {
        this.mappings = mappings;
        this.evidence = evidence;
        this.source = source;
    }

    public RestApiExposureDto scan(List<String> basePackages) {
        MappingProvider mappings = this.mappings.get();
        if (mappings == null || !mappings.available()) {
            return RestApiExposureDto.unavailable("Application route mappings are not available.");
        }
        if (basePackages == null || basePackages.isEmpty()) {
            return RestApiExposureDto.unavailable("Application route ownership cannot be established.");
        }

        List<MappingDto> all = mappings.mappings();
        Map<Operation, MappingDto> routes = new LinkedHashMap<>();
        int unclassified = 0;
        int inspected = 0;
        boolean truncated = false;
        for (MappingDto route : all) {
            if (++inspected > MAX_INSPECTED) {
                truncated = true;
                break;
            }
            if (frameworkHandler(route.handler())) continue;
            if (!applicationHandler(route.handler(), basePackages)) {
                unclassified++;
                continue;
            }
            String path = route.pattern();
            String method = route.method() == null ? "" : route.method().toUpperCase(Locale.ROOT);
            if (path == null
                    || !path.startsWith("/")
                    || path.length() > MAX_PATH_LENGTH
                    || path.contains("?")
                    || path.contains("#")
                    || path.contains("\n")
                    || path.contains("\r")
                    || !METHODS.contains(method)) {
                unclassified++;
                continue;
            }
            Operation key = new Operation(method, path);
            if (!routes.containsKey(key) && routes.size() == MAX_ROUTES) {
                truncated = true;
                continue;
            }
            routes.putIfAbsent(key, route);
        }

        Observation observation = evidence == null
                ? Observation.unavailable("OpenAPI and authentication observations are unavailable.")
                : evidence.observe(List.copyOf(routes.values()));
        if (observation == null) {
            observation = Observation.unavailable("OpenAPI and authentication observations are unavailable.");
        }
        Set<Operation> documented = observation.documented().stream()
                .filter(operation -> operation.method() != null && canonical(operation.path()) != null)
                .map(operation ->
                        new Operation(operation.method().toUpperCase(Locale.ROOT), canonical(operation.path())))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<RestApiExposureEndpointDto> endpoints = new ArrayList<>();
        int undocumented = 0;
        int unauthenticated = 0;
        boolean unknownEvidence = false;
        boolean unknownAuthentication = false;
        String basePath = mappings.basePath();
        for (Operation route : routes.keySet()) {
            String path = canonical(route.path());
            String mountedPath = canonical(mounted(basePath, route.path()));
            boolean documentedRoute = observation.documentationAvailable()
                    && path != null
                    && (documented.contains(new Operation(route.method(), path))
                            || mountedPath != null && documented.contains(new Operation(route.method(), mountedPath)));
            String documentation = documentedRoute
                    ? "DOCUMENTED"
                    : !observation.documentationAvailable()
                            ? "UNAVAILABLE"
                            : observation.documentationComplete() && path != null && !"ANY".equals(route.method())
                                    ? "UNDOCUMENTED"
                                    : "UNKNOWN";
            Authentication authentication = "ANY".equals(route.method())
                    ? Authentication.UNKNOWN
                    : observation.authentication().getOrDefault(route, Authentication.UNKNOWN);
            unknownAuthentication |= authentication == Authentication.UNKNOWN;
            unknownEvidence |= authentication == Authentication.UNKNOWN
                    || "UNKNOWN".equals(documentation)
                    || "UNAVAILABLE".equals(documentation);
            boolean shadow = "UNDOCUMENTED".equals(documentation);
            boolean publicMutation = MUTATING.contains(route.method()) && authentication == Authentication.PUBLIC;
            if (shadow) undocumented++;
            if (publicMutation) unauthenticated++;
            endpoints.add(new RestApiExposureEndpointDto(
                    route.method(),
                    maskPath(mounted(basePath, route.path())),
                    documentation,
                    authentication.name(),
                    shadow,
                    publicMutation));
        }
        endpoints.sort(Comparator.comparing(RestApiExposureEndpointDto::path)
                .thenComparing(RestApiExposureEndpointDto::method));
        String message = observation.limitation() == null ? "" : observation.limitation();
        if (unknownAuthentication) {
            message += (message.isBlank() ? "" : " ") + "Authentication is unknown for some endpoints.";
        }
        return new RestApiExposureDto(
                truncated
                                || unclassified > 0
                                || unknownEvidence
                                || !observation.documentationComplete()
                                || "DECLARED".equals(source)
                        ? "PARTIAL"
                        : "AVAILABLE",
                source,
                message,
                undocumented,
                unauthenticated,
                unclassified,
                truncated,
                endpoints);
    }

    private String maskPath(String path) {
        // The snapshot is cached, so retain no values that a later stricter exposure policy would hide.
        String masked = UriMasking.maskPath(path, true, ValueExposure.METADATA_ONLY);
        StringBuilder result = new StringBuilder();
        SecretMasker masker = new SecretMasker();
        boolean first = true;
        for (String segment : masked.split("/", -1)) {
            if (!first) result.append('/');
            first = false;
            result.append(masker.mask("route", segment));
        }
        return result.toString();
    }

    private static String mounted(String prefix, String path) {
        if (prefix == null || prefix.isBlank() || "/".equals(prefix)) return path;
        String normalized = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        return "/".equals(path) ? normalized : normalized + path;
    }

    private static boolean applicationHandler(String handler, List<String> packages) {
        if (handler == null) return false;
        return packages.stream().anyMatch(prefix -> handler.startsWith(prefix + "."));
    }

    private static boolean frameworkHandler(String handler) {
        return handler != null
                && (handler.startsWith("org.springframework.")
                        || handler.startsWith("io.github.jdubois.bootui.autoconfigure.")
                        || handler.startsWith("io.quarkus.")
                        || handler.startsWith("org.jboss."));
    }

    /** Parameter names do not affect OpenAPI path identity; unsupported patterns remain unknown. */
    private static String canonical(String path) {
        if (path == null
                || !path.startsWith("/")
                || path.length() > MAX_PATH_LENGTH
                || path.contains("*")
                || path.contains("?")
                || path.contains(";")) return null;
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < path.length(); i++) {
            char current = path.charAt(i);
            if (current == '{') {
                int end = path.indexOf('}', i + 1);
                if (end < 0 || path.indexOf('{', i + 1) >= 0 && path.indexOf('{', i + 1) < end) return null;
                result.append("{}");
                i = end;
            } else if (current == '}') {
                return null;
            } else {
                result.append(current);
            }
        }
        return result.toString();
    }
}
