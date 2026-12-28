package io.github.jdubois.bootui.engine.journal;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.SecretValueDetector;
import io.github.jdubois.bootui.engine.support.CredentialRedaction;
import io.github.jdubois.bootui.spi.ConfigEntry;
import io.github.jdubois.bootui.spi.ConfigProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Tells which sensitive configuration properties a log event wrote the value of, while the event is captured, so the
 * journal can record the property names without keeping the text. A property is sensitive when its name ends like the
 * name of a credential, when its value is recognised as one, or when its value is a URL with a credential in it, which
 * then counts alone. A name with a word such as {@code auth} or {@code key} in it is not enough. The resolved value is
 * compared as is: an encoded or split value is not found, except the percent-decoded credential of a URL.
 *
 * <p>The values are read when this matcher is created and on {@link #refresh()}, on the caller's thread, and never while
 * an event is logged, since an appender may hold a lock then.</p>
 */
public final class LogSecretMatcher {

    /** The shortest value compared: a shorter one would match ordinary text. */
    public static final int MIN_LENGTH = 12;

    /** Exceptions of one event read at most: the logged one, its causes, and their suppressed ones, breadth first. */
    public static final int MAX_THROWABLES = 8;

    /** Characters read at most of the message, and of each exception's message. */
    public static final int MAX_TEXT_LENGTH = 16_384;

    private static final Pattern URL =
            Pattern.compile("(?:[a-z][a-z0-9+.:-]*://|classpath\\*?:|file:)\\S*", Pattern.CASE_INSENSITIVE);

    /** A file's path. A credential in Base64 has no dot. */
    private static final Pattern PATH = Pattern.compile("(?:~|\\.{0,2}|[A-Za-z]:)[/\\\\]\\S*\\.\\w{2,10}");

    /**
     * How many sensitive values are looked for, and how many are not, because they are shorter than {@link
     * #MIN_LENGTH}, do not resolve, are already masked, or are a path or a URL without a recognised credential. The
     * reasons are not told apart, so that no count gives away the length of a single value.
     */
    public record Values(int compared, int leftOut) {}

    /** A value and what an event containing it records. */
    private record Value(String text, LogSecrets match) {

        @Override
        public String toString() {
            return match.toString();
        }
    }

    private record State(List<Value> list, Values counts) {}

    private final ConfigProvider config;
    private volatile State state;

    public LogSecretMatcher(ConfigProvider config) {
        this.config = config;
        refresh();
    }

    /** Reads the application's configuration again. Never throws for a configuration that cannot be read. */
    public synchronized void refresh() {
        try {
            state = read();
        } catch (RuntimeException ex) {
            state = new State(List.of(), null);
        }
    }

    /** What the last read found, or {@code null} when the configuration could not be read. */
    public Values values() {
        return state.counts();
    }

    /**
     * What {@code message}, the formatted one, and the messages of {@code thrown} contain, or {@code null} when there is
     * no value to look for. A text that a bound or a failure left unread makes the answer incomplete.
     */
    public LogSecrets compare(String message, Throwable thrown) {
        List<Value> values = state.list();
        if (values.isEmpty()) {
            return null;
        }
        LogSecrets found = search(values, message, LogSecrets.NONE);
        if (thrown == null) {
            return found;
        }
        List<Throwable> chain = new ArrayList<>(MAX_THROWABLES);
        chain.add(thrown);
        for (int i = 0; i < chain.size(); i++) {
            try {
                Throwable next = chain.get(i);
                found = search(values, next.getMessage(), found);
                boolean room = add(chain, next.getCause());
                for (Throwable suppressed : next.getSuppressed()) {
                    room &= add(chain, suppressed);
                }
                found = room ? found : found.partlyRead();
            } catch (RuntimeException | LinkageError ex) {
                // The application's own exception class failed, which must not disturb its logging.
                found = found.partlyRead();
            }
        }
        return found;
    }

    private static LogSecrets search(List<Value> values, String text, LogSecrets found) {
        if (text == null) {
            return found;
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            return search(values, text.substring(0, MAX_TEXT_LENGTH), found.partlyRead());
        }
        for (Value value : values) {
            if (text.contains(value.text())) {
                found = found.with(value.match());
            }
        }
        return found;
    }

    /** Adds an exception not met yet, or answers {@code false} when there is no room left for it. */
    private static boolean add(List<Throwable> chain, Throwable thrown) {
        if (thrown == null) {
            return true;
        }
        for (Throwable known : chain) {
            if (known == thrown) {
                return true;
            }
        }
        return chain.size() < MAX_THROWABLES && chain.add(thrown);
    }

    private State read() {
        Map<String, List<String>> names = new LinkedHashMap<>();
        int compared = 0;
        int leftOut = 0;
        for (ConfigEntry entry : config.entries()) {
            if (entry.value() == null || entry.value().toString().isBlank()) {
                continue;
            }
            boolean named = CredentialRedaction.namesCredential(entry.name());
            String value = config.resolvedValue(entry.name());
            boolean readable = value != null && !value.contains("${") && !value.equals(SecretMasker.MASKED_VALUE);
            List<String> secrets = readable ? secrets(value.strip(), named) : List.of();
            if (named && secrets.isEmpty()) {
                leftOut++;
            }
            for (String secret : secrets) {
                if (secret.length() < MIN_LENGTH) {
                    leftOut++;
                } else {
                    compared++;
                    names.computeIfAbsent(secret, text -> new ArrayList<>()).add(entry.name());
                }
            }
        }
        List<Value> values = new ArrayList<>(names.size());
        names.forEach((text, properties) -> values.add(
                new Value(text, new LogSecrets(properties.stream().sorted().toList(), true))));
        return new State(List.copyOf(values), new Values(compared, leftOut));
    }

    /**
     * What is secret in a value: the credentials of a URL, nothing of a path, and all of another value whose property is
     * {@code named} for a credential or that is recognised as one.
     */
    private static List<String> secrets(String value, boolean named) {
        if (URL.matcher(value).matches()) {
            return CredentialRedaction.credentials(value, MIN_LENGTH);
        }
        boolean secret = named ? !PATH.matcher(value).matches() : SecretValueDetector.looksLikeSecret(value);
        return secret ? List.of(value) : List.of();
    }
}
