package io.github.jdubois.bootui.autoconfigure.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.github.jdubois.bootui.engine.sqltrace.SqlTracedDataSource;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * Tests for the Spring binding of {@code ConnectionPoolProvider}: the HikariCP discovery (direct beans and
 * proxied/wrapped {@code DataSource} beans), the live {@link HikariPoolMXBean} snapshot read, and the
 * closed-pool / no-bean-factory paths. The provider returns the <em>raw</em>, unmasked JDBC URL and username —
 * masking is the engine's job and is covered by {@code ConnectionPoolServiceTests}.
 */
class SpringConnectionPoolProviderTests {

    // Built by concatenation so the userinfo segment is never a literal credential.
    private static final String RAW_JDBC_URL =
            "jdbc:postgresql://" + "app" + ":" + "examplepass" + "@localhost:5432/demo";

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ListableBeanFactory> provider(ListableBeanFactory factory) {
        ObjectProvider<ListableBeanFactory> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(factory);
        return provider;
    }

    private static ListableBeanFactory beanFactoryWith(String beanName, HikariDataSource dataSource) {
        ListableBeanFactory factory = mock(ListableBeanFactory.class);
        when(factory.getBeanNamesForType(HikariDataSource.class)).thenReturn(new String[] {beanName});
        when(factory.getBean(beanName, HikariDataSource.class)).thenReturn(dataSource);
        return factory;
    }

    private static ListableBeanFactory beanFactoryWithProxiedDataSource(String beanName, DataSource dataSource) {
        ListableBeanFactory factory = mock(ListableBeanFactory.class);
        when(factory.getBeanNamesForType(HikariDataSource.class)).thenReturn(new String[0]);
        when(factory.getBeanNamesForType(DataSource.class)).thenReturn(new String[] {beanName});
        when(factory.getBean(beanName, DataSource.class)).thenReturn(dataSource);
        return factory;
    }

    private static HikariDataSource runningDataSource() {
        HikariDataSource dataSource = mock(HikariDataSource.class);
        when(dataSource.getPoolName()).thenReturn("HikariPool-1");
        when(dataSource.getJdbcUrl()).thenReturn(RAW_JDBC_URL);
        when(dataSource.getUsername()).thenReturn("app");
        when(dataSource.getDriverClassName()).thenReturn("org.postgresql.Driver");
        when(dataSource.getMinimumIdle()).thenReturn(5);
        when(dataSource.getMaximumPoolSize()).thenReturn(10);
        when(dataSource.getConnectionTimeout()).thenReturn(30000L);
        when(dataSource.getIdleTimeout()).thenReturn(600000L);
        when(dataSource.getMaxLifetime()).thenReturn(1800000L);
        when(dataSource.getValidationTimeout()).thenReturn(5000L);
        when(dataSource.getKeepaliveTime()).thenReturn(0L);
        when(dataSource.isReadOnly()).thenReturn(false);
        when(dataSource.isAutoCommit()).thenReturn(true);

        HikariPoolMXBean mxBean = mock(HikariPoolMXBean.class);
        when(mxBean.getActiveConnections()).thenReturn(3);
        when(mxBean.getIdleConnections()).thenReturn(2);
        when(mxBean.getTotalConnections()).thenReturn(5);
        when(mxBean.getThreadsAwaitingConnection()).thenReturn(1);
        when(dataSource.getHikariPoolMXBean()).thenReturn(mxBean);
        return dataSource;
    }

    private static DataSource proxyFor(HikariDataSource target) {
        ProxyFactory proxyFactory = new ProxyFactory();
        proxyFactory.setInterfaces(DataSource.class);
        proxyFactory.setTarget(target);
        return (DataSource) proxyFactory.getProxy();
    }

    @Test
    void readsRawMetadataAndLiveSnapshot() {
        SpringConnectionPoolProvider provider =
                new SpringConnectionPoolProvider(provider(beanFactoryWith("dataSource", runningDataSource())));

        List<ConnectionPoolInfo> pools = provider.pools();

        assertThat(pools).hasSize(1);
        ConnectionPoolInfo pool = pools.get(0);
        assertThat(pool.beanName()).isEqualTo("dataSource");
        assertThat(pool.poolName()).isEqualTo("HikariPool-1");
        assertThat(pool.jdbcUrl()).isEqualTo(RAW_JDBC_URL);
        assertThat(pool.username()).isEqualTo("app");
        assertThat(pool.driverClassName()).isEqualTo("org.postgresql.Driver");
        assertThat(pool.minimumIdle()).isEqualTo(5);
        assertThat(pool.maximumPoolSize()).isEqualTo(10);
        assertThat(pool.validationTimeoutMs()).isEqualTo(5000L);
        assertThat(pool.keepaliveTimeMs()).isZero();
        assertThat(pool.poolingEnabled()).isTrue();
        assertThat(pool.connectionTestQueryInvalid()).isFalse();
        assertThat(pool.available()).isTrue();
        assertThat(pool.snapshot().active()).isEqualTo(3);
        assertThat(pool.snapshot().idle()).isEqualTo(2);
        assertThat(pool.snapshot().total()).isEqualTo(5);
        assertThat(pool.snapshot().pending()).isEqualTo(1);
    }

    @Test
    void discoversWrappedHikariDataSourceProxy() {
        SpringConnectionPoolProvider provider = new SpringConnectionPoolProvider(
                provider(beanFactoryWithProxiedDataSource("dataSource", proxyFor(runningDataSource()))));

        List<ConnectionPoolInfo> pools = provider.pools();

        assertThat(pools).hasSize(1);
        assertThat(pools.get(0).beanName()).isEqualTo("dataSource");
        assertThat(pools.get(0).poolName()).isEqualTo("HikariPool-1");
        assertThat(pools.get(0).available()).isTrue();
    }

    @Test
    void marksClosedPoolUnavailable() {
        HikariDataSource dataSource = mock(HikariDataSource.class);
        when(dataSource.getPoolName()).thenReturn("HikariPool-closed");
        when(dataSource.getJdbcUrl()).thenReturn("jdbc:h2:mem:test");
        when(dataSource.getHikariPoolMXBean()).thenReturn(null);
        when(dataSource.isClosed()).thenReturn(true);
        SpringConnectionPoolProvider provider =
                new SpringConnectionPoolProvider(provider(beanFactoryWith("closedDataSource", dataSource)));

        ConnectionPoolInfo pool = provider.pools().get(0);

        assertThat(pool.available()).isFalse();
        assertThat(pool.unavailableReason()).isEqualTo("Pool is closed");
        assertThat(pool.snapshot()).isNull();
    }

    @Test
    void returnsEmptyWhenNoBeanFactory() {
        SpringConnectionPoolProvider provider = new SpringConnectionPoolProvider(provider(null));

        assertThat(provider.pools()).isEmpty();
    }

    // --- poolFor: attribute a datasource to its pool by physical identity ---------------------------------------

    private static ListableBeanFactory beanFactoryWith(
            String firstName, HikariDataSource first, String secondName, HikariDataSource second) {
        ListableBeanFactory factory = mock(ListableBeanFactory.class);
        when(factory.getBeanNamesForType(HikariDataSource.class)).thenReturn(new String[] {firstName, secondName});
        when(factory.getBean(firstName, HikariDataSource.class)).thenReturn(first);
        when(factory.getBean(secondName, HikariDataSource.class)).thenReturn(second);
        return factory;
    }

    private static HikariDataSource pool(boolean autoCommit) {
        HikariDataSource dataSource = runningDataSource();
        when(dataSource.isAutoCommit()).thenReturn(autoCommit);
        return dataSource;
    }

    private static DataSource traced(DataSource target) {
        return (DataSource) Proxy.newProxyInstance(
                SpringConnectionPoolProviderTests.class.getClassLoader(),
                new Class<?>[] {DataSource.class, SqlTracedDataSource.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "unwrap" -> target;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    @Test
    void readsOnlyAllowListedDriverPropertiesFromEachPoolsDataSourceProperties() {
        HikariDataSource orders = runningDataSource();
        java.util.Properties ordersProperties = new java.util.Properties();
        ordersProperties.setProperty("reWriteBatchedInserts", "true");
        ordersProperties.setProperty("user", "app");
        ordersProperties.setProperty("password", "examplepass");
        when(orders.getDataSourceProperties()).thenReturn(ordersProperties);
        HikariDataSource billing = runningDataSource();
        java.util.Properties billingProperties = new java.util.Properties();
        billingProperties.setProperty("USEAFFECTEDROWS", "true");
        when(billing.getDataSourceProperties()).thenReturn(billingProperties);
        ListableBeanFactory factory = mock(ListableBeanFactory.class);
        when(factory.getBeanNamesForType(HikariDataSource.class)).thenReturn(new String[] {"orders", "billing"});
        when(factory.getBean("orders", HikariDataSource.class)).thenReturn(orders);
        when(factory.getBean("billing", HikariDataSource.class)).thenReturn(billing);

        java.util.Map<String, java.util.Map<String, String>> properties =
                new SpringConnectionPoolProvider(provider(factory)).driverProperties();

        assertThat(properties).containsOnlyKeys("orders", "billing");
        assertThat(properties.get("orders")).containsOnly(java.util.Map.entry("reWriteBatchedInserts", "true"));
        assertThat(properties.get("billing")).containsOnly(java.util.Map.entry("USEAFFECTEDROWS", "true"));
        assertThat(properties.toString()).doesNotContain("examplepass", "user");
    }

    @Test
    void aPoolBuiltOnASuppliedDataSourceOrClassHasNoEntryBecauseItsDriverSettingsLiveElsewhere() {
        HikariDataSource supplied = runningDataSource();
        when(supplied.getDataSource()).thenReturn(mock(DataSource.class));
        HikariDataSource byClass = runningDataSource();
        when(byClass.getDataSourceClassName()).thenReturn("com.mysql.cj.jdbc.MysqlDataSource");
        ListableBeanFactory factory = mock(ListableBeanFactory.class);
        when(factory.getBeanNamesForType(HikariDataSource.class)).thenReturn(new String[] {"supplied", "byClass"});
        when(factory.getBean("supplied", HikariDataSource.class)).thenReturn(supplied);
        when(factory.getBean("byClass", HikariDataSource.class)).thenReturn(byClass);

        assertThat(new SpringConnectionPoolProvider(provider(factory)).driverProperties())
                .isEmpty();
    }

    @Test
    void aPoolWhoseDriverPropertiesCannotBeReadContributesNoEntryAndNoBeanFactoryMeansNone() {
        HikariDataSource broken = runningDataSource();
        when(broken.getDataSourceProperties()).thenThrow(new IllegalStateException("closed"));

        assertThat(new SpringConnectionPoolProvider(provider(beanFactoryWith("broken", broken))).driverProperties())
                .isEmpty();
        assertThat(new SpringConnectionPoolProvider(provider(null)).driverProperties())
                .isEmpty();
    }

    @Test
    void attributesTheHikariPoolItselfWithoutBorrowingAConnection() throws SQLException {
        HikariDataSource hikari = pool(false);
        SpringConnectionPoolProvider provider =
                new SpringConnectionPoolProvider(provider(beanFactoryWith("dataSource", hikari)));

        Optional<ConnectionPoolInfo> match = provider.poolFor(hikari);

        assertThat(match).get().satisfies(pool -> {
            assertThat(pool.beanName()).isEqualTo("dataSource");
            assertThat(pool.implementation()).isEqualTo(ConnectionPoolInfo.HIKARI);
            assertThat(pool.autoCommit()).isFalse();
        });
        verify(hikari, never()).getConnection();
    }

    @Test
    void attributesThroughTheTraceProxyLazyWrapperAndStaticAopProxyAndEvenTheirNesting() {
        HikariDataSource hikari = pool(true);
        SpringConnectionPoolProvider provider =
                new SpringConnectionPoolProvider(provider(beanFactoryWith("dataSource", hikari)));

        for (DataSource wrapped : List.of(
                traced(hikari),
                new LazyConnectionDataSourceProxy(hikari),
                proxyFor(hikari),
                traced(new LazyConnectionDataSourceProxy(traced(hikari))))) {
            assertThat(provider.poolFor(wrapped))
                    .as(wrapped.getClass().getSimpleName())
                    .get()
                    .satisfies(pool -> {
                        assertThat(pool.beanName()).isEqualTo("dataSource");
                        assertThat(pool.autoCommit()).isTrue();
                    });
        }
    }

    @Test
    void twoUnitsSharingOnePoolShareTheAttributionAndTwoPoolsStayApart() {
        HikariDataSource orders = pool(false);
        HikariDataSource billing = pool(true);
        SpringConnectionPoolProvider provider = new SpringConnectionPoolProvider(
                provider(beanFactoryWith("ordersDataSource", orders, "billingDataSource", billing)));

        assertThat(provider.poolFor(orders))
                .get()
                .extracting(ConnectionPoolInfo::beanName)
                .isEqualTo("ordersDataSource");
        assertThat(provider.poolFor(traced(orders)))
                .get()
                .extracting(ConnectionPoolInfo::beanName)
                .isEqualTo("ordersDataSource");
        assertThat(provider.poolFor(billing))
                .get()
                .extracting(ConnectionPoolInfo::beanName)
                .isEqualTo("billingDataSource");
        assertThat(provider.poolFor(billing))
                .get()
                .extracting(ConnectionPoolInfo::autoCommit)
                .isEqualTo(true);
    }

    @Test
    void neverGuessesForAnUnknownRoutingOrNonHikariDataSource() {
        HikariDataSource hikari = pool(false);
        SpringConnectionPoolProvider provider =
                new SpringConnectionPoolProvider(provider(beanFactoryWith("dataSource", hikari)));
        AbstractRoutingDataSource routing = new AbstractRoutingDataSource() {
            @Override
            protected Object determineCurrentLookupKey() {
                return "key";
            }
        };

        assertThat(provider.poolFor(mock(DataSource.class)))
                .as("a pool that is not a bean")
                .isEmpty();
        assertThat(provider.poolFor(pool(false))).as("another Hikari pool").isEmpty();
        assertThat(provider.poolFor(routing)).as("a routing wrapper").isEmpty();
        assertThat(provider.poolFor(null)).isEmpty();
        assertThat(new SpringConnectionPoolProvider(provider(null)).poolFor(hikari))
                .isEmpty();
    }

    @Test
    void neverCreatesAnUnrelatedLazyDataSourceWhileAttributingAnExistingPool() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        HikariDataSource hikari = pool(false);
        beans.registerSingleton("dataSource", hikari);
        RootBeanDefinition lazy = new RootBeanDefinition(HikariDataSource.class, () -> {
            throw new AssertionError("an unrelated lazy pool must not be created by attribution");
        });
        lazy.setLazyInit(true);
        beans.registerBeanDefinition("lazyPool", lazy);

        SpringConnectionPoolProvider poolProvider = new SpringConnectionPoolProvider(provider(beans));
        Optional<ConnectionPoolInfo> match = poolProvider.poolFor(hikari);

        assertThat(match).get().extracting(ConnectionPoolInfo::beanName).isEqualTo("dataSource");
        assertThat(poolProvider.existingPools())
                .extracting(ConnectionPoolInfo::beanName)
                .containsExactly("dataSource");
        assertThat(io.github.jdubois.bootui.engine.insights.PoolFacts.sizesMap(poolProvider))
                .containsKey("dataSource")
                .doesNotContainKey("lazyPool");
        assertThat(io.github.jdubois.bootui.engine.insights.PoolFacts.fromProvider(poolProvider, null)
                        .apply("dataSource"))
                .isNotNull();
    }

    @Test
    void verifiesConfigurationPropertiesPrefixOnlyOnDirectHikariBeans() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();

        // 1. Default auto-configured Hikari bean (@ConfigurationProperties("spring.datasource.hikari"))
        HikariDataSource defaultHikari = pool(false);
        RootBeanDefinition defaultDef = new RootBeanDefinition(HikariDataSource.class);
        defaultDef.setFactoryBeanName("hikariConfigHolder");
        defaultDef.setFactoryMethodName("defaultDataSource");
        beans.registerBeanDefinition("dataSource", defaultDef);
        beans.registerSingleton("dataSource", defaultHikari);

        // 2. Named Hikari bean with custom @ConfigurationProperties("app.orders.hikari")
        HikariDataSource ordersHikari = pool(false);
        RootBeanDefinition ordersDef = new RootBeanDefinition(HikariDataSource.class);
        ordersDef.setFactoryBeanName("hikariConfigHolder");
        ordersDef.setFactoryMethodName("ordersDataSource");
        beans.registerBeanDefinition("ordersDataSource", ordersDef);
        beans.registerSingleton("ordersDataSource", ordersHikari);

        // 3. Programmatic Hikari bean without @ConfigurationProperties -> unverified
        HikariDataSource manualHikari = pool(false);
        beans.registerBeanDefinition("manualDataSource", new RootBeanDefinition(HikariDataSource.class));
        beans.registerSingleton("manualDataSource", manualHikari);

        // 4. LazyConnectionDataSourceProxy wrapper -> unverified even if factory had @ConfigurationProperties
        LazyConnectionDataSourceProxy wrapped = new LazyConnectionDataSourceProxy(pool(false));
        RootBeanDefinition wrappedDef = new RootBeanDefinition(LazyConnectionDataSourceProxy.class);
        wrappedDef.setFactoryBeanName("hikariConfigHolder");
        wrappedDef.setFactoryMethodName("wrappedDataSource");
        beans.registerBeanDefinition("wrappedDataSource", wrappedDef);
        beans.registerSingleton("wrappedDataSource", wrapped);

        beans.registerSingleton("hikariConfigHolder", new SampleHikariFactory());

        SpringConnectionPoolProvider poolProvider = new SpringConnectionPoolProvider(provider(beans));
        List<ConnectionPoolInfo> existing = poolProvider.existingPools();
        java.util.Map<String, ConnectionPoolInfo> byName = new java.util.HashMap<>();
        existing.forEach(p -> byName.put(p.beanName(), p));

        var defaultMap = poolProvider.configMapping(byName.get("dataSource"));
        assertThat(defaultMap.mappingVerified()).isTrue();
        assertThat(defaultMap.propertyKey()).isEqualTo("spring.datasource.hikari.maximum-pool-size");
        assertThat(defaultMap.headerComment()).isEqualTo("# Spring Boot: default Hikari datasource");

        var ordersMap = poolProvider.configMapping(byName.get("ordersDataSource"));
        assertThat(ordersMap.mappingVerified()).isTrue();
        assertThat(ordersMap.propertyKey()).isEqualTo("app.orders.hikari.maximum-pool-size");
        assertThat(ordersMap.headerComment()).isEqualTo("# Spring Boot: Hikari datasource bean 'ordersDataSource'");

        var manualMap = poolProvider.configMapping(byName.get("manualDataSource"));
        assertThat(manualMap.mappingVerified()).isFalse();
        assertThat(manualMap.propertyKey()).isNull();

        var wrappedMap = poolProvider.configMapping(new ConnectionPoolInfo(
                "wrappedDataSource",
                "p",
                "HikariCP",
                null,
                null,
                null,
                1,
                5,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null));
        assertThat(wrappedMap.mappingVerified()).isFalse();
        assertThat(wrappedMap.propertyKey()).isNull();
    }

    static class SampleHikariFactory {
        @org.springframework.boot.context.properties.ConfigurationProperties(prefix = "spring.datasource.hikari")
        public HikariDataSource defaultDataSource() {
            return null;
        }

        @org.springframework.boot.context.properties.ConfigurationProperties(prefix = "app.orders.hikari")
        public HikariDataSource ordersDataSource() {
            return null;
        }

        @org.springframework.boot.context.properties.ConfigurationProperties(prefix = "app.wrapped.hikari")
        public DataSource wrappedDataSource() {
            return null;
        }
    }

    @Test
    void aLazyWrapperWithADistinctReadOnlyTargetIsNotAttributedToItsPrimaryPool() {
        HikariDataSource primary = pool(false);
        HikariDataSource readOnly = pool(true);
        LazyConnectionDataSourceProxy lazy = new LazyConnectionDataSourceProxy(primary);
        lazy.setReadOnlyDataSource(readOnly);
        SpringConnectionPoolProvider provider =
                new SpringConnectionPoolProvider(provider(beanFactoryWith("primary", primary, "readOnly", readOnly)));

        assertThat(provider.poolFor(lazy)).isEmpty();
        assertThat(provider.poolFor(new LazyConnectionDataSourceProxy(primary)))
                .get()
                .extracting(ConnectionPoolInfo::beanName)
                .isEqualTo("primary");
    }

    @Test
    void honorsFactoryMethodPrecedenceSqlTraceProxiesLazySafetyAndWrapperPriority() {
        for (boolean sqlTraced : List.of(false, true)) {
            try (var ctx = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
                if (sqlTraced) {
                    var recorder = new io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder(
                            true, true, false, false, 10, 100, 256, 128, 5);
                    ctx.getBeanFactory().registerSingleton("sqlTraceRecorder", recorder);
                    ctx.getBeanFactory()
                            .addBeanPostProcessor(
                                    new io.github.jdubois.bootui.autoconfigure.sqltrace
                                            .SqlTraceDataSourceBeanPostProcessor(ctx.getBeanFactory()
                                            .getBeanProvider(
                                                    io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder.class)));
                }
                ctx.register(PrecedenceAndProxyConfig.class);
                ctx.refresh();

                assertThat(ctx.getBeanFactory().containsSingleton("lazyHikari")).isFalse();

                SpringConnectionPoolProvider poolProvider = new SpringConnectionPoolProvider(provider(ctx));
                List<ConnectionPoolInfo> passiveExisting = poolProvider.existingPools();
                assertThat(ctx.getBeanFactory().containsSingleton("lazyHikari")).isFalse();
                assertThat(passiveExisting)
                        .extracting(ConnectionPoolInfo::beanName)
                        .contains("directHikari", "overriddenPool", "subclassOnlyPool")
                        .doesNotContain("txProxy", "lazyHikari");

                List<ConnectionPoolInfo> discovered = poolProvider.pools();
                java.util.Map<String, ConnectionPoolInfo> byName = new java.util.HashMap<>();
                discovered.forEach(p -> byName.put(p.beanName(), p));

                // Direct SQL-traced Hikari bean ("directHikari") wins over TransactionAwareDataSourceProxy ("txProxy")
                // even though "txProxy" was declared first!
                assertThat(byName).containsKey("directHikari").doesNotContainKey("txProxy");
                assertThat(poolProvider
                                .configMapping(byName.get("directHikari"))
                                .propertyKey())
                        .isEqualTo("app.direct.hikari.maximum-pool-size");

                // Factory @Bean method @ConfigurationProperties("method.level") wins over subclass ("class.level").
                assertThat(poolProvider
                                .configMapping(byName.get("overriddenPool"))
                                .propertyKey())
                        .isEqualTo("method.level.maximum-pool-size");

                // Unannotated @Bean returning a @ConfigurationProperties("class.level") subclass resolves under SQL
                // Trace proxy too.
                assertThat(poolProvider
                                .configMapping(byName.get("subclassOnlyPool"))
                                .propertyKey())
                        .isEqualTo("class.level.maximum-pool-size");

                // TransactionAwareDataSourceProxy and lazy uninstantiated bean remain unverified.
                assertThat(poolProvider
                                .configMapping(new ConnectionPoolInfo(
                                        "txProxy",
                                        "p",
                                        "HikariCP",
                                        null,
                                        null,
                                        null,
                                        1,
                                        5,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        false,
                                        null,
                                        null))
                                .mappingVerified())
                        .isFalse();
                assertThat(poolProvider
                                .configMapping(new ConnectionPoolInfo(
                                        "uninstantiatedGhostBean",
                                        "p",
                                        "HikariCP",
                                        null,
                                        null,
                                        null,
                                        1,
                                        5,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        false,
                                        null,
                                        null))
                                .mappingVerified())
                        .isFalse();
            }
        }
    }

    @org.springframework.boot.context.properties.ConfigurationProperties(prefix = "class.level")
    static class AnnotatedHikariSubclass extends HikariDataSource {}

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    static class PrecedenceAndProxyConfig {

        @org.springframework.context.annotation.Bean
        public DataSource txProxy(
                @org.springframework.beans.factory.annotation.Qualifier("directHikari") DataSource d) {
            return new org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy(d);
        }

        @org.springframework.context.annotation.Bean
        @org.springframework.boot.context.properties.ConfigurationProperties(prefix = "app.direct.hikari")
        public HikariDataSource directHikari() {
            HikariDataSource ds = new HikariDataSource();
            ds.setPoolName("direct-pool");
            ds.setMaximumPoolSize(12);
            return ds;
        }

        @org.springframework.context.annotation.Bean
        @org.springframework.boot.context.properties.ConfigurationProperties(prefix = "method.level")
        public AnnotatedHikariSubclass overriddenPool() {
            AnnotatedHikariSubclass ds = new AnnotatedHikariSubclass();
            ds.setPoolName("overridden-pool");
            ds.setMaximumPoolSize(8);
            return ds;
        }

        @org.springframework.context.annotation.Bean
        public AnnotatedHikariSubclass subclassOnlyPool() {
            AnnotatedHikariSubclass ds = new AnnotatedHikariSubclass();
            ds.setPoolName("subclass-only-pool");
            ds.setMaximumPoolSize(8);
            return ds;
        }

        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Lazy
        @org.springframework.boot.context.properties.ConfigurationProperties(prefix = "app.lazy.hikari")
        public HikariDataSource lazyHikari() {
            throw new AssertionError("@Lazy HikariDataSource must not be instantiated");
        }
    }
}
