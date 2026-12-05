package io.github.jdubois.bootui.engine.restapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.MappingProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Observation;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RestApiExposureServiceTests {
    @Test
    void joinsApplicationRoutesWithDocumentationAndConservativeSecurityEvidence() {
        List<MappingDto> routes = List.of(
                route("GET", "/pets/{id}", "example.app.Pets#get"),
                route("POST", "/pets", "example.app.Pets#create"),
                route("DELETE", "/pets/{id}", "example.app.Pets#delete"),
                route("PUT", "/other", "example.app.Pets#update"),
                route("ANY", "/any", "example.app.Pets#any"),
                route("GET", "/actuator/health", "org.springframework.boot.HealthEndpoint#health"),
                route("GET", "/functional", "unknown.handler"));
        Observation observed = new Observation(
                true,
                true,
                Set.of(new Operation("GET", "/pets/{petId}")),
                Map.of(
                        new Operation("POST", "/pets"), Authentication.PUBLIC,
                        new Operation("DELETE", "/pets/{id}"), Authentication.RESTRICTED),
                "");
        var report = service(routes, observed, "/app").scan(List.of("example.app"));

        assertThat(report.source()).isEqualTo("LIVE");
        assertThat(report.status()).isEqualTo("PARTIAL");
        assertThat(report.unclassifiedRoutes()).isEqualTo(1);
        assertThat(report.undocumentedCount()).isEqualTo(3);
        assertThat(report.unauthenticatedMutationCount()).isEqualTo(1);
        assertThat(report.endpoints()).hasSize(5);
        assertThat(report.endpoints()).anySatisfy(endpoint -> {
            assertThat(endpoint.path()).isEqualTo("/app/pets/{id}");
            assertThat(endpoint.method()).isEqualTo("GET");
            assertThat(endpoint.documentation()).isEqualTo("DOCUMENTED");
            assertThat(endpoint.authentication()).isEqualTo("UNKNOWN");
        });
        assertThat(report.endpoints()).anySatisfy(endpoint -> {
            assertThat(endpoint.path()).isEqualTo("/app/pets");
            assertThat(endpoint.undocumented()).isTrue();
            assertThat(endpoint.unauthenticatedMutation()).isTrue();
        });
        assertThat(report.endpoints()).anySatisfy(endpoint -> {
            assertThat(endpoint.path()).isEqualTo("/app/any");
            assertThat(endpoint.documentation()).isEqualTo("UNKNOWN");
            assertThat(endpoint.unauthenticatedMutation()).isFalse();
        });
        assertThat(report.endpoints()).anySatisfy(endpoint -> {
            assertThat(endpoint.path()).isEqualTo("/app/other");
            assertThat(endpoint.authentication()).isEqualTo("UNKNOWN");
            assertThat(endpoint.unauthenticatedMutation()).isFalse();
        });
    }

    @Test
    void absentAndIncompleteDocumentsNeverProduceShadowApiFindings() {
        List<MappingDto> routes = List.of(route("POST", "/pets", "example.app.Pets#create"));
        var absent = service(routes, Observation.unavailable("No OpenAPI model."), "")
                .scan(List.of("example.app"));
        assertThat(absent.endpoints().get(0).documentation()).isEqualTo("UNAVAILABLE");
        assertThat(absent.undocumentedCount()).isZero();
        assertThat(absent.unauthenticatedMutationCount()).isZero();

        var incomplete = service(routes, new Observation(true, false, Set.of(), Map.of(), "Incomplete."), "")
                .scan(List.of("example.app"));
        assertThat(incomplete.endpoints().get(0).documentation()).isEqualTo("UNKNOWN");
        assertThat(incomplete.undocumentedCount()).isZero();
    }

    @Test
    void unresolvedAuthenticationMakesAnOtherwiseCompleteInventoryPartial() {
        List<MappingDto> routes = List.of(route("POST", "/pets", "example.app.Pets#create"));
        var report = service(
                        routes, new Observation(true, true, Set.of(new Operation("POST", "/pets")), Map.of(), ""), "")
                .scan(List.of("example.app"));

        assertThat(report.status()).isEqualTo("PARTIAL");
        assertThat(report.message()).contains("Authentication is unknown");
        assertThat(report.endpoints().get(0).documentation()).isEqualTo("DOCUMENTED");
        assertThat(report.endpoints().get(0).authentication()).isEqualTo("UNKNOWN");
        assertThat(report.unauthenticatedMutationCount()).isZero();
    }

    @Test
    void boundsAndMasksTheCachedInventory() {
        List<MappingDto> routes = java.util.stream.IntStream.range(0, 1002)
                .mapToObj(index -> route("GET", "/items/" + index, "example.app.Pets#get"))
                .toList();
        var report = service(routes, Observation.unavailable("No model."), "").scan(List.of("example.app"));
        assertThat(report.endpoints()).hasSize(1000);
        assertThat(report.truncated()).isTrue();
        assertThat(report.status()).isEqualTo("PARTIAL");

        var secret = service(
                        List.of(
                                route("GET", "/items/AKIAIOSFODNN7EXAMPLE;token=abc", "example.app.Pets#get"),
                                route("GET", "/items/{id:AKIAIOSFODNN7EXAMPLE}", "example.app.Pets#get")),
                        Observation.unavailable("No model."),
                        "")
                .scan(List.of("example.app"));
        assertThat(secret.endpoints())
                .allSatisfy(endpoint -> assertThat(endpoint.path()).doesNotContain("AKIAIOSFODNN7EXAMPLE", "abc"));
    }

    private static RestApiExposureService service(List<MappingDto> routes, Observation observation, String basePath) {
        MappingProvider mappings = new MappingProvider() {
            public boolean available() {
                return true;
            }

            public List<MappingDto> mappings() {
                return routes;
            }

            public String basePath() {
                return basePath;
            }
        };
        RestApiExposureProvider evidence = ignored -> observation;
        return new RestApiExposureService(mappings, evidence, "LIVE");
    }

    private static MappingDto route(String method, String path, String handler) {
        return new MappingDto(method, path, handler, null, null);
    }
}
