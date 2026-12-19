package io.github.jdubois.bootui.core.dto;

/** Relative POM location and opaque identifiers, never the absolute checkout or home paths. */
public record MavenWorkspaceDto(String pom, String checkoutId, String historyId, String command, String notice) {}
