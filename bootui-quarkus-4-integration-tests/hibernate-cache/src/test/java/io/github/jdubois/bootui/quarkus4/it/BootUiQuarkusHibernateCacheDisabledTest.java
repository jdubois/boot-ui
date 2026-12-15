package io.github.jdubois.bootui.quarkus4.it;

import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.CACHE_RULES;
import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.ruleIds;
import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.scan;
import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.skippedCount;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.core.dto.HibernateReport;
import io.github.jdubois.bootui.core.dto.HibernateRuleResultDto;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservation;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource;
import io.github.jdubois.bootui.engine.hibernate.HibernateFactorySettings;
import io.github.jdubois.bootui.engine.hibernate.HibernatePersistenceUnitObservation;
import io.github.jdubois.bootui.engine.hibernate.HibernateScanner;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.net.URL;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.acme.hibcache.CatalogItem;
import org.acme.hibcache.PriceList;
import org.acme.hibcache.StockLevel;
import org.acme.hibcache.Warehouse;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;

/**
 * With {@code quarkus.hibernate-orm.second-level-caching-enabled=false}, the same annotated fixtures must not
 * produce any HIB-CACHE-001 to HIB-CACHE-004 finding: the observed factory setting is {@code false}, and each rule is
 * skipped rather than reported or left incomplete.
 */
@QuarkusTest
@TestProfile(BootUiQuarkusHibernateCacheDisabledTest.SecondLevelCacheDisabled.class)
class BootUiQuarkusHibernateCacheDisabledTest {

    public static class SecondLevelCacheDisabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("quarkus.hibernate-orm.second-level-caching-enabled", "false");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Inject
    EntityManager entityManager;

    @Inject
    EntityManagerFactory entityManagerFactory;

    @Inject
    HibernateAdvisorObservationSource observationSource;

    @Test
    void everyCacheRuleIsSkippedWhenTheUnitDisablesTheSecondLevelCache() {
        SessionFactoryImplementor factory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        assertThat(factory.getSessionFactoryOptions().isSecondLevelCacheEnabled())
                .isFalse();
        HibernateAdvisorObservation observed = observationSource.observe();
        assertThat(observed.units())
                .singleElement()
                .satisfies(
                        unit -> assertThat(unit.settings().secondLevelCache()).isFalse());

        JsonNode report = scan(baseUrl);
        assertThat(ruleIds(report)).doesNotContainAnyElementsOf(CACHE_RULES);

        // The same observation with only the cache flag flipped: the four rules then report, so the HTTP scan
        // skipped exactly these four rules because the unit's cache is disabled.
        HibernateReport enabled = HibernateScanner.observing(() -> cacheEnabled(observed), Clock.systemUTC())
                .scan();
        List<String> enabledIds =
                enabled.results().stream().map(HibernateRuleResultDto::id).toList();
        List<String> expected = new ArrayList<>(ruleIds(report));
        expected.addAll(CACHE_RULES);
        assertThat(enabledIds).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(enabled.diagnostics()).isEmpty();
        assertThat(skippedCount(report.path("scan").path("message").asText()))
                .isEqualTo(skippedCount(enabled.scan().message()) + CACHE_RULES.size());
    }

    @Test
    void annotatedEntitiesAreNeitherCachedNorServedFromTheCache() {
        SessionFactoryImplementor factory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        for (Class<?> entity : List.of(Warehouse.class, PriceList.class, CatalogItem.class, StockLevel.class)) {
            var persister = factory.getMappingMetamodel().getEntityDescriptor(entity);
            assertThat(persister.canReadFromCache()).as(entity.getSimpleName()).isFalse();
            assertThat(persister.canWriteToCache()).as(entity.getSimpleName()).isFalse();
        }

        long id = QuarkusTransaction.requiringNew().call(() -> {
            StockLevel level = new StockLevel();
            level.setQuantity(3);
            entityManager.persist(level);
            return level.getId();
        });
        Statistics statistics = factory.getStatistics();
        long loads = statistics.getEntityStatistics(StockLevel.class.getName()).getLoadCount();
        long hits = statistics.getSecondLevelCacheHitCount();
        long puts = statistics.getSecondLevelCachePutCount();
        for (int i = 0; i < 2; i++) {
            assertThat(QuarkusTransaction.requiringNew()
                            .call(() -> entityManager.find(StockLevel.class, id).getQuantity()))
                    .isEqualTo(3);
        }
        assertThat(statistics.getEntityStatistics(StockLevel.class.getName()).getLoadCount() - loads)
                .isEqualTo(2);
        assertThat(statistics.getSecondLevelCacheHitCount() - hits).isZero();
        assertThat(statistics.getSecondLevelCachePutCount() - puts).isZero();
    }

    private static HibernateAdvisorObservation cacheEnabled(HibernateAdvisorObservation observed) {
        List<HibernatePersistenceUnitObservation> units = observed.units().stream()
                .map(unit -> new HibernatePersistenceUnitObservation(
                        unit.unitKey(),
                        unit.label(),
                        unit.entities(),
                        unit.repositories(),
                        unit.hibernateVersion(),
                        withSecondLevelCache(unit.settings()),
                        unit.enhancementVerified(),
                        unit.pool()))
                .toList();
        return new HibernateAdvisorObservation(units, observed.application(), observed.diagnostics());
    }

    private static HibernateFactorySettings withSecondLevelCache(HibernateFactorySettings s) {
        return new HibernateFactorySettings(
                s.jdbcBatchSize(),
                s.defaultBatchFetchSize(),
                s.orderInserts(),
                s.orderUpdates(),
                Boolean.TRUE,
                s.queryCache(),
                s.paginationGuard(),
                s.statisticsEnabled(),
                s.regionFactory(),
                s.connectionProvider(),
                s.schemaAction(),
                s.lazyLoadOutsideTransaction(),
                s.inClausePadding(),
                s.slowQueryThreshold(),
                s.showSql(),
                s.formatSql(),
                s.sqlComments(),
                s.jdbcTimeZoneConfigured(),
                s.jdbcFetchSize(),
                s.oracle(),
                s.postgresql(),
                s.providerDisablesAutoCommit(),
                s.transactionMode(),
                s.defaultToOneFetchType(),
                s.supportsSequences(),
                s.explicitStandardDialect());
    }
}
