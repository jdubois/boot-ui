package io.github.jdubois.bootui.quarkus.web;

import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import io.github.jdubois.bootui.quarkus.BootUiQuarkusSafetyFilter;
import io.github.jdubois.bootui.quarkus.QuarkusBootUiPaths;
import io.github.jdubois.bootui.quarkus.QuarkusExposurePolicy;
import io.github.jdubois.bootui.quarkus.QuarkusPanelAccessConfig;
import io.github.jdubois.bootui.quarkus.QuarkusServerPortSupplier;
import io.vertx.ext.web.RoutingContext;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import org.eclipse.microprofile.config.Config;

@Path("/bootui/api/tailscale-access")
@Produces(MediaType.APPLICATION_JSON)
public class TailscaleAccessResource {
    private final BootUiQuarkusSafetyFilter filter;
    private final QuarkusExposurePolicy exposure;
    private final QuarkusServerPortSupplier port;
    private final Config config;

    @Inject
    public TailscaleAccessResource(
            BootUiQuarkusSafetyFilter filter,
            QuarkusExposurePolicy exposure,
            QuarkusServerPortSupplier port,
            Config config) {
        this.filter = filter;
        this.exposure = exposure;
        this.port = port;
        this.config = config;
    }

    @GET
    public TailscaleAccessStatus status(@Context RoutingContext context) {
        var settings = new TailscaleAccessState.Settings(
                port.localServerPort(),
                QuarkusBootUiPaths.applicationApiPath(config),
                config.getOptionalValues("bootui.allowed-hosts", String.class).orElse(List.of()),
                flag("bootui.allow-non-localhost"),
                config.getOptionalValue("bootui.authentication.token", String.class)
                        .filter(value -> !value.isBlank())
                        .isPresent(),
                false,
                flag("quarkus.http.proxy.proxy-address-forwarding") && flag("quarkus.http.proxy.enable-forwarded-host"),
                new QuarkusPanelAccessConfig(config).isPanelReadOnly(BootUiPanels.TAILSCALE_ACCESS));
        return filter.tailscale().status(context.get(TailscaleAccessState.REQUEST), settings, exposure);
    }

    private boolean flag(String name) {
        return config.getOptionalValue(name, Boolean.class).orElse(false);
    }

    @POST
    @Path("/toggle")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response toggle(@Context RoutingContext context, Toggle body) {
        if (body == null)
            return Response.status(400)
                    .entity(Map.of("error", "A toggle request is required."))
                    .build();
        TailscaleAccessState.Request request = context.get(TailscaleAccessState.REQUEST);
        if (!filter.tailscale().toggle(request, body.enabled())) {
            return Response.status(403)
                    .entity(Map.of("error", filter.tailscale().refusalMessage(request)))
                    .build();
        }
        return Response.ok(status(context)).build();
    }

    public record Toggle(Boolean enabled) {}
}
