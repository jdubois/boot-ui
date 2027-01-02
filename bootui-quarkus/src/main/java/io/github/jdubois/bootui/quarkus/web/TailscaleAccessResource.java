package io.github.jdubois.bootui.quarkus.web;

import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import io.github.jdubois.bootui.quarkus.BootUiQuarkusSafetyFilter;
import io.github.jdubois.bootui.quarkus.QuarkusBootUiPaths;
import io.github.jdubois.bootui.quarkus.QuarkusExposurePolicy;
import io.github.jdubois.bootui.quarkus.QuarkusPanelAccessConfig;
import io.github.jdubois.bootui.quarkus.QuarkusServerPortSupplier;
import io.vertx.core.json.DecodeException;
import io.vertx.core.json.Json;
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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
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
        return filter.tailscale().status(context.get(TailscaleAccessState.REQUEST), settings(), exposure);
    }

    private TailscaleAccessState.Settings settings() {
        return new TailscaleAccessState.Settings(
                port.localServerPort(),
                QuarkusBootUiPaths.applicationPath(config, QuarkusBootUiPaths.uiPath(config)),
                QuarkusBootUiPaths.applicationApiPath(config),
                config.getOptionalValues("bootui.allowed-hosts", String.class).orElse(List.of()),
                flag("bootui.allow-non-localhost"),
                config.getOptionalValue("bootui.authentication.token", String.class)
                        .filter(value -> !value.isBlank())
                        .isPresent(),
                false,
                flag("quarkus.http.proxy.proxy-address-forwarding") && flag("quarkus.http.proxy.enable-forwarded-host"),
                new QuarkusPanelAccessConfig(config).isPanelReadOnly(BootUiPanels.TAILSCALE_ACCESS));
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

    @POST
    @Path("/check")
    @Consumes(MediaType.APPLICATION_JSON)
    public CompletionStage<Response> check(@Context RoutingContext context) {
        TailscaleAccessState.Request request = context.get(TailscaleAccessState.REQUEST);
        var state = filter.tailscale();
        if (!state.canManage(request)) {
            return CompletableFuture.completedFuture(Response.status(403)
                    .entity(Map.of("error", state.refusalMessage(request)))
                    .build());
        }
        return state.check(request, settings(), exposure, TailscaleAccessResource::decode)
                .thenApply(result ->
                        Response.ok(result).header("Cache-Control", "no-store").build());
    }

    @POST
    @Path("/local-user")
    @Consumes(MediaType.APPLICATION_JSON)
    public CompletionStage<Response> localUser(@Context RoutingContext context, LocalUser body) {
        TailscaleAccessState.Request request = context.get(TailscaleAccessState.REQUEST);
        var state = filter.tailscale();
        if (!state.canManage(request))
            return CompletableFuture.completedFuture(Response.status(403)
                    .entity(Map.of("error", state.refusalMessage(request)))
                    .build());
        if (body == null)
            return CompletableFuture.completedFuture(Response.status(400)
                    .entity(Map.of("error", "A local user request is required."))
                    .build());
        return state.changeLocalUser(request, body.action(), body.checkId(), TailscaleAccessResource::decode)
                .thenApply(changed -> changed
                        ? Response.ok(status(context)).build()
                        : Response.status(409)
                                .entity(Map.of("error", TailscaleAccessState.CHECK_AGAIN))
                                .build());
    }

    private static Map<?, ?> decode(byte[] bytes) throws IOException {
        try {
            return Json.decodeValue(new String(bytes, StandardCharsets.UTF_8), Map.class);
        } catch (DecodeException invalid) {
            throw new IOException("Invalid Tailscale response", invalid);
        }
    }

    public record LocalUser(String action, String checkId) {}
}
