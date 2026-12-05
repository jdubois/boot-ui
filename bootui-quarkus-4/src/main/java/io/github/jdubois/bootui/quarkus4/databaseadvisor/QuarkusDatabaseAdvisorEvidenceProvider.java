package io.github.jdubois.bootui.quarkus4.databaseadvisor;

import io.github.jdubois.bootui.engine.databaseadvisor.DefaultDatabaseAdvisorEvidenceProvider;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.BeanManager;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;

/**
 * Quarkus binding of the {@link DatabaseAdvisorEvidenceProvider} SPI. It only says where to find the datasources (through
 * {@link QuarkusDatabaseAdvisorDataSourceProvider}), the optional pool provider and the optional Hibernate observation
 * source; attribution and batching live in the engine's {@link DefaultDatabaseAdvisorEvidenceProvider}.
 *
 * <p>It is constructed directly by the always-produced scanner and imports neither Agroal nor Hibernate ORM: the
 * {@link ConnectionPoolProvider} is produced only with the {@code AGROAL} capability and the
 * {@link HibernateAdvisorObservationSource} only with {@code HIBERNATE_ORM}, each read through an {@link Instance}
 * that is unsatisfied (or ambiguous) when absent, which means no evidence rather than a failure or a guess.</p>
 */
public final class QuarkusDatabaseAdvisorEvidenceProvider implements DatabaseAdvisorEvidenceProvider {

    private final DefaultDatabaseAdvisorEvidenceProvider delegate;
    private final Config config;

    public QuarkusDatabaseAdvisorEvidenceProvider(
            Instance<DataSource> dataSources,
            BeanManager beanManager,
            Instance<ConnectionPoolProvider> pools,
            Instance<HibernateAdvisorObservationSource> hibernate) {
        this(dataSources, beanManager, pools, hibernate, resolveGlobalConfig());
    }

    public QuarkusDatabaseAdvisorEvidenceProvider(
            Instance<DataSource> dataSources,
            BeanManager beanManager,
            Instance<ConnectionPoolProvider> pools,
            Instance<HibernateAdvisorObservationSource> hibernate,
            Config config) {
        QuarkusDatabaseAdvisorDataSourceProvider provider =
                new QuarkusDatabaseAdvisorDataSourceProvider(dataSources, beanManager);
        this.delegate = new DefaultDatabaseAdvisorEvidenceProvider(
                () -> provider.discover().dataSources(), () -> resolved(pools), () -> resolved(hibernate));
        this.config = config;
    }

    private static Config resolveGlobalConfig() {
        try {
            return ConfigProvider.getConfig();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static <T> T resolved(Instance<T> instance) {
        return instance != null && instance.isResolvable() ? instance.get() : null;
    }

    @Override
    public List<DataSourceConfiguration> dataSourceConfigurations() {
        List<DataSourceConfiguration> configurations = delegate.dataSourceConfigurations();
        if (config == null || configurations.isEmpty()) {
            return configurations;
        }
        return configurations.stream().map(this::withConfigFallback).toList();
    }

    private DataSourceConfiguration withConfigFallback(DataSourceConfiguration configuration) {
        PoolSettings pool = configuration.pool();
        if (pool == null
                || !ConnectionPoolInfo.AGROAL.equals(pool.implementation())
                || pool.transactionRequirement() != null) {
            return configuration;
        }
        String requirement = resolveTransactionRequirement(configuration.dataSourceName());
        if (requirement == null) {
            return configuration;
        }
        PoolSettings enriched = new PoolSettings(
                pool.implementation(),
                pool.maximumPoolSize(),
                pool.minimumIdle(),
                pool.idleTimeoutMs(),
                pool.maxLifetimeMs(),
                pool.keepaliveTimeMs(),
                pool.connectionTimeoutMs(),
                pool.validationTimeoutMs(),
                pool.poolingEnabled(),
                pool.backgroundValidationMs(),
                pool.foregroundValidationMs(),
                pool.validateOnBorrow(),
                pool.connectionTestQueryInvalid(),
                requirement);
        return new DataSourceConfiguration(
                configuration.dataSourceName(),
                enriched,
                configuration.driverProperties(),
                configuration.driverPropertiesKnown());
    }

    private String resolveTransactionRequirement(String dataSourceName) {
        if (config == null || dataSourceName == null) {
            return null;
        }
        List<String> keys = "default".equals(dataSourceName)
                ? List.of("quarkus.datasource.jdbc.transaction-requirement")
                : List.of(
                        "quarkus.datasource.\"" + dataSourceName + "\".jdbc.transaction-requirement",
                        "quarkus.datasource." + dataSourceName + ".jdbc.transaction-requirement");
        try {
            for (String key : keys) {
                String value = config.getOptionalValue(key, String.class).orElse(null);
                if (value != null && !value.isBlank()) {
                    return value.trim();
                }
            }
            return "OFF";
        } catch (RuntimeException ex) {
            return null;
        }
    }

    @Override
    public List<String> activeProfiles() {
        if (config == null) {
            return List.of();
        }
        try {
            List<String> profiles =
                    config.unwrap(io.smallrye.config.SmallRyeConfig.class).getProfiles();
            if (profiles != null && !profiles.isEmpty()) {
                return List.copyOf(profiles);
            }
        } catch (RuntimeException | LinkageError ex) {
            // Fall back to quarkus.profile when Config is a test double that does not unwrap to SmallRyeConfig.
        }
        try {
            return Arrays.stream(config.getOptionalValue("quarkus.profile", String.class)
                            .orElse("")
                            .split(","))
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .toList();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    @Override
    public Map<String, JdbcBatching> jdbcBatching() {
        return delegate.jdbcBatching();
    }

    @Override
    public Map<String, String> entityDataSources() {
        return delegate.entityDataSources();
    }
}
