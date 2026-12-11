package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Retained findings from already-running Optimizer instances, separate from BootUI's own advisor rules. The Hibernate
 * report carries {@code null} instead while no instance is attached, so a present report always means an active source.
 *
 * @param complete whether every attached instance has a completed snapshot that covered all of its retained events
 * @param omitted how many retained events fell outside the bounded number of finding groups
 */
public record OptimizerReportDto(boolean complete, List<OptimizerFindingDto> findings, int omitted) {
    public OptimizerReportDto {
        findings = DtoCollections.immutableCopy(findings);
    }
}
