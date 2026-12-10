package io.github.jdubois.bootui.quarkus4.web;

import io.github.jdubois.bootui.core.dto.JvmTuningAdvisorReport;
import io.github.jdubois.bootui.core.dto.LiveMemoryReport;
import io.github.jdubois.bootui.core.dto.StartupCheckReport;
import io.github.jdubois.bootui.engine.mcp.McpToolClientException;
import io.github.jdubois.bootui.engine.memory.JvmTuningAdvisorService;
import io.github.jdubois.bootui.engine.memory.MemoryReportProvider;
import io.github.jdubois.bootui.engine.startup.StartupCheck;
import io.github.jdubois.bootui.engine.startup.StartupCheckContext;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Map;

/**
 * JAX-RS resource for the JVM Tuning panel ({@code GET /bootui/api/jvm-tuning}).
 *
 * <p>The Quarkus analogue of the Spring adapter's {@code JvmTuningController}: it returns the same shared
 * {@link LiveMemoryReport} the Live Memory panel uses, built by the engine {@link MemoryReportProvider},
 * but the JVM Tuning view also renders the calculator inputs and the Kubernetes recommendation. The query
 * parameters mirror the Spring controller exactly so the same Vue view binds unchanged; each is optional
 * and {@code null} when omitted, in which case the engine falls back to its detected/default value. The
 * report is read-only (no mutation), and the framework-specific facts the view needs — whether an
 * app-wide virtual-threads switch exists, and which Kubernetes health-probe paths to render — come from
 * the Quarkus {@code MemoryRuntimeConfig} binding through the engine, so no Spring detail leaks here.</p>
 */
@Path("/bootui/api/jvm-tuning")
public class JvmTuningResource {

    private final MemoryReportProvider provider;
    private final JvmTuningAdvisorService advisorService;

    public JvmTuningResource(MemoryReportProvider provider) {
        this(provider, new JvmTuningAdvisorService(null, null, null));
    }

    @Inject
    public JvmTuningResource(MemoryReportProvider provider, JvmTuningAdvisorService advisorService) {
        this.provider = provider;
        this.advisorService = advisorService;
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public LiveMemoryReport jvmTuning(
            @QueryParam("totalMemoryMb") Long totalMemoryMb,
            @QueryParam("threadCount") Integer threadCount,
            @QueryParam("headRoomPercent") Integer headRoomPercent,
            @QueryParam("kubernetesBurstableEnabled") Boolean kubernetesBurstableEnabled,
            @QueryParam("kubernetesActuatorEnabled") Boolean kubernetesActuatorEnabled) {
        return provider.buildReport(
                totalMemoryMb, threadCount, headRoomPercent, kubernetesBurstableEnabled, kubernetesActuatorEnabled);
    }

    @GET
    @Path("/advisor")
    @Produces(MediaType.APPLICATION_JSON)
    public Response advisor(
            @QueryParam("targetJavaVersion") String targetJavaVersion,
            @QueryParam("targetJvmVendor") String targetJvmVendor,
            @QueryParam("cpuCores") String cpuCores,
            @QueryParam("memoryBudgetMb") String memoryBudgetMb,
            @QueryParam("objective") String objective,
            @QueryParam("latencySloMs") String latencySloMs) {
        try {
            return Response.ok(advisorService.advise(
                            targetJavaVersion, targetJvmVendor, cpuCores, memoryBudgetMb, objective, latencySloMs))
                    .build();
        } catch (IllegalArgumentException ex) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", ex.getMessage() == null ? "Invalid request" : ex.getMessage()))
                    .build();
        }
    }

    public JvmTuningAdvisorReport advisorForMcp(String query) {
        try {
            return advisorService.adviseFromQuery(query);
        } catch (IllegalArgumentException ex) {
            throw new McpToolClientException(400, ex.getMessage() == null ? "Invalid request" : ex.getMessage());
        }
    }

    /**
     * The JVM start-up check ({@code GET /bootui/api/jvm-tuning/startup-check}). The Spring-only facts (lazy
     * initialization, JSP, Tomcat TLD skip patterns) and the time to ready stay unknown here.
     */
    @GET
    @Path("/startup-check")
    @Produces(MediaType.APPLICATION_JSON)
    public StartupCheckReport startupCheck() {
        return StartupCheck.report(StartupCheckContext.unknown());
    }
}
