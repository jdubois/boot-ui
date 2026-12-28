package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.RuntimeInsightAgentDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightCheckDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDetailDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationRowDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.exceptions.LogCoverage;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;
import io.github.jdubois.bootui.engine.journal.LogSecrets;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SecretInLogTests {

    private static final String LOGGER = "com.example.PaymentClient";
    private static final LogSecrets CLEAN = new LogSecrets(List.of(), true);
    private static final LogSecrets MATCHED = new LogSecrets(List.of("payment.api-secret"), true);

    private static final String ONE_LEFT_OUT =
            "1 sensitive value not looked for: shorter than 12 characters, unresolved, already masked, or a path or URL"
                    + " without a recognised credential.";

    private final RuntimeJournal journal = new RuntimeJournal(
            new RuntimeJournalSettings(true, 10_000, 50_000_000, 10_000, 10, 10, JournalSource.all()),
            RunIdentity.start());
    private final LogCoverage[] coverage = {proven()};
    private LogSecretMatcher.Values values = new LogSecretMatcher.Values(1, 0);
    private boolean configPanel = true;
    private final RuntimeInsightsService service = new RuntimeInsightsService(
            journal, null, panel -> configPanel || !panel.equals(BootUiPanels.CONFIG), null, null);

    SecretInLogTests() {
        service.setLogCoverage(() -> coverage[0]);
        service.setLogSecretValues(() -> values);
    }

    @AfterEach
    void close() {
        journal.close();
    }

    @Test
    void groupsOneLogCallAcrossRoutesAndEventsWithoutARequest() {
        request("r1", "/api/a", log("WARN", MATCHED), log("WARN", MATCHED));
        request("r2", "/api/b", log("WARN", MATCHED));
        offer(null, log("WARN", MATCHED));

        RuntimeObservationDto row = onlyRow();
        RuntimeObservationDetailDto detail = service.insight(row.id());

        assertThat(row.subject()).isEqualTo("payment.api-secret");
        assertThat(row.status()).isEqualTo("OBSERVED");
        assertThat(row.listed()).isTrue();
        assertThat(row.affected()).isEqualTo(4);
        assertThat(row.eligible()).as("no request frequency is claimed").isZero();
        assertThat(row.sentence())
                .isEqualTo(
                        "`PaymentClient` logged the value of `payment.api-secret` at `WARN` in 4 events, on 2 routes,"
                                + " 1 of them with no request.");
        assertThat(row.exemplarRequestIds()).containsExactly("r1", "r2");
        assertThat(detail.columns())
                .containsExactly("Property", "Logger", "Level", "Route", "Events", "Example request");
        assertThat(detail.rows())
                .extracting(RuntimeObservationRowDto::cells)
                .containsExactly(
                        List.of("payment.api-secret", LOGGER, "WARN", "GET /api/a", "2", "r1"),
                        List.of("payment.api-secret", LOGGER, "WARN", "GET /api/b", "1", "r2"),
                        List.of("payment.api-secret", LOGGER, "WARN", "No request", "1", ""));
    }

    @Test
    void separatesLevelsAndProperties() {
        request(
                "r1",
                "/api/a",
                log("WARN", MATCHED),
                log("ERROR", MATCHED),
                log("WARN", new LogSecrets(List.of("mail.password", "payment.api-secret"), true)));

        assertThat(rows())
                .extracting(RuntimeObservationDto::subject)
                .containsExactlyInAnyOrder("payment.api-secret", "payment.api-secret", "mail.password and 1 more");
    }

    @Test
    void neverShowsTheTemplateOrTheException() {
        request(
                "r1",
                "/api/a",
                new LogPayload(
                        LOGGER, "WARN", "text of the application", "com.example.QuotingException", null, MATCHED));

        RuntimeObservationDto row = onlyRow();

        assertThat(row + " " + service.insight(row.id())).doesNotContain("text of the application", "QuotingException");
    }

    @Test
    void aComparedEventWithoutAValueIsEvaluatedAndNotReported() {
        request("r1", "/api/a", log("WARN", CLEAN));

        assertThat(rows()).isEmpty();
        assertThat(check().status()).isEqualTo("EVALUATED");
        assertThat(check().eligibleRequests()).isEqualTo(1);
        assertThat(check().reason()).isNull();
    }

    @Test
    void aStartupEventAloneIsEligibleWork() {
        offer(null, log("ERROR", CLEAN));

        assertThat(check().status()).isEqualTo("EVALUATED");
    }

    @Test
    void anEventThatWasNotComparedIsNeverReportedClean() {
        request("r1", "/api/a", log("WARN", null));

        assertThat(check().status()).isEqualTo("INSUFFICIENT");
        assertThat(check().eligibleRequests()).isZero();
        assertThat(check().reason())
                .contains("1 request or execution was not assessed.", "1 log event was not compared.");
    }

    @Test
    void anEventReadInPartIsNeverReportedClean() {
        request("r1", "/api/a", log("WARN", new LogSecrets(List.of(), false)));

        assertThat(check().status()).isNotEqualTo("EVALUATED");
        assertThat(check().eligibleRequests()).isZero();
        assertThat(check().reason()).contains("1 log event was read only in part", "8 exceptions", "16384 characters");
    }

    @Test
    void saysWhenThereIsNothingToLookForWithoutTellingWhy() {
        values = new LogSecretMatcher.Values(0, 1);
        request("r1", "/api/a");

        assertThat(check().status()).isEqualTo("INSUFFICIENT");
        assertThat(check().reason())
                .contains("No sensitive property has a value that can be looked for.", ONE_LEFT_OUT);
    }

    @Test
    void namesTheLeftOutValuesOnTheFinding() {
        values = new LogSecretMatcher.Values(1, 1);
        request("r1", "/api/a", log("WARN", MATCHED));

        assertThat(onlyRow().limitations()).contains(ONE_LEFT_OUT);
    }

    @Test
    void aChangeOfTheComparedValuesReachesTheNextReadWithoutANewEvent() {
        request("r1", "/api/a", log("WARN", CLEAN));
        assertThat(check().reason()).isNull();

        values = new LogSecretMatcher.Values(1, 1);

        assertThat(check().reason()).contains(ONE_LEFT_OUT);
    }

    @Test
    void aRequestWhoseLogCaptureIsNotProvenIsNotAssessed() {
        coverage[0] = LogCoverage.UNREADABLE;
        request("r1", "/api/a");

        assertThat(check().status()).isEqualTo("INSUFFICIENT");
        assertThat(check().reason()).contains("Log capture is not proven complete", "was not assessed.");
    }

    @Test
    void aDisabledConfigurationPanelHidesThePropertyName() {
        request("r1", "/api/a", log("WARN", MATCHED));
        String id = onlyRow().id();
        configPanel = false;

        RuntimeObservationDto row = onlyRow();

        assertThat(row.id()).isEqualTo(id);
        assertThat(row + " " + service.insight(id)).doesNotContain("payment.api-secret");
        assertThat(row.limitations()).contains("The Configuration panel is disabled, so the property is not named.");
    }

    @Test
    void valuesThatAreNotKnownAreNotReportedAsLookedFor() {
        service.setLogSecretValues(() -> null);
        request("r1", "/api/a");

        assertThat(check().status()).isEqualTo("INSUFFICIENT");
        assertThat(check().reason()).contains("The sensitive values could not be read, so none was looked for.");
    }

    @Test
    void theNextStepIsItsOwnEvidence() {
        request("r1", "/api/a", log("WARN", MATCHED));

        assertThat(RuntimeInsightsAgentView.list(service.report(), "security", 50)
                        .toString())
                .contains("get_runtime_insight")
                .doesNotContain("get_request_profile");
    }

    @Test
    void theSecurityQuerySelectsIt() {
        request("r1", "/api/a", log("WARN", MATCHED));

        assertThat(RuntimeInsightsAgentView.list(service.report(), "security", 50)
                        .observations())
                .extracting(RuntimeInsightAgentDto::kind)
                .containsExactly(SecretInLog.KIND);
    }

    private RuntimeObservationDto onlyRow() {
        assertThat(rows()).hasSize(1);
        return rows().get(0);
    }

    private List<RuntimeObservationDto> rows() {
        return service.report().observations().stream()
                .filter(row -> row.kind().equals(SecretInLog.KIND))
                .toList();
    }

    private RuntimeInsightCheckDto check() {
        RuntimeInsightsReportDto report = service.report();
        return report.checks().stream()
                .filter(check -> check.kind().equals(SecretInLog.KIND))
                .findFirst()
                .orElseThrow();
    }

    private static LogPayload log(String level, LogSecrets secrets) {
        return new LogPayload(LOGGER, level, "Refused {}", null, null, secrets);
    }

    private void request(String id, String path, LogPayload... logs) {
        CorrelationContext context = CorrelationContext.forRequest(id);
        for (LogPayload log : logs) {
            offer(context, log);
        }
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                1_000,
                30_000_000,
                context,
                "http-1",
                null,
                false,
                new HttpPayload("GET", path, path, null, 200)));
        drain();
    }

    private void offer(CorrelationContext context, LogPayload log) {
        journal.offer(RuntimeEvent.of(JournalSource.LOG, 1_000, -1, context, "http-1", null, false, log));
        drain();
    }

    private void drain() {
        try {
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private static LogCoverage proven() {
        return new LogCoverage() {
            @Override
            public String gap(long fromMillis, long toMillis) {
                return null;
            }

            @Override
            public List<String> bypassingLoggers() {
                return List.of();
            }
        };
    }
}
