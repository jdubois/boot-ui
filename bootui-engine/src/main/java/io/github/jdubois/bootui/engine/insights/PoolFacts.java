package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.engine.journal.ComparabilityFacts;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Secret-free configuration and live-counter facts for one JDBC connection pool, keyed by its canonical datasource
 * name. Normalizes Quarkus's internal default datasource token ({@code "<default>"}) to {@code "default"} so SQL Trace
 * connection events, {@link ConnectionPoolProvider}, and UI deep links resolve the same pool identity.
 */
public record PoolFacts(
        String canonicalName,
        Integer maximumPoolSize,
        Long connectionTimeoutMs,
        boolean coLocatedDatabase,
        Integer liveActiveConnections) {

    /** Quarkus's internal name for the unnamed default Agroal datasource. */
    public static final String QUARKUS_DEFAULT_TOKEN = "<default>";

    /** Canonical rendered name for the unnamed default datasource. */
    public static final String DEFAULT_DATASOURCE = "default";

    public PoolFacts {
        canonicalName = canonicalizeDataSourceName(canonicalName);
        if (maximumPoolSize != null && maximumPoolSize <= 0) {
            maximumPoolSize = null;
        }
        // Both HikariCP and Agroal use 0 to mean acquisition timeout disabled (infinite wait).
        if (connectionTimeoutMs != null && connectionTimeoutMs <= 0L) {
            connectionTimeoutMs = null;
        }
        if (liveActiveConnections != null && liveActiveConnections < 0) {
            liveActiveConnections = null;
        }
    }

    /** Maps {@code "<default>"} to {@code "default"}, trimming surrounding whitespace when non-null. */
    public static String canonicalizeDataSourceName(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        return QUARKUS_DEFAULT_TOKEN.equals(trimmed) ? DEFAULT_DATASOURCE : trimmed;
    }

    /**
     * Resolves {@link PoolFacts} from {@code provider}, falling back to {@code fallbackSizes} (such as reflective bean
     * lookup or test overrides) when {@code provider} has no matching pool.
     */
    public static Function<String, PoolFacts> fromProvider(
            ConnectionPoolProvider provider, Function<String, Integer> fallbackSizes) {
        return rawName -> {
            String canonical = canonicalizeDataSourceName(rawName);
            if (canonical == null) {
                return null;
            }
            if (provider != null) {
                try {
                    List<ConnectionPoolInfo> pools = provider.existingPools();
                    if (pools != null) {
                        for (ConnectionPoolInfo pool : pools) {
                            if (pool != null && matches(canonical, pool)) {
                                Integer max = pool.maximumPoolSize() > 0 ? pool.maximumPoolSize() : null;
                                if (max == null && fallbackSizes != null) {
                                    max = lookupSize(fallbackSizes, rawName, canonical);
                                }
                                Long timeout = pool.connectionTimeoutMs() != null && pool.connectionTimeoutMs() > 0L
                                        ? pool.connectionTimeoutMs()
                                        : null;
                                boolean coLocated = ComparabilityFacts.isCoLocatedUrl(pool.jdbcUrl());
                                Integer liveActive = pool.available()
                                                && pool.snapshot() != null
                                                && pool.snapshot().active() >= 0
                                        ? pool.snapshot().active()
                                        : null;
                                return new PoolFacts(canonical, max, timeout, coLocated, liveActive);
                            }
                        }
                    }
                } catch (RuntimeException ignored) {
                    // Fall back to size-only lookup if the provider fails.
                }
            }
            Integer fallbackMax = lookupSize(fallbackSizes, rawName, canonical);
            return fallbackMax == null ? null : new PoolFacts(canonical, fallbackMax, null, false, null);
        };
    }

    /**
     * Snapshot of positive maximum pool sizes from {@code provider} for durable run metadata persistence, registering
     * both {@code "default"} and {@code "<default>"} when a default pool is present so historical events match before
     * or after canonicalization.
     */
    public static Map<String, Integer> sizesMap(ConnectionPoolProvider provider) {
        if (provider == null) {
            return Map.of();
        }
        try {
            List<ConnectionPoolInfo> pools = provider.existingPools();
            if (pools == null || pools.isEmpty()) {
                return Map.of();
            }
            Map<String, Integer> sizes = new LinkedHashMap<>();
            for (ConnectionPoolInfo pool : pools) {
                if (pool == null || pool.maximumPoolSize() <= 0) {
                    continue;
                }
                int max = pool.maximumPoolSize();
                String bean = canonicalizeDataSourceName(pool.beanName());
                if (bean != null) {
                    sizes.putIfAbsent(bean, max);
                    if (DEFAULT_DATASOURCE.equals(bean)) {
                        sizes.putIfAbsent(QUARKUS_DEFAULT_TOKEN, max);
                    }
                }
                String poolName = canonicalizeDataSourceName(pool.poolName());
                if (poolName != null) {
                    sizes.putIfAbsent(poolName, max);
                    if (DEFAULT_DATASOURCE.equals(poolName)) {
                        sizes.putIfAbsent(QUARKUS_DEFAULT_TOKEN, max);
                    }
                }
            }
            return Map.copyOf(sizes);
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }

    private static boolean matches(String canonicalTarget, ConnectionPoolInfo pool) {
        return canonicalTarget.equals(canonicalizeDataSourceName(pool.beanName()))
                || canonicalTarget.equals(canonicalizeDataSourceName(pool.poolName()));
    }

    private static Integer lookupSize(Function<String, Integer> sizes, String rawName, String canonicalName) {
        if (sizes == null) {
            return null;
        }
        try {
            Integer direct = rawName == null ? null : sizes.apply(rawName);
            if (direct != null && direct > 0) {
                return direct;
            }
            if (!canonicalName.equals(rawName)) {
                Integer byCanonical = sizes.apply(canonicalName);
                if (byCanonical != null && byCanonical > 0) {
                    return byCanonical;
                }
            }
            if (DEFAULT_DATASOURCE.equals(canonicalName)) {
                Integer byQuarkusDefault = sizes.apply(QUARKUS_DEFAULT_TOKEN);
                if (byQuarkusDefault != null && byQuarkusDefault > 0) {
                    return byQuarkusDefault;
                }
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }
}
