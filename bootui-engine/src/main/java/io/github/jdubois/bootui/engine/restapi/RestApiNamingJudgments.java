package io.github.jdubois.bootui.engine.restapi;

import io.github.jdubois.bootui.engine.restapi.RestApiModel.HandlerMethodModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Scan-local naming judgments for {@code RAPI-NAME-001}: the user-configured {@link RestApiActionVocabulary}, then
 * the local {@link RestApiSegmentJudge} for each HTTP method the handler serves.
 */
final class RestApiNamingJudgments {

    private final RestApiActionVocabulary vocabulary;

    private RestApiNamingJudgments(RestApiActionVocabulary vocabulary) {
        this.vocabulary = vocabulary == null ? RestApiActionVocabulary.none() : vocabulary;
    }

    /** Judgments with the built-in lexicon only. */
    static RestApiNamingJudgments local() {
        return new RestApiNamingJudgments(RestApiActionVocabulary.none());
    }

    static RestApiNamingJudgments of(RestApiActionVocabulary vocabulary) {
        return new RestApiNamingJudgments(vocabulary);
    }

    /**
     * Whether the literal segment at {@code index} of {@code segments} names an action for any HTTP method the
     * handler serves.
     */
    boolean isAction(HandlerMethodModel handler, List<String> segments, int index) {
        for (String method : methods(handler)) {
            if (RestApiSegmentJudge.isAction(method, segments, index, vocabulary)) {
                return true;
            }
        }
        return false;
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
}
