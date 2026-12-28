package io.github.jdubois.bootui.engine.journal;

import java.util.List;
import java.util.TreeSet;

/**
 * What {@link LogSecretMatcher} found in one log event's text: the names of the sensitive configuration properties whose
 * value it contained, and whether the whole text was read. Never a value, a part of one, its length, or a hash. A log
 * event that was not compared has none.
 *
 * @param properties the property names, sorted; empty when no value was found
 * @param complete whether no bound left a part of the text unread
 */
public record LogSecrets(List<String> properties, boolean complete) {

    static final LogSecrets NONE = new LogSecrets(List.of(), true);

    public LogSecrets {
        properties = List.copyOf(properties);
    }

    LogSecrets with(LogSecrets other) {
        if (properties.isEmpty() && complete) {
            return other;
        }
        TreeSet<String> names = new TreeSet<>(properties);
        names.addAll(other.properties);
        return new LogSecrets(List.copyOf(names), complete && other.complete);
    }

    /** The same names, for an event of which a part was not read. */
    LogSecrets partlyRead() {
        return new LogSecrets(properties, false);
    }
}
