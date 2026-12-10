package io.github.jdubois.bootui.core.dto;

/** Bounded safe diagnostic; never contains raw JDBC exception messages, SQL, URLs, or host addresses. */
public record OracleDiagnosticDto(String source, String level, String message) {}
