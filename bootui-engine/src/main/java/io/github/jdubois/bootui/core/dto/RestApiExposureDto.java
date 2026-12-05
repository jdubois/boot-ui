package io.github.jdubois.bootui.core.dto;

import java.util.List;

/** The bounded exposure inventory captured by the most recent explicit REST API scan. */
public record RestApiExposureDto(
        String status,
        String source,
        String message,
        int undocumentedCount,
        int unauthenticatedMutationCount,
        int unclassifiedRoutes,
        boolean truncated,
        List<RestApiExposureEndpointDto> endpoints) {

    public RestApiExposureDto {
        endpoints = DtoCollections.immutableCopy(endpoints);
    }

    public static RestApiExposureDto notScanned() {
        return new RestApiExposureDto(
                "NOT_SCANNED", "UNKNOWN", "Run REST API checks to inspect API exposure.", 0, 0, 0, false, List.of());
    }

    public static RestApiExposureDto unavailable(String message) {
        return new RestApiExposureDto("UNAVAILABLE", "UNKNOWN", message, 0, 0, 0, false, List.of());
    }
}
