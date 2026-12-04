package io.github.jdubois.bootui.quarkus4.it;

import static io.github.jdubois.bootui.quarkus4.it.HibernateLiveScans.ORACLE_FETCH_SIZE;
import static io.github.jdubois.bootui.quarkus4.it.HibernateLiveScans.POSTGRES_LOB;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.agroal.api.AgroalDataSource;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.net.URL;
import java.sql.Connection;
import java.util.Map;
import org.acme.hiblive.DocumentStore;
import org.junit.jupiter.api.Test;

/** HIB-CONFIG-020 against a real Oracle server with the statement fetch size left unset. */
@QuarkusTest
@TestProfile(BootUiQuarkusOracleLiveTest.LiveProfile.class)
@QuarkusTestResource(value = OracleLiveResource.class, restrictToAnnotatedClass = true)
class BootUiQuarkusOracleLiveTest {

    public static final class LiveProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            // The database kind is build time; the resource supplies the runtime URL and credentials.
            return Map.of("quarkus.datasource.db-kind", "oracle", "quarkus.datasource.devservices.enabled", "false");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Inject
    HibernateAdvisorObservationSource observationSource;

    @Inject
    DocumentStore store;

    @Inject
    AgroalDataSource dataSource;

    @Test
    void unsetFetchSizeIsReportedOnOracleWhileThePostgreSqlLobRuleIsNot() throws Exception {
        HibernateLiveScans.roundTrip(store);
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("Oracle");
        }
        var settings = HibernateLiveScans.settings(observationSource);
        assertThat(settings.oracle()).isTrue();
        assertThat(settings.postgresql()).isFalse();
        assertThat(settings.jdbcFetchSize()).isZero();

        JsonNode report = HibernateLiveScans.scan(baseUrl);

        JsonNode fetchSize = HibernateLiveScans.result(report, ORACLE_FETCH_SIZE);
        assertThat(fetchSize.isMissingNode()).as(report.toString()).isFalse();
        assertThat(fetchSize.path("violationCount").asInt()).isEqualTo(1);
        assertThat(fetchSize.path("sampleViolations").toString())
                .contains("Oracle was detected and hibernate.jdbc.fetch_size is not configured");
        assertThat(HibernateLiveScans.ruleIds(report)).doesNotContain(POSTGRES_LOB);
    }
}
