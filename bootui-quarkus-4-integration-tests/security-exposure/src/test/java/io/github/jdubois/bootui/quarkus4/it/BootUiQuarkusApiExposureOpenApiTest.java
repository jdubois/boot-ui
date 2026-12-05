package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.quarkus4.restapi.QuarkusApiExposureProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.net.URL;
import java.util.List;
import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Test;

@QuarkusTest
class BootUiQuarkusApiExposureOpenApiTest {

    @TestHTTPResource
    URL baseUrl;

    @Inject
    Config config;

    @Test
    void observesTheAlreadyMaterializedSmallRyeDocument() {
        var probe = new BootUiHttpProbe(baseUrl.toExternalForm());
        assertThat(probe.get("/q/openapi?format=json").status()).isEqualTo(200);
        var route =
                new MappingDto("GET", "/api-exposure-fixture", "org.acme.exposure.ApiExposureResource#get", null, null);
        var observation = new QuarkusApiExposureProvider(config).observe(List.of(route));
        assertThat(observation.documentationAvailable()).isTrue();
        assertThat(observation.documented()).contains(new Operation("GET", "/api-exposure-fixture"));
    }
}
