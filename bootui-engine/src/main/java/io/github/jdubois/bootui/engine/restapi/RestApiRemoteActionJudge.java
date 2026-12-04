package io.github.jdubois.bootui.engine.restapi;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * An opt-in, remote judgment of whether REST path segments name actions, used by the REST API naming rule
 * ({@code RAPI-NAME-001}) on top of BootUI's local judgment.
 *
 * <p>Only the HTTP method, the normalized route template, and the literal segment of each question leave the
 * application. A judge is called at most once per scan, only when a user runs the scan, and never on page load.</p>
 */
public interface RestApiRemoteActionJudge {

    /** A short, user-facing name for findings and fallback messages, such as {@code TypeSafe Jev}. */
    String name();

    /**
     * Returns, for each question id it could answer, the probability that the segment names an action rather than
     * a resource. Missing ids, or values outside {@code [0, 1]}, are judged locally.
     *
     * @throws RestApiRemoteJudgmentException when the judgment is unavailable; its message must be safe to show and
     *     must not contain credentials
     */
    Map<String, Double> judge(List<Question> questions) throws RestApiRemoteJudgmentException;

    /**
     * One segment to judge.
     *
     * @param id an opaque id unique within the batch
     * @param method the upper-case HTTP method
     * @param route the normalized route template, for example {@code /invoices/{id}/approve}
     * @param segment the literal segment of {@code route} to judge
     */
    record Question(String id, String method, String route, String segment) {
        public Question {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(route, "route");
            Objects.requireNonNull(segment, "segment");
        }
    }

    /** A remote judgment failure whose message is safe to show to the user. */
    final class RestApiRemoteJudgmentException extends Exception {
        private static final long serialVersionUID = 1L;

        public RestApiRemoteJudgmentException(String message) {
            super(message);
        }

        public RestApiRemoteJudgmentException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
