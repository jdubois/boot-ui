package io.github.jdubois.bootui.sample;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.SmartFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "spring.docker.compose.enabled=false",
            "bootui.show-banner=false",
            "springdoc.api-docs.path=/api/docs",
            "springdoc.paths-to-exclude=/api/errors/conflict",
            "springdoc.group-configs[0].group=errors",
            "springdoc.group-configs[0].paths-to-match=/api/errors/**",
            "springdoc.group-configs[0].paths-to-exclude=/api/errors/conflict"
        })
@Import(SpringApiExposureOpenApiTest.CustomizerProbe.class)
class SpringApiExposureOpenApiTest {

    static final AtomicInteger CUSTOMIZATIONS = new AtomicInteger();
    static final AtomicInteger FACTORY_CALLBACKS = new AtomicInteger();
    static final AtomicInteger FACTORY_OBJECTS = new AtomicInteger();
    static volatile boolean tracingFactoryCallbacks;

    @LocalServerPort
    int port;

    @Test
    void observesTheAlreadyGeneratedSpringdocModelWithoutRequestingItDuringAScan() {
        CUSTOMIZATIONS.set(0);
        BootUiHttpProbe probe = new BootUiHttpProbe("http://localhost:" + port);
        JsonNode before = scan(probe);
        assertThat(endpoint(before, "/api/errors/not-found")
                        .path("documentation")
                        .asText())
                .isEqualTo("UNAVAILABLE");
        assertThat(endpoint(before, "/api/secure").path("authentication").asText())
                .isEqualTo("RESTRICTED");
        assertThat(CUSTOMIZATIONS).hasValue(0);

        assertThat(probe.get("/api/docs").status()).isEqualTo(200);
        int invokedByDocumentRequest = CUSTOMIZATIONS.get();
        assertThat(invokedByDocumentRequest).isPositive();
        JsonNode after = scan(probe);
        assertThat(CUSTOMIZATIONS).hasValue(invokedByDocumentRequest);
        assertThat(endpoint(after, "/api/errors/not-found")
                        .path("documentation")
                        .asText())
                .isEqualTo("DOCUMENTED");
        assertThat(endpoint(after, "/api/errors/conflict").path("documentation").asText())
                .isEqualTo("UNKNOWN");

        assertThat(probe.get("/api/docs/errors").status()).isEqualTo(200);
        int invokedByGroupRequest = CUSTOMIZATIONS.get();
        after = scan(probe);
        assertThat(CUSTOMIZATIONS).hasValue(invokedByGroupRequest);
        JsonNode excluded = endpoint(after, "/api/errors/conflict");
        assertThat(excluded.path("documentation").asText()).isEqualTo("UNDOCUMENTED");
        assertThat(excluded.path("undocumented").asBoolean()).isTrue();
    }

    private static JsonNode scan(BootUiHttpProbe probe) {
        probe.get("/bootui/api/overview");
        String csrf = probe.cookie("XSRF-TOKEN").orElseThrow();
        int previousFactoryCallbacks = FACTORY_CALLBACKS.get();
        int previousFactoryObjects = FACTORY_OBJECTS.get();
        tracingFactoryCallbacks = true;
        try {
            var response = probe.post(
                    "/bootui/api/rest-api/scan",
                    Map.of("Content-Type", "application/json", "Origin", probe.origin(), "X-XSRF-TOKEN", csrf));
            assertThat(response.status()).isEqualTo(200);
            assertThat(FACTORY_CALLBACKS).hasValue(previousFactoryCallbacks);
            assertThat(FACTORY_OBJECTS).hasValue(previousFactoryObjects);
            return response.json().path("exposure");
        } finally {
            tracingFactoryCallbacks = false;
        }
    }

    private static void factoryCallback() {
        if (tracingFactoryCallbacks
                && StackWalker.getInstance()
                        .walk(frames -> frames.anyMatch(frame -> frame.getClassName()
                                        .equals(
                                                "io.github.jdubois.bootui.autoconfigure.restapi.SpringApiExposureProvider")
                                && frame.getMethodName().equals("observe")))) {
            FACTORY_CALLBACKS.incrementAndGet();
        }
    }

    private static JsonNode endpoint(JsonNode exposure, String path) {
        for (JsonNode endpoint : exposure.path("endpoints")) {
            if ("GET".equals(endpoint.path("method").asText())
                    && path.equals(endpoint.path("path").asText())) return endpoint;
        }
        throw new AssertionError("Missing route " + path + " in " + exposure);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class CustomizerProbe {
        @Bean
        OpenApiCustomizer exposureTestCustomizer() {
            return model -> CUSTOMIZATIONS.incrementAndGet();
        }

        @Bean
        SmartFactoryBean<Object> unrelatedApplicationFactory() {
            return new SmartFactoryBean<>() {
                @Override
                public Object getObject() {
                    FACTORY_OBJECTS.incrementAndGet();
                    factoryCallback();
                    return new Object();
                }

                @Override
                public Class<?> getObjectType() {
                    factoryCallback();
                    return Object.class;
                }

                @Override
                public boolean supportsType(Class<?> requestedType) {
                    factoryCallback();
                    return false;
                }
            };
        }
    }
}
