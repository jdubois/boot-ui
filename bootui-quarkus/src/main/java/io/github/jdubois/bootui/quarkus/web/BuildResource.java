package io.github.jdubois.bootui.quarkus.web;

import io.github.jdubois.bootui.engine.build.BuildService;
import io.github.jdubois.bootui.engine.build.MavenBuildHistory;
import io.github.jdubois.bootui.engine.panel.BuildPanelPolicy;
import io.smallrye.common.annotation.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@ApplicationScoped
@Path("/bootui/api/build")
@Blocking
public class BuildResource {

    private final BuildService service;

    @Inject
    public BuildResource(BuildService service) {
        this.service = service;
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public MavenBuildHistory.Report build() {
        BuildPanelPolicy.requireAvailable(service);
        return service.report();
    }
}
