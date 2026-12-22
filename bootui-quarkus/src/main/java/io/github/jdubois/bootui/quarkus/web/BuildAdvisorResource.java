package io.github.jdubois.bootui.quarkus.web;

import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.BuildAdvisorReport;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.build.BuildService;
import io.github.jdubois.bootui.engine.panel.BuildPanelPolicy;
import io.smallrye.common.annotation.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@ApplicationScoped
@Path("/bootui/api/build-advisor")
@Blocking
public class BuildAdvisorResource implements AdvisorViolationsEndpoint {

    private final BuildService service;
    private final DismissedRulesStore dismissedRules;

    @Inject
    public BuildAdvisorResource(BuildService service, DismissedRulesStore dismissedRules) {
        this.service = service;
        this.dismissedRules = dismissedRules;
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public BuildAdvisorReport buildAdvisor() {
        BuildPanelPolicy.requireAvailable(service);
        return service.applyDismissals(service.lastReport(), dismissedRules.load());
    }

    @POST
    @Path("/scan")
    @Produces(MediaType.APPLICATION_JSON)
    public BuildAdvisorReport scan() {
        BuildPanelPolicy.requireAvailable(service);
        return service.applyDismissals(service.scan(), dismissedRules.load());
    }

    @Override
    public AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        BuildPanelPolicy.requireAvailable(service);
        return service.ruleViolations(ruleId, scanId, offset, limit);
    }
}
