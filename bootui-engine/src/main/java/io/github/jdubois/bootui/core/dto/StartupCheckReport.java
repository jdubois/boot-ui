package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Launch-level start-up signals of the running JVM and the rule-based findings derived from them.
 *
 * <p>{@code applicable} is {@code false}, with a reason and no signals or findings, when the process is not a JVM
 * the checks apply to, such as a GraalVM native image.</p>
 */
public record StartupCheckReport(
        boolean applicable, String notApplicableReason, StartupSignalsDto signals, List<StartupFindingDto> findings) {

    public StartupCheckReport {
        findings = DtoCollections.immutableCopy(findings);
    }
}
