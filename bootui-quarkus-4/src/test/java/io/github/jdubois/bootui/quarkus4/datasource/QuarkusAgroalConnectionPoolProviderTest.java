package io.github.jdubois.bootui.quarkus4.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.PoolConfigMapping;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigValue;
import org.eclipse.microprofile.config.spi.ConfigSource;
import org.eclipse.microprofile.config.spi.Converter;
import org.junit.jupiter.api.Test;

class QuarkusAgroalConnectionPoolProviderTest {

    @Test
    void mapsUnnamedDefaultNamedSimpleDottedQuotedAndAmbiguousDefaultDatasources() {
        Config configWithQuotedOrdersAndSource = fakeConfig(
                Map.of(
                        "quarkus.datasource.jdbc.max-size", "16",
                        "quarkus.datasource.\"orders\".jdbc.url", "jdbc:postgresql://localhost/orders"),
                "application.properties[classpath]");

        QuarkusAgroalConnectionPoolProvider defaultProvider = new QuarkusAgroalConnectionPoolProvider(
                () -> List.of("<default>", "orders", "my.db"), () -> configWithQuotedOrdersAndSource);
        ConnectionPoolInfo unnamedDefault = pool("default", true);
        PoolConfigMapping defaultMap = defaultProvider.configMapping(unnamedDefault);
        assertThat(defaultMap.mappingVerified()).isTrue();
        assertThat(defaultMap.propertyKey()).isEqualTo("quarkus.datasource.jdbc.max-size");
        assertThat(defaultMap.headerComment()).isEqualTo("# Quarkus: default JDBC datasource");
        assertThat(defaultMap.mappingNote())
                .contains("application.properties[classpath]")
                .doesNotContain("16");
        assertThat(defaultProvider.isCheckoutCaptureSupported(unnamedDefault)).isTrue();

        ConnectionPoolInfo ordersPool = pool("orders", true);
        PoolConfigMapping ordersMap = defaultProvider.configMapping(ordersPool);
        assertThat(ordersMap.mappingVerified()).isTrue();
        assertThat(ordersMap.propertyKey()).isEqualTo("quarkus.datasource.\"orders\".jdbc.max-size");
        assertThat(defaultProvider.isCheckoutCaptureSupported(ordersPool)).isFalse();

        PoolConfigMapping dottedMap = defaultProvider.configMapping(pool("my.db", true));
        assertThat(dottedMap.mappingVerified()).isTrue();
        assertThat(dottedMap.propertyKey()).isEqualTo("quarkus.datasource.\"my.db\".jdbc.max-size");

        QuarkusAgroalConnectionPoolProvider unquotedProvider =
                new QuarkusAgroalConnectionPoolProvider(() -> List.of("reporting"), () -> fakeConfig(Map.of(), null));
        PoolConfigMapping reportingMap = unquotedProvider.configMapping(pool("reporting", true));
        assertThat(reportingMap.mappingVerified()).isTrue();
        assertThat(reportingMap.propertyKey()).isEqualTo("quarkus.datasource.reporting.jdbc.max-size");

        QuarkusAgroalConnectionPoolProvider namedDefaultOnly =
                new QuarkusAgroalConnectionPoolProvider(() -> List.of("default"), () -> fakeConfig(Map.of(), null));
        PoolConfigMapping namedDefaultMap = namedDefaultOnly.configMapping(pool("default", true));
        assertThat(namedDefaultMap.mappingVerified()).isTrue();
        assertThat(namedDefaultMap.propertyKey()).isEqualTo("quarkus.datasource.default.jdbc.max-size");
        assertThat(namedDefaultOnly.isCheckoutCaptureSupported(pool("default", true)))
                .isFalse();

        QuarkusAgroalConnectionPoolProvider bothDefaults = new QuarkusAgroalConnectionPoolProvider(
                () -> List.of("<default>", "default"), () -> fakeConfig(Map.of(), null));
        PoolConfigMapping ambiguousMap = bothDefaults.configMapping(pool("default", true));
        assertThat(ambiguousMap.mappingVerified()).isFalse();
        assertThat(ambiguousMap.propertyKey()).isNull();
        assertThat(bothDefaults.isCheckoutCaptureSupported(pool("default", true)))
                .isFalse();

        assertThat(unquotedProvider.configMapping(pool("reporting", false)).mappingVerified())
                .isFalse();
        assertThat(unquotedProvider.configMapping(pool("bad name!", true)).mappingVerified())
                .isFalse();
    }

    private static ConnectionPoolInfo pool(String beanName, Boolean poolingEnabled) {
        return new ConnectionPoolInfo(
                beanName,
                beanName,
                ConnectionPoolInfo.AGROAL,
                "jdbc:postgresql://localhost/app",
                "app",
                null,
                2,
                10,
                5_000L,
                300_000L,
                0L,
                null,
                null,
                null,
                true,
                true,
                null,
                null,
                poolingEnabled,
                null,
                null,
                null,
                null,
                null);
    }

    private static Config fakeConfig(Map<String, String> values, String sourceName) {
        return new Config() {
            @Override
            public <T> T getValue(String propertyName, Class<T> propertyType) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ConfigValue getConfigValue(String propertyName) {
                String raw = values.get(propertyName);
                return new ConfigValue() {
                    @Override
                    public String getName() {
                        return propertyName;
                    }

                    @Override
                    public String getValue() {
                        return raw;
                    }

                    @Override
                    public String getRawValue() {
                        return raw;
                    }

                    @Override
                    public String getSourceName() {
                        return raw == null ? null : sourceName;
                    }

                    @Override
                    public int getSourceOrdinal() {
                        return 100;
                    }
                };
            }

            @Override
            public <T> Optional<T> getOptionalValue(String propertyName, Class<T> propertyType) {
                return Optional.empty();
            }

            @Override
            public Iterable<String> getPropertyNames() {
                return values.keySet();
            }

            @Override
            public Iterable<ConfigSource> getConfigSources() {
                return List.of();
            }

            @Override
            public <T> Optional<Converter<T>> getConverter(Class<T> forType) {
                return Optional.empty();
            }

            @Override
            public <T> T unwrap(Class<T> type) {
                throw new UnsupportedOperationException();
            }
        };
    }
}
