package io.github.jdubois.bootui.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveLocalhostOnlyFilter;
import io.github.jdubois.bootui.autoconfigure.safety.LocalhostOnlyFilter;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardRequest;
import io.github.jdubois.bootui.spi.CorrelationContext;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration;
import org.springframework.boot.webflux.autoconfigure.error.ErrorWebFluxAutoConfiguration;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorMvcAutoConfiguration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

class DeveloperPagesTests {
    private static final LocalhostGuardRequest LOCAL =
            new LocalhostGuardRequest("GET", "127.0.0.1", "localhost", null, "none");
    private final BootUiProperties properties = new BootUiProperties();
    private final DeveloperPages pages = new DeveloperPages(properties, "/app");

    @EnableConfigurationProperties(BootUiProperties.class)
    static class Settings {}

    @ParameterizedTest
    @CsvSource({"false,false,false", "true,false,false", "true,true,false", "true,true,true"})
    void springErrorViewsWinUnlessExplicitlyOverriddenLocally(
            boolean custom, boolean override, boolean serve, @TempDir Path dir) throws Exception {
        properties.getTailscale().setEnabled(BootUiProperties.Mode.ON);
        properties.getTailscale().setAllowedUsers(new String[] {"developer@example.org"});
        if (custom) {
            Files.createDirectories(dir.resolve("error"));
            Files.writeString(dir.resolve("error/404.html"), "Application not found");
        }
        String[] settings = {
            "spring.web.resources.static-locations=" + dir.toUri(),
            "bootui.path=/tools",
            "bootui.developer-pages.override-application-pages=" + override
        };
        String expected = custom && (!override || serve) ? "Application not found" : "Your application is running";
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        TomcatServletWebServerAutoConfiguration.class,
                        DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class,
                        ErrorMvcAutoConfiguration.class))
                .withUserConfiguration(Settings.class, MvcDeveloperPagesConfiguration.class)
                .withBean(LocalhostOnlyFilter.class, () -> new LocalhostOnlyFilter(properties))
                .withPropertyValues(settings)
                .run(context -> {
                    var mvc = MockMvcBuilders.webAppContextSetup(context.getSourceApplicationContext())
                            .build();
                    var response = mvc.perform(get("/error")
                                    .accept(MediaType.TEXT_HTML)
                                    .header("Sec-Fetch-Dest", "document")
                                    .header("Host", "localhost")
                                    .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/")
                                    .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                                    .with(request -> {
                                        request.setDispatcherType(DispatcherType.ERROR);
                                        if (serve) request.addHeader("Tailscale-User-Login", "developer@example.org");
                                        return request;
                                    }))
                            .andReturn()
                            .getResponse();
                    assertThat(response.getStatus()).isEqualTo(404);
                    assertThat(response.getContentAsString()).contains(expected);
                    if (override && !serve)
                        assertThat(response.getContentAsString()).contains("/tools/#/mappings");
                });
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(WebFluxAutoConfiguration.class, ErrorWebFluxAutoConfiguration.class))
                .withUserConfiguration(Settings.class, ReactiveDeveloperPagesConfiguration.class)
                .withBean(ReactiveLocalhostOnlyFilter.class, () -> new ReactiveLocalhostOnlyFilter(properties))
                .withPropertyValues(settings)
                .run(context -> {
                    var request = MockServerHttpRequest.get("/")
                            .remoteAddress(new InetSocketAddress("127.0.0.1", 8080))
                            .header("Sec-Fetch-Dest", "document")
                            .header("Host", "localhost")
                            .accept(MediaType.TEXT_HTML);
                    if (serve) request.header("Tailscale-User-Login", "developer@example.org");
                    var exchange = MockServerWebExchange.from(request);
                    context.getBean(ErrorWebExceptionHandler.class)
                            .handle(exchange, new ResponseStatusException(HttpStatus.NOT_FOUND))
                            .block();
                    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                    String body = exchange.getResponse().getBodyAsString().block();
                    assertThat(body).contains(expected);
                    if (override && !serve) assertThat(body).contains("/tools/#/mappings");
                });
    }

    @Test
    void suggestionsUseOnlyDeclaredTemplatesAndNeverRequestValues() {
        properties.setPath("/tools");
        var renderer = new DeveloperPages(properties, "/app");
        renderer.setRoutes(Stream.of("/api/customers/{id}", "/tools/config", "/bootui/api"));
        assertThat(renderer.render(
                        404, "/api/customer/private", LOCAL, "document", "text/html", CorrelationContext.NONE, null))
                .contains(
                        "<strong>GET</strong> /app/api/customers/{id}",
                        "/app/tools/#/http-probe?method=GET&amp;path=%2Fapp%2Fapi%2Fcustomers%2F%7Bid%7D")
                .doesNotContain("private");
        properties.setReadOnly(true);
        properties.panel("mappings").setEnabled(false);
        assertThat(renderer.render(
                        404, "/api/customer/private", LOCAL, "document", "text/html", CorrelationContext.NONE, null))
                .doesNotContain("private", "/customers", "#/http-probe", "#/mappings");
    }

    @Test
    void nonBrowserAndRemoteRequestsAreUntouchedEvenWithOverrides() {
        properties.setAllowNonLocalhost(true);
        properties.getDeveloperPages().setOverrideApplicationPages(true);
        for (var request : new LocalhostGuardRequest[] {
            new LocalhostGuardRequest("GET", "192.0.2.1", "localhost", null, null),
            new LocalhostGuardRequest("GET", "127.0.0.1", "example.org", null, null)
        }) {
            assertThat(pages.render(404, "/", request, "document", "text/html", CorrelationContext.NONE, null))
                    .isNull();
        }
        assertThat(pages.render(404, "/", LOCAL, "empty", "text/html", CorrelationContext.NONE, null))
                .isNull();
        assertThat(pages.render(404, "/", LOCAL, "document", "application/json", CorrelationContext.NONE, null))
                .isNull();
        assertThat(pages.render(404, "/", LOCAL, "document", "text/html;q=0", CorrelationContext.NONE, null))
                .isNull();
        assertThat(pages.render(404, "/", LOCAL, "document", "broken", CorrelationContext.NONE, null))
                .isNull();
        assertThat(pages.render(404, "/bootui/api/x", LOCAL, "document", "text/html", CorrelationContext.NONE, null))
                .isNull();
        assertThat(pages.render(403, "/", LOCAL, "document", "text/html", CorrelationContext.NONE, null))
                .isNull();
    }

    @Test
    void welcomeAndErrorPageSwitchesAreIndependent() {
        var settings = properties.getDeveloperPages();
        settings.setWelcome(false);
        assertThat(pages.render(404, "/", LOCAL, "document", "text/html", CorrelationContext.NONE, null))
                .contains("Page not found")
                .doesNotContain("Your application is running");
        settings.setNotFound(false);
        assertThat(pages.render(404, "/", LOCAL, "document", "text/html", CorrelationContext.NONE, null))
                .isNull();
        properties.panel("exceptions").setEnabled(false);
        assertThat(pages.render(
                        500,
                        "/",
                        LOCAL,
                        "document",
                        "text/html",
                        CorrelationContext.NONE,
                        new IllegalArgumentException()))
                .contains("Internal server error")
                .doesNotContain("IllegalArgumentException", "#/exceptions");
        settings.setServerError(false);
        assertThat(pages.render(500, "/", LOCAL, "document", "text/html", CorrelationContext.NONE, null))
                .isNull();
    }
}
