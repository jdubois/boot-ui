package io.github.jdubois.bootui.engine.restapi;

import io.github.jdubois.bootui.engine.restapi.RestApiModel.HandlerMethodModel;
import io.github.jdubois.bootui.engine.restapi.RestApiRemoteActionJudge.Question;
import io.github.jdubois.bootui.engine.restapi.RestApiRemoteActionJudge.RestApiRemoteJudgmentException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Scan-local naming judgments for {@code RAPI-NAME-001}.
 *
 * <p>The local {@link RestApiSegmentJudge} always runs. When a {@link RestApiRemoteActionJudge} is configured, every
 * undecided literal segment of the scan is sent to it in one batch, on first use. A confident remote answer
 * (above {@link #ACTION_THRESHOLD} or below {@link #RESOURCE_THRESHOLD}) wins; an uncertain or missing answer is
 * judged locally. If the batch would exceed {@link #MAX_QUESTIONS}, or the remote judge fails, nothing is retried and
 * the whole scan is judged locally, which findings state.</p>
 */
final class RestApiNamingJudgments {

    static final double ACTION_THRESHOLD = 0.7;
    static final double RESOURCE_THRESHOLD = 0.3;
    static final int MAX_QUESTIONS = 2000;
    static final int MAX_ROUTE_LENGTH = 2048;

    private static final Pattern SAFE_VARIABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private final List<HandlerMethodModel> handlers;
    private final RestApiActionVocabulary vocabulary;
    private final RestApiRemoteActionJudge remote;
    private final int maxQuestions;
    private Map<Key, Double> remoteAnswers;
    private String fallbackReason;

    private RestApiNamingJudgments(
            List<HandlerMethodModel> handlers,
            RestApiActionVocabulary vocabulary,
            RestApiRemoteActionJudge remote,
            int maxQuestions) {
        this.maxQuestions = maxQuestions;
        this.handlers = handlers == null ? List.of() : handlers;
        this.vocabulary = vocabulary == null ? RestApiActionVocabulary.none() : vocabulary;
        this.remote = remote;
    }

    /** Local-only judgments with the built-in lexicon. */
    static RestApiNamingJudgments local() {
        return new RestApiNamingJudgments(List.of(), RestApiActionVocabulary.none(), null, MAX_QUESTIONS);
    }

    static RestApiNamingJudgments of(
            List<HandlerMethodModel> handlers, RestApiActionVocabulary vocabulary, RestApiRemoteActionJudge remote) {
        return of(handlers, vocabulary, remote, MAX_QUESTIONS);
    }

    static RestApiNamingJudgments of(
            List<HandlerMethodModel> handlers,
            RestApiActionVocabulary vocabulary,
            RestApiRemoteActionJudge remote,
            int maxQuestions) {
        return new RestApiNamingJudgments(handlers, vocabulary, remote, maxQuestions);
    }

    /**
     * Whether the literal segment at {@code index} of {@code segments} names an
     * action for any HTTP method the handler serves.
     */
    boolean isAction(HandlerMethodModel handler, List<String> segments, int index) {
        String segment = segments.get(index);
        Boolean configured = RestApiSegmentJudge.configured(segment, vocabulary);
        if (configured != null) {
            return configured;
        }
        String route = remote == null ? null : route(segments);
        for (String method : methods(handler)) {
            if (judge(method, route, segments, index)) {
                return true;
            }
        }
        return false;
    }

    private boolean judge(String method, String route, List<String> segments, int index) {
        if (route != null && !RestApiSegmentJudge.ANY_METHOD.equals(method)) {
            Double probability = remoteAnswers().get(new Key(method, route, segments.get(index)));
            if (probability != null) {
                if (probability > ACTION_THRESHOLD) {
                    return true;
                }
                if (probability < RESOURCE_THRESHOLD) {
                    return false;
                }
            }
        }
        return RestApiSegmentJudge.isAction(method, segments, index, vocabulary);
    }

    /**
     * Text appended to a finding to say who judged it; empty when no remote judge is configured, so default
     * findings keep their historical wording.
     */
    String findingSuffix(HandlerMethodModel handler, List<String> segments, int index) {
        if (remote == null) {
            return "";
        }
        remoteAnswers();
        if (fallbackReason != null) {
            return " (judged locally: " + fallbackReason + ")";
        }
        String route = route(segments);
        if (route != null && RestApiSegmentJudge.configured(segments.get(index), vocabulary) == null) {
            for (String method : methods(handler)) {
                Double probability = remoteAnswers.get(new Key(method, route, segments.get(index)));
                if (probability != null && probability > ACTION_THRESHOLD) {
                    return " (judged by " + remote.name() + ")";
                }
            }
        }
        return " (judged locally)";
    }

    private Map<Key, Double> remoteAnswers() {
        if (remoteAnswers != null) {
            return remoteAnswers;
        }
        remoteAnswers = Map.of();
        Map<Key, Question> questions = new LinkedHashMap<>();
        for (HandlerMethodModel handler : handlers) {
            if (!handler.serializesBody()) {
                continue;
            }
            for (String path : handler.effectivePaths()) {
                List<String> segments = RestApiRuleHelp.segments(path);
                String route = route(segments);
                if (route == null) {
                    continue;
                }
                for (String segment : segments) {
                    if (RestApiRuleHelp.isVariable(segment)
                            || RestApiSegmentJudge.configured(segment, vocabulary) != null) {
                        continue;
                    }
                    for (String method : methods(handler)) {
                        if (RestApiSegmentJudge.ANY_METHOD.equals(method)) {
                            continue;
                        }
                        Key key = new Key(method, route, segment);
                        if (!questions.containsKey(key)) {
                            String id = String.format(Locale.ROOT, "s%04d", questions.size());
                            questions.put(key, new Question(id, method, route, segment));
                        }
                    }
                }
            }
        }
        if (questions.isEmpty()) {
            return remoteAnswers;
        }
        if (questions.size() > maxQuestions) {
            fallbackReason = remote.name() + " was not asked because the scan has more than " + maxQuestions
                    + " route segments to judge";
            return remoteAnswers;
        }
        Map<String, Double> answers;
        try {
            answers = remote.judge(List.copyOf(questions.values()));
        } catch (RestApiRemoteJudgmentException e) {
            fallbackReason = remote.name() + " was unavailable: " + e.getMessage();
            return remoteAnswers;
        } catch (RuntimeException e) {
            fallbackReason = remote.name() + " was unavailable: " + e.getClass().getSimpleName();
            return remoteAnswers;
        }
        Map<Key, Double> result = new HashMap<>();
        if (answers != null) {
            questions.forEach((key, question) -> {
                Double probability = answers.get(question.id());
                if (probability != null && probability >= 0.0 && probability <= 1.0) {
                    result.put(key, probability);
                }
            });
        }
        remoteAnswers = Map.copyOf(result);
        return remoteAnswers;
    }

    private static List<String> methods(HandlerMethodModel handler) {
        if (handler.httpMethods().isEmpty()) {
            return List.of(RestApiSegmentJudge.ANY_METHOD);
        }
        List<String> methods = new ArrayList<>();
        for (String method : handler.httpMethods()) {
            methods.add(method.toUpperCase(Locale.ROOT));
        }
        return methods;
    }

    /**
     * The route template sent to a remote judge, or {@code null} when the route must stay local: property
     * placeholders and expressions are never sent, and variable patterns are reduced to their names.
     */
    static String route(List<String> segments) {
        StringBuilder route = new StringBuilder();
        for (String segment : segments) {
            if (segment.contains("${") || segment.contains("#{")) {
                return null;
            }
            route.append('/');
            if (RestApiRuleHelp.isVariable(segment)) {
                route.append('{').append(variableName(segment)).append('}');
            } else {
                route.append(segment);
            }
            if (route.length() > MAX_ROUTE_LENGTH) {
                return null;
            }
        }
        return route.isEmpty() ? "/" : route.toString();
    }

    private static String variableName(String segment) {
        String name = null;
        if (segment.startsWith("{") && segment.endsWith("}")) {
            name = segment.substring(1, segment.length() - 1);
            int colon = name.indexOf(':');
            if (colon >= 0) {
                name = name.substring(0, colon);
            }
        } else if (segment.startsWith(":")) {
            name = segment.substring(1);
        }
        return name != null && SAFE_VARIABLE.matcher(name.strip()).matches() ? name.strip() : "";
    }

    private record Key(String method, String route, String segment) {}
}
