package io.github.jdubois.bootui.engine.architecture;

/** Host runtime that determines which architecture checks and container semantics apply. */
public enum ArchitecturePlatform {
    SPRING,
    QUARKUS,
    STANDALONE
}
