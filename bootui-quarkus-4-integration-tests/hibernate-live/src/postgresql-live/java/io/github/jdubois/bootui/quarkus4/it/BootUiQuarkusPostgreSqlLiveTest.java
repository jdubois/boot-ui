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
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import org.acme.hiblive.DocumentStore;
import org.junit.jupiter.api.Test;

/** HIB-MAP-024 against a real PostgreSQL server: the dialect family comes from the live SessionFactory. */
@QuarkusTest
@TestProfile(BootUiQuarkusPostgreSqlLiveTest.LiveProfile.class)
@QuarkusTestResource(value = PostgreSqlLiveResource.class, restrictToAnnotatedClass = true)
class BootUiQuarkusPostgreSqlLiveTest {

    public static final class LiveProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            // The database kind is build time; the resource supplies the runtime URL and credentials.
            return Map.of(
                    "quarkus.datasource.db-kind", "postgresql", "quarkus.datasource.devservices.enabled", "false");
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
    void lobStringAndBytesAreReportedOnPostgreSqlButTheExplicitTextMappingAndFetchSizeAreNot() throws Exception {
        HibernateLiveScans.roundTrip(store);
        assertThat(columnTypes())
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "id", "bigint",
                        "title", "character varying",
                        "body", "oid",
                        "payload", "oid",
                        "notes", "text"));
        var settings = HibernateLiveScans.settings(observationSource);
        assertThat(settings.postgresql()).isTrue();
        assertThat(settings.oracle()).isFalse();

        JsonNode report = HibernateLiveScans.scan(baseUrl);

        JsonNode lob = HibernateLiveScans.result(report, POSTGRES_LOB);
        assertThat(lob.isMissingNode()).as(report.toString()).isFalse();
        assertThat(lob.path("violationCount").asInt()).isEqualTo(2);
        assertThat(HibernateLiveScans.members(lob)).containsExactlyInAnyOrder("body", "payload");
        assertThat(lob.path("sampleViolations").toString())
                .contains("Document#body is @Lob on PostgreSQL", "Document#payload is @Lob on PostgreSQL")
                .doesNotContain("Document#notes");
        assertThat(HibernateLiveScans.ruleIds(report)).doesNotContain(ORACLE_FETCH_SIZE);
    }

    private Map<String, String> columnTypes() throws Exception {
        Map<String, String> types = new LinkedHashMap<>();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet columns =
                        statement.executeQuery("select column_name, data_type from information_schema.columns"
                                + " where table_schema = current_schema() and table_name = 'document'")) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("PostgreSQL");
            while (columns.next()) {
                types.put(columns.getString(1), columns.getString(2));
            }
        }
        return types;
    }
}
