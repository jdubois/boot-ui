package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * The advisor findings dismissed one by one, as stored in {@code .bootui/boot-ui.yml}.
 *
 * @param ignored stored entries that could not be read (malformed, oversized, or from a newer format); they are kept
 *     in the file untouched and never counted as dismissed findings
 * @param withoutNote dismissed findings that carry no note, kept valid and counted so a team can review them
 * @param noteRequired whether {@code bootui.advisors.require-dismissal-note} currently requires a non-blank note
 */
public record DismissedFindingsDto(
        List<DismissedFindingDto> dismissed, int ignored, int withoutNote, boolean noteRequired) {

    public DismissedFindingsDto {
        dismissed = DtoCollections.immutableCopy(dismissed);
        withoutNote = Math.max(0, withoutNote);
    }

    public DismissedFindingsDto(List<DismissedFindingDto> dismissed, int ignored) {
        this(dismissed, ignored, countWithoutNote(dismissed), false);
    }

    private static int countWithoutNote(List<DismissedFindingDto> dismissed) {
        if (dismissed == null || dismissed.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (DismissedFindingDto finding : dismissed) {
            if (finding != null && isBlank(finding.note())) {
                count++;
            }
        }
        return count;
    }

    private static boolean isBlank(String note) {
        if (note == null || note.isEmpty()) {
            return true;
        }
        for (int i = 0; i < note.length(); ) {
            int cp = note.codePointAt(i);
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }
}
