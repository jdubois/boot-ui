package io.github.jdubois.bootui.engine.build;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** The same offline result is rendered by the application and the standalone CLI. */
record BuildDoctor(int projects, List<Result> rules, List<String> limitations) {
    private static final List<String> SEVERITIES = List.of("HIGH", "MEDIUM", "LOW", "INFO");

    BuildDoctor {
        rules = rules.stream()
                .sorted(Comparator.comparingInt(result -> SEVERITIES.indexOf(result.severity())))
                .toList();
        limitations = List.copyOf(limitations);
    }

    record Result(BuildRule rule, String status, List<String> details, boolean wrapper, String severity) {
        String snippet() {
            return rule.tip() && !"TIP".equals(status) ? "" : rule.snippet(wrapper);
        }

        Map<String, String> followUpSnippets() {
            return "TIP".equals(status) ? rule.followUpSnippets(wrapper) : Map.of();
        }
    }

    List<Result> findings() {
        return rules.stream().filter(r -> r.status.equals("VIOLATION")).toList();
    }
}
