package io.github.jdubois.bootui.quarkus4.it;

import static io.github.jdubois.bootui.quarkus4.it.HibernateLiveScans.ORACLE_FETCH_SIZE;
import static io.github.jdubois.bootui.quarkus4.it.HibernateLiveScans.POSTGRES_LOB;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.engine.hibernate.HibernateAdvisorObservationSource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.net.URL;
import org.acme.hiblive.DocumentStore;
import org.junit.jupiter.api.Test;

/**
 * Docker-free control for the live profiles: the same {@code @Lob} model with an unset statement fetch size on H2.
 * H2 is neither PostgreSQL nor Oracle, so both dialect-family rules are observed as not applicable rather than
 * reported or left as an evidence gap.
 */
@QuarkusTest
class BootUiQuarkusHibernateDialectH2Test {

    @TestHTTPResource
    URL baseUrl;

    @Inject
    HibernateAdvisorObservationSource observationSource;

    @Inject
    DocumentStore store;

    @Test
    void neitherDialectFamilyRuleReportsTheLobModelOrTheUnsetFetchSizeOnH2() {
        HibernateLiveScans.roundTrip(store);
        var settings = HibernateLiveScans.settings(observationSource);
        assertThat(settings.postgresql()).isFalse();
        assertThat(settings.oracle()).isFalse();
        assertThat(settings.jdbcFetchSize()).as("observed unset fetch size").isZero();

        JsonNode report = HibernateLiveScans.scan(baseUrl);

        assertThat(HibernateLiveScans.ruleIds(report)).doesNotContain(POSTGRES_LOB, ORACLE_FETCH_SIZE);
    }
}
