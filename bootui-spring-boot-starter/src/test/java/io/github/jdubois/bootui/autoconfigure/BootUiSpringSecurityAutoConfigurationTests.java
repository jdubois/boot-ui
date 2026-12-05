package io.github.jdubois.bootui.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.config.Customizer.withDefaults;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import jakarta.servlet.DispatcherType;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.access.intercept.RequestMatcherDelegatingAuthorizationManager;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

@SpringBootTest(
        classes = BootUiSpringSecurityAutoConfigurationTests.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "bootui.enabled=ON")
@ExtendWith(OutputCaptureExtension.class)
class BootUiSpringSecurityAutoConfigurationTests {

    @LocalServerPort
    private int port;

    @Autowired
    @Qualifier("bootUiSecurityFilterChain")
    private SecurityFilterChain bootUiSecurityFilterChain;

    private RestClient client;

    @Test
    void observesAuthenticationWithoutInitializingTheSecurityAdvisorController() {
        var factory = new DefaultListableBeanFactory();
        var manager = RequestMatcherDelegatingAuthorizationManager.builder()
                .anyRequest()
                .authenticated()
                .build();
        factory.registerSingleton(
                "springSecurityFilterChain",
                new FilterChainProxy(
                        new DefaultSecurityFilterChain(AnyRequestMatcher.INSTANCE, new AuthorizationFilter(manager))));
        var provider = new BootUiSpringSecurityAutoConfiguration()
                .bootUiRestApiAuthenticationProvider(factory, new MockEnvironment());
        var route = new MappingDto("GET", "/protected", "example.Controller#get", null, null);

        assertThat(provider.observe(List.of(route)))
                .containsEntry(new Operation("GET", "/protected"), Authentication.RESTRICTED);
    }

    @Test
    void permitsBootUiRouteWhenApplicationSecurityRequiresAuthentication() {
        ResponseEntity<String> bootUi =
                client().get().uri("/bootui/api/overview").retrieve().toEntity(String.class);
        assertThat(bootUi.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> protectedRoute =
                client().get().uri("/protected").retrieve().toEntity(String.class);
        assertThat(protectedRoute.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void permitsMcpJsonRpcPostWithoutCsrfToken() {
        // Non-browser MCP clients (e.g. VS Code) cannot present the SPA CSRF token; a 403 here would
        // make them fall back to an OAuth flow ("Dynamic Client Registration not supported").
        ResponseEntity<String> mcp = client().post()
                .uri("/bootui/api/mcp")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")
                .retrieve()
                .toEntity(String.class);
        assertThat(mcp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void permitsCliToolPostWithoutCsrfToken() {
        // The bootui CLI is a non-browser programmatic client for the same reason MCP clients are: it has no
        // SPA session to carry a CSRF token, so a 403 here would make the whole endpoint unreachable.
        ResponseEntity<String> cli = client().post()
                .uri("/bootui/api/cli/tools/get_overview")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .retrieve()
                .toEntity(String.class);
        assertThat(cli.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void permitsMcpServerTogglePostWithoutCsrfToken() {
        // 'bootui mcp enable|disable' drives this panel action, and the CLI has no SPA session to carry a
        // CSRF token. Only the exact toggle path is exempt; the rest of the panel still requires one.
        ResponseEntity<String> toggle = client().post()
                .uri("/bootui/api/mcp-server/toggle")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"enabled\":false}")
                .retrieve()
                .toEntity(String.class);
        assertThat(toggle.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void stillRequiresACsrfTokenForOtherBootUiWrites() {
        // The exemption above must not become a blanket hole: a write BootUI does not exempt is still
        // rejected before it reaches a handler.
        ResponseEntity<String> denied = client().post()
                .uri("/bootui/api/not-a-real-endpoint")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .retrieve()
                .onStatus(status -> true, (request, response) -> {})
                .toEntity(String.class);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void permitsAuthenticationSessionPostWithoutCsrfToken() {
        ResponseEntity<Void> session =
                client().post().uri("/bootui/api/auth/session").retrieve().toBodilessEntity();

        assertThat(session.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void bootUiSecurityChainMatchesExactRootsAndDescendants() {
        assertThat(bootUiSecurityFilterChain.matches(request("/bootui"))).isTrue();
        assertThat(bootUiSecurityFilterChain.matches(request("/bootui/"))).isTrue();
        assertThat(bootUiSecurityFilterChain.matches(request("/bootui/api"))).isTrue();
        assertThat(bootUiSecurityFilterChain.matches(request("/bootui/api/overview")))
                .isTrue();
        assertThat(bootUiSecurityFilterChain.matches(request("/protected"))).isFalse();
    }

    @Test
    void logsWarningWhenOpeningBootUiRoute(CapturedOutput output) {
        assertThat(output)
                .contains(
                        "BootUI detected Spring Security and is permitting unauthenticated access to /bootui, /bootui/**");
    }

    private MockHttpServletRequest request(String path) {
        return new MockHttpServletRequest("GET", path);
    }

    private RestClient client() {
        if (client == null) {
            client = RestClient.builder()
                    .baseUrl("http://localhost:" + port)
                    .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
                    .build();
        }
        return client;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableWebSecurity
    @Import(TestApplication.ProtectedController.class)
    static class TestApplication {

        @Bean
        SecurityFilterChain applicationSecurity(HttpSecurity http) throws Exception {
            return http.authorizeHttpRequests(authorize -> authorize
                            .dispatcherTypeMatchers(DispatcherType.ERROR)
                            .permitAll()
                            .anyRequest()
                            .authenticated())
                    .httpBasic(withDefaults())
                    .build();
        }

        @RestController
        static class ProtectedController {

            @GetMapping("/protected")
            String protectedEndpoint() {
                return "protected";
            }
        }
    }
}
