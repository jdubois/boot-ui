package io.github.jdubois.bootui.engine.build;

import java.util.Map;

interface BuildRule {
    String id();

    String title();

    String category();

    String severity();

    String description();

    String recommendation();

    String url();

    String snippet(boolean wrapper);

    boolean tip();

    default boolean heuristic() {
        return false;
    }

    default Map<String, String> followUpSnippets(boolean wrapper) {
        return Map.of();
    }
}
