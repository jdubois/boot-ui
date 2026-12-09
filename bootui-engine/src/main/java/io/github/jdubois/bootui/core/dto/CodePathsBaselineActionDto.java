package io.github.jdubois.bootui.core.dto;

/**
 * Compact acknowledgement for Code Paths baseline actions ({@code pin_code_paths_baseline} and
 * {@code clear_code_paths_baseline}).
 *
 * @param action {@code pinned} or {@code cleared}
 * @param available whether the code-paths sensor records this run
 * @param unavailableReason why not, or {@code null}
 * @param baseline the retained baseline snapshot after the action, or {@code null} when cleared
 */
public record CodePathsBaselineActionDto(
        String action, boolean available, String unavailableReason, CodePathsBaselineDto baseline) {}
