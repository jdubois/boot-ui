package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.lang.annotation.Annotation;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import org.acme.hibkotlin.Author;
import org.acme.hibkotlin.Book;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;

/**
 * Real-boot checks for the Hibernate advisor's Kotlin data-class rule, HIB-ENTITY-011, on a Quarkus Kotlin
 * application whose entities are compiled by kotlinc with the {@code jpa} (no-arg) and {@code all-open} compiler
 * plugins. {@link Book} is a {@code data class} and {@link Author} a regular class; the rule must report only the
 * former, with a location that resolves to its Kotlin source file.
 */
@QuarkusTest
class BootUiQuarkusKotlinDataClassEntityTest {

    private static final Map<String, String> JSON_HEADERS = Map.of("Content-Type", "application/json");

    @TestHTTPResource
    URL baseUrl;

    @Inject
    EntityManager entityManager;

    @Test
    void entitiesAreKotlinCompiledWithTheJpaAndAllOpenPlugins() throws NoSuchMethodException {
        for (Class<?> entity : new Class<?>[] {Book.class, Author.class}) {
            assertThat(Arrays.stream(entity.getAnnotations())
                            .map(Annotation::annotationType)
                            .map(Class::getName))
                    .as("%s is produced by the Kotlin compiler", entity.getSimpleName())
                    .contains("kotlin.Metadata");
            assertThat(Modifier.isFinal(entity.getModifiers()))
                    .as("all-open opens %s for jakarta.persistence.Entity", entity.getSimpleName())
                    .isFalse();
        }
        assertThat(Book.class.getDeclaredConstructor())
                .as("Book.title has no default, so only the jpa plugin can provide a no-argument constructor")
                .isNotNull();
    }

    @Test
    void kotlinEntitiesArePersistedAndLoadedThroughHibernate() {
        long[] ids = QuarkusTransaction.requiringNew().call(() -> {
            Book book = new Book("Kotlin in Action", null);
            Author author = new Author("Ada");
            entityManager.persist(book);
            entityManager.persist(author);
            return new long[] {book.getId(), author.getId()};
        });

        QuarkusTransaction.requiringNew().run(() -> {
            assertThat(entityManager.find(Book.class, ids[0])).isEqualTo(new Book("Kotlin in Action", ids[0]));

            Author author = entityManager.getReference(Author.class, ids[1]);
            assertThat(Hibernate.isInitialized(author)).isFalse();
            assertThat(author.getName()).isEqualTo("Ada");
            assertThat(Hibernate.isInitialized(author)).isTrue();
        });
    }

    @Test
    void scanReportsTheDataClassEntityOnlyWithItsKotlinSourceLocation() {
        Response scan = new BootUiHttpProbe(baseUrl.toExternalForm()).post("/bootui/api/hibernate/scan", JSON_HEADERS);
        assertThat(scan.status()).as("POST /bootui/api/hibernate/scan status").isEqualTo(200);
        JsonNode scanned = scan.json();
        assertThat(scanned.path("evidence").path("usable").asBoolean()).isTrue();
        assertThat(scanned.path("evidence").path("coverageComplete").asBoolean(false))
                .isTrue();
        assertThat(scanned.path("scan").path("status").asText()).isEqualTo("SCANNED");
        assertThat(scanned.path("diagnostics")).isEmpty();
        assertThat(scanned.path("entitiesAnalyzed").asInt()).isEqualTo(2);
        assertThat(scanned.path("violationDetails").path("locationNotes")).isEmpty();

        JsonNode dataClass = null;
        for (JsonNode result : scanned.path("results")) {
            if ("HIB-ENTITY-011".equals(result.path("id").asText())) {
                assertThat(dataClass).as("HIB-ENTITY-011 is reported once").isNull();
                dataClass = result;
            }
        }
        assertThat(dataClass).as("HIB-ENTITY-011 result").isNotNull();
        assertThat(dataClass.path("status").asText()).isEqualTo("VIOLATION");
        assertThat(dataClass.path("severity").asText()).isEqualTo("HIGH");
        assertThat(dataClass.path("violationCount").asInt()).isEqualTo(1);
        assertThat(dataClass.path("sampleViolations"))
                .singleElement()
                .satisfies(sample -> assertThat(sample.asText())
                        .startsWith("[unit-1] org.acme.hibkotlin.Book is declared as a Kotlin data class;")
                        .doesNotContain("Author"));
        assertThat(dataClass.path("sampleLocations")).singleElement().satisfies(location -> {
            assertThat(location.path("className").asText()).isEqualTo("org.acme.hibkotlin.Book");
            assertThat(location.path("memberName").isNull()).isTrue();
            assertThat(location.path("kind").asText()).isEqualTo("CLASS");
            assertThat(location.path("precision").asText()).isEqualTo("CLASS");
            assertThat(location.path("line").isNull()).isTrue();
            assertThat(location.path("sourceFile").asText()).isEqualTo("Book.kt");
            assertThat(Path.of(location.path("sourcePath").asText()))
                    .isRegularFile()
                    .endsWith(Path.of("src", "main", "kotlin", "org", "acme", "hibkotlin", "Book.kt"));
        });

        for (JsonNode result : scanned.path("results")) {
            for (JsonNode location : result.path("sampleLocations")) {
                String simpleName = location.path("className").asText().replace("org.acme.hibkotlin.", "");
                assertThat(location.path("sourceFile").asText())
                        .as("%s location of %s", result.path("id").asText(), simpleName)
                        .isEqualTo(simpleName + ".kt");
                assertThat(Path.of(location.path("sourcePath").asText()))
                        .isRegularFile()
                        .endsWith(Path.of("src", "main", "kotlin", "org", "acme", "hibkotlin", simpleName + ".kt"));
            }
        }
    }
}
