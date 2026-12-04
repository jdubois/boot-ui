package io.github.jdubois.bootui.engine.restapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.github.jdubois.bootui.core.dto.RestApiRuleResultDto;
import java.util.List;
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
        RestApiRuleResultDto result = evaluate(RestApiActionVocabulary.none());

        assertThat(result.status()).isEqualTo("VIOLATION");
        assertThat(result.violationCount()).isEqualTo(2);
        assertThat(result.sampleViolations())
                .anyMatch(text -> text.endsWith("verb-like path segment 'mark_uncollectible'"))
                .anyMatch(text -> text.endsWith("verb-like path segment 'send'"));
    }

    @Test
    void nounHeadedCompoundsAndDeleteRoutesAreResourcesUnlessActionShaped() {
        assertThat(local("GET", "/v1/accounts/delete-request")).isFalse();
        assertThat(local("GET", "/v1/jobs/update-status")).isFalse();
        assertThat(local("DELETE", "/v1/documents/{id}/archive")).isFalse();
        assertThat(local("DELETE", "/v1/orders/{id}/cancel-reasons")).isFalse();

        assertThat(local("POST", "/v1/accounts/{id}/delete-request")).isTrue();
        assertThat(local("POST", "/v1/documents/{id}/archive")).isTrue();
        assertThat(local("DELETE", "/v1/orders/{id}/cancel")).isTrue();
    }

    @Test
    void verbObjectCompoundsAreActionsWhenPosted() {
        assertThat(local("POST", "/v1/payment_records/report_payment")).isTrue();
        assertThat(local("POST", "/v1/test_helpers/customers/{customer}/fund_cash_balance"))
                .isTrue();
        assertThat(local("POST", "/v1/charges/process-payment")).isTrue();

        assertThat(local("GET", "/v1/payment_records/report_payment")).isFalse();
        assertThat(local("POST", "/v1/files/upload-url")).isFalse();
        assertThat(local("POST", "/v1/search-results")).isFalse();
        assertThat(local("POST", "/v1/payment_records/report_payment/{id}")).isFalse();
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

    private static RestApiRuleResultDto evaluate(RestApiActionVocabulary vocabulary) {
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
                RestApiNamingJudgments.of(vocabulary));
        return new ResourcePathsAreNounsRule().evaluate(context);
    }
}
