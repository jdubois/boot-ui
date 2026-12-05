package io.github.jdubois.bootui.autoconfigure.spring;

import java.util.List;
import java.util.Map;

/**
 * Immutable Spring-local input facts with scan-local evaluation accounting. Missing entries are
 * UNKNOWN, never inferred defaults. Values are fixed classifications or bounded framework metadata,
 * not application property values.
 */
record SpringObservations(
        Map<Fact, Object> facts, List<String> incomplete, SpringEvaluation evaluation, boolean inventoryAvailable) {
    SpringObservations(Map<Fact, Object> facts, List<String> incomplete) {
        this(facts, incomplete, new SpringEvaluation(), true);
    }

    enum Fact {
        OVERRIDING,
        CIRCULAR,
        ASYNC_SELECTION,
        ASYNC_QUEUE_CAPACITY,
        ASYNC_UNREACHABLE_MAX_POOL_SIZE,
        ASYNC_NON_POOL,
        ASYNC_QUALIFIED_ONLY,
        SCHEDULER_POOL_SIZE,
        SCHEDULER_NON_POOL,
        SCHEDULED_TASK_COUNT,
        BOOT_WEB_SERVER,
        JACKSON3_CONFIGURATION,
        HTTP_CLIENT_DEFAULTS,
        HTTP_SERVICE_GROUPS,
        HTTP_CLIENTS_ABSENT,
        BOOT_ERROR_HANDLING,
        BOOT_CODEC_CONFIGURATION,
        CODEC_LIMIT,
        OSIV,
        JDBC_KIND,
        JDBC_IN_MEMORY_DETAILS,
        JDBC_INCOMPLETE,
        R2DBC_KIND,
        ENDPOINTS,
        TOMCAT_VIRTUAL_EXECUTOR,
        JACKSON2_AUTOCONFIGURATION,
        PROPERTIES_MIGRATOR,
        JAVA_FEATURE_VERSION,
        MULTIPART_MAX_REQUEST_SIZE,
        MULTIPART_MAX_FILE_SIZE,
        MULTIPART_DISABLED,
        APPLICATION_SECURITY_CHAIN,
        BEAN_INDEX_INCOMPLETE,
        TASK_EXECUTION_PROPERTIES,
        BOOT_VIRTUAL_TASK_EXECUTOR,
        BOOT_VIRTUAL_TASK_SCHEDULER,
        SPRING_BOOT_VERSION,
        HIKARI_DATASOURCE,
        HIKARI_VERSION
    }

    enum AsyncSelection {
        FRAMEWORK_FALLBACK,
        SELECTED,
        AMBIGUOUS
    }

    /**
     * A non-null registration is observed presence, null with complete coverage is confirmed
     * absence, and null with incomplete coverage is unknown. Presence survives incomplete discovery.
     */
    record OsivObservation(String registration, boolean complete) {}

    SpringObservations {
        facts = Map.copyOf(facts);
        incomplete = List.copyOf(incomplete);
    }

    static SpringObservations unknown() {
        return new SpringObservations(Map.of(), List.of(), new SpringEvaluation(), false);
    }

    <T> T get(Fact fact, Class<T> type) {
        Object value = facts.get(fact);
        return type.isInstance(value) ? type.cast(value) : null;
    }

    boolean known(Fact fact) {
        return facts.containsKey(fact);
    }

    boolean yes(Fact fact) {
        return Boolean.TRUE.equals(get(fact, Boolean.class));
    }
}
