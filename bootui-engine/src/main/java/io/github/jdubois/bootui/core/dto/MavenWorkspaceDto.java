package io.github.jdubois.bootui.core.dto;

/** Relative or symbolic build file and opaque identifiers. Only Maven has a POM and history. */
public record MavenWorkspaceDto(
        String pom, String checkoutId, String historyId, String command, String notice, String tool, String buildFile) {
    public MavenWorkspaceDto(String pom, String checkoutId, String historyId, String command, String notice) {
        this(pom, checkoutId, historyId, command, notice, "MAVEN", pom);
    }
}
