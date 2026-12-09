package io.github.jdubois.bootui.autoconfigure.datasource;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.github.jdubois.bootui.autoconfigure.web.HikariDataSourceDiscovery;
import io.github.jdubois.bootui.engine.databaseadvisor.DriverSettingCatalog;
import io.github.jdubois.bootui.engine.datasource.PhysicalDataSources;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import io.github.jdubois.bootui.spi.ConnectionPoolSnapshot;
import io.github.jdubois.bootui.spi.PoolConfigMapping;
import jakarta.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.type.MethodMetadata;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * Spring binding of the {@link ConnectionPoolProvider} SPI: it discovers the application's
 * {@code com.zaxxer.hikari.HikariDataSource} beans (directly, and through proxied/wrapped {@code DataSource}
 * beans) and reads each pool's configuration getters plus the live {@link HikariPoolMXBean} counters.
 *
 * <p>It reads the pool sizing/timeout getters through {@code safeXxx} helpers that report an unreadable setting as
 * {@code null} (or {@code -1} for a pool size), the {@code snapshotOf} MXBean read, and the
 * {@code unavailableReason} text. It returns
 * the <em>raw</em>, unmasked JDBC URL and username; the engine {@code ConnectionPoolService} masks them
 * through the exposure policy, so the Spring panel's wire output is unchanged.</p>
 *
 * <p>It is the sole HikariCP importer on the Spring side and is only constructed in the nested
 * {@code @ConditionalOnClass(HikariDataSource.class)} backend configuration, so {@code com.zaxxer.hikari}
 * types are never linked in a pool-absent application.</p>
 */
public final class SpringConnectionPoolProvider implements ConnectionPoolProvider {

    private static final String SPRING_RELOAD_REQUIREMENT =
            "Requires an application restart (or Spring DevTools restart); Hikari maximumPoolSize bound via"
                    + " @ConfigurationProperties is applied when the datasource initializes.";

    private final ObjectProvider<ListableBeanFactory> beanFactoryProvider;

    public SpringConnectionPoolProvider(ObjectProvider<ListableBeanFactory> beanFactoryProvider) {
        this.beanFactoryProvider = beanFactoryProvider;
    }

    @Override
    public List<ConnectionPoolInfo> pools() {
        ListableBeanFactory factory = beanFactoryProvider.getIfAvailable();
        if (factory == null) {
            return List.of();
        }
        return HikariDataSourceDiscovery.discover(factory).stream()
                .map(this::toInfo)
                .toList();
    }

    @Override
    public List<ConnectionPoolInfo> existingPools() {
        ListableBeanFactory factory = beanFactoryProvider.getIfAvailable();
        if (factory == null) {
            return List.of();
        }
        return HikariDataSourceDiscovery.discoverExisting(factory).stream()
                .map(this::toInfo)
                .toList();
    }

    /**
     * Matches {@code dataSource} to a Hikari pool by identity, after looking through BootUI's SQL Trace proxy,
     * Spring's single-target {@code DataSource} wrappers and static AOP proxies. A wrapper with a second, read-only
     * target, a dynamic AOP target, a routing wrapper, or any other pool library is not a match.
     *
     * <p>Only beans that already exist are read. The pool Hibernate holds is necessarily one of them, so an unrelated
     * lazy datasource is never created, and nothing here borrows a connection.</p>
     */
    @Override
    public Optional<ConnectionPoolInfo> poolFor(DataSource dataSource) {
        ListableBeanFactory factory = beanFactoryProvider.getIfAvailable();
        if (factory == null || dataSource == null) {
            return Optional.empty();
        }
        DataSource physical = PhysicalDataSources.physical(dataSource, SpringConnectionPoolProvider::wrappedTarget);
        if (!(physical instanceof HikariDataSource pool)) {
            return Optional.empty();
        }
        String beanName = existingBeanName(factory, HikariDataSource.class, pool, false);
        if (beanName == null) {
            beanName = existingBeanName(factory, DataSource.class, pool, true);
        }
        if (beanName == null) {
            beanName = existingBeanName(factory, DataSource.class, pool, false);
        }
        return beanName == null
                ? Optional.empty()
                : Optional.of(toInfo(new HikariDataSourceDiscovery.PoolEntry(beanName, pool)));
    }

    /**
     * Each Hikari pool's {@code dataSourceProperties}, reduced to the driver-setting allow-list so a credential the
     * application also passes to the driver ({@code user}, {@code password}, ...) is never read into a value. A pool
     * configured with a {@code DataSource} object or class has no entry: its driver settings are not readable here.
     */
    @Override
    public Map<String, Map<String, String>> driverProperties() {
        ListableBeanFactory factory = beanFactoryProvider.getIfAvailable();
        if (factory == null) {
            return Map.of();
        }
        Map<String, Map<String, String>> properties = new LinkedHashMap<>();
        for (HikariDataSourceDiscovery.PoolEntry entry : HikariDataSourceDiscovery.discover(factory)) {
            try {
                if (entry.dataSource().getDataSource() != null
                        || entry.dataSource().getDataSourceClassName() != null) {
                    // The driver's settings live on that DataSource object (set directly or through its setters),
                    // which neither the URL nor dataSourceProperties describe: unknown, not none.
                    continue;
                }
                properties.put(
                        entry.beanName(),
                        DriverSettingCatalog.allowListed(entry.dataSource().getDataSourceProperties()));
            } catch (RuntimeException ex) {
                // A pool that cannot report its driver properties contributes no evidence.
            }
        }
        return properties;
    }

    @Override
    public PoolConfigMapping configMapping(ConnectionPoolInfo pool) {
        String beanName = pool == null ? null : pool.beanName();
        ListableBeanFactory rawFactory = beanFactoryProvider.getIfAvailable();
        ListableBeanFactory factory =
                rawFactory instanceof org.springframework.context.ConfigurableApplicationContext cac
                        ? cac.getBeanFactory()
                        : rawFactory;
        if (beanName == null || beanName.isBlank() || !(factory instanceof ConfigurableListableBeanFactory clbf)) {
            return unverifiedSpringMapping(beanName);
        }
        try {
            if (!clbf.containsSingleton(beanName)) {
                return unverifiedSpringMapping(beanName);
            }
            Object rawSingleton = clbf.getSingleton(beanName);
            if (!(rawSingleton instanceof DataSource ds)) {
                return unverifiedSpringMapping(beanName);
            }
            DataSource unwrapped = HikariDataSourceDiscovery.unwrapPassiveWrappers(ds);
            if (!(unwrapped instanceof HikariConfig)) {
                return new PoolConfigMapping(
                        "spring-boot",
                        false,
                        null,
                        null,
                        "Bean '"
                                + beanName
                                + "' wraps its Hikari pool inside another DataSource, so its external property prefix"
                                + " cannot be verified safely.",
                        SPRING_RELOAD_REQUIREMENT);
            }
            ConfigurationProperties cp = resolveConfigurationProperties(clbf, beanName, unwrapped);
            if (cp == null) {
                return unverifiedSpringMapping(beanName);
            }
            String prefix =
                    !cp.prefix().isBlank() ? cp.prefix().strip() : cp.value().strip();
            if (prefix.isEmpty()) {
                return unverifiedSpringMapping(beanName);
            }
            String propertyKey = prefix + ".maximum-pool-size";
            String header = "spring.datasource.hikari".equals(prefix)
                    ? "# Spring Boot: default Hikari datasource"
                    : "# Spring Boot: Hikari datasource bean '" + beanName + "'";
            String note = "Verified @ConfigurationProperties(prefix = \""
                    + prefix
                    + "\") binding on Hikari bean '"
                    + beanName
                    + "'.";
            return new PoolConfigMapping("spring-boot", true, propertyKey, header, note, SPRING_RELOAD_REQUIREMENT);
        } catch (RuntimeException ex) {
            return unverifiedSpringMapping(beanName);
        }
    }

    private static ConfigurationProperties resolveConfigurationProperties(
            ConfigurableListableBeanFactory clbf, String beanName, DataSource unwrapped) {
        BeanDefinition bd = clbf.containsBeanDefinition(beanName) ? clbf.getMergedBeanDefinition(beanName) : null;
        if (bd != null) {
            ConfigurationProperties factoryMethodCp = resolveFactoryMethodConfigurationProperties(clbf, bd);
            if (factoryMethodCp != null) {
                return factoryMethodCp;
            }
        }
        if (unwrapped != null) {
            Class<?> targetClass = ClassUtils.getUserClass(unwrapped.getClass());
            ConfigurationProperties classCp =
                    AnnotatedElementUtils.findMergedAnnotation(targetClass, ConfigurationProperties.class);
            if (classCp != null) {
                return classCp;
            }
        }
        if (bd == null || bd.getFactoryMethodName() == null) {
            return clbf.findAnnotationOnBean(beanName, ConfigurationProperties.class, false);
        }
        return null;
    }

    private static ConfigurationProperties resolveFactoryMethodConfigurationProperties(
            ConfigurableListableBeanFactory clbf, BeanDefinition bd) {
        if (bd instanceof AnnotatedBeanDefinition abd) {
            MethodMetadata factoryMeta = abd.getFactoryMethodMetadata();
            if (factoryMeta != null) {
                MergedAnnotation<ConfigurationProperties> merged =
                        factoryMeta.getAnnotations().get(ConfigurationProperties.class);
                if (merged.isPresent()) {
                    return merged.synthesize();
                }
            }
        }
        if (bd instanceof RootBeanDefinition rbd && rbd.getResolvedFactoryMethod() != null) {
            ConfigurationProperties resolved = AnnotatedElementUtils.findMergedAnnotation(
                    rbd.getResolvedFactoryMethod(), ConfigurationProperties.class);
            if (resolved != null) {
                return resolved;
            }
        }
        String methodName = bd.getFactoryMethodName();
        if (methodName != null && !methodName.isBlank()) {
            Class<?> factoryClass = resolveFactoryClass(clbf, bd);
            if (factoryClass != null) {
                java.lang.reflect.Method match = null;
                int matches = 0;
                for (java.lang.reflect.Method m : ReflectionUtils.getUniqueDeclaredMethods(factoryClass)) {
                    if (methodName.equals(m.getName())) {
                        match = m;
                        matches++;
                    }
                }
                if (matches == 1 && match != null) {
                    return AnnotatedElementUtils.findMergedAnnotation(match, ConfigurationProperties.class);
                }
            }
        }
        return null;
    }

    private static Class<?> resolveFactoryClass(ConfigurableListableBeanFactory clbf, BeanDefinition bd) {
        String factoryBeanName = bd.getFactoryBeanName();
        if (factoryBeanName != null && clbf.containsSingleton(factoryBeanName)) {
            Object fb = clbf.getSingleton(factoryBeanName);
            if (fb != null) {
                return ClassUtils.getUserClass(fb);
            }
        }
        String className = bd.getBeanClassName();
        if (className != null && !className.isBlank()) {
            try {
                return ClassUtils.forName(className, clbf.getBeanClassLoader());
            } catch (ClassNotFoundException | LinkageError ignored) {
                return null;
            }
        }
        return null;
    }

    private static PoolConfigMapping unverifiedSpringMapping(String beanName) {
        String label = beanName == null || beanName.isBlank() ? "<unknown>" : beanName;
        return new PoolConfigMapping(
                "spring-boot",
                false,
                null,
                null,
                "Bean '"
                        + label
                        + "' has no verified @ConfigurationProperties prefix binding HikariConfig directly, so BootUI"
                        + " omits an application.properties snippet rather than guessing 'spring.datasource.hikari.*'.",
                SPRING_RELOAD_REQUIREMENT);
    }

    private static String existingBeanName(
            ListableBeanFactory factory, Class<?> type, HikariDataSource pool, boolean passiveOnly) {
        String[] names;
        try {
            names = factory.getBeanNamesForType(type);
        } catch (BeansException ex) {
            return null;
        }
        SingletonBeanRegistry registry = factory instanceof SingletonBeanRegistry sbr
                ? sbr
                : (factory instanceof org.springframework.context.ConfigurableApplicationContext cac
                        ? cac.getBeanFactory()
                        : null);
        for (String name : names == null ? new String[0] : names) {
            String beanName = name.startsWith("&") ? name.substring(1) : name;
            if (registry != null && !registry.containsSingleton(beanName)) {
                continue;
            }
            try {
                Object bean = factory.getBean(beanName, type);
                if (!(bean instanceof DataSource candidate)) {
                    continue;
                }
                DataSource target = passiveOnly
                        ? HikariDataSourceDiscovery.unwrapPassiveWrappers(candidate)
                        : PhysicalDataSources.physical(candidate, SpringConnectionPoolProvider::wrappedTarget);
                if (target == pool) {
                    return beanName;
                }
            } catch (BeansException ex) {
                // A bean that cannot be read is not evidence for or against this pool.
            }
        }
        return null;
    }

    private static DataSource wrappedTarget(DataSource dataSource) {
        if (DelegatingDataSources.isSingleTarget(dataSource.getClass())) {
            return DelegatingDataSources.hasDistinctReadOnlyTarget(dataSource)
                    ? null
                    : DelegatingDataSources.target(dataSource);
        }
        return SpringAopDataSources.isProxy(dataSource) ? SpringAopDataSources.staticTarget(dataSource) : null;
    }

    private ConnectionPoolInfo toInfo(HikariDataSourceDiscovery.PoolEntry entry) {
        HikariDataSource dataSource = entry.dataSource();
        String poolName = safeString(dataSource::getPoolName);
        String jdbcUrl = safeString(dataSource::getJdbcUrl);
        String username = safeString(dataSource::getUsername);
        String driverClassName = safeString(dataSource::getDriverClassName);
        int minimumIdle = safeInt(dataSource::getMinimumIdle);
        int maximumPoolSize = safeInt(dataSource::getMaximumPoolSize);
        Long connectionTimeout = safeLong(dataSource::getConnectionTimeout);
        Long idleTimeout = safeLong(dataSource::getIdleTimeout);
        Long maxLifetime = safeLong(dataSource::getMaxLifetime);
        Long validationTimeout = safeLong(dataSource::getValidationTimeout);
        Long keepaliveTime = safeLong(dataSource::getKeepaliveTime);
        Boolean readOnly = safeBoolean(dataSource::isReadOnly);
        Boolean autoCommit = safeBoolean(dataSource::isAutoCommit);
        Boolean connectionTestQueryInvalid = safeConnectionTestQueryInvalid(dataSource);

        ConnectionPoolSnapshot snapshot = snapshotOf(dataSource);
        boolean available = snapshot != null;
        String unavailableReason = available ? null : unavailableReason(dataSource);

        return new ConnectionPoolInfo(
                entry.beanName(),
                poolName,
                ConnectionPoolInfo.HIKARI,
                jdbcUrl,
                username,
                driverClassName,
                minimumIdle,
                maximumPoolSize,
                connectionTimeout,
                idleTimeout,
                maxLifetime,
                validationTimeout,
                keepaliveTime,
                readOnly,
                autoCommit,
                available,
                unavailableReason,
                snapshot,
                true,
                null,
                null,
                null,
                connectionTestQueryInvalid,
                null);
    }

    @Nullable
    private ConnectionPoolSnapshot snapshotOf(HikariDataSource dataSource) {
        HikariPoolMXBean mxBean;
        try {
            mxBean = dataSource.getHikariPoolMXBean();
        } catch (Exception ex) {
            return null;
        }
        if (mxBean == null) {
            return null;
        }
        try {
            return new ConnectionPoolSnapshot(
                    System.currentTimeMillis(),
                    mxBean.getActiveConnections(),
                    mxBean.getIdleConnections(),
                    mxBean.getTotalConnections(),
                    mxBean.getThreadsAwaitingConnection());
        } catch (Exception ex) {
            return null;
        }
    }

    private String unavailableReason(HikariDataSource dataSource) {
        try {
            if (dataSource.isClosed()) {
                return "Pool is closed";
            }
        } catch (Exception ex) {
            // fall through to the generic reason below
        }
        return "Pool is not initialized or its runtime MXBean is unavailable";
    }

    @Nullable
    private String safeString(Supplier<String> getter) {
        try {
            return getter.get();
        } catch (Exception ex) {
            return null;
        }
    }

    private int safeInt(IntSupplier getter) {
        try {
            return getter.getAsInt();
        } catch (Exception ex) {
            return -1;
        }
    }

    @Nullable
    private Long safeLong(LongSupplier getter) {
        try {
            return getter.getAsLong();
        } catch (Exception ex) {
            return null;
        }
    }

    @Nullable
    private Boolean safeBoolean(BooleanSupplier getter) {
        try {
            return getter.getAsBoolean();
        } catch (Exception ex) {
            return null;
        }
    }

    @Nullable
    private Boolean safeConnectionTestQueryInvalid(HikariDataSource dataSource) {
        try {
            String query = dataSource.getConnectionTestQuery();
            return query != null && query.isBlank();
        } catch (Exception ex) {
            return null;
        }
    }
}
