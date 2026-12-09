package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Spring Boot DevTools restart, classpath-watching, and development property-defaults status.
 */
public record DevToolsStatus(
        boolean devToolsPresent,
        boolean restartAvailable,
        String restartUnavailableReason,
        boolean restartPending,
        boolean automaticRestartEnabled,
        String automaticRestartReason,
        int watchedClasspathEntries,
        Long pollIntervalMillis,
        Long quietPeriodMillis,
        String triggerFile,
        boolean triggerFileOmitted,
        Boolean logConditionEvaluationDelta,
        boolean propertyDefaultsActive,
        String propertyDefaultsReason,
        boolean valuesOmitted,
        List<DevToolsPropertyDefaultDto> propertyDefaults) {

    public DevToolsStatus {
        propertyDefaults = propertyDefaults == null ? List.of() : List.copyOf(propertyDefaults);
    }
}
