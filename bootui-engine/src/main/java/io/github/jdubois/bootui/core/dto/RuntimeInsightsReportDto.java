package io.github.jdubois.bootui.core.dto;

import java.util.List;
import java.util.Map;

/**
 * The Runtime Insights report ({@code docs/PLAN-v2.md} §5.5): what this run did that no single panel shows, projected on
 * read from the runtime journal. Coverage comes first, because the reliability of every observation depends on it, and
 * every check says whether it ran, so an empty list of observations never reads as healthy.
 *
 * @param available whether the journal records, so the report could be projected
 * @param unavailableReason why it could not, with the property to set, or {@code null}
 * @param window the run and events the report covers
 * @param coverage how each source's events are linked to their request or execution
 * @param checks every observation kind, with whether it could run and over how many requests
 * @param observations what the checks found, most affected requests first
 * @param limitations what the report as a whole cannot see
 * @param notExercised the application's declared routes no request of this run reached, such as
 *     {@code DELETE /api/orders/{id}}, at most {@value #MAX_NOT_EXERCISED}
 * @param notExercisedOmitted the declared routes not reached beyond those listed
 * @param exercisedOwnerCounts SHA-256 digests of exercised routes, non-HTTP executions, and transactional method owners
 *     mapped to their retained sample counts (at most {@value #MAX_EXERCISED_OWNERS}; empty when unavailable or
 *     overflowed so baseline comparison fails closed to inconclusive)
 */
public record RuntimeInsightsReportDto(
        boolean available,
        String unavailableReason,
        RuntimeInsightsWindowDto window,
        List<RuntimeInsightCoverageDto> coverage,
        List<RuntimeInsightCheckDto> checks,
        List<RuntimeObservationDto> observations,
        List<String> limitations,
        List<String> notExercised,
        int notExercisedOmitted,
        Map<String, Long> exercisedOwnerCounts) {

    /** The declared routes not reached that a report lists at most. */
    public static final int MAX_NOT_EXERCISED = 100;

    /** Maximum distinct owner digests carried for CI baseline comparison before failing closed. */
    public static final int MAX_EXERCISED_OWNERS = 1024;

    public RuntimeInsightsReportDto {
        notExercised = DtoCollections.immutableCopy(notExercised);
        coverage = DtoCollections.immutableCopy(coverage);
        checks = DtoCollections.immutableCopy(checks);
        observations = DtoCollections.immutableCopy(observations);
        limitations = DtoCollections.immutableCopy(limitations);
        exercisedOwnerCounts = DtoCollections.immutableCopy(exercisedOwnerCounts);
    }

    public RuntimeInsightsReportDto(
            boolean available,
            String unavailableReason,
            RuntimeInsightsWindowDto window,
            List<RuntimeInsightCoverageDto> coverage,
            List<RuntimeInsightCheckDto> checks,
            List<RuntimeObservationDto> observations,
            List<String> limitations,
            List<String> notExercised,
            int notExercisedOmitted) {
        this(
                available,
                unavailableReason,
                window,
                coverage,
                checks,
                observations,
                limitations,
                notExercised,
                notExercisedOmitted,
                Map.of());
    }
}
