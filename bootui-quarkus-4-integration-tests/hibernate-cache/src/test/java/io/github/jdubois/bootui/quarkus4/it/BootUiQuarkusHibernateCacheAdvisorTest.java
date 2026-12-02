package io.github.jdubois.bootui.quarkus4.it;

import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.CACHE_RULES;
import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.result;
import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.ruleIds;
import static io.github.jdubois.bootui.quarkus4.it.CacheAdvisorScans.scan;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource;
import io.github.jdubois.bootui.engine.hibernate.HibernateFactorySettings;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManagerFactory;
import java.net.URL;
import java.util.regex.Pattern;
import org.acme.hibcache.CatalogItem;
import org.acme.hibcache.Country;
import org.acme.hibcache.ExchangeRate;
import org.acme.hibcache.PriceList;
import org.acme.hibcache.PublishedPriceList;
import org.acme.hibcache.Region;
import org.acme.hibcache.Sku;
import org.acme.hibcache.StockLevel;
import org.acme.hibcache.Warehouse;
import org.hibernate.cache.spi.access.AccessType;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.EntityPersister;
import org.junit.jupiter.api.Test;

/**
 * Real-boot Quarkus 4 evidence for HIB-CACHE-001 to HIB-CACHE-004: each rule reports exactly its positive fixture in
 * {@code org.acme.hibcache}, never its control, while the observed second-level cache setting matches the native
 * factory and the persisters Hibernate actually built.
 */
@QuarkusTest
class BootUiQuarkusHibernateCacheAdvisorTest {

    @TestHTTPResource
    URL baseUrl;

    @Inject
    EntityManagerFactory entityManagerFactory;

    @Inject
    HibernateAdvisorObservationSource observationSource;

    @Test
    void scanReportsEachCacheRuleOnlyForItsPositiveFixture() {
        JsonNode report = scan(baseUrl);

        assertThat(ruleIds(report).stream().filter(id -> id.startsWith("HIB-CACHE-")))
                .containsExactlyInAnyOrderElementsOf(CACHE_RULES);

        assertSingleViolation(
                report,
                "HIB-CACHE-001",
                "INFO",
                "Warehouse",
                "country",
                "org.acme.hibcache.Warehouse#country references uncached entity org.acme.hibcache.Country.");
        assertThat(result(report, "HIB-CACHE-001").toString()).doesNotContain("#region", "org.acme.hibcache.Region");

        assertSingleViolation(
                report,
                "HIB-CACHE-002",
                "MEDIUM",
                "PriceList",
                null,
                "org.acme.hibcache.PriceList uses @Cache(usage=READ_ONLY) but appears to be writable"
                        + " (@Version or @DynamicUpdate present).");
        assertThat(result(report, "HIB-CACHE-002").toString()).doesNotContain("PublishedPriceList");

        assertSingleViolation(
                report,
                "HIB-CACHE-003",
                "INFO",
                "ExchangeRate",
                null,
                "org.acme.hibcache.ExchangeRate is @Immutable but uses @Cache(usage=READ_WRITE).");
        assertThat(result(report, "HIB-CACHE-003").toString()).doesNotContain("PublishedPriceList");

        assertSingleViolation(
                report,
                "HIB-CACHE-004",
                "MEDIUM",
                "Sku",
                null,
                "org.acme.hibcache.Sku declares @NaturalIdCache without entity second-level caching");
        assertThat(result(report, "HIB-CACHE-004").toString()).doesNotContain("CatalogItem");
    }

    @Test
    void observedSecondLevelCacheMatchesTheNativeFactoryAndItsPersisters() {
        SessionFactoryImplementor factory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);

        assertThat(factory.getSessionFactoryOptions().isSecondLevelCacheEnabled())
                .isTrue();
        assertThat(observationSource.observe().units()).singleElement().satisfies(unit -> {
            assertThat(unit.settings().secondLevelCache()).isTrue();
            assertThat(unit.settings().regionFactory()).isEqualTo(HibernateFactorySettings.RegionFactory.AVAILABLE);
        });

        assertThat(accessType(factory, Country.class)).isNull();
        assertThat(accessType(factory, Region.class)).isEqualTo(AccessType.READ_WRITE);
        assertThat(accessType(factory, Warehouse.class)).isEqualTo(AccessType.READ_WRITE);
        assertThat(accessType(factory, PriceList.class)).isEqualTo(AccessType.READ_ONLY);
        assertThat(accessType(factory, PublishedPriceList.class)).isEqualTo(AccessType.READ_ONLY);
        assertThat(accessType(factory, ExchangeRate.class)).isEqualTo(AccessType.READ_WRITE);
        assertThat(accessType(factory, Sku.class)).isNull();
        assertThat(accessType(factory, CatalogItem.class)).isEqualTo(AccessType.READ_WRITE);
        assertThat(accessType(factory, StockLevel.class)).isEqualTo(AccessType.READ_WRITE);
        assertThat(persister(factory, Sku.class).hasNaturalIdCache()).isTrue();
        assertThat(persister(factory, CatalogItem.class).hasNaturalIdCache()).isTrue();
    }

    private static void assertSingleViolation(
            JsonNode report, String ruleId, String severity, String entity, String member, String detail) {
        JsonNode result = result(report, ruleId);
        assertThat(result.path("status").asText()).isEqualTo("VIOLATION");
        assertThat(result.path("severity").asText()).isEqualTo(severity);
        assertThat(result.path("violationCount").asInt()).as(result.toString()).isEqualTo(1);
        assertThat(result.path("sampleViolations").size()).isEqualTo(1);
        assertThat(result.path("sampleViolations").get(0).asText())
                .matches("\\[[A-Za-z0-9_.-]+\\] " + Pattern.quote(detail) + ".*");

        assertThat(result.path("sampleLocations").size()).isEqualTo(1);
        JsonNode location = result.path("sampleLocations").get(0);
        assertThat(location.path("className").asText()).isEqualTo("org.acme.hibcache." + entity);
        assertThat(location.path("sourceFile").asText()).isEqualTo(entity + ".java");
        assertThat(location.path("sourcePath").asText())
                .endsWith("/src/main/java/org/acme/hibcache/" + entity + ".java");
        if (member == null) {
            assertThat(location.path("memberName").isNull()).isTrue();
            assertThat(location.path("kind").asText()).isEqualTo("CLASS");
            assertThat(location.path("precision").asText()).isEqualTo("CLASS");
        } else {
            assertThat(location.path("memberName").asText()).isEqualTo(member);
            assertThat(location.path("kind").asText()).isEqualTo("FIELD");
            assertThat(location.path("precision").asText()).isEqualTo("MEMBER");
        }
    }

    private static EntityPersister persister(SessionFactoryImplementor factory, Class<?> entity) {
        return factory.getMappingMetamodel().getEntityDescriptor(entity);
    }

    private static AccessType accessType(SessionFactoryImplementor factory, Class<?> entity) {
        EntityPersister persister = persister(factory, entity);
        return persister.hasCache() ? persister.getCacheAccessStrategy().getAccessType() : null;
    }
}
