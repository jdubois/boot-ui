package io.github.jdubois.bootui.quarkus.restapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.engine.quarkussecurity.QuarkusApiExposure;
import io.github.jdubois.bootui.quarkus.security.QuarkusSecuritySnapshotProviderImpl;
import io.github.jdubois.bootui.spi.RestApiExposureProvider;
import io.quarkus.arc.Arc;
import jakarta.enterprise.context.ApplicationScoped;
import java.lang.reflect.Field;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.microprofile.config.Config;

/** Reads materialized SmallRye documents without generating them or invoking per-request filters. */
public final class QuarkusApiExposureProvider implements RestApiExposureProvider {
    private static final String SERVICE = "io.quarkus.smallrye.openapi.runtime.OpenApiDocumentService";
    private static final Object UNREADABLE = new Object();
    private static final int MAX_DOCUMENTS = 128;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PATHS = 10000;
    private static final List<String> METHODS =
            List.of("get", "post", "put", "patch", "delete", "head", "options", "trace");
    private final Config config;

    public QuarkusApiExposureProvider(Config config) {
        this.config = config;
    }

    @Override
    public Observation observe(List<MappingDto> routes) {
        Documents documents = documents();
        Map<Operation, Authentication> access;
        boolean securityFailed = false;
        try {
            access = QuarkusApiExposure.authentication(
                    new QuarkusSecuritySnapshotProviderImpl(config).snapshot(), routes);
        } catch (RuntimeException | LinkageError ex) {
            access = Map.of();
            securityFailed = true;
        }
        String limitation = "Routes are build-time JAX-RS declarations, not a complete live route table. "
                + (documents.available
                        ? documents.complete
                                ? "Authentication is based on supported permission and annotation metadata."
                                : "Some OpenAPI documents are not materialized or use request filters; missing operations are unknown."
                        : "No materialized in-process OpenAPI document is available; missing operations are not treated as undocumented.");
        if (securityFailed) limitation += " Security observations could not be collected.";
        return new Observation(documents.available, documents.complete, documents.operations, access, limitation);
    }

    private static Documents documents() {
        Documents documents = new Documents();
        try {
            Class<?> type = Class.forName(SERVICE, false, Thread.currentThread().getContextClassLoader());
            var container = Arc.container();
            if (container == null) return documents;
            var handle = container.instance(type);
            if (!handle.isAvailable()) return documents;
            var context = container.getActiveContext(ApplicationScoped.class);
            Object service = context == null ? null : context.get(handle.getBean());
            if (service == null || service.getClass() != type) return documents;
            Object holders = field(service, "documentHolders");
            if (!(holders instanceof Map<?, ?> map) || map.size() > MAX_DOCUMENTS) return documents;
            for (Object holder : map.values()) readHolder(holder, documents);
            documents.complete &= documents.available;
        } catch (ClassNotFoundException ex) {
            documents.complete = false;
        } catch (RuntimeException | LinkageError ex) {
            documents.complete = false;
        }
        return documents;
    }

    private static void readHolder(Object holder, Documents documents) {
        if (holder == null || !holder.getClass().getName().equals(SERVICE + "$StaticDocument")) {
            documents.complete = false;
            return;
        }
        // Quarkus 3.33 LTS stores the rendered bytes directly; newer releases defer them behind "formats".
        Object raw = field(holder, "jsonDocument");
        if (raw == UNREADABLE) {
            Object deferred = field(holder, "formats");
            if (deferred == UNREADABLE || field(deferred, "loader") != null) {
                documents.complete = false;
                return;
            }
            raw = field(field(deferred, "materialized"), "json");
        }
        if (!(raw instanceof byte[] bytes) || bytes.length == 0 || bytes.length > MAX_BYTES) {
            documents.complete = false;
            return;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(bytes);
            if (root == null || !root.isObject()) {
                documents.complete = false;
                return;
            }
            JsonNode paths = root.get("paths");
            if (paths == null || paths.isNull()) {
                documents.available = true;
                return;
            }
            if (!paths.isObject() || paths.size() > MAX_PATHS) {
                documents.complete = false;
                return;
            }
            documents.available = true;
            for (Map.Entry<String, JsonNode> entry : paths.properties()) {
                String path = entry.getKey();
                JsonNode item = entry.getValue();
                if (path.length() > 2048 || item == null || !item.isObject() || item.has("$ref")) {
                    documents.complete = false;
                    continue;
                }
                for (String method : METHODS) {
                    if (item.has(method))
                        documents.operations.add(new Operation(method.toUpperCase(java.util.Locale.ROOT), path));
                }
            }
        } catch (java.io.IOException | RuntimeException ex) {
            documents.complete = false;
        }
    }

    private static Object field(Object target, String name) {
        if (target == null || target == UNREADABLE) return UNREADABLE;
        try {
            Field field = target.getClass().getDeclaredField(name);
            if (!field.trySetAccessible()) return UNREADABLE;
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return UNREADABLE;
        }
    }

    private static final class Documents {
        private final Set<Operation> operations = new LinkedHashSet<>();
        private boolean available;
        private boolean complete = true;
    }
}
