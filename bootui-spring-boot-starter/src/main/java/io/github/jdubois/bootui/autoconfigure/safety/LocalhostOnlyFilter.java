package io.github.jdubois.bootui.autoconfigure.safety;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.autoconfigure.web.AbstractBootUiFilter;
import io.github.jdubois.bootui.engine.safety.ContainerGatewayDetector;
import io.github.jdubois.bootui.engine.safety.LocalhostGuard;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Allow;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reject;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardRequest;
import io.github.jdubois.bootui.engine.safety.TailnetIdentity;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Rejects any BootUI request that does not originate from the local machine.
 *
 * <p>This Spring servlet filter is a thin binding over the framework-neutral
 * {@link LocalhostGuard}: it translates the {@link HttpServletRequest} and the BootUI configuration
 * into a {@link LocalhostGuardRequest} / {@link io.github.jdubois.bootui.engine.safety.LocalhostGuardConfig},
 * asks the guard to {@link LocalhostGuard#decide decide}, and renders the {@link LocalhostGuardDecision}.
 * The access policy itself (trusted-source / Host allow-list / cross-site-write defenses, their
 * evaluation order, and the canonical 403 messages) lives in the engine so the Quarkus adapter shares
 * it.</p>
 *
 * <p>{@code bootui.allow-non-localhost=true} bypasses only the source restriction:</p>
 * <ol>
 *   <li><strong>Trusted source</strong> — the remote address must be a loopback address, fall
 *       within a range configured via {@code bootui.trusted-proxies} (CIDR notation), or equal an
 *       auto-detected container gateway when {@code bootui.trust-container-gateway} permits it (see
 *       {@link ContainerGatewayDetector}).</li>
 *   <li><strong>Host allow-list (DNS-rebinding defense)</strong> — a present {@code Host} header
 *       must parse as a well-formed authority and resolve to a known loopback name or a configured
 *       {@code bootui.allowed-hosts} entry; a malformed value is rejected the same way.</li>
 *   <li><strong>Cross-site write protection (CSRF defense)</strong> — state-changing methods are
 *       admitted only when Fetch Metadata and Origin satisfy the shared write policy.</li>
 * </ol>
 *
 * <p>The per-instance caches and side effects the guard intentionally does not own (the
 * {@code bootui.trusted-proxies} parse cache, the resolve-once container-gateway snapshot, and the
 * once-only "trusting container gateway" warning) live in {@link LocalhostGuardConfigSupport}, shared
 * with the WebFlux sibling {@code ReactiveLocalhostOnlyFilter} since none of that translation touches a
 * servlet or reactive request type. This class keeps only the per-reason rejection logging, which does
 * read the servlet request.</p>
 *
 * <p>BootUI is a developer tool, not a production endpoint, so we fail closed by default.</p>
 */
public class LocalhostOnlyFilter extends AbstractBootUiFilter {

    private static final Logger log = LoggerFactory.getLogger(LocalhostOnlyFilter.class);

    private final LocalhostGuard guard = new LocalhostGuard();
    private final LocalhostGuardConfigSupport configSupport;
    private final ServletPeerAddress peerAddress;
    private final TailscaleAccessState tailscale;

    public LocalhostOnlyFilter(BootUiProperties properties) {
        this(properties, new ContainerGatewayDetector());
    }

    LocalhostOnlyFilter(BootUiProperties properties, ContainerGatewayDetector gatewayDetector) {
        this(properties, gatewayDetector, false, properties.getTailscale().createState());
    }

    public LocalhostOnlyFilter(BootUiProperties properties, boolean nativeForwarding) {
        this(properties, nativeForwarding, properties.getTailscale().createState());
    }

    public LocalhostOnlyFilter(BootUiProperties properties, boolean nativeForwarding, TailscaleAccessState tailscale) {
        this(properties, new ContainerGatewayDetector(), nativeForwarding, tailscale);
    }

    private LocalhostOnlyFilter(
            BootUiProperties properties,
            ContainerGatewayDetector gatewayDetector,
            boolean nativeForwarding,
            TailscaleAccessState tailscale) {
        super(properties);
        this.tailscale = tailscale;
        this.configSupport = new LocalhostGuardConfigSupport(properties, gatewayDetector);
        this.peerAddress = new ServletPeerAddress(nativeForwarding);
    }

    public String remoteAddress(HttpServletRequest request) {
        return peerAddress.remoteAddress(request);
    }

    public static TailnetIdentity identity(HttpServletRequest request) {
        var raw = ServletPeerAddress.rawRequest(request);
        var names = raw.getHeaderNames();
        if (names == null) return TailnetIdentity.UNKNOWN;
        var observed = TailnetIdentity.from(names::asIterator, name -> {
            var values = raw.getHeaders(name);
            return values == null ? null : Collections.list(values);
        });
        if (!observed.possibleServe()
                && raw.getAttribute(ServletPeerAddress.PROXY_MARKER) instanceof TailnetIdentity original) {
            return original;
        }
        return observed;
    }

    public boolean permitsDeveloperPage(HttpServletRequest request) {
        return tailscale.rejection(identity(request)) == null;
    }

    public void filterApplication(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Skip only a dispatch the earlier console guard actually admitted, not a second path guess.
        if (!(request.getAttribute(TailscaleAccessState.REQUEST) instanceof TailscaleAccessState.Request)) {
            Reject denied = tailscale.applicationRejection(identity(request), remoteAddress(request));
            if (denied != null) {
                reject(response, denied.message());
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /**
     * Returns whether {@code remoteAddr} is a genuinely trusted source (loopback, a configured trusted
     * range, or a trusted container gateway) under the same {@link LocalhostGuard} policy and
     * {@link LocalhostGuardConfigSupport} cache this filter uses — <em>not</em> whether
     * {@code bootui.allow-non-localhost} merely bypassed the check. Reused by {@code ApiAuthenticationFilter}
     * and {@code RequestCorrelationFilter} so bearer-token authentication and opt-in request-id header
     * exposure treat an already-trusted source (e.g. via {@code bootui.trusted-proxies} or
     * {@code bootui.trust-container-gateway}) exactly as frictionlessly as this filter does, instead of
     * re-deriving a narrower, drift-prone notion of "local".
     */
    public boolean isTrustedSource(String remoteAddr) {
        return guard.isTrustedSource(remoteAddr, configSupport.buildConfig(log));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isBootUiRequest(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        LocalhostGuardRequest guardRequest = new LocalhostGuardRequest(
                request.getMethod(),
                remoteAddress(request),
                ServletPeerAddress.rawRequest(request).getHeader("Host"),
                request.getHeader("Origin"),
                request.getHeader("Sec-Fetch-Site"),
                request.getScheme());

        var identity = identity(request);
        String path = pathWithinApplication(request);
        LocalhostGuardDecision decision =
                guard.decide(guardRequest, configSupport.buildConfig(log), tailscale, identity);

        if (decision instanceof Reject reject) {
            tailscale.refused(identity, reject, guardRequest.method(), path);
            logRejection(reject, request);
            reject(response, reject.message());
            return;
        }

        if (decision instanceof Allow allow && allow.trustedViaGateway()) {
            configSupport.warnTrustedGatewayOnce(log, allow.trustedGateway());
        }
        request.setAttribute(
                TailscaleAccessState.REQUEST, new TailscaleAccessState.Request(identity, guardRequest.remoteAddr()));
        try {
            chain.doFilter(request, response);
        } finally {
            tailscale.responded(identity, guardRequest.method(), path, response.getStatus());
        }
    }

    private void logRejection(Reject reject, HttpServletRequest request) {
        switch (reject.reason()) {
            case AMBIGUOUS_PROXY, TAILSCALE_DISABLED, FUNNEL_REQUEST, NO_TAILNET_IDENTITY, TAILNET_USER_NOT_ALLOWED ->
                log.debug("BootUI rejected a proxied request: {}", reject.reason());
            case NON_LOOPBACK_SOURCE ->
                log.warn(
                        "BootUI rejected non-loopback request from {} to {}",
                        remoteAddress(request),
                        request.getRequestURI());
            case DISALLOWED_HOST ->
                log.warn(
                        "BootUI rejected request with disallowed Host '{}' to {}",
                        request.getHeader("Host"),
                        request.getRequestURI());
            case CROSS_SITE_WRITE ->
                log.warn("BootUI rejected cross-site {} request to {}", request.getMethod(), request.getRequestURI());
        }
    }

    private void reject(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }
}
