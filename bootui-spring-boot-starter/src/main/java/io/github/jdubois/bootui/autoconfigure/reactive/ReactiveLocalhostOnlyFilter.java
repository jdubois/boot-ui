package io.github.jdubois.bootui.autoconfigure.reactive;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.autoconfigure.safety.LocalhostGuardConfigSupport;
import io.github.jdubois.bootui.engine.safety.ContainerGatewayDetector;
import io.github.jdubois.bootui.engine.safety.LocalhostGuard;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Allow;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reject;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardRequest;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.web.WebServerNamespace;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Reactive (WebFlux) sibling of {@code LocalhostOnlyFilter}: the exact same thin binding over the
 * framework-neutral {@link LocalhostGuard}, translating a {@link ServerWebExchange} instead of an
 * {@code HttpServletRequest}/{@code HttpServletResponse} pair. See {@code LocalhostOnlyFilter}'s
 * Javadoc for the full policy write-up (trusted-source / Host allow-list / cross-site-write defenses,
 * their order, and the canonical 403 message) &mdash; that policy is unchanged here, it lives entirely
 * in the engine {@link LocalhostGuard}.
 *
 * <p>The guard-config translation (caching / lazy gateway resolution) is shared with the servlet
 * filter via {@link LocalhostGuardConfigSupport}, since none of it touches a servlet or reactive
 * request type. Only the request/response glue that genuinely differs by transport &mdash; reading the
 * {@link ServerHttpRequest}, and per-reason rejection logging &mdash; stays local to this class,
 * mirroring how the Quarkus Vert.x binding remains its own independent translation layer over the same
 * guard.</p>
 */
public class ReactiveLocalhostOnlyFilter extends AbstractReactiveBootUiFilter implements Ordered {

    private static final Logger log = LoggerFactory.getLogger(ReactiveLocalhostOnlyFilter.class);

    private final LocalhostGuard guard = new LocalhostGuard();
    private final LocalhostGuardConfigSupport configSupport;
    private final boolean nativeForwarding;
    private final TailscaleAccessState tailscale;

    public ReactiveLocalhostOnlyFilter(BootUiProperties properties) {
        this(properties, new ContainerGatewayDetector());
    }

    ReactiveLocalhostOnlyFilter(BootUiProperties properties, ContainerGatewayDetector gatewayDetector) {
        this(properties, gatewayDetector, false, properties.getTailscale().createState());
    }

    public ReactiveLocalhostOnlyFilter(BootUiProperties properties, boolean nativeForwarding) {
        this(properties, nativeForwarding, properties.getTailscale().createState());
    }

    public ReactiveLocalhostOnlyFilter(
            BootUiProperties properties, boolean nativeForwarding, TailscaleAccessState tailscale) {
        this(properties, new ContainerGatewayDetector(), nativeForwarding, tailscale);
    }

    private ReactiveLocalhostOnlyFilter(
            BootUiProperties properties,
            ContainerGatewayDetector gatewayDetector,
            boolean nativeForwarding,
            TailscaleAccessState tailscale) {
        super(properties);
        this.tailscale = tailscale;
        this.configSupport = new LocalhostGuardConfigSupport(properties, gatewayDetector);
        this.nativeForwarding = nativeForwarding;
    }

    /**
     * Returns whether {@code remoteAddr} is a genuinely trusted source (loopback, a configured trusted
     * range, or a trusted container gateway) under the same {@link LocalhostGuard} policy and
     * {@link LocalhostGuardConfigSupport} cache this filter uses — <em>not</em> whether
     * {@code bootui.allow-non-localhost} merely bypassed the check. Reused by
     * {@code ReactiveApiAuthenticationFilter} and {@code ReactiveRequestCorrelationFilter} so bearer-token
     * authentication and opt-in request-id header exposure treat an already-trusted source (e.g. via
     * {@code bootui.trusted-proxies} or {@code bootui.trust-container-gateway}) exactly as frictionlessly
     * as this filter does, instead of re-deriving a narrower, drift-prone notion of "local".
     */
    public boolean isTrustedSource(String remoteAddr) {
        return guard.isTrustedSource(remoteAddr, configSupport.buildConfig(log));
    }

    /**
     * Matches the servlet filter's {@code FilterRegistrationBean} order ({@code Integer.MIN_VALUE + 1}),
     * one after {@link ReactiveSecurityHeadersFilter}: WebFlux has no registration-level ordering, so
     * this is the sole ordering mechanism.
     */
    @Override
    public int getOrder() {
        return Integer.MIN_VALUE + 1;
    }

    @Override
    protected boolean shouldNotFilter(ServerWebExchange exchange) {
        return !isBootUiRequest(exchange.getRequest());
    }

    @Override
    protected Mono<Void> doFilterInternal(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        LocalhostGuardRequest guardRequest = new LocalhostGuardRequest(
                request.getMethod() != null ? request.getMethod().name() : null,
                remoteAddress(request),
                ReactivePeerAddress.hostAuthority(request),
                request.getHeaders().getFirst("Origin"),
                request.getHeaders().getFirst("Sec-Fetch-Site"),
                request.getURI().getScheme());

        var identity = ReactivePeerAddress.identity(request);
        String path = pathWithinApplication(request);
        LocalhostGuardDecision decision =
                guard.decide(guardRequest, configSupport.buildConfig(log), tailscale, identity);

        if (decision instanceof Reject reject) {
            tailscale.refused(identity, reject, guardRequest.method(), path);
            logRejection(reject, request);
            // Not escaped: mirrors LocalhostOnlyFilter.reject(...), the message is an engine-owned
            // fixed string, never attacker-controlled input.
            return writeJson(exchange, HttpStatus.FORBIDDEN, "{\"error\":\"" + reject.message() + "\"}");
        }

        if (decision instanceof Allow allow && allow.trustedViaGateway()) {
            configSupport.warnTrustedGatewayOnce(log, allow.trustedGateway());
        }
        exchange.getAttributes()
                .put(
                        TailscaleAccessState.REQUEST,
                        new TailscaleAccessState.Request(identity, guardRequest.remoteAddr()));
        if (TailscaleAccessState.observesResponse(identity, guardRequest.method(), path)) {
            exchange.getResponse().beforeCommit(() -> {
                var status = exchange.getResponse().getStatusCode();
                tailscale.responded(identity, guardRequest.method(), path, status == null ? 200 : status.value());
                return Mono.empty();
            });
        }
        return chain.filter(exchange);
    }

    /**
     * The raw TCP peer address of the socket, mirroring {@code HttpServletRequest#getRemoteAddr()}.
     * Never a forwarded header &mdash; matches the guard's contract that {@code remoteAddr} is the
     * actual peer, not client-supplied.
     */
    public String remoteAddress(ServerHttpRequest request) {
        return ReactivePeerAddress.remoteAddress(request, nativeForwarding);
    }

    public boolean permitsDeveloperPage(ServerHttpRequest request) {
        return tailscale.rejection(ReactivePeerAddress.identity(request)) == null;
    }

    public Mono<Void> filterApplication(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        // The management child context inherits the application's WebFilters, but has its own Actuator guard.
        if (!tailscale.protectsApplication() || isBootUiRequest(request)) return chain.filter(exchange);
        var context = exchange.getApplicationContext();
        if (context != null && WebServerNamespace.MANAGEMENT.equals(WebServerNamespace.from(context))) {
            return chain.filter(exchange);
        }
        Reject denied = tailscale.applicationRejection(ReactivePeerAddress.identity(request), remoteAddress(request));
        if (denied != null) {
            return writeJson(exchange, HttpStatus.FORBIDDEN, "{\"error\":\"" + denied.message() + "\"}");
        }
        return chain.filter(exchange);
    }

    private void logRejection(Reject reject, ServerHttpRequest request) {
        switch (reject.reason()) {
            case AMBIGUOUS_PROXY, TAILSCALE_DISABLED, FUNNEL_REQUEST, NO_TAILNET_IDENTITY, TAILNET_USER_NOT_ALLOWED ->
                log.debug("BootUI rejected a proxied request: {}", reject.reason());
            case NON_LOOPBACK_SOURCE ->
                log.warn(
                        "BootUI rejected non-loopback request from {} to {}",
                        remoteAddress(request),
                        request.getPath().value());
            case DISALLOWED_HOST ->
                log.warn(
                        "BootUI rejected request with disallowed Host '{}' to {}",
                        request.getHeaders().getFirst("Host"),
                        request.getPath().value());
            case CROSS_SITE_WRITE ->
                log.warn(
                        "BootUI rejected cross-site {} request to {}",
                        request.getMethod(),
                        request.getPath().value());
        }
    }
}
