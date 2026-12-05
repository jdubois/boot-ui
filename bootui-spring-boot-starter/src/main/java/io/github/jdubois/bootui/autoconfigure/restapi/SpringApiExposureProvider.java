package io.github.jdubois.bootui.autoconfigure.restapi;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.RestApiAuthenticationProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.config.SingletonBeanRegistry;

/** Reads only already-built springdoc models; never initializes or generates a document. */
public final class SpringApiExposureProvider implements RestApiExposureProvider {
    private static final int MAX_SINGLETONS = 5000;
    private static final int MAX_DOCUMENTS = 128;
    private static final int MAX_PATHS = 10000;
    private static final Object UNREADABLE = new Object();
    private static final Set<String> RESOURCES = Set.of(
            "org.springdoc.webmvc.api.OpenApiWebMvcResource",
            "org.springdoc.webflux.api.OpenApiWebfluxResource",
            "org.springdoc.webmvc.api.OpenApiActuatorResource",
            "org.springdoc.webflux.api.OpenApiActuatorResource");
    private static final Set<String> GROUP_RESOURCES = Set.of(
            "org.springdoc.webmvc.api.MultipleOpenApiWebMvcResource",
            "org.springdoc.webflux.api.MultipleOpenApiWebFluxResource");
    private static final List<String> METHODS =
            List.of("get", "post", "put", "patch", "delete", "head", "options", "trace");

    private final SingletonBeanRegistry singletons;

    public SpringApiExposureProvider(SingletonBeanRegistry singletons) {
        this.singletons = singletons;
    }

    @Override
    public Observation observe(List<MappingDto> routes) {
        var documents = documents();
        Map<Operation, Authentication> access;
        boolean securityFailed = false;
        try {
            RestApiAuthenticationProvider provider =
                    ExposureSingletons.unique(singletons, RestApiAuthenticationProvider.class);
            access = provider == null ? Map.of() : provider.observe(routes);
        } catch (RuntimeException | LinkageError ex) {
            access = Map.of();
            securityFailed = true;
        }
        String limitation = documents.available
                ? documents.complete
                        ? "Authentication is a best-effort interpretation of supported security metadata."
                        : "Some OpenAPI documents are not cached or could not be inspected; missing operations are unknown."
                : "No generated in-process OpenAPI model is cached; missing operations are not treated as undocumented.";
        if (securityFailed) limitation += " Security observations could not be collected.";
        return new Observation(documents.available, documents.complete, documents.operations, access, limitation);
    }

    private Documents documents() {
        Documents documents = new Documents();
        if (singletons == null) return documents;
        String[] names = singletons.getSingletonNames();
        if (singletons instanceof org.springframework.beans.factory.config.ConfigurableListableBeanFactory factory) {
            for (String name : List.of("multipleOpenApiWebMvcResource", "multipleOpenApiWebFluxResource")) {
                if (factory.containsBeanDefinition(name) && !factory.containsSingleton(name))
                    documents.complete = false;
            }
        }
        if (names.length > MAX_SINGLETONS) documents.complete = false;
        for (int i = 0; i < Math.min(names.length, MAX_SINGLETONS); i++) {
            Object value = singletons.containsSingleton(names[i]) ? singletons.getSingleton(names[i]) : null;
            if (value == null) continue;
            if (RESOURCES.contains(value.getClass().getName())) {
                readResource(value, documents);
            } else if (GROUP_RESOURCES.contains(value.getClass().getName())) {
                Object grouped = field(value, "groupedOpenApiResources");
                if (!(grouped instanceof Map<?, ?> map) || map.size() > MAX_DOCUMENTS) {
                    documents.complete = false;
                    continue;
                }
                for (Object resource : map.values()) {
                    if (resource == null
                            || !RESOURCES.contains(resource.getClass().getName())) {
                        documents.complete = false;
                    } else {
                        readResource(resource, documents);
                    }
                }
            }
        }
        documents.complete &= documents.available;
        return documents;
    }

    private static void readResource(Object resource, Documents documents) {
        if (++documents.count > MAX_DOCUMENTS) {
            documents.complete = false;
            return;
        }
        Object service = field(resource, "openAPIService");
        if (service == null || !service.getClass().getName().equals("org.springdoc.core.service.OpenAPIService")) {
            documents.complete = false;
            return;
        }
        Object cached = field(service, "cachedOpenAPI");
        if (!(cached instanceof Map<?, ?> map)) {
            documents.complete = false;
            return;
        }
        List<?> models;
        synchronized (map) {
            if (map.isEmpty() || map.size() > MAX_DOCUMENTS) {
                documents.complete = false;
                return;
            }
            models = new ArrayList<>(map.values());
        }
        for (Object model : models) readModel(model, documents);
    }

    private static void readModel(Object model, Documents documents) {
        if (model == null || !model.getClass().getName().equals("io.swagger.v3.oas.models.OpenAPI")) {
            documents.complete = false;
            return;
        }
        Object paths = field(model, "paths");
        if (paths == UNREADABLE) {
            documents.complete = false;
            return;
        }
        if (paths == null) {
            documents.available = true;
            return;
        }
        if (!paths.getClass().getName().equals("io.swagger.v3.oas.models.Paths") || !(paths instanceof Map<?, ?> map)) {
            documents.complete = false;
            return;
        }
        documents.available = true;
        if (map.size() > MAX_PATHS) {
            documents.complete = false;
            return;
        }
        for (var entry : map.entrySet()) {
            Object item = entry.getValue();
            if (!(entry.getKey() instanceof String path)
                    || path.length() > 2048
                    || item == null
                    || !item.getClass().getName().equals("io.swagger.v3.oas.models.PathItem")) {
                documents.complete = false;
                continue;
            }
            Object reference = field(item, "$ref");
            if (reference != null) documents.complete = false;
            for (String method : METHODS) {
                Object operation = field(item, method);
                if (operation == UNREADABLE) documents.complete = false;
                else if (operation != null)
                    documents.operations.add(new Operation(method.toUpperCase(java.util.Locale.ROOT), path));
            }
        }
    }

    private static Object field(Object target, String name) {
        if (target == null) return UNREADABLE;
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                if (!field.trySetAccessible()) return UNREADABLE;
                return field.get(target);
            } catch (NoSuchFieldException ex) {
                // Continue through the framework resource's own superclasses.
            } catch (IllegalAccessException | RuntimeException | LinkageError ex) {
                return UNREADABLE;
            }
        }
        return UNREADABLE;
    }

    private static final class Documents {
        private final Set<Operation> operations = new LinkedHashSet<>();
        private boolean available;
        private boolean complete = true;
        private int count;
    }
}
