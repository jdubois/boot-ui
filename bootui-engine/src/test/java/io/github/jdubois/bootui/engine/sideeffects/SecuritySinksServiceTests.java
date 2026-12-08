package io.github.jdubois.bootui.engine.sideeffects;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.agent.bridge.AgentBridge;
import io.github.jdubois.bootui.agent.bridge.RequestValues;
import io.github.jdubois.bootui.agent.bridge.SideEffects;
import io.github.jdubois.bootui.core.dto.SideEffectsRowDto;
import io.github.jdubois.bootui.core.dto.SideEffectsSensorDto;
import io.github.jdubois.bootui.core.dto.SideEffectsSensorReport;
import io.github.jdubois.bootui.engine.javaagent.AgentBridgeAccess;
import io.github.jdubois.bootui.engine.javaagent.AgentClaim;
import io.github.jdubois.bootui.engine.javaagent.AgentHandoffs;
import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.engine.javaagent.AgentSensorSettings;
import io.github.jdubois.bootui.engine.javaagent.JavaAgentService;
import io.github.jdubois.bootui.engine.javaagent.RequestValuesTesting;
import io.github.jdubois.bootui.engine.journal.AgentEvidence;
import io.github.jdubois.bootui.engine.journal.RunSummaryBytes;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sideeffectsapp.Launcher;

/**
 * {@code request-input-in-sink} as Security sinks rows ({@code docs/PLAN-v2.md} §5.16, §5.17, M5-6b), against the real
 * bridge: a concatenated statement is a row with its redacted, literal-masked text and a sentence worded as a fact; a
 * parameterized one is none; a match outside a literal or of digits only waits for a second request that confirms the
 * text varies with the value, and one that never varies is not shown; and no seeded value, 4-character ones included,
 * reaches any report.
 */
class SecuritySinksServiceTests {

    private static final String FIRST = "00000000000000ab";
    private static final String SECOND = "00000000000000cd";

    private final AtomicReference<CorrelationContext> context = new AtomicReference<>(CorrelationContext.NONE);
    private final AtomicLong clock = new AtomicLong();
    private final Map<String, String> routes = new LinkedHashMap<>();
    private final AgentEvidence evidence = new AgentEvidence(panel -> true, null);
    private SideEffectsService service;
    private AgentClaim claim;

    @BeforeEach
    void installAgent() {
        resetBridge();
        AgentBridge.install(request -> {
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("status", "ok");
            return answer;
        });
        clock.set(System.currentTimeMillis() - 60_000L);
        RequestValuesTesting.bind(RequestValues.class);
        AgentRequestValues.configure(true);
        routes.put(FIRST, "GET /api/sample/search");
        routes.put(SECOND, "GET /api/sample/search");
    }

    @AfterEach
    void resetAgent() {
        AgentRequestValues.configure(false);
        RequestValuesTesting.rebind();
        if (service != null) {
            service.close();
        }
        if (claim != null) {
            claim.disarm();
        }
        resetBridge();
    }

    @Test
    void aConcatenatedStatementIsARowWithItsRedactedTextAndAParameterizedOneIsNone() {
        start();
        String value = seeded("alice-smith");
        inRequest(FIRST, "name", value, () -> {
            Launcher.sql("select * from users where name = '" + value + "' and active = 1", context.get());
            Launcher.sql("select * from users where name = ?", context.get());
        });

        SideEffectsSensorReport report = service.sensor(SideEffectsCatalog.SECURITY_SINKS_ID, null, null);

        assertThat(report.sensor().state()).isEqualTo(SideEffectsSensorDto.RECORDING);
        assertThat(report.rows()).singleElement().satisfies(row -> {
            assertThat(row.kind()).isEqualTo(SideEffectsCatalog.SQL_TEXT);
            assertThat(row.target()).isEqualTo("select * from users where name = '{name}' and active = ?");
            assertThat(row.location()).isEqualTo(SideEffectsCatalog.INSIDE_LITERAL);
            assertThat(row.parameter()).isEqualTo("name");
            assertThat(row.callSite()).isEqualTo("sideeffectsapp.Launcher#sql");
            assertThat(row.attribution()).isEqualTo("GET /api/sample/search");
            assertThat(row.detail())
                    .startsWith("Request input reached this SQL text unchanged: the value of `name` appeared inside a"
                            + " literal. Check that it is bound as a parameter or escaped.")
                    .endsWith(SinkWording.SEEN_ONCE)
                    .doesNotContainIgnoringCase("vulnerab")
                    .doesNotContainIgnoringCase("injection");
            assertThat(row.totalMillis())
                    .as("no raw-text hash leaks as a duration")
                    .isZero();
        });
    }

    @Test
    void aBroadApplicationPackageDoesNotMistakeTheEngineSinkForItsCaller() {
        start(List.of("sideeffectsapp", "io.github.jdubois.bootui"));
        String value = seeded("alice-smith");
        inRequest(
                FIRST,
                "name",
                value,
                () -> Launcher.sql("select * from users where name = '" + value + "'", context.get()));

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.kind()).isEqualTo(SideEffectsCatalog.SQL_TEXT);
            assertThat(row.target()).isEqualTo("select * from users where name = '{name}'");
            assertThat(row.callSite()).isEqualTo("sideeffectsapp.Launcher#sql");
            assertThat(row.attribution()).isEqualTo("GET /api/sample/search");
        });
    }

    @Test
    void aSecondRequestWithAnotherValueConfirmsTheRow() {
        start();
        inRequest(
                FIRST,
                "name",
                seeded("alice-smith"),
                () -> Launcher.sql("select * from users where name = 'alice-smith'", context.get()));
        inRequest(
                SECOND,
                "name",
                seeded("bob-jones"),
                () -> Launcher.sql("select * from users where name = 'bob-jones'", context.get()));

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.count()).isEqualTo(2L);
            assertThat(row.detail()).doesNotContain(SinkWording.SEEN_ONCE);
            assertThat(row.exemplarRequestIds()).containsExactlyInAnyOrder(FIRST, SECOND);
        });
    }

    @Test
    void theAgentReportStatesRequestValueMatchingAndUnconfirmedMatchesAsFields() {
        start();
        var before = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        inRequest(
                FIRST,
                "sort",
                seeded("created_at"),
                () -> Launcher.sql("select * from orders order by created_at", context.get()));

        var pending = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        assertThat(pending.requestValueMatching()).isTrue();
        assertThat(pending.unconfirmedSinkMatches()).isEqualTo(1);
        assertThat(pending.requestValuesHeld()).isEqualTo(before.requestValuesHeld() + 1);
        assertThat(pending.requestValueChecksSkipped()).isEqualTo(before.requestValueChecksSkipped());
        assertThat(pending.requestValueChecks()).isGreaterThan(before.requestValueChecks());

        inRequest(
                SECOND,
                "sort",
                seeded("updated_at"),
                () -> Launcher.sql("select * from orders order by updated_at", context.get()));
        var confirmed = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        assertThat(confirmed.unconfirmedSinkMatches()).isZero();
        assertThat(confirmed.rows())
                .singleElement()
                .satisfies(row -> assertThat(row.kind()).isEqualTo(SideEffectsCatalog.SQL_TEXT));

        AgentRequestValues.configure(false);
        assertThat(service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null)
                        .requestValueMatching())
                .isFalse();
    }

    @Test
    void theAgentReportCountsTruncatedChecksAndExcludedValuesAsIncomplete() {
        start();
        var before = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        inRequest(
                FIRST,
                "name",
                seeded("alice-smith"),
                () -> Launcher.sql("select '" + "x".repeat(RequestValues.MAX_SCAN) + "' from users", context.get()));
        inRequest(SECOND, "name", "x".repeat(RequestValues.MAX_LENGTH + 1), () -> {});

        var after = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        assertThat(after.rows()).isEmpty();
        assertThat(after.requestValueChecksSkipped()).isGreaterThanOrEqualTo(before.requestValueChecksSkipped() + 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void clearingRecordedOrPendingSinkMatchesCannotRestoreCompleteCapture(boolean confirmed) {
        start();
        String value = confirmed ? "alice-smith" : "created_at";
        inRequest(
                FIRST,
                "name",
                seeded(value),
                () -> Launcher.sql(
                        confirmed
                                ? "select * from users where name = '" + value + "'"
                                : "select " + value + " from users",
                        context.get()));
        var before = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        assertThat(before.rows().size() + before.unconfirmedSinkMatches()).isGreaterThan(0);

        evidence.clear();

        var after = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        assertThat(after.rows()).isEmpty();
        assertThat(after.unconfirmedSinkMatches()).isZero();
        assertThat(after.requestValueChecks()).isPositive();
        assertThat(after.requestValueChecksSkipped()).isGreaterThan(before.requestValueChecksSkipped());
    }

    @Test
    void switchingTheSinkSensorLeavesAStickyCaptureGap() {
        start();
        var before = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);

        service.sensorSwitched(SideEffectsCatalog.SECURITY_SINKS_ID);

        assertThat(service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null)
                        .requestValueChecksSkipped())
                .isGreaterThan(before.requestValueChecksSkipped());
    }

    @Test
    void aSinkMatchWaitingForItsRequestRouteCannotLookClean() {
        start();
        routes.remove(FIRST);
        inRequest(
                FIRST,
                "name",
                seeded("alice-smith"),
                () -> Launcher.sql("select * from users where name = 'alice-smith'", context.get()));

        var waiting = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        assertThat(waiting.rows()).isEmpty();
        assertThat(waiting.unconfirmedSinkMatches()).isEqualTo(1);
        assertThat(waiting.requestValueChecks()).isPositive();

        routes.put(FIRST, "GET /api/sample/search");
        clock.addAndGet(1_000);
        var resolved = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);
        assertThat(resolved.rows()).hasSize(1);
        assertThat(resolved.unconfirmedSinkMatches()).isZero();
    }

    @Test
    void valuesBelowTheDocumentedMatchingMinimumAreNotCaptureLoss() {
        start();
        var before = service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null);

        inRequest(FIRST, "page", "1", () -> Launcher.sql("select * from users where page = ?", context.get()));

        assertThat(service.agentReport(SideEffectsCatalog.SECURITY_SINKS_ID, null)
                        .requestValueChecksSkipped())
                .isEqualTo(before.requestValueChecksSkipped());
    }

    @Test
    void aMatchOutsideALiteralWaitsForConfirmationAndOneThatNeverVariesIsNotShown() {
        start();
        // A column the statement always names: coincidental, never confirmed.
        inRequest(
                FIRST,
                "fields",
                seeded("status"),
                () -> Launcher.sql("select status from orders where id = 1", context.get()));
        inRequest(
                SECOND,
                "fields",
                seeded("status"),
                () -> Launcher.sql("select status from orders where id = 1", context.get()));
        // A concatenated ORDER BY column: shown once a second request varies it.
        inRequest(
                FIRST,
                "sort",
                seeded("created_at"),
                () -> Launcher.sql("select * from orders order by created_at", context.get()));
        assertThat(rows()).as("one request, outside a literal").isEmpty();
        inRequest(
                SECOND,
                "sort",
                seeded("updated_at"),
                () -> Launcher.sql("select * from orders order by updated_at", context.get()));

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.target()).isEqualTo("select * from orders order by {sort}");
            assertThat(row.location()).isEqualTo(SideEffectsCatalog.OUTSIDE_LITERAL);
            assertThat(row.detail()).contains("outside a literal").doesNotContain(SinkWording.SEEN_ONCE);
        });
        assertThat(service.sensor(SideEffectsCatalog.SECURITY_SINKS_ID, null, null)
                        .limitations())
                .anyMatch(line -> line.startsWith("1 security-sinks match is not shown yet"));
    }

    @Test
    void aValueInsideAnotherValuesSpanIsNeverShownFromOneRequestNorSaidToBeInsideALiteral() {
        start();
        context.set(CorrelationContext.forRequest(FIRST));
        AgentRequestValues.begin(
                FIRST,
                new AgentRequestValues.Values()
                        .add("sort", seeded("created_at"))
                        .add("field", seeded("created")));
        Launcher.sql("select * from orders order by created_at", context.get());
        AgentRequestValues.end(FIRST);
        context.set(CorrelationContext.NONE);

        assertThat(rows()).as("both wait for a second request").isEmpty();
        assertThat(service.sensor(SideEffectsCatalog.SECURITY_SINKS_ID, null, null)
                        .limitations())
                .anyMatch(line -> line.startsWith("2 security-sinks matches are not shown yet"));
    }

    @Test
    void anAssessmentProbeOnAConstantLiteralIsNeverShownAndARealOneIsOnceTheTextVaries() {
        start();
        String constant = "select * from users where username='foo' and password=?";
        inAssessment(FIRST, "foo", seeded("foo"), () -> Launcher.sql(constant, context.get()));
        inAssessment(SECOND, "foo", seeded("foo'"), () -> Launcher.sql(constant, context.get()));
        assertThat(rows()).as("the text never varied with the value").isEmpty();

        inAssessment(
                FIRST,
                "q",
                seeded("bar"),
                () -> Launcher.sql("select * from users where password='bar'", context.get()));
        assertThat(rows()).as("one assessment request").isEmpty();
        inAssessment(
                SECOND,
                "q",
                seeded("baz"),
                () -> Launcher.sql("select * from users where password='baz'", context.get()));

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.target()).isEqualTo("select * from users where password='{q}'");
            assertThat(row.detail()).doesNotContain(SinkWording.SEEN_ONCE);
        });

        // A short constant parameter (ownerId=1) alongside varying canary probes must neither split the canary's
        // redacted target nor be falsely confirmed by the canary's variation!
        context.set(CorrelationContext.forRequest(FIRST));
        AgentRequestValues.begin(
                FIRST,
                new AgentRequestValues.Values()
                        .assessment("bui")
                        .add("ownerId", seeded("1"))
                        .add("search", seeded("bui_canary_alpha_71")));
        Launcher.sql("select * from invoices where owner_id = 1 and note like '%bui_canary_alpha_71%'", context.get());
        AgentRequestValues.end(FIRST);

        context.set(CorrelationContext.forRequest(SECOND));
        AgentRequestValues.begin(
                SECOND,
                new AgentRequestValues.Values()
                        .assessment("bui")
                        .add("ownerId", seeded("1"))
                        .add("search", seeded("bui_canary_omega_93")));
        Launcher.sql("select * from invoices where owner_id = 1 and note like '%bui_canary_omega_93%'", context.get());
        AgentRequestValues.end(SECOND);
        context.set(CorrelationContext.NONE);

        assertThat(rows())
                .filteredOn(row -> row.target().contains("invoices"))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.parameter()).isEqualTo("search");
                    assertThat(row.target())
                            .isEqualTo("select * from invoices where owner_id = {ownerId} and note like '…{search}…'");
                });
    }

    @Test
    void aDigitsOnlyValueInsideALiteralAlsoWaitsForConfirmation() {
        start();
        inRequest(
                FIRST, "id", seeded("4242"), () -> Launcher.sql("select * from orders where id = 4242", context.get()));
        assertThat(rows()).isEmpty();
        inRequest(
                SECOND,
                "id",
                seeded("4343"),
                () -> Launcher.sql("select * from orders where id = 4343", context.get()));

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.target()).isEqualTo("select * from orders where id = {id}");
            assertThat(row.location()).isEqualTo(SideEffectsCatalog.INSIDE_LITERAL);
        });
    }

    @Test
    void aStatementWithMoreMatchesThanCanBeRedactedKeepsNoText() {
        start();
        String value = seeded("alice-smith");
        StringBuilder sql = new StringBuilder("select * from users where");
        for (int i = 0; i < 9; i++) {
            sql.append(i == 0 ? "" : " or").append(" name = '").append(value).append("'");
        }
        inRequest(FIRST, "name", value, () -> Launcher.sql(sql.toString(), context.get()));

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.target()).isEqualTo(SideEffectsService.TEXT_NOT_KEPT);
            assertThat(row.toString()).doesNotContain(value);
        });
        assertThat(service.sensor(SideEffectsCatalog.SECURITY_SINKS_ID, null, null)
                        .limitations())
                .anyMatch(line -> line.startsWith("Request-value matching: "));
    }

    @Test
    void workTheRequestHandedOffIsNeverChecked() {
        start();
        inRequest(FIRST, "name", seeded("alice-smith"), () -> {
            CorrelationContext propagated = new CorrelationContext(
                    FIRST, "async-00000000000000ef", null, null, null, null, null, null, null, false);
            Launcher.sql("select * from users where name = 'alice-smith'", propagated);
        });

        assertThat(rows()).isEmpty();
    }

    @Test
    void noSeededValueReachesAnyReportOrRowEvenAFourCharacterOne() {
        start();
        String four = seeded("abcd");
        String name = seeded("alice-smith");
        String file = seeded("q3-report");
        context.set(CorrelationContext.forRequest(FIRST));
        AgentRequestValues.begin(
                FIRST,
                new AgentRequestValues.Values()
                        .add("code", four)
                        .add("name", name)
                        .add("file", file));
        Launcher.sql("select * from t where code = '" + four + "' or name = '" + name + "'", context.get());
        Launcher.writeFile("/srv/reports/" + file + ".csv");
        Launcher.failedStart("/usr/bin/convert", "/srv/in/" + file + ".pdf");
        AgentRequestValues.end(FIRST);
        context.set(CorrelationContext.NONE);

        StringBuilder everything = new StringBuilder();
        everything.append(service.report());
        for (SideEffectsCatalog.Sensor sensor : SideEffectsCatalog.SENSORS) {
            everything.append(service.sensor(sensor.id(), null, null));
        }
        everything.append(service.agentReport(null, null));
        everything.append(service.modelAccesses());
        everything.append(service.status());
        // What leaves the panel: the run's side effects, the summary written to disk, the evidence, the bridge's
        // status.
        everything.append(service.runSideEffects());
        everything.append(new String(
                RunSummaryBytes.encode(service.runSideEffects()), java.nio.charset.StandardCharsets.ISO_8859_1));
        everything.append(evidence.status());
        everything.append(AgentBridge.status());
        String all = everything.toString();
        assertThat(rows()).hasSizeGreaterThanOrEqualTo(3);
        assertThat(all).doesNotContain(four).doesNotContain(name).doesNotContain(file);
    }

    private List<SideEffectsRowDto> rows() {
        return service.sensor(SideEffectsCatalog.SECURITY_SINKS_ID, null, null).rows();
    }

    private void inRequest(String request, String name, String value, Runnable work) {
        context.set(CorrelationContext.forRequest(request));
        try {
            AgentRequestValues.begin(request, new AgentRequestValues.Values().add(name, value));
            work.run();
        } finally {
            AgentRequestValues.end(request);
            context.set(CorrelationContext.NONE);
        }
    }

    private void inAssessment(String request, String name, String value, Runnable work) {
        context.set(CorrelationContext.forRequest(request));
        try {
            AgentRequestValues.begin(
                    request, new AgentRequestValues.Values().assessment("zap").add(name, value));
            work.run();
        } finally {
            AgentRequestValues.end(request);
            context.set(CorrelationContext.NONE);
        }
    }

    private static String seeded(String value) {
        return new String(value.toCharArray());
    }

    private void start() {
        start(List.of("sideeffectsapp"));
    }

    private void start(List<String> packages) {
        claim = AgentClaim.claim(
                AgentBridgeAccess.bind(AgentBridge.class),
                "shop",
                "shop-owner",
                "dev",
                packages,
                new AgentSensorSettings(
                        List.of("processes", "files", AgentSensorSettings.SECURITY_SINKS),
                        List.of(),
                        List.of(),
                        null,
                        AgentSensorSettings.DEFAULT_RING_CAPACITY));
        claim.attach(new AgentHandoffs(context::get, null, null));
        SideEffects.enable(SideEffects.MASK_PROCESSES | SideEffects.MASK_FILES | SideEffects.MASK_SECURITY_SINKS);
        service = new SideEffectsService(
                AgentBridgeAccess.bind(AgentBridge.class),
                () -> claim,
                () -> null,
                id -> new JavaAgentService.SideEffectsCoverage(
                        SideEffectsSensorDto.RECORDING, null, List.of(), 0L, Map.of()),
                evidence,
                clock::get,
                "/home/someone");
        service.setRequestRoutes(ids -> {
            Map<String, String> named = new LinkedHashMap<>();
            for (String id : ids) {
                if (routes.containsKey(id)) {
                    named.put(id, routes.get(id));
                }
            }
            return named;
        });
        service.start();
    }

    private static void resetBridge() {
        try {
            Method reset = AgentBridge.class.getDeclaredMethod("reset");
            reset.setAccessible(true);
            reset.invoke(null);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
