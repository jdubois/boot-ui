package io.github.jdubois.bootui.quarkus4.it;

import static io.github.jdubois.bootui.quarkus4.it.HibernateLiveScans.ORACLE_FETCH_SIZE;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.net.URL;
import java.util.Map;
import org.acme.hiblive.DocumentStore;
import org.junit.jupiter.api.Test;

/** HIB-CONFIG-020 boundary against a real Oracle server: an explicit fetch size of 10 is still the driver default. */
@QuarkusTest
@TestProfile(BootUiQuarkusOracleDriverDefaultFetchSizeLiveTest.LiveProfile.class)
@QuarkusTestResource(value = OracleLiveResource.class, restrictToAnnotatedClass = true)
class BootUiQuarkusOracleDriverDefaultFetchSizeLiveTest {

    public static final class LiveProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "quarkus.datasource.db-kind",
                    "oracle",
                    "quarkus.datasource.devservices.enabled",
                    "false",
                    "quarkus.hibernate-orm.jdbc.statement-fetch-size",
                    "10");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Inject
    HibernateAdvisorObservationSource observationSource;

    @Inject
    DocumentStore store;

    @Test
    void explicitFetchSizeOfTenIsReportedWithItsConfiguredValueOnOracle() {
        HibernateLiveScans.roundTrip(store);
        var settings = HibernateLiveScans.settings(observationSource);
        assertThat(settings.oracle()).isTrue();
        assertThat(settings.jdbcFetchSize()).isEqualTo(10);

        JsonNode report = HibernateLiveScans.scan(baseUrl);

        JsonNode fetchSize = HibernateLiveScans.result(report, ORACLE_FETCH_SIZE);
        assertThat(fetchSize.isMissingNode()).as(report.toString()).isFalse();
        assertThat(fetchSize.path("sampleViolations").toString())
                .contains("Oracle was detected and hibernate.jdbc.fetch_size is set to 10");
    }
}
