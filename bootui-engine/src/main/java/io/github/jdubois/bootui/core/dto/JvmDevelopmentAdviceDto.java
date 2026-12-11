package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * One local-development JVM suggestion emitted only for the {@code DEVELOPMENT} advisor objective.
 *
 * <p>These flags shorten the edit-restart loop on a developer machine and must never be copied into production or
 * Kubernetes launch options.</p>
 *
 * @param id stable identifier such as {@code DEV-TIERED-C1}
 * @param title short human-readable title
 * @param detail what the suggestion does and its tradeoff
 * @param jvmFlags suggested launch options, empty for purely procedural advice
 * @param applied whether the running JVM already uses this suggestion
 */
public record JvmDevelopmentAdviceDto(String id, String title, String detail, List<String> jvmFlags, boolean applied) {

    public JvmDevelopmentAdviceDto {
        jvmFlags = DtoCollections.immutableCopy(jvmFlags);
    }
}
