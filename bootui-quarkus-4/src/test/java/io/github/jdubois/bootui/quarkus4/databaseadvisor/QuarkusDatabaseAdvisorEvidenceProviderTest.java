package io.github.jdubois.bootui.quarkus4.databaseadvisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.quarkus4.StubConfig;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.DataSourceConfiguration;
import io.quarkus.arc.InjectableInstance;
import io.quarkus.arc.InstanceHandle;
import jakarta.enterprise.inject.Instance;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class QuarkusDatabaseAdvisorEvidenceProviderTest {

    @Test
    void exposesActiveProfilesAndResolvesTransactionRequirementFallbackFromConfig() {
        InjectableInstance<DataSource> dataSources = mock();
        InstanceHandle<DataSource> handle = mock();
        DataSource pool = mock();
        when(dataSources.handles()).thenReturn(List.of(handle));
        when(handle.get()).thenReturn(pool);

        ConnectionPoolProvider poolProvider = new ConnectionPoolProvider() {
            @Override
            public List<ConnectionPoolInfo> pools() {
                return List.of();
            }

            @Override
            public Optional<ConnectionPoolInfo> poolFor(DataSource candidate) {
                return candidate == pool
                        ? Optional.of(new ConnectionPoolInfo(
                                "default",
                                "default",
                                ConnectionPoolInfo.AGROAL,
                                "jdbc:postgresql://localhost/app",
                                "app",
                                null,
                                0,
                                20,
                                5_000L,
                                300_000L,
                                0L,
                                null,
                                null,
                                null,
                                false,
                                true,
                                null,
                                null))
                        : Optional.empty();
            }
        };
        @SuppressWarnings("unchecked")
        Instance<ConnectionPoolProvider> pools = mock(Instance.class);
        when(pools.isResolvable()).thenReturn(true);
        when(pools.get()).thenReturn(poolProvider);

        QuarkusDatabaseAdvisorEvidenceProvider evidence = new QuarkusDatabaseAdvisorEvidenceProvider(
                dataSources,
                null,
                pools,
                null,
                new StubConfig(Map.of(
                        "quarkus.profile", "prod",
                        "quarkus.datasource.jdbc.transaction-requirement", "strict")));

        assertThat(evidence.activeProfiles()).containsExactly("prod");
        assertThat(evidence.dataSourceConfigurations())
                .singleElement()
                .extracting(DataSourceConfiguration::pool)
                .satisfies(settings ->
                        assertThat(settings.transactionRequirement()).isEqualTo("strict"));
    }
}
