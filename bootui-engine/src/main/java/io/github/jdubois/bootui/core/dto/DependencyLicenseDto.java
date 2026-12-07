package io.github.jdubois.bootui.core.dto;

/** One locally reported licence, its source, and its informational classification. */
public record DependencyLicenseDto(String value, String spdxId, String category, String source) {}
