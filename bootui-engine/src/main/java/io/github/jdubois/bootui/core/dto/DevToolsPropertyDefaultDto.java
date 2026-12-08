package io.github.jdubois.bootui.core.dto;

/**
 * One development-time property default contributed by Spring Boot DevTools' {@code devtools} property source.
 *
 * @param name the property name in the {@code devtools} property source
 * @param value the exposure-governed default value ({@code null} when omitted under {@code METADATA_ONLY})
 * @param masked {@code true} when {@code value} was replaced by secret masking
 * @param effective {@code true} when no higher-precedence property source overrides this key
 */
public record DevToolsPropertyDefaultDto(String name, String value, boolean masked, boolean effective) {}
