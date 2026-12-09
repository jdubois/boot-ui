package io.github.jdubois.bootui.cli.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.client.JsonValue;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CiRuntimeGateTests {

    private static final String KIND = "anonymous-data-reach";

    @Test
    void anObservedRowIsAViolationWithItsAffectedCount() {
        CiRuntimeGate.Result result = CiRuntimeGate.evaluate(KIND, report(List.of(), "OBSERVED", 3, 0, false));

        assertThat(result).isEqualTo(new CiRuntimeGate.Result(KIND, "VIOLATION", "-", 3));
    }

    @Test
    void anEvaluatedCheckWithoutARowPasses() {
        CiRuntimeGate.Result result =
                CiRuntimeGate.evaluate(KIND, report(List.of("other-kind: NOT_APPLICABLE"), null, 0, 0, false));

        assertThat(result).isEqualTo(new CiRuntimeGate.Result(KIND, "PASS", "-", 0));
    }

    @Test
    void aCheckThatDidNotRunOrRanPartlyIsNotAssessed() {
        assertThat(CiRuntimeGate.evaluate(KIND, report(List.of(KIND + ": NOT_APPLICABLE, no SQL"), null, 0, 0, false)))
                .isEqualTo(new CiRuntimeGate.Result(KIND, "NOT_ASSESSED", "CHECK_NOT_RUN", 0));
        assertThat(CiRuntimeGate.evaluate(KIND, report(List.of(KIND + ": EVALUATED, partly: x"), null, 0, 0, false)))
                .isEqualTo(new CiRuntimeGate.Result(KIND, "NOT_ASSESSED", "CHECK_NOT_RUN", 0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"INSUFFICIENT", "PARTIAL"})
    void incompleteRowsAreNotAssessed(String status) {
        assertThat(CiRuntimeGate.evaluate(KIND, report(List.of(), status, 0, 0, false)))
                .isEqualTo(new CiRuntimeGate.Result(KIND, "NOT_ASSESSED", status, 0));
    }

    @Test
    void omittedRowsOrAPausedCaptureCannotPass() {
        assertThat(CiRuntimeGate.evaluate(KIND, report(List.of(), null, 0, 1, false))
                        .reason())
                .isEqualTo("OMITTED");
        assertThat(CiRuntimeGate.evaluate(KIND, report(List.of(), null, 0, 0, true))
                        .reason())
                .isEqualTo("PARTIAL_CAPTURE");
    }

    @Test
    void anUnavailableJournalIsNotAssessed() {
        JsonValue unavailable = JsonValue.parseStrict("{\"available\":false,\"unavailableReason\":\"private\"}");

        assertThat(CiRuntimeGate.evaluate(KIND, unavailable))
                .isEqualTo(new CiRuntimeGate.Result(KIND, "NOT_ASSESSED", "UNAVAILABLE", 0));
    }

    @Test
    void aProvenObservationOutranksAGapInTheSameCheck() {
        assertThat(CiRuntimeGate.evaluate(
                                KIND, report(List.of(KIND + ": EVALUATED, partly: x"), "OBSERVED", 2, 4, true))
                        .result())
                .isEqualTo("VIOLATION");
    }

    @Test
    void cleanEvidenceMustPositivelyNameTheEvaluatedCheck() {
        String clean = report(List.of(), null, 0, 0, false).toJson();
        assertThat(CiRuntimeGate.evaluate(
                                KIND,
                                JsonValue.parseStrict(clean.replace(
                                        "\"evaluatedChecks\":[\"" + KIND + "\"]", "\"evaluatedChecks\":[]")))
                        .reason())
                .isEqualTo("CHECK_NOT_EVALUATED");
        assertThat(CiRuntimeGate.evaluate(
                                KIND,
                                JsonValue.parseStrict(clean.replace(
                                        "\"evaluatedChecks\":[\"" + KIND + "\"]", "\"evaluatedChecks\":null")))
                        .reason())
                .isEqualTo("UNSUPPORTED");
        assertThat(CiRuntimeGate.evaluate(
                                KIND, JsonValue.parseStrict(clean.replace("\"requests\":3", "\"requests\":0")))
                        .reason())
                .isEqualTo("NO_REQUESTS");
    }

    @Test
    void lostOrMalformedEvidenceCannotBecomeACleanGate() {
        String clean = report(List.of(), null, 0, 0, false).toJson();
        JsonValue lost = JsonValue.parseStrict(clean.replace("\"completeWindow\":true", "\"completeWindow\":false"));
        assertThat(CiRuntimeGate.evaluate(KIND, lost).reason()).isEqualTo("PARTIAL_CAPTURE");
        assertThat(CiRuntimeGate.start(KIND, lost).result()).isEqualTo("NOT_ASSESSED");
        assertThat(CiRuntimeGate.evaluate(
                                KIND,
                                JsonValue.parseStrict(
                                        clean.replace("\"completeWindow\":true", "\"completeWindow\":null")))
                        .reason())
                .isEqualTo("UNSUPPORTED");
        assertThat(CiRuntimeGate.evaluate(
                                KIND,
                                JsonValue.parseStrict(
                                        clean.replace("\"coverage\":[]", "\"coverage\":[{\"dropped\":1}]")))
                        .reason())
                .isEqualTo("PARTIAL_CAPTURE");
        assertThatThrownBy(() -> CiRuntimeGate.evaluate(
                        KIND, JsonValue.parseStrict(clean.replace("\"omitted\":0", "\"omitted\":0.5"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CiRuntimeGate.evaluate(
                        KIND, JsonValue.parseStrict(clean.replace("\"checksNotRun\":[]", "\"checksNotRun\":[null]"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CiRuntimeGate.evaluate(
                        KIND,
                        JsonValue.parseStrict(clean.replace("\"query\":\"" + KIND + "\"", "\"query\":\"other\""))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void holdingValuesWithoutCheckingASinkIsNotCoverage() {
        String clean = sinks(true, "recording", 0, 0, 0).toJson();
        assertThat(CiRuntimeGate.evaluate(
                                SINK,
                                JsonValue.parseStrict(
                                        clean.replace("\"requestValueChecks\":1", "\"requestValueChecks\":0")))
                        .reason())
                .isEqualTo("NO_SINK_CHECKS");
    }

    @Test
    void theEvidenceWindowMustStartBeforeAnyEligibleTraffic() {
        assertThat(CiRuntimeGate.start(SINK, sinks(true, "recording", 0, 0, 0)).reason())
                .isEqualTo("PREEXISTING_EVIDENCE");
        assertThat(CiRuntimeGate.start(
                                SINK,
                                JsonValue.parseStrict(sinks(true, "recording", 0, 0, 0)
                                        .toJson()
                                        .replace("\"requestValueChecks\":1", "\"requestValueChecks\":0")))
                        .reason())
                .isEqualTo("PREEXISTING_EVIDENCE");
        assertThat(CiRuntimeGate.start(KIND, report(List.of(), null, 0, 0, false))
                        .reason())
                .isEqualTo("PREEXISTING_EVIDENCE");
        JsonValue empty = JsonValue.parseStrict(sinks(0, 0, true, "recording", 0, 0, 0)
                .toJson()
                .replace("\"requestValueChecks\":1", "\"requestValueChecks\":0"));
        assertThat(CiRuntimeGate.start(SINK, empty).result()).isEqualTo("PASS");
    }

    @Test
    void anOmittedBaselineCannotMasqueradeAsAnEmptyWindow() {
        JsonValue empty = JsonValue.parseStrict(report(List.of(KIND + ": NOT_APPLICABLE"), null, 0, 1, false)
                .toJson()
                .replace("\"requests\":3", "\"requests\":0"));

        assertThat(CiRuntimeGate.start(KIND, empty).result()).isEqualTo("NOT_ASSESSED");
    }

    @Test
    void rowsOfAnotherKindAreIgnored() {
        JsonValue other = report(List.of(), "OBSERVED", 5, 0, false);
        String text = io.github.jdubois.bootui.client.JsonWriter.pretty(other)
                .replace("\"kind\": \"" + KIND + "\"", "\"kind\": \"repeated-selects\"");

        assertThat(CiRuntimeGate.evaluate(KIND, JsonValue.parseStrict(text)).result())
                .isEqualTo("PASS");
    }

    @Test
    void aMalformedReportIsRejected() {
        assertThatThrownBy(() -> CiRuntimeGate.evaluate(KIND, JsonValue.parseStrict("{\"available\":true}")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CiRuntimeGate.evaluate(KIND, report(List.of(), "SOMETHING", 1, 0, false)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void policyNamesOnlyGateableKindsAndRequiresInsights() {
        CiPolicy policy =
                CiPolicy.parse(policy(true, "[\"anonymous-success-on-restricted-route\",\"" + KIND + "\"]"), "s");

        assertThat(policy.failOnObservations()).containsExactly("anonymous-success-on-restricted-route", KIND);
        assertThat(CiPolicy.parse(policy(true, null), "s").failOnObservations()).isEmpty();
        assertThatThrownBy(() -> CiPolicy.parse(policy(false, "[\"" + KIND + "\"]"), "s"))
                .hasMessageContaining("failOnObservations requires runtimeContext.includeInsights");
        assertThatThrownBy(() -> CiPolicy.parse(policy(true, "[\"repeated-selects\"]"), "s"))
                .hasMessageContaining("cannot gate on repeated-selects");
        assertThatThrownBy(() -> CiPolicy.parse(policy(true, "[\"" + KIND + "\",\"" + KIND + "\"]"), "s"))
                .hasMessageContaining("duplicate");
        assertThatThrownBy(() -> CiPolicy.parse(policy(true, "[]"), "s")).hasMessageContaining("at least one");
        assertThatThrownBy(() -> CiPolicy.parse(policy(true, "\"" + KIND + "\""), "s"))
                .hasMessageContaining("array");
    }

    private static final String SINK = "request-input-in-sink";

    @Test
    void aConfirmedSinkRowAcrossAllSevenSinkKindsIsAViolationAndJdkCheckRowsAreNot() {
        for (String sinkKind :
                List.of("SQL text", "command", "file path", "outbound URL", "expression", "template", "JNDI lookup")) {
            assertThat(CiRuntimeGate.evaluate(
                            SINK, sinks(true, "recording", 0, 0, 0, row(sinkKind, 3), row("weak digest", 9))))
                    .isEqualTo(new CiRuntimeGate.Result(SINK, "VIOLATION", "-", 3));
        }
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(true, "recording", 0, 0, 0, row("weak digest", 9))))
                .isEqualTo(new CiRuntimeGate.Result(SINK, "PASS", "-", 0));
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(true, "recording", 0, 0, 0, row("future sink kind", 1)))
                        .reason())
                .isEqualTo("UNSUPPORTED");
    }

    @Test
    void sinkMatchingThatIsOffUnknownPausedLossyOrPendingCannotPass() {
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(false, "recording", 0, 0, 0))
                        .reason())
                .isEqualTo("REQUEST_VALUES_OFF");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(null, "recording", 0, 0, 0))
                        .reason())
                .isEqualTo("UNSUPPORTED");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(true, "disabled", 0, 0, 0))
                        .reason())
                .isEqualTo("SENSOR_NOT_RECORDING");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(true, "recording", 4, 0, 0))
                        .reason())
                .isEqualTo("PARTIAL_CAPTURE");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(true, "recording", 0, 1, 0))
                        .reason())
                .isEqualTo("UNCONFIRMED");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(true, "recording", 0, 0, 2))
                        .reason())
                .isEqualTo("OMITTED");
        assertThat(CiRuntimeGate.evaluate(SINK, JsonValue.parseStrict("{\"available\":false}"))
                        .reason())
                .isEqualTo("UNAVAILABLE");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(true, "recording", 4, 1, 2, row("command", 1)))
                        .result())
                .isEqualTo("VIOLATION");
    }

    @Test
    void theSinkKindDoesNotNeedRuntimeInsights() {
        CiPolicy policy = CiPolicy.parse(policy(false, "[\"" + SINK + "\"]"), "s");

        assertThat(policy.failOnObservations()).containsExactly(SINK);
        assertThat(CiRuntimeGate.toolFor(SINK)).isEqualTo("get_side_effects");
        assertThat(CiRuntimeGate.queryFor(SINK)).isEqualTo("security-sinks");
        assertThat(CiRuntimeGate.toolFor(KIND)).isEqualTo("get_runtime_insights");
        assertThat(CiRuntimeGate.queryFor(KIND)).isEqualTo(KIND);
    }

    private static String row(String kind, long count) {
        return """
                {"scope":"route","attribution":"private-route","sensor":"security-sinks","kind":"%s",
                 "target":"private target","count":%d,"completed":0,"detail":"private detail"}
                """.formatted(kind, count);
    }

    private static JsonValue sinks(
            Boolean matching, String state, long dropped, long unconfirmed, int omitted, String... rows) {
        return sinks(6, 0, matching, state, dropped, unconfirmed, omitted, rows);
    }

    private static JsonValue sinks(
            long held,
            long skipped,
            Boolean matching,
            String state,
            long dropped,
            long unconfirmed,
            int omitted,
            String... rows) {
        return JsonValue.parseStrict("""
                {"available":true,"unavailableReason":null,"query":"security-sinks",
                 "sensors":[{"id":"processes","state":"disabled","dropped":7},
                            {"id":"security-sinks","state":"%s","dropped":%d}],
                 "matched":%d,"rows":[%s],"omitted":%d,"limitations":["private limitation"]%s,
                 "unconfirmedSinkMatches":%d,"requestValuesHeld":%d,"requestValueChecksSkipped":%d,"requestValueChecks":1}
                """.formatted(
                        state,
                        dropped,
                        rows.length + omitted,
                        String.join(",", rows),
                        omitted,
                        matching == null ? "" : ",\"requestValueMatching\":" + matching,
                        unconfirmed,
                        held,
                        skipped));
    }

    @Test
    void aSinkViolationKeepsUpToFiveDistinctWellFormedCallSites() {
        String[] rows = new String[8];
        for (int i = 0; i < 6; i++) {
            rows[i] = rowAt("com.example.Repo#find" + i);
        }
        rows[6] = rowAt("com.example.Repo#find0");
        rows[7] = rowAt("select * from private where x = 1");

        CiRuntimeGate.Result result = CiRuntimeGate.evaluate(SINK, sinks(true, "recording", 0, 0, 0, rows));

        assertThat(result.callSites())
                .containsExactly(
                        "com.example.Repo#find0",
                        "com.example.Repo#find1",
                        "com.example.Repo#find2",
                        "com.example.Repo#find3",
                        "com.example.Repo#find4");
        assertThat(result.toJson().get("callSites").size()).isEqualTo(5);
        assertThat(CiRuntimeGate.evaluate(KIND, report(List.of(), "OBSERVED", 3, 0, false))
                        .callSites())
                .isEmpty();
    }

    private static String rowAt(String callSite) {
        return """
                {"scope":"route","attribution":"private-route","sensor":"security-sinks","kind":"SQL text",
                 "target":"private target","count":1,"completed":0,"callSite":"%s","detail":"private detail"}
                """.formatted(callSite);
    }

    @Test
    void sinkMatchingThatCheckedNoRequestOrSkippedChecksCannotPass() {
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(0, 0, true, "recording", 0, 0, 0))
                        .reason())
                .isEqualTo("NO_REQUEST_VALUES");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(6, 2, true, "recording", 0, 0, 0))
                        .reason())
                .isEqualTo("PARTIAL_CAPTURE");
        assertThat(CiRuntimeGate.evaluate(SINK, sinks(0, 2, true, "recording", 0, 0, 0, row("SQL text", 1)))
                        .result())
                .isEqualTo("VIOLATION");
    }

    private static String policy(boolean includeInsights, String failOnObservations) {
        return """
                {"schemaVersion":1,"advisors":{"architecture":{"required":true,"failOn":"high"}},
                 "runtimeContext":{"includeInsights":%s%s}}
                """.formatted(
                includeInsights, failOnObservations == null ? "" : ",\"failOnObservations\":" + failOnObservations);
    }

    private static JsonValue report(
            List<String> checksNotRun, String status, long affected, int omitted, boolean paused) {
        StringBuilder notRun = new StringBuilder();
        for (String entry : checksNotRun) {
            notRun.append(notRun.isEmpty() ? "" : ",").append('"').append(entry).append('"');
        }
        String observations = status == null ? "" : """
                {"id":"private-id","kind":"%s","status":"%s","subject":"private-route","sentence":"private sentence",
                 "eligible":4,"affected":%d,"listed":false}
                """.formatted(KIND, status, affected);
        String lowFootprint = paused ? ",\"lowFootprint\":{\"active\":true,\"paused\":true}" : "";
        return JsonValue.parseStrict("""
                {"available":true,"unavailableReason":null,"query":"%s","requests":3,"coverage":[],
                 "evaluatedChecks":["%s"],"completeWindow":true,
                 "checksNotRun":[%s],"observations":[%s],"omitted":%d,"limitations":["private limitation"]%s}
                """.formatted(KIND, KIND, notRun, observations, omitted, lowFootprint));
    }
}
