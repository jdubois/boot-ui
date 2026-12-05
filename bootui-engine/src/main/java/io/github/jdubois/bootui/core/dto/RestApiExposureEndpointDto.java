package io.github.jdubois.bootui.core.dto;

/** One application route and the evidence available for its documentation and authentication. */
public record RestApiExposureEndpointDto(
        String method,
        String path,
        String documentation,
        String authentication,
        boolean undocumented,
        boolean unauthenticatedMutation) {}
