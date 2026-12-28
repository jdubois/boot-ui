package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;

/**
 * What {@code secret-in-log} can look for.
 *
 * @param values how many sensitive values the log capture compares and leaves out, or {@code null} when unknown
 * @param namesVisible whether their property names may be shown, which the Configuration panel owns
 */
record SecretCapture(LogSecretMatcher.Values values, boolean namesVisible) {

    boolean comparing() {
        return values != null && values.compared() > 0;
    }

    /** The sensitive values that are not looked for, or {@code null} when there are none. */
    String leftOut() {
        return values == null || values.leftOut() == 0
                ? null
                : InsightText.counted(values.leftOut(), "sensitive value")
                        + " not looked for: shorter than " + LogSecretMatcher.MIN_LENGTH
                        + " characters, unresolved, already masked, or a path or URL without a recognised credential.";
    }
}
