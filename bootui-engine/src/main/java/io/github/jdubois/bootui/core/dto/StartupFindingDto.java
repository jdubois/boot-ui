package io.github.jdubois.bootui.core.dto;

/**
 * One start-up check finding: the derived evidence, the suggested change, and how BootUI confirms its effect.
 * {@code severity} is one of {@code MEDIUM}, {@code LOW}, or {@code INFO}.
 */
public record StartupFindingDto(
        String id, String severity, String title, String evidence, String suggestion, String verification) {}
