package io.github.jdubois.bootui.quarkus.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManagerFactory;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.hibernate.SessionFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;

/**
 * Real-boot checks for the Quarkus Hibernate (ORM mapping) advisor on an application that <strong>does</strong>
 * have {@code quarkus-hibernate-orm} (this module adds it, on an in-memory H2 database). It is the ORM-present
 * counterpart to {@code BootUiQuarkusHibernateResourceWithoutOrmTest} in the base IT module.
 *
 * <p>It pins the Quarkus-specific end-to-end pipeline: that the {@code HIBERNATE_ORM} capability lights up the
 * panel, that {@code POST /scan} reads the application's mapped entities from the {@code EntityManagerFactory}
 * metamodel (via the capability-gated {@code QuarkusHibernateAdvisorObservationSource}) and runs the shared engine rule registry,
 * that a known annotation-driven advisory fires against the deliberately-imperfect {@link org.acme.hibdemo.Product}
 * entity, and that retired identifiers such as the former Spring-only Open-Session-in-View rule
 * {@code HIB-CONFIG-001} are never reported. Native factory defaults, rather than property aliases,
 * provide batch/cache/statistics evidence; unavailable scalar observations remain incomplete instead
 * of producing false-positive findings.</p>
 */
@QuarkusTest
class BootUiQuarkusHibernateAdvisorTest {

    private static final Map<String, String> JSON_HEADERS = Map.of("Content-Type", "application/json");

    @TestHTTPResource
    URL baseUrl;

    @Inject
    EntityManagerFactory entityManagerFactory;

    @Inject
    io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource observationSource;

    @Inject
    HypersistenceOptimizer optimizer;

    private BootUiHttpProbe probe() {
        return new BootUiHttpProbe(baseUrl.toExternalForm());
    }

    @Test
    void persistenceUnitIsAttributedToItsAgroalPoolWithoutBorrowingAConnection() {
        var observation = observationSource.observe();

        assertThat(observation.units()).singleElement().satisfies(unit -> {
            assertThat(unit.pool()).as("the unit's Agroal pool").isNotNull();
            assertThat(unit.pool().implementation()).isEqualTo("Agroal");
            assertThat(unit.pool().dataSourceName()).isEqualTo("default");
            assertThat(unit.pool().autoCommit()).isNotNull();
            assertThat(unit.settings().providerDisablesAutoCommit()).isNotNull();
            assertThat(unit.settings().transactionMode())
                    .as("the transaction mode must be read, never defaulted to resource-local")
                    .isNotEqualTo(
                            io.github.jdubois.bootui.engine.hibernate.HibernateFactorySettings.TransactionMode.UNKNOWN);
        });
    }

    @Inject
    jakarta.enterprise.inject.Instance<io.github.jdubois.bootui.spi.ConnectionPoolProvider> pools;

    @Test
    void poolForMatchesTheRealAgroalPoolThroughTheTraceProxyAndNeverGuesses() {
        var provider = pools.get();
        javax.sql.DataSource held =
                io.github.jdubois.bootui.engine.hibernate.HibernateFactorySettingsReader.connectionDataSource(
                        entityManagerFactory.unwrap(SessionFactoryImplementor.class), "orders", new ArrayList<>());
        javax.sql.DataSource traced = (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {
                    javax.sql.DataSource.class, io.github.jdubois.bootui.engine.sqltrace.SqlTracedDataSource.class
                },
                (proxy, method, args) -> method.getName().equals("unwrap") ? held : null);
        javax.sql.DataSource unrelated = (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {javax.sql.DataSource.class},
                (proxy, method, args) -> null);

        assertThat(provider.poolFor(held)).get().satisfies(pool -> {
            assertThat(pool.beanName()).isEqualTo("default");
            assertThat(pool.implementation()).isEqualTo("Agroal");
        });
        assertThat(provider.poolFor(traced)).isPresent();
        assertThat(provider.poolFor(unrelated)).isEmpty();
    }

    @Test
    void hibernatePanelIsAvailableWhenHibernateOrmIsPresent() {
        Response panels = probe().get("/bootui/api/panels");
        assertThat(panels.status()).as("GET /bootui/api/panels status").isEqualTo(200);

        boolean hibernateAvailable = false;
        for (JsonNode panel : panels.json().path("panels")) {
            if ("hibernate".equals(panel.path("id").asText(null))) {
                hibernateAvailable = panel.path("available").asBoolean(false);
            }
        }
        assertThat(hibernateAvailable)
                .as("the Hibernate panel is lit up when quarkus-hibernate-orm is on the classpath")
                .isTrue();
    }

    @Test
    void scanReadsTheEntityMetamodelRunsTheRulesAndNeutralizesOpenInView() {
        // A GET before any scan returns the local-only "not scanned" report.
        Response initial = probe().get("/bootui/api/hibernate");
        assertThat(initial.status()).as("GET /bootui/api/hibernate status").isEqualTo(200);
        assertThat(initial.isJson())
                .as("GET /bootui/api/hibernate content-type (%s)", initial.contentType())
                .isTrue();
        assertThat(initial.json().path("localOnly").asBoolean())
                .as("the advisor report must be flagged local-only")
                .isTrue();
        assertThat(initial.json().path("scan").path("status").asText())
                .as("a GET before POST /scan reports NOT_SCANNED")
                .isEqualTo("NOT_SCANNED");

        // POST /scan reads the mapped entities from the metamodel and runs the shared rule registry.
        Response scan = probe().post("/bootui/api/hibernate/scan", JSON_HEADERS);
        assertThat(scan.status()).as("POST /bootui/api/hibernate/scan status").isEqualTo(200);
        JsonNode scanned = scan.json();
        assertThat(scanned.path("evidence").path("usable").asBoolean()).isTrue();
        // Quarkus persistence units coordinate transactions through JTA, so HIB-CONFIG-008 and HIB-CONFIG-021 are
        // skipped as not applicable instead of reporting missing evidence, and every required observation is known.
        assertThat(scanned.path("evidence").path("coverageComplete").asBoolean(false))
                .isTrue();
        assertThat(scanned.path("evidence").path("limitations")).isEmpty();
        assertThat(probe().get("/bootui/api/hibernate").json().path("evidence")).isEqualTo(scanned.path("evidence"));
        assertThat(scanned.path("scan").path("status").asText()).isEqualTo("SCANNED");
        assertThat(scanned.path("scan").path("message").asText()).contains("required evidence unavailable 0");
        assertThat(scanned.path("diagnostics")).isEmpty();
        assertThat(scanned.path("entitiesAnalyzed").asInt())
                .as("Category, Product and Tag are all read from the metamodel")
                .isGreaterThanOrEqualTo(3);
        assertThat(scanned.path("rulesEvaluated").asInt())
                .as("the shared curated rule registry must have run")
                .isEqualTo(80);

        List<String> violationIds = ruleIds(scanned.path("results"));
        assertThat(violationIds)
                .doesNotHaveDuplicates()
                .doesNotContain(
                        "HIB-FETCH-004",
                        "HIB-MAP-012",
                        "HIB-MAP-017",
                        "HIB-MAP-019",
                        "HIB-MAP-021",
                        "HIB-ENTITY-002",
                        "HIB-ENTITY-003",
                        "HIB-ENTITY-004",
                        "HIB-QUERY-006",
                        "HIB-CONFIG-001",
                        "HIB-CONFIG-007",
                        "HIB-CONFIG-011");
        assertThat(violationIds)
                .as("the JTA unit owns its auto-commit contract, so the pool auto-commit rules never report on it")
                .doesNotContain("HIB-CONFIG-008", "HIB-CONFIG-021");
        for (JsonNode result : scanned.path("results")) {
            assertThat(result.path("status").asText()).isEqualTo("VIOLATION");
            for (JsonNode sample : result.path("sampleViolations"))
                assertThat(sample.asText()).startsWith("[");
        }

        assertThat(violationIds)
                .as("the eager @ManyToOne on Product triggers the eager-fetch advisory")
                .contains("HIB-FETCH-001");
        JsonNode eager = null;
        for (JsonNode result : scanned.path("results")) {
            if ("HIB-FETCH-001".equals(result.path("id").asText())) eager = result;
        }
        assertThat(eager).isNotNull();
        assertThat(eager.path("severity").asText()).isEqualTo("MEDIUM");
        assertThat(eager.path("violationCount").asInt()).isEqualTo(1);
        assertThat(violationIds).doesNotContain("HIB-FETCH-010");
        assertThat(eager.path("sampleLocations")).hasSameSizeAs(eager.path("sampleViolations"));
        JsonNode category = eager.path("sampleLocations").get(0);
        assertThat(category.path("className").asText()).isEqualTo("org.acme.hibdemo.Product");
        assertThat(category.path("memberName").asText()).isEqualTo("category");
        assertThat(category.path("kind").asText()).isEqualTo("FIELD");
        assertThat(category.path("precision").asText()).isEqualTo("MEMBER");
        assertThat(category.path("line").isNull()).isTrue();
        assertThat(category.path("sourceFile").asText()).isEqualTo("Product.java");
        assertThat(java.nio.file.Path.of(category.path("sourcePath").asText()))
                .as("the entity's source path resolves during the explicit scan on Quarkus")
                .isRegularFile()
                .endsWith(java.nio.file.Path.of("src", "main", "java", "org", "acme", "hibdemo", "Product.java"));
        assertThat(violationIds)
                .as("the effective factory fetch batch size is 16, so the Product.tags lazy @ManyToMany collection is"
                        + " covered and HIB-FETCH-002 does not false-positive")
                .doesNotContain("HIB-FETCH-002");
        assertThat(violationIds)
                .as("quarkus.hibernate-orm.log.queries-slower-than-ms=25 must be read back as Hibernate's"
                        + " slow-query threshold, so HIB-CONFIG-006 does not false-positive")
                .doesNotContain("HIB-CONFIG-006");
        assertThat(violationIds)
                .as("Quarkus-managed second-level caching must satisfy HIB-CONFIG-010 without requiring an"
                        + " unsupported explicit Hibernate region-factory property")
                .doesNotContain("HIB-CONFIG-010");
        assertThat(violationIds)
                .as("quarkus.hibernate-orm.jdbc.timezone=UTC must be read back as hibernate.jdbc.time_zone, so"
                        + " HIB-CONFIG-013 does not false-positive")
                .doesNotContain("HIB-CONFIG-013");

        // The result is cached, so a subsequent GET reflects the scan without re-running it.
        Response cached = probe().get("/bootui/api/hibernate");
        assertThat(cached.json().path("scan").path("status").asText())
                .as("the last report is cached across requests")
                .isEqualTo(scanned.path("scan").path("status").asText());
    }

    @Test
    void observationUsesNativeQuarkusFactoryDefaultsAndVerifiedEnhancement() {
        var observed = observationSource.observe();
        var options =
                entityManagerFactory.unwrap(SessionFactoryImplementor.class).getSessionFactoryOptions();
        assertThat(observed.units()).singleElement().satisfies(unit -> {
            assertThat(unit.settings().jdbcBatchSize()).isEqualTo(options.getJdbcBatchSize());
            assertThat(unit.settings().defaultBatchFetchSize()).isEqualTo(options.getDefaultBatchFetchSize());
            assertThat(unit.settings().queryCache()).isEqualTo(options.isQueryCacheEnabled());
            assertThat(unit.settings().secondLevelCache()).isEqualTo(options.isSecondLevelCacheEnabled());
            assertThat(unit.enhancementVerified()).isTrue();
            assertThat(unit.repositories()).isEmpty();
        });
        assertThat(observed.diagnostics()).isEmpty();
    }

    @Test
    void hibernateStatisticsPanelIsAvailableWhenOrmStatisticsAreEnabled() {
        // quarkus.hibernate-orm.statistics=true (application.properties) enables Statistics collection, so
        // the additive Session Monitoring panel must report available rather than the "enable statistics"
        // unavailable state.
        Response statistics = probe().get("/bootui/api/hibernate-statistics");
        assertThat(statistics.status())
                .as("GET /bootui/api/hibernate-statistics status")
                .isEqualTo(200);
        JsonNode body = statistics.json();
        assertThat(body.path("available").asBoolean(false))
                .as("statistics must be available since quarkus.hibernate-orm.statistics=true")
                .isTrue();
        assertThat(body.path("statistics").isMissingNode())
                .as("the statistics payload must be present when available")
                .isFalse();
        assertThat(body.path("statistics").path("sessionOpenCount").isNumber())
                .as("sessionOpenCount must be a numeric counter")
                .isTrue();
    }

    @Test
    void hibernateStatisticsCanBeEnabledForTheCurrentRuntime() {
        Statistics liveStatistics =
                entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        liveStatistics.setStatisticsEnabled(false);
        try {
            Response disabled = probe().get("/bootui/api/hibernate-statistics");
            assertThat(disabled.status()).isEqualTo(200);
            assertThat(disabled.json().path("available").asBoolean(true)).isFalse();
            assertThat(disabled.json().path("enableAvailable").asBoolean(false)).isTrue();

            Response enabled = probe().post("/bootui/api/hibernate-statistics/enable", JSON_HEADERS);
            assertThat(enabled.status()).isEqualTo(200);
            assertThat(enabled.json().path("available").asBoolean(false)).isTrue();
            assertThat(liveStatistics.isStatisticsEnabled()).isTrue();
        } finally {
            liveStatistics.setStatisticsEnabled(true);
        }
    }

    @Test
    void attachesToTheExistingApplicationOptimizerForBothViews() throws InterruptedException {
        optimizer.getEvents();
        JsonNode hibernate = awaitRetainedOptimizerFinding();
        assertThat(hibernate.path("optimizer").isObject()).isTrue();
        assertThat(hibernate.path("optimizer").path("findings").toString()).contains("RetainedMappingEvent");

        optimizer.publish(new RuntimeOptimizerEvent());

        JsonNode activity = probe().get("/bootui/api/activity?source=buffers").json();
        assertThat(activity.path("typeCounts").path("HYPERSISTENCE_OPTIMIZER").asInt())
                .isEqualTo(1);
        assertThat(activity.path("entries").toString()).contains("RuntimeOptimizerEvent");
    }

    private JsonNode awaitRetainedOptimizerFinding() throws InterruptedException {
        // A lazily created Optimizer is discovered by a read at most once per discovery interval.
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        JsonNode latest;
        do {
            latest = probe().get("/bootui/api/hibernate").json();
            if (latest.path("optimizer").path("findings").toString().contains("RetainedMappingEvent")) {
                return latest;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return latest;
    }

    private static final class RuntimeOptimizerEvent implements io.hypersistence.optimizer.core.event.Event {
        @Override
        public Priority getPriority() {
            return Priority.CRITICAL;
        }

        @Override
        public String getDescription() {
            return "The [SELECT p FROM Post p WHERE p.title = 'secret title'] query was slow.";
        }
    }

    private static List<String> ruleIds(JsonNode resultsNode) {
        List<String> ids = new ArrayList<>();
        if (resultsNode != null && resultsNode.isArray()) {
            resultsNode.forEach(node -> ids.add(node.path("id").asText()));
        }
        return ids;
    }
}
