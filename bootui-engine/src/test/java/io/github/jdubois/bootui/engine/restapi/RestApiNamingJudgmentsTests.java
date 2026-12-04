package io.github.jdubois.bootui.engine.restapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.github.jdubois.bootui.core.dto.RestApiRuleResultDto;
import io.github.jdubois.bootui.engine.restapi.RestApiRemoteActionJudge.Question;
import io.github.jdubois.bootui.engine.restapi.RestApiRemoteActionJudge.RestApiRemoteJudgmentException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RestApiNamingJudgmentsTests {

    private static final String NAMING = "io.github.jdubois.bootui.engine.restapi.naming";

    @Test
    void localJudgeFindsCompoundAndShapedActionsButNotNouns() {
        assertThat(local("POST", "/v1/invoices/{invoice}/mark_uncollectible")).isTrue();
        assertThat(local("POST", "/v1/subscriptions/{id}/force-cancel")).isTrue();
        assertThat(local("POST", "/v1/orders/{id}/markAsPaid")).isTrue();
        assertThat(local("PUT", "/v1/refunds/{id}/approve")).isTrue();
        assertThat(local("POST", "/v1/invoices/{invoice}/send")).isTrue();
        assertThat(local("POST", "/v1/cards/{card}/shipping/deliver")).isTrue();
        assertThat(local("GET", "/getOrders")).isTrue();

        assertThat(local("GET", "/v1/invoices/{invoice}/send")).isFalse();
        assertThat(local("POST", "/blog/post")).isFalse();
        assertThat(local("GET", "/blog/post/{id}")).isFalse();
        assertThat(local("GET", "/v1/invoices/{invoice}/cancel-reasons")).isFalse();
        assertThat(local("POST", "/v1/accounts/{id}/link_account_sessions")).isFalse();
        assertThat(local("GET", "/v1/add-ons")).isFalse();
        assertThat(local("POST", "/v1/invoices")).isFalse();
    }

    @Test
    void wordsSplitSeparatorsAndCamelCase() {
        assertThat(RestApiSegmentJudge.words("markAsPaid")).containsExactly("mark", "as", "paid");
        assertThat(RestApiSegmentJudge.words("force-cancel_now.v2")).containsExactly("force", "cancel", "now", "v2");
        assertThat(RestApiSegmentJudge.words("HTTPStatus")).containsExactly("http", "status");
    }

    @Test
    void configuredWordsTakePrecedenceIgnoredFirst() {
        RestApiActionVocabulary vocabulary =
                RestApiActionVocabulary.of(List.of("Escalate", "approve"), List.of("approve"));
        List<String> escalate = RestApiRuleHelp.segments("/tickets/escalate_now");
        List<String> approve = RestApiRuleHelp.segments("/refunds/{id}/approve");

        assertThat(RestApiSegmentJudge.isAction("GET", escalate, 1, vocabulary)).isTrue();
        assertThat(RestApiSegmentJudge.isAction("POST", approve, 2, vocabulary)).isFalse();
    }

    @Test
    void vocabularyRejectsInvalidOrExcessiveWords() {
        assertThatThrownBy(() -> RestApiActionVocabulary.of(List.of("two words"), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("extra-action-words");
        List<String> tooMany = IntStream.rangeClosed(0, RestApiActionVocabulary.MAX_WORDS)
                .mapToObj(i -> "w" + i)
                .toList();
        assertThatThrownBy(() -> RestApiActionVocabulary.of(List.of(), tooMany))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ignored-words");
    }

    @Test
    void ruleFlagsActionSegmentsTheVerbListMissedWithDefaultWording() {
        RestApiRuleResultDto result = evaluate(null, RestApiActionVocabulary.none());

        assertThat(result.status()).isEqualTo("VIOLATION");
        assertThat(result.violationCount()).isEqualTo(2);
        assertThat(result.sampleViolations())
                .anyMatch(text -> text.endsWith("verb-like path segment 'mark_uncollectible'"))
                .anyMatch(text -> text.endsWith("verb-like path segment 'send'"));
    }

    @Test
    void confidentRemoteAnswersWinAndUncertainOnesStayLocal() {
        RecordingJudge remote = new RecordingJudge(question -> switch (question.segment()) {
            case "mark_uncollectible" -> 0.5;
            case "send" -> 0.1;
            case "cancel-reasons" -> 0.9;
            default -> 0.0;
        });

        RestApiRuleResultDto result = evaluate(remote, RestApiActionVocabulary.none());

        assertThat(remote.calls).isEqualTo(1);
        assertThat(result.sampleViolations())
                .hasSize(2)
                .anyMatch(text -> text.endsWith("segment 'mark_uncollectible' (judged locally)"))
                .anyMatch(text -> text.endsWith("segment 'cancel-reasons' (judged by Fake)"));
    }

    @Test
    void remoteQuestionsCarryOnlyMethodRouteAndSegment() {
        RecordingJudge remote = new RecordingJudge(question -> 0.0);

        evaluate(remote, RestApiActionVocabulary.of(List.of(), List.of("blog")));

        assertThat(remote.questions)
                .extracting(question -> question.method() + " " + question.route() + " " + question.segment())
                .containsExactlyInAnyOrder(
                        "POST /invoices/{invoice}/mark_uncollectible invoices",
                        "POST /invoices/{invoice}/mark_uncollectible mark_uncollectible",
                        "POST /invoices/{invoice}/send invoices",
                        "POST /invoices/{invoice}/send send",
                        "GET /blog/post/{id} post",
                        "GET /invoices/{invoice}/cancel-reasons invoices",
                        "GET /invoices/{invoice}/cancel-reasons cancel-reasons");
    }

    @Test
    void remoteFailureFallsBackToLocalForTheWholeScan() {
        RestApiRemoteActionJudge failing = new RestApiRemoteActionJudge() {
            @Override
            public String name() {
                return "Fake";
            }

            @Override
            public Map<String, Double> judge(List<Question> questions) throws RestApiRemoteJudgmentException {
                throw new RestApiRemoteJudgmentException("the service answered HTTP 503");
            }
        };

        RestApiRuleResultDto result = evaluate(failing, RestApiActionVocabulary.none());

        assertThat(result.violationCount()).isEqualTo(2);
        assertThat(result.sampleViolations())
                .allMatch(
                        text -> text.endsWith("(judged locally: Fake was unavailable: the service answered HTTP 503)"));
    }

    @Test
    void routesNormalizeVariablesAndKeepPlaceholdersLocal() {
        assertThat(RestApiNamingJudgments.route(RestApiRuleHelp.segments("/a/{id:[0-9]+}/b/{x y}/:slug")))
                .isEqualTo("/a/{id}/b/{}/{slug}");
        assertThat(RestApiNamingJudgments.route(RestApiRuleHelp.segments("/${api.base}/approve")))
                .isNull();
    }

    @Test
    void oversizedBatchIsNeverSent() {
        RecordingJudge remote = new RecordingJudge(question -> 1.0);
        List<RestApiModel.HandlerMethodModel> handlers = handlers();
        RestApiNamingJudgments naming = RestApiNamingJudgments.of(handlers, RestApiActionVocabulary.none(), remote, 2);
        RestApiModel.HandlerMethodModel handler = handlers.stream()
                .filter(candidate -> candidate.methodName().equals("cancelReasons"))
                .findFirst()
                .orElseThrow();
        List<String> segments =
                RestApiRuleHelp.segments(handler.effectivePaths().get(0));

        assertThat(naming.isAction(handler, segments, 2)).isFalse();
        assertThat(naming.findingSuffix(handler, segments, 2)).contains("more than 2 route segments");
        assertThat(remote.calls).isZero();
    }

    private static boolean local(String method, String path) {
        List<String> segments = RestApiRuleHelp.segments(path);
        for (int i = 0; i < segments.size(); i++) {
            if (!RestApiRuleHelp.isVariable(segments.get(i))
                    && RestApiSegmentJudge.isAction(method, segments, i, RestApiActionVocabulary.none())) {
                return true;
            }
        }
        return false;
    }

    private static List<RestApiModel.HandlerMethodModel> handlers() {
        return RestApiHandlerModelBuilder.build(new ClassFileImporter().importPackages(NAMING))
                .handlers();
    }

    private static RestApiRuleResultDto evaluate(RestApiRemoteActionJudge remote, RestApiActionVocabulary vocabulary) {
        RestApiHandlerModelBuilder model =
                RestApiHandlerModelBuilder.build(new ClassFileImporter().importPackages(NAMING));
        RestApiContext context = new RestApiContext(
                List.of(NAMING),
                model.controllers(),
                model.handlers(),
                model.exceptionHandlers(),
                false,
                false,
                model.hasExceptionHandling(),
                model.responseStatusExceptionClasses(),
                model.thrownExceptions(),
                model.framework(),
                new RestApiEvaluationEvidence(),
                null,
                model.locations(),
                RestApiNamingJudgments.of(model.handlers(), vocabulary, remote));
        return new ResourcePathsAreNounsRule().evaluate(context);
    }

    private static final class RecordingJudge implements RestApiRemoteActionJudge {
        private final java.util.function.ToDoubleFunction<Question> answer;
        private final List<Question> questions = new ArrayList<>();
        private int calls;

        RecordingJudge(java.util.function.ToDoubleFunction<Question> answer) {
            this.answer = answer;
        }

        @Override
        public String name() {
            return "Fake";
        }

        @Override
        public Map<String, Double> judge(List<Question> batch) {
            calls++;
            questions.addAll(batch);
            Map<String, Double> answers = new HashMap<>();
            batch.forEach(question -> answers.put(question.id(), answer.applyAsDouble(question)));
            return answers;
        }
    }
}
