package io.github.jdubois.bootui.engine.panel;

import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.build.BuildService;

/** Both Maven panels require current project evidence, even on direct requests without a manifest read. */
public final class BuildPanelPolicy {

    public static final String UNAVAILABLE = "No Maven project detected for this application.";

    private BuildPanelPolicy() {}

    public static void requireAvailable(BuildService service) {
        if (!service.available()) {
            throw new AdvisorViolationException(409, UNAVAILABLE);
        }
    }
}
