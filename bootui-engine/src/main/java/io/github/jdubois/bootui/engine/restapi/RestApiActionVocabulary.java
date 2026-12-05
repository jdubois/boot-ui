package io.github.jdubois.bootui.engine.restapi;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * User-configured words that refine how the REST API naming rule ({@code RAPI-NAME-001}) judges a path segment.
 *
 * <p>{@code extraActionWords} name domain actions the built-in lexicon does not know; {@code ignoredWords} name
 * resources it would otherwise judge as actions. Each word matches either a whole literal segment or the leading word
 * of a compound segment ({@code mark} in {@code mark_paid}). Ignored words take precedence. Words are normalized to
 * lower case; invalid or excessive configuration is rejected rather than silently ignored.</p>
 */
public record RestApiActionVocabulary(Set<String> extraActionWords, Set<String> ignoredWords) {

    /** Maximum number of words accepted in each list. */
    public static final int MAX_WORDS = 200;

    private static final Pattern WORD = Pattern.compile("[a-z0-9][a-z0-9_.~-]{0,63}");
    private static final RestApiActionVocabulary NONE = new RestApiActionVocabulary(Set.of(), Set.of());

    public RestApiActionVocabulary {
        extraActionWords = Set.copyOf(extraActionWords);
        ignoredWords = Set.copyOf(ignoredWords);
    }

    /** The empty vocabulary: only the built-in lexicon applies. */
    public static RestApiActionVocabulary none() {
        return NONE;
    }

    /**
     * Normalizes configured word lists.
     *
     * @throws IllegalArgumentException when a list holds more than {@link #MAX_WORDS} words or a word is not a
     *     plain path-segment token of at most 64 characters
     */
    public static RestApiActionVocabulary of(Collection<String> extraActionWords, Collection<String> ignoredWords) {
        return new RestApiActionVocabulary(
                normalize("extra-action-words", extraActionWords), normalize("ignored-words", ignoredWords));
    }

    private static Set<String> normalize(String name, Collection<String> words) {
        Set<String> result = new LinkedHashSet<>();
        if (words == null) {
            return result;
        }
        for (String word : words) {
            if (word == null || word.isBlank()) {
                continue;
            }
            String normalized = word.strip().toLowerCase(Locale.ROOT);
            if (!WORD.matcher(normalized).matches()) {
                throw new IllegalArgumentException("bootui.rest-api.naming." + name
                        + " entries must be path-segment words of at most 64 letters, digits, '_', '.', '~', or '-'.");
            }
            result.add(normalized);
        }
        if (result.size() > MAX_WORDS) {
            throw new IllegalArgumentException(
                    "bootui.rest-api.naming." + name + " accepts at most " + MAX_WORDS + " words.");
        }
        return result;
    }
}
