package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Retained Hypersistence Optimizer events of one type, priority, and category in one persistence unit.
 *
 * @param priority the vendor priority: {@code BLOCKER}, {@code CRITICAL}, {@code MAJOR}, or {@code MINOR}
 * @param occurrences how many retained events the group holds
 * @param infoUrl the vendor documentation for this event type, an HTTPS link BootUI never fetches, or {@code null}
 * @param samples up to five distinct event descriptions, bounded, with bracketed statements normalized and quoted values
 *     replaced by {@code ?}, and masked by the live exposure policy; empty when descriptions are withheld or unavailable
 */
public record OptimizerFindingDto(
        String unit,
        String eventType,
        String category,
        String priority,
        int occurrences,
        String infoUrl,
        List<String> samples) {

    public OptimizerFindingDto {
        samples = DtoCollections.immutableCopy(samples);
    }

    public OptimizerFindingDto(String unit, String eventType, String category, String priority, int occurrences) {
        this(unit, eventType, category, priority, occurrences, null, List.of());
    }
}
