package io.github.jdubois.bootui.engine.panel;

import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.build.BuildService;

/** Direct requests must enforce the same project selection as the manifest. */
public final class BuildPanelPolicy {

    public static final String UNAVAILABLE = "No local build project detected for this application.";

    private BuildPanelPolicy() {}

    public static String reason(BuildService service) {
        String reason = service.unavailableReason();
        return reason != null ? reason : UNAVAILABLE;
    }

    public static void requireAvailable(BuildService service) {
        if (!service.available()) {
            throw new AdvisorViolationException(409, reason(service));
        }
    }

    public static String dashboardReason(BuildService service) {
        String reason = service.dashboardUnavailableReason();
        return reason != null ? reason : UNAVAILABLE;
    }

    public static void requireDashboard(BuildService service) {
        if (!service.dashboardAvailable()) throw new AdvisorViolationException(409, dashboardReason(service));
    }
}
