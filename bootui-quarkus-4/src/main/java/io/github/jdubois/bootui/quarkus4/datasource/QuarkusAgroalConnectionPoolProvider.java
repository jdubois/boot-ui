package io.github.jdubois.bootui.quarkus4.datasource;

import io.agroal.api.AgroalDataSource;
import io.agroal.api.AgroalDataSourceMetrics;
import io.agroal.api.configuration.AgroalConnectionFactoryConfiguration;
import io.agroal.api.configuration.AgroalConnectionPoolConfiguration;
import io.agroal.api.configuration.AgroalDataSourceConfiguration;
import io.github.jdubois.bootui.engine.databaseadvisor.DriverSettingCatalog;
import io.github.jdubois.bootui.engine.datasource.PhysicalDataSources;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import io.github.jdubois.bootui.spi.ConnectionPoolSnapshot;
import io.github.jdubois.bootui.spi.PoolConfigMapping;
import io.quarkus.agroal.runtime.AgroalDataSourceUtil;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ClientProxy;
import io.quarkus.arc.InjectableBean;
import io.quarkus.arc.InjectableContext;
import io.quarkus.datasource.common.runtime.DataSourceUtil;
import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.config.ConfigValue;

/**
 * Quarkus/Agroal binding of the {@link ConnectionPoolProvider} SPI: it enumerates the application's active
 * Agroal datasources and maps each pool's {@code io.agroal.api} configuration and live
 * {@link AgroalDataSourceMetrics} onto the framework-neutral {@link ConnectionPoolInfo} the engine assembles.
 *
 * <p>It is the <strong>sole</strong> importer of the {@code io.agroal.*} API in BootUI and is constructed only
 * by {@link io.github.jdubois.bootui.quarkus4.BootUiAgroalProducer}, which the deployment processor excludes
 * from bean discovery unless the {@code AGROAL} capability is present (R2) — so the {@code io.agroal} types are
 * never linked in a datasource-absent application.</p>
 *
 * <p>The shared DTO types are HikariCP-named for historical reasons; their fields are generic pool metrics and each
 * pool reports {@code implementation=Agroal}. The mapping: active←{@code activeCount}, idle←{@code availableCount},
 * total←active+idle, pending←{@code awaitingCount}; connection timeout←acquisition timeout, idle timeout←reap
 * timeout, plus max-lifetime (zero, Agroal's default, means no limit), min-size and max-size. Agroal has no
 * faithful analogue of HikariCP's per-call validation timeout, keepalive interval, or read-only flag, so those
 * are {@code null} (the UI renders "—"); the JDBC driver class is often unknown at runtime and is then
 * {@code null}.</p>
 *
 * <p>Live counts are only available when {@code quarkus.datasource.jdbc.metrics.enabled=true}: when metrics are
 * disabled the configuration still renders, but the snapshot is {@code null}, the pool is marked unavailable,
 * and a specific reason points the operator at the metrics flag.</p>
 */
public final class QuarkusAgroalConnectionPoolProvider implements ConnectionPoolProvider {

    private static final String METRICS_DISABLED_REASON =
            "Pool metrics are disabled; set quarkus.datasource.jdbc.metrics.enabled=true to see live connection counts";
    private static final String QUARKUS_RELOAD_REQUIREMENT =
            "Requires a Quarkus live reload in dev mode or an application restart for packaged runs;"
                    + " quarkus.datasource.*.jdbc.max-size is applied when Agroal initializes.";
    private static final Pattern SIMPLE_DS_SEGMENT = Pattern.compile("^[A-Za-z0-9_-]+$");
    private static final Pattern QUOTABLE_DS_SEGMENT = Pattern.compile("^[A-Za-z0-9_.-]+$");

    private final Supplier<Iterable<String>> activeNamesSupplier;
    private final Supplier<Config> configSupplier;

    public QuarkusAgroalConnectionPoolProvider() {
        this(AgroalDataSourceUtil::activeDataSourceNames, ConfigProvider::getConfig);
    }

    QuarkusAgroalConnectionPoolProvider(
            Supplier<Iterable<String>> activeNamesSupplier, Supplier<Config> configSupplier) {
        this.activeNamesSupplier = activeNamesSupplier;
        this.configSupplier = configSupplier;
    }

    @Override
    public List<ConnectionPoolInfo> pools() {
        List<ConnectionPoolInfo> pools = new ArrayList<>();
        for (String name : AgroalDataSourceUtil.activeDataSourceNames()) {
            Optional<AgroalDataSource> dataSource = dataSourceIfActive(name);
            dataSource.ifPresent(agroal -> pools.add(toInfo(name, agroal)));
        }
        return pools;
    }

    /**
     * Matches {@code dataSource} to an active Agroal datasource by identity, after looking through BootUI's SQL
     * Trace proxy and the CDI client proxy around each active Agroal datasource. Hibernate ORM is handed the
     * contextual Agroal datasource, so that is the physical pool; any other datasource, or one that matches no active
     * pool, is not attributed. Nothing here borrows a connection, and an active datasource the container has not yet
     * created is left uncreated.
     */
    @Override
    public Optional<ConnectionPoolInfo> poolFor(DataSource dataSource) {
        if (dataSource == null) {
            return Optional.empty();
        }
        DataSource physical = PhysicalDataSources.physical(dataSource, ClientProxy::unwrap);
        List<ConnectionPoolInfo> matches = new ArrayList<>();
        for (String name : AgroalDataSourceUtil.activeDataSourceNames()) {
            // The active datasource is a CDI client proxy; Hibernate holds the contextual Agroal instance behind it.
            dataSourceIfActive(name)
                    .filter(agroal -> existingInstance(agroal) == physical)
                    .ifPresent(agroal -> matches.add(toInfo(name, agroal)));
        }
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    /**
     * Each active Agroal datasource's JDBC properties ({@code quarkus.datasource.jdbc.additional-jdbc-properties.*}),
     * reduced to the driver-setting allow-list so a credential passed to the driver is never read into a value.
     */
    @Override
    public Map<String, Map<String, String>> driverProperties() {
        Map<String, Map<String, String>> properties = new LinkedHashMap<>();
        for (String name : AgroalDataSourceUtil.activeDataSourceNames()) {
            dataSourceIfActive(name).ifPresent(agroal -> {
                try {
                    AgroalConnectionFactoryConfiguration factory = agroal.getConfiguration()
                            .connectionPoolConfiguration()
                            .connectionFactoryConfiguration();
                    if (factory.jdbcUrl() == null || factory.jdbcUrl().isBlank()) {
                        // Not URL-configured: the driver's settings are not described by these properties.
                        return;
                    }
                    properties.put(displayName(name), DriverSettingCatalog.allowListed(factory.jdbcProperties()));
                } catch (RuntimeException ex) {
                    // A pool that cannot report its driver properties contributes no evidence.
                }
            });
        }
        return properties;
    }

    @Override
    public PoolConfigMapping configMapping(ConnectionPoolInfo pool) {
        String name = pool == null ? null : pool.beanName();
        if (name == null || name.isBlank()) {
            return new PoolConfigMapping(
                    "quarkus",
                    false,
                    null,
                    null,
                    "Quarkus datasource name is unavailable.",
                    QUARKUS_RELOAD_REQUIREMENT);
        }
        if (Boolean.FALSE.equals(pool.poolingEnabled())) {
            return new PoolConfigMapping(
                    "quarkus",
                    false,
                    null,
                    null,
                    "Connection pooling is disabled for Quarkus datasource '" + name + "' (pooling-enabled=false).",
                    QUARKUS_RELOAD_REQUIREMENT);
        }
        List<String> rawMatches = matchingActiveNames(name);
        if (rawMatches.size() > 1) {
            return new PoolConfigMapping(
                    "quarkus",
                    false,
                    null,
                    null,
                    "Both the unnamed default Quarkus datasource and a named '"
                            + name
                            + "' datasource are active, so BootUI omits an application.properties snippet rather than"
                            + " targeting the wrong pool.",
                    QUARKUS_RELOAD_REQUIREMENT);
        }
        String rawName = rawMatches.size() == 1 ? rawMatches.get(0) : null;
        boolean unnamedDefault = rawName != null
                ? DataSourceUtil.isDefault(rawName)
                : ("default".equals(name) || DataSourceUtil.isDefault(name));
        if (unnamedDefault) {
            String key = "quarkus.datasource.jdbc.max-size";
            return new PoolConfigMapping(
                    "quarkus",
                    true,
                    key,
                    "# Quarkus: default JDBC datasource",
                    appendConfigSourceNote("Verified Quarkus default Agroal JDBC datasource property.", key),
                    QUARKUS_RELOAD_REQUIREMENT);
        }
        String trimmed = (rawName != null ? rawName : name).strip();
        if (!QUOTABLE_DS_SEGMENT.matcher(trimmed).matches()) {
            return new PoolConfigMapping(
                    "quarkus",
                    false,
                    null,
                    null,
                    "Datasource name '" + trimmed + "' contains characters that cannot be safely formatted as an"
                            + " unescaped MicroProfile Config key.",
                    QUARKUS_RELOAD_REQUIREMENT);
        }
        boolean useQuotes = !SIMPLE_DS_SEGMENT.matcher(trimmed).matches() || prefersQuotedNamedKey(trimmed);
        String segment = useQuotes ? "\"" + trimmed + "\"" : trimmed;
        String key = "quarkus.datasource." + segment + ".jdbc.max-size";
        return new PoolConfigMapping(
                "quarkus",
                true,
                key,
                "# Quarkus: JDBC datasource '" + trimmed + "'",
                appendConfigSourceNote(
                        "Verified Quarkus named Agroal JDBC datasource property for '" + trimmed + "'.", key),
                QUARKUS_RELOAD_REQUIREMENT);
    }

    @Override
    public boolean isCheckoutCaptureSupported(ConnectionPoolInfo pool) {
        String name = pool == null ? null : pool.beanName();
        if (name == null || name.isBlank()) {
            return false;
        }
        List<String> rawMatches = matchingActiveNames(name);
        if (rawMatches.size() > 1) {
            return false;
        }
        if (rawMatches.size() == 1) {
            return DataSourceUtil.isDefault(rawMatches.get(0));
        }
        return "default".equals(name) || DataSourceUtil.isDefault(name);
    }

    private List<String> matchingActiveNames(String displayOrRawName) {
        List<String> matches = new ArrayList<>();
        try {
            Iterable<String> active = activeNamesSupplier.get();
            if (active == null) {
                return matches;
            }
            for (String candidate : active) {
                if (candidate == null) {
                    continue;
                }
                if (candidate.equals(displayOrRawName) || displayName(candidate).equals(displayOrRawName)) {
                    matches.add(candidate);
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to explicit name inspection when Arc is not running.
        }
        return matches;
    }

    private String appendConfigSourceNote(String baseNote, String key) {
        try {
            Config cfg = configSupplier.get();
            if (cfg == null) {
                return baseNote;
            }
            ConfigValue cv = cfg.getConfigValue(key);
            if (cv != null
                    && cv.getValue() != null
                    && cv.getSourceName() != null
                    && !cv.getSourceName().isBlank()) {
                return baseNote
                        + " Current setting comes from "
                        + cv.getSourceName()
                        + "; profile-scoped keys (such as %dev.) or environment variables override plain"
                        + " application.properties entries.";
            }
        } catch (RuntimeException ignored) {
            // Source metadata is optional context.
        }
        return baseNote;
    }

    private boolean prefersQuotedNamedKey(String name) {
        try {
            var cfg = configSupplier.get();
            if (cfg == null) {
                return false;
            }
            String quotedPrefix = "quarkus.datasource.\"" + name + "\".";
            for (String prop : cfg.getPropertyNames()) {
                if (prop != null && prop.startsWith(quotedPrefix)) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to standard unquoted syntax for simple datasource names.
        }
        return false;
    }

    /**
     * The contextual instance behind a CDI client proxy only when the container already created it, so matching one
     * pool never instantiates (and possibly opens connections for) another active datasource.
     */
    private static DataSource existingInstance(DataSource candidate) {
        if (!(candidate instanceof ClientProxy proxy)) {
            return candidate;
        }
        try {
            InjectableBean<?> bean = proxy.arc_bean();
            InjectableContext context = Arc.container().getActiveContext(bean.getScope());
            return context != null && context.get(bean) instanceof DataSource existing ? existing : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Optional<AgroalDataSource> dataSourceIfActive(String name) {
        try {
            return AgroalDataSourceUtil.dataSourceIfActive(name);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private ConnectionPoolInfo toInfo(String dataSourceName, AgroalDataSource dataSource) {
        String displayName = displayName(dataSourceName);

        AgroalDataSourceConfiguration config = dataSource.getConfiguration();
        AgroalConnectionPoolConfiguration poolConfig = config.connectionPoolConfiguration();
        AgroalConnectionFactoryConfiguration factoryConfig = poolConfig.connectionFactoryConfiguration();

        String jdbcUrl = factoryConfig.jdbcUrl();
        String username = principalName(factoryConfig.principal());
        String driverClassName = factoryConfig.connectionProviderClass() == null
                ? null
                : factoryConfig.connectionProviderClass().getName();
        int minimumIdle = poolConfig.minSize();
        int maximumPoolSize = poolConfig.maxSize();
        Long connectionTimeout = millis(poolConfig.acquisitionTimeout());
        Long idleTimeout = millis(poolConfig.reapTimeout());
        Long maxLifetime = millis(poolConfig.maxLifetime());
        boolean autoCommit = factoryConfig.autoCommit();
        Boolean poolingEnabled = config.dataSourceImplementation() == null
                ? null
                : config.dataSourceImplementation()
                        != AgroalDataSourceConfiguration.DataSourceImplementation.AGROAL_POOLLESS;
        Long backgroundValidation = millis(poolConfig.validationTimeout());
        Long foregroundValidation = millis(poolConfig.idleValidationTimeout());
        Boolean validateOnBorrow = poolConfig.validateOnBorrow();
        String transactionRequirement = poolConfig.transactionRequirement() == null
                ? null
                : poolConfig.transactionRequirement().name();

        ConnectionPoolSnapshot snapshot = snapshotOf(config, dataSource);
        boolean available = snapshot != null;
        String unavailableReason = available ? null : METRICS_DISABLED_REASON;

        return new ConnectionPoolInfo(
                displayName,
                displayName,
                ConnectionPoolInfo.AGROAL,
                jdbcUrl,
                username,
                driverClassName,
                minimumIdle,
                maximumPoolSize,
                connectionTimeout,
                idleTimeout,
                maxLifetime,
                null,
                null,
                null,
                autoCommit,
                available,
                unavailableReason,
                snapshot,
                poolingEnabled,
                backgroundValidation,
                foregroundValidation,
                validateOnBorrow,
                null,
                transactionRequirement);
    }

    private ConnectionPoolSnapshot snapshotOf(AgroalDataSourceConfiguration config, AgroalDataSource dataSource) {
        if (!config.metricsEnabled()) {
            return null;
        }
        try {
            AgroalDataSourceMetrics metrics = dataSource.getMetrics();
            int active = (int) metrics.activeCount();
            int idle = (int) metrics.availableCount();
            int pending = (int) metrics.awaitingCount();
            return new ConnectionPoolSnapshot(System.currentTimeMillis(), active, idle, active + idle, pending);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private String displayName(String dataSourceName) {
        return DataSourceUtil.isDefault(dataSourceName) ? "default" : dataSourceName;
    }

    private String principalName(Principal principal) {
        return principal == null ? null : principal.getName();
    }

    private Long millis(Duration duration) {
        return duration == null ? null : duration.toMillis();
    }
}
