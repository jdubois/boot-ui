package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;
import io.github.jdubois.bootui.engine.journal.LogSecrets;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.web.CorrelationTier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code secret-in-log}: {@code WARN} and {@code ERROR} events whose text contained the resolved value of a sensitive
 * configuration property, grouped by logger, level, and property. The text was compared while the event was captured
 * ({@link LogSecretMatcher}). No row quotes the message or the exception.
 */
public final class SecretInLog implements Observation {

    public static final String KIND = "secret-in-log";

    /** The route of the events that carried no request or execution id. */
    static final String NO_REQUEST = "No request";

    /** What stands for the property names while the Configuration panel, which owns them, is disabled. */
    static final String HIDDEN_NAME = "a sensitive property";

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public String title() {
        return "Secrets written to the log";
    }

    @Override
    public CorrelationTier minimumTier() {
        return CorrelationTier.REQUEST_ID;
    }

    @Override
    public Set<JournalSource> reads() {
        return Set.of(JournalSource.LOG);
    }

    @Override
    public Evaluation evaluate(InsightsSnapshot snapshot) {
        SecretCapture capture = snapshot.secretCapture();
        Tally tally = new Tally();
        long units = 0;
        long eligible = 0;
        for (List<ProjectedRequest> requests :
                snapshot.byRouteIncludingTailRescued().values()) {
            for (ProjectedRequest request : requests) {
                boolean assessed = capture.comparing() && snapshot.logGap(request) == null;
                boolean matched = false;
                for (RuntimeEvent event : request.children(JournalSource.LOG)) {
                    LogSecrets secrets = tally.add(event, request.route(), request.requestId());
                    assessed &= secrets != null && secrets.complete();
                    matched |= secrets != null && !secrets.properties().isEmpty();
                }
                units++;
                eligible += assessed || matched ? 1 : 0;
            }
        }
        for (RuntimeEvent event : snapshot.unownedLogs()) {
            tally.add(event, NO_REQUEST, null);
        }
        List<Finding> findings = new ArrayList<>();
        tally.groups.forEach((key, group) -> findings.add(finding(key, group, capture)));
        return new Evaluation(eligible, findings, uncounted(units - eligible, tally, capture), tally.judged > 0);
    }

    private static String uncounted(long unassessed, Tally tally, SecretCapture capture) {
        List<String> reasons = new ArrayList<>();
        if (!capture.comparing()) {
            reasons.add(
                    capture.values() == null
                            ? "The sensitive values could not be read, so none was looked for."
                            : "No sensitive property has a value that can be looked for.");
        }
        if (unassessed > 0) {
            reasons.add(InsightText.counted(unassessed, "request or execution", "requests or executions")
                    + (unassessed == 1 ? " was" : " were") + " not assessed.");
        }
        if (tally.notCompared > 0) {
            reasons.add(InsightText.counted(tally.notCompared, "log event")
                    + (tally.notCompared == 1 ? " was" : " were") + " not compared.");
        }
        if (tally.partlyRead > 0) {
            reasons.add(InsightText.counted(tally.partlyRead, "log event") + (tally.partlyRead == 1 ? " was" : " were")
                    + " read only in part: an exception failed, or the text went beyond "
                    + LogSecretMatcher.MAX_THROWABLES + " exceptions or " + LogSecretMatcher.MAX_TEXT_LENGTH
                    + " characters.");
        }
        if (capture.leftOut() != null) {
            reasons.add(capture.leftOut());
        }
        return reasons.isEmpty() ? null : String.join(" ", reasons);
    }

    private static Finding finding(String key, Group group, SecretCapture capture) {
        List<String> names = capture.namesVisible() ? group.properties : List.of(HIDDEN_NAME);
        String first = names.get(0);
        String more = names.size() == 1 ? "" : " and " + (names.size() - 1) + " more";
        List<Map.Entry<String, Route>> routes = new ArrayList<>(group.routes.entrySet());
        routes.sort(Comparator.comparingLong(route -> -route.getValue().events));
        long events =
                routes.stream().mapToLong(route -> route.getValue().events).sum();
        Route unowned = group.routes.get(NO_REQUEST);
        int owned = routes.size() - (unowned == null ? 0 : 1);
        String where = owned == 0
                ? "with no request"
                : (owned == 1
                                ? "on `"
                                        + routes.stream()
                                                .map(Map.Entry::getKey)
                                                .filter(route -> !route.equals(NO_REQUEST))
                                                .findFirst()
                                                .orElseThrow()
                                        + "`"
                                : "on " + owned + " routes")
                        + (unowned == null ? "" : ", " + unowned.events + " of them with no request");
        List<String> limitations = new ArrayList<>(List.of(
                "Compares WARN and ERROR events only: the formatted message and the messages of the exception, its"
                        + " causes, and their suppressed ones. Lower levels, standard output, encoded or split values,"
                        + " and tokens that are not a configuration value are not looked for.",
                "Its affected count is log events, not requests.",
                "Not yet compared with the previous run, whose summary does not keep log events."));
        if (capture.leftOut() != null) {
            limitations.add(capture.leftOut());
        }
        if (!capture.namesVisible()) {
            limitations.add("The Configuration panel is disabled, so the property is not named.");
        }
        return new Finding(
                key,
                first + more,
                true,
                "`" + InsightText.simpleName(group.logger) + "` logged the value of "
                        + (capture.namesVisible() ? "`" + first + "`" : first) + more + " at `" + group.level + "` in "
                        + InsightText.counted(events, "event") + ", " + where + ".",
                0,
                events,
                List.of(
                        "Find the log call or the exception message behind `" + group.logger
                                + "` and leave the value out, or mask it before it is logged.",
                        "If the value is a real credential, replace it wherever this log was kept or sent.",
                        "If the property holds no secret, such as a user name, nothing needs to change."),
                routes.stream()
                        .map(route -> route.getValue().example)
                        .filter(example -> example != null)
                        .limit(3)
                        .toList(),
                List.of("Property", "Logger", "Level", "Route", "Events", "Example request"),
                routes.stream()
                        .map(route -> List.of(
                                String.join(", ", names),
                                group.logger,
                                group.level,
                                route.getKey(),
                                String.valueOf(route.getValue().events),
                                route.getValue().example == null ? "" : route.getValue().example))
                        .toList(),
                limitations);
    }

    /** What the retained log events held, by logger, level, and properties. */
    private static final class Tally {

        private final Map<String, Group> groups = new LinkedHashMap<>();
        private long judged;
        private long notCompared;
        private long partlyRead;

        LogSecrets add(RuntimeEvent event, String route, String requestId) {
            if (!(event.payload() instanceof LogPayload log) || log.secrets() == null) {
                notCompared++;
                return null;
            }
            LogSecrets secrets = log.secrets();
            judged += secrets.complete() || !secrets.properties().isEmpty() ? 1 : 0;
            partlyRead += secrets.complete() ? 0 : 1;
            if (!secrets.properties().isEmpty()) {
                String key = log.logger() + "\n" + log.level() + "\n" + String.join("\n", secrets.properties());
                Route found = groups.computeIfAbsent(
                                key, k -> new Group(log.logger(), log.level(), secrets.properties()))
                        .routes
                        .computeIfAbsent(route, k -> new Route(requestId));
                found.events++;
            }
            return secrets;
        }
    }

    private static final class Group {

        private final String logger;
        private final String level;
        private final List<String> properties;
        private final Map<String, Route> routes = new LinkedHashMap<>();

        Group(String logger, String level, List<String> properties) {
            this.logger = logger;
            this.level = level;
            this.properties = properties;
        }
    }

    private static final class Route {

        private final String example;
        private long events;

        Route(String example) {
            this.example = example;
        }
    }
}
