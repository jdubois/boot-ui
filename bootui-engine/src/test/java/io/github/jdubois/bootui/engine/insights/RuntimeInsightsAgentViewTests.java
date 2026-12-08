package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.core.dto.RuntimeInsightAgentDetailDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightCheckDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsAgentReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsWindowDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDetailDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationRowDto;
import io.github.jdubois.bootui.core.dto.RuntimeRunChangeDto;
import io.github.jdubois.bootui.core.dto.RuntimeRunComparisonAgentDto;
import io.github.jdubois.bootui.core.dto.RuntimeRunComparisonDto;
import io.github.jdubois.bootui.core.dto.RuntimeRunRefDto;
import io.github.jdubois.bootui.engine.mcp.McpToolClientException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** §5.6: the panel's report, observation, and comparison compacted into facts an agent can refuse to act on. */
class RuntimeInsightsAgentViewTests {

    @Test
    void theDefaultListPutsCoverageAndUnrunChecksFirstAndNeverMentionsValidation() {
        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(report(), null, null);

        assertThat(list.available()).isTrue();
        assertThat(list.checksNotRun())
                .containsExactly("event-loop-blocking: NOT_APPLICABLE, Spring MVC serves requests on worker threads.");
        assertThat(list.observations())
                .extracting(observation -> observation.kind())
                .contains(RouteTimeBreakdown.KIND)
                .hasSize(8);
        assertThat(list.omitted()).isEqualTo(3);
        assertThat(list.observations().get(0).exemplarRequestId()).isEqualTo("r-0");
        assertThat(list.observations().get(0).verify()).isEqualTo("Check the call site.");
        assertThat(list.limitations())
                .noneMatch(limitation ->
                        limitation.toLowerCase(java.util.Locale.ROOT).contains("validat"))
                .noneMatch(limitation -> limitation.contains("Latency rows are included"))
                .noneMatch(limitation -> limitation.contains("repeated-selects row"))
                .noneMatch(limitation -> limitation.contains("Latency-only observations are left out"));
        assertThat(list.requests()).isEqualTo(12);
        assertThat(list.notExercised()).hasSize(8).first().isEqualTo("GET /api/unused/0");
        assertThat(list.notExercisedOmitted()).isEqualTo(2 + 5);
    }

    @Test
    void aProlificKindCannotHideTheOthersAndWhatIsLeftOutSaysHowToListIt() {
        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(report(), null, null);

        assertThat(list.observations())
                .extracting(observation -> observation.kind())
                .contains(AnonymousDataReach.KIND, ExceptionHotspots.KIND)
                .filteredOn(RepeatedSelects.KIND::equals)
                .hasSize(5);
        assertThat(list.limitations()).contains("Left out by limit: repeated-selects 3.");
        assertThat(list.next())
                .extracting(step -> step.command())
                .contains("bootui insights list --query repeated-selects");
        assertThat(RuntimeInsightsAgentView.list(report(), "Repeated-Selects", 20)
                        .observations())
                .hasSize(8)
                .extracting(observation -> observation.kind())
                .containsOnly(RepeatedSelects.KIND);
    }

    @Test
    void aRunWithoutRequestsSaysItsEmptyListMeansNotExercised() {
        RuntimeInsightsReportDto idle = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", null, null, 40, 0, 0, 0),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                0);

        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(idle, null, null);

        assertThat(list.requests()).isZero();
        assertThat(list.observations()).isEmpty();
        assertThat(list.limitations().get(0)).contains("not exercised, not healthy");
    }

    @Test
    void evaluatedChecksArePositiveUnfilteredEvidenceAndExcludePartialOrUnsupportedChecks() {
        RuntimeInsightsReportDto source = report();
        List<RuntimeInsightCheckDto> checks = List.of(
                new RuntimeInsightCheckDto("clean", "Clean", "EVALUATED", 3, 0, null),
                new RuntimeInsightCheckDto("gap", "Gap", "EVALUATED", 3, 0, "Some source events were lost."),
                new RuntimeInsightCheckDto("partial", "Partial", "PARTIAL", 3, 0, null),
                new RuntimeInsightCheckDto("absent", "Absent", "NOT_APPLICABLE", 0, 0, null));
        RuntimeInsightsReportDto evaluated = new RuntimeInsightsReportDto(
                true, null, source.window(), List.of(), checks, List.of(), List.of(), List.of(), 0);

        RuntimeInsightsAgentReportDto answer = RuntimeInsightsAgentView.list(evaluated, "clean", 1);

        assertThat(answer.observations()).isEmpty();
        assertThat(answer.evaluatedChecks()).containsExactly("clean");
        assertThat(answer.checksNotRun()).hasSize(3);
    }

    @Test
    void evictionDropsClearsAndUnknownLifecycleCannotBeCompleteWindows() {
        for (long[] losses : new long[][] {{0, 0, 0}, {1, 0, 0}, {0, 1, 0}, {0, 0, 1}, {0, 0, -1}}) {
            RuntimeInsightsReportDto source = new RuntimeInsightsReportDto(
                    true,
                    null,
                    new RuntimeInsightsWindowDto("run", null, null, 2, 1, losses[0], losses[1], losses[2]),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    0);

            assertThat(RuntimeInsightsAgentView.list(source, null, null).completeWindow())
                    .isEqualTo(losses[0] == 0 && losses[1] == 0 && losses[2] == 0);
        }
        RuntimeInsightsReportDto interrupted = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run", null, null, 2, 1, 0, 0, 0, true),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                0);
        assertThat(RuntimeInsightsAgentView.list(interrupted, null, null).completeWindow())
                .isFalse();
    }

    @Test
    void requestsZeroIsNotIdleWhenObservationsEvictionOrNonHttpExecutionsSayOtherwise() {
        RuntimeInsightsReportDto observed = idleReport(List.of(observation(1, RepeatedSelects.KIND, "job", "ran")), 0);
        assertThat(RuntimeInsightsAgentView.list(observed, null, null)
                        .limitations()
                        .get(0))
                .contains("requests counts completed HTTP exchanges only")
                .doesNotContain("not exercised, not healthy")
                .doesNotContain("nothing was exercised");

        RuntimeInsightsReportDto evicted = idleReport(List.of(), 4);
        assertThat(RuntimeInsightsAgentView.list(evicted, null, null)
                        .limitations()
                        .get(0))
                .contains("not proof the run was idle")
                .doesNotContain("not exercised, not healthy");

        RuntimeInsightsReportDto jobs = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", null, null, 40, 0, 0, 0),
                List.of(),
                List.of(),
                List.of(),
                List.of(RuntimeInsightsService.NON_HTTP_PREFIX + " 1 scheduled run and 0 consumed messages."),
                List.of(),
                0);
        assertThat(RuntimeInsightsAgentView.list(jobs, null, null).limitations().get(0))
                .contains(RuntimeInsightsService.NON_HTTP_PREFIX)
                .doesNotContain("not exercised, not healthy");
    }

    @Test
    void requestsZeroAfterAClearSaysRequestsWereLeftOutRatherThanAskingForTraffic() {
        RuntimeInsightsReportDto cleared = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", null, null, 12, 0, 0, 0),
                List.of(),
                List.of(),
                List.of(),
                List.of(RuntimeInsightsService.leftOutBeforeLoss(2, 0)),
                List.of(),
                0);

        assertThat(RuntimeInsightsAgentView.list(cleared, null, null)
                        .limitations()
                        .get(0))
                .contains(RuntimeInsightsService.LEFT_OUT_BEFORE_LOSS, "not proof the run was idle")
                .doesNotContain("not exercised, not healthy", "send it traffic");
    }

    @Test
    void theEmptyQueryOmitsRepeatedSelectsUnderTheFloorAndANamedQueryDoesNot() {
        RuntimeObservationDto cheap = observation(
                1,
                RepeatedSelects.KIND,
                "GET /api/cheap",
                "a cheap repeat",
                List.of(RepeatedSelects.UNDER_DEFAULT_FLOOR));
        RuntimeObservationDto kept = observation(2, RepeatedSelects.KIND, "GET /api/kept", "a measured repeat");
        RuntimeInsightsReportDto report = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", 1L, 2L, 10, 3, 0, 0),
                List.of(),
                List.of(),
                List.of(cheap, kept),
                List.of(),
                List.of(),
                0);

        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(report, null, null);
        assertThat(list.observations())
                .extracting(observation -> observation.id())
                .containsExactly("repeated-selects:2");
        assertThat(list.limitations()).anyMatch(limitation -> limitation.contains("Left out 1 repeated-selects row"));
        assertThat(list.next())
                .anyMatch(step -> step.tool().equals("get_runtime_insights")
                        && step.arguments().equals(java.util.Map.of("query", RepeatedSelects.KIND)));
        assertThat(RuntimeInsightsAgentView.list(report, "repeated-selects", 20).observations())
                .extracting(observation -> observation.id())
                .containsExactly("repeated-selects:1", "repeated-selects:2");
        assertThat(RuntimeInsightsAgentView.list(report, "repeated-selects", 20).limitations())
                .noneMatch(limitation -> limitation.contains("Left out"));
    }

    @Test
    void aRunLevelObservationWithNoExemplarDoesNotHideTheIdleGuidance() {
        RuntimeObservationDto heap = new RuntimeObservationDto(
                "heap-growth-after-gc:1",
                HeapGrowthAfterGc.KIND,
                "jvm",
                "INSUFFICIENT",
                "one collection is not enough to judge heap growth",
                0,
                0,
                "RUN",
                List.of(),
                List.of(),
                0,
                List.of(),
                false,
                DefaultListing.MEMORY);

        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(idleReport(List.of(heap), 0), null, null);

        assertThat(list.observations())
                .as("heap rows are reached from the Memory panel")
                .isEmpty();
        assertThat(RuntimeInsightsAgentView.list(idleReport(List.of(heap), 0), "all", null)
                        .observations())
                .hasSize(1);
        assertThat(list.limitations().get(0))
                .contains("not exercised, not healthy", "Run the application's tests")
                .doesNotContain("empty list")
                .doesNotContain("not proof nothing ran");
    }

    @Test
    void aQueryNamesLatencySecurityNewARouteOrPointsToTheComparison() {
        assertThat(RuntimeInsightsAgentView.list(report(), "latency", 20).observations())
                .singleElement()
                .extracting(observation -> observation.kind())
                .isEqualTo(RouteTimeBreakdown.KIND);
        assertThat(RuntimeInsightsAgentView.list(report(), "security", 20).observations())
                .extracting(observation -> observation.kind())
                .containsOnly(AnonymousDataReach.KIND);
        assertThat(RuntimeInsightsAgentView.list(report(), "new", 20).observations())
                .extracting(observation -> observation.kind())
                .containsOnly(ExceptionHotspots.KIND);
        assertThat(RuntimeInsightsAgentView.list(report(), "/api/orders/3", 20).observations())
                .extracting(observation -> observation.subject())
                .containsExactly("GET /api/orders/3");
        assertThat(RuntimeInsightsAgentView.list(report(), "diff", 20).next())
                .first()
                .satisfies(step -> {
                    assertThat(step.command()).isEqualTo("bootui insights compare previous");
                    assertThat(step.tool()).isEqualTo("get_runtime_run_comparison");
                    assertThat(step.arguments()).containsExactly(java.util.Map.entry("id", "previous"));
                });
    }

    /**
     * The empty query lists what the panel lists by default (M4-19); {@code all}, a kind, or a route reach the rest,
     * listed rows first, and a limitation counts what the default left out.
     */
    @Test
    void theDefaultListLeavesOutUnlistedRowsAndSaysHowToReachThem() {
        List<RuntimeObservationDto> observations = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            observations.add(unlisted(
                    observation(i, RouteTimeBreakdown.KIND, "GET /api/fast/" + i, "warm median 3 ms"),
                    RouteTimeBreakdown.NOT_PROMINENT));
        }
        observations.add(observation(6, RouteTimeBreakdown.KIND, "GET /api/slow", "warm median 120 ms"));
        observations.add(unlisted(
                observation(7, GcInflatedLatency.KIND, "GET /api/slow", "a pause completed during"),
                DefaultListing.MEMORY));
        RuntimeInsightsReportDto report = idleReport(observations, 0);

        RuntimeInsightsAgentReportDto byDefault = RuntimeInsightsAgentView.list(report, "", 8);
        assertThat(byDefault.observations()).singleElement().satisfies(observation -> {
            assertThat(observation.subject()).isEqualTo("GET /api/slow");
            assertThat(observation.listed()).isTrue();
        });
        assertThat(byDefault.omitted()).isZero();
        assertThat(byDefault.limitations())
                .contains("Not listed by default: route-time-breakdown 6, gc-inflated-latency 1. Pass the query all,"
                        + " a kind, or a route to list them; get_runtime_insight on one says why it is left out.");

        assertThat(byDefault.next())
                .as("the next calls name the query that lists what the default left out")
                .anyMatch(step -> "all".equals(step.arguments().get("query")));
        assertThat(RuntimeInsightsAgentView.list(report, "all", 50).observations())
                .hasSize(8);
        RuntimeInsightsAgentReportDto byKind = RuntimeInsightsAgentView.list(report, RouteTimeBreakdown.KIND, 2);
        assertThat(byKind.observations())
                .extracting(observation -> observation.subject())
                .as("the listed row comes first, whatever the report order")
                .containsExactly("GET /api/slow", "GET /api/fast/0");
        assertThat(byKind.observations().get(1).listed()).isFalse();
        assertThat(byKind.limitations()).noneMatch(limitation -> limitation.startsWith("Not listed by default"));

        RuntimeInsightAgentDetailDto detail = RuntimeInsightsAgentView.detail(
                new RuntimeObservationDetailDto(true, null, observations.get(0), List.of("Phase"), List.of(), 0));
        assertThat(detail.limitations().get(0)).isEqualTo("Not listed by default: " + RouteTimeBreakdown.NOT_PROMINENT);
    }

    @Test
    void anUnavailableReportOrObservationSaysWhyInsteadOfReturningAnEmptySuccess() {
        RuntimeInsightsReportDto disabled = new RuntimeInsightsReportDto(
                false, "The journal is disabled.", null, List.of(), List.of(), List.of(), List.of(), List.of(), 0);
        assertThat(RuntimeInsightsAgentView.list(disabled, "", 8).unavailableReason())
                .isEqualTo("The journal is disabled.");
        RuntimeInsightAgentDetailDto off = RuntimeInsightsAgentView.detail(
                new RuntimeObservationDetailDto(false, "The journal is disabled.", null, List.of(), List.of(), 0));
        assertThat(off.available())
                .as("Runtime Insights being unavailable is not an unknown id")
                .isFalse();
        assertThat(off.unavailableReason()).isEqualTo("The journal is disabled.");
        assertThat(off.next())
                .singleElement()
                .satisfies(step -> assertThat(step.command()).isEqualTo("bootui insights list"));
        String evicted = "No observation x in this run's retained events: it may have been evicted or cleared.";
        assertThatThrownBy(() -> RuntimeInsightsAgentView.detail(
                        new RuntimeObservationDetailDto(false, evicted, null, List.of(), List.of(), 0)))
                .as("an unknown id is a tool error that names the call that lists the current ones")
                .isInstanceOfSatisfying(McpToolClientException.class, refusal -> {
                    assertThat(refusal.status()).isEqualTo(404);
                    assertThat(refusal.getMessage()).startsWith(evicted).contains("get_runtime_insights");
                });
        assertThat(RuntimeInsightsAgentView.list(disabled, "", 8).next())
                .extracting(step -> step.command())
                .containsExactly("bootui config --query bootui.runtime-journal");

        RuntimeInsightAgentDetailDto known = RuntimeInsightsAgentView.detail(new RuntimeObservationDetailDto(
                true,
                null,
                observation(1, RepeatedSelects.KIND, "GET /api/orders/1", "sentence"),
                List.of("Request"),
                List.of(new RuntimeObservationRowDto(List.of("r-1"))),
                4));
        assertThat(known.observation().id()).isEqualTo("repeated-selects:1");
        assertThat(known.whatToCheck()).containsExactly("Check the call site.", "Then the join.");
        assertThat(known.truncated()).isEqualTo(4);
    }

    @Test
    void aComparisonKeepsComparabilityAndEightBehaviorRowsAndLeavesOutLatency() {
        List<RuntimeRunChangeDto> behavior = IntStream.range(0, 11)
                .mapToObj(i -> new RuntimeRunChangeDto("k", "GET /a", null, "INCREASED", 1.0, 2.0, 5, 5, "s" + i))
                .toList();
        RuntimeRunComparisonAgentDto compact = RuntimeInsightsAgentView.comparison(new RuntimeRunComparisonDto(
                "NOT_COMPARABLE",
                "The data source changed.",
                new RuntimeRunRefDto("run-5", 5, 3, null, 12, "CURRENT"),
                new RuntimeRunRefDto("run-4", 4, 1, 2L, 10, "KEPT"),
                List.of(new RuntimeRunRefDto("run-4", 4, 1, 2L, 10, "KEPT")),
                List.of("jdbc:h2 then jdbc:postgresql"),
                behavior,
                List.of(),
                null,
                List.of(behavior.get(0)),
                List.of()));

        assertThat(compact.status()).isEqualTo("NOT_COMPARABLE");
        assertThat(compact.notComparableReasons()).containsExactly("jdbc:h2 then jdbc:postgresql");
        assertThat(compact.previousRunId()).isEqualTo("run-4");
        assertThat(compact.currentRunId()).isEqualTo("run-5");
        assertThat(compact.runs()).extracting(run -> run.runId()).containsExactly("run-4");
        assertThat(compact.behavior()).hasSize(8);
        assertThat(compact.behaviorOmitted()).isEqualTo(3);
        assertThat(compact.limitations()).anyMatch(limitation -> limitation.contains("Latency rows are left out"));
        assertThat(RuntimeInsightsAgentView.runId(" previous ")).isNull();
        assertThat(RuntimeInsightsAgentView.runId("run-4")).isEqualTo("run-4");
    }

    @Test
    void aListNamesTheEvidenceAndOneRequestOfItsLeadObservation() {
        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(report(), null, null);

        assertThat(list.next())
                .extracting(step -> step.command())
                .containsExactly(
                        "bootui insights show repeated-selects:0",
                        "bootui request-profile r-0",
                        "bootui insights list --query repeated-selects");
        assertThat(list.next().get(0).why()).contains("call sites");
        assertThat(list.next().get(1).arguments()).containsExactly(java.util.Map.entry("id", "r-0"));
    }

    @Test
    void theWaysToAskForMoreKeepTheirPlaceBesideABusyLeadObservation() {
        List<RuntimeObservationDto> observations = new ArrayList<>();
        observations.add(observation(0, ExceptionHotspots.KIND, "GET /api/boom", "recorded `X`"));
        for (int i = 1; i < 6; i++) {
            observations.add(observation(i, RepeatedSelects.KIND, "GET /api/orders/" + i, "repeated a SELECT"));
        }
        RuntimeInsightsReportDto report = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", 1L, 2L, 10, 3, 0, 0),
                List.of(),
                List.of(),
                observations,
                List.of(),
                List.of(),
                0);

        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(report, null, 3);
        assertThat(list.next())
                .extracting(step -> step.command())
                .containsExactly(
                        "bootui exceptions list",
                        "bootui insights show exception-hotspots:0",
                        "bootui insights list --query repeated-selects");

        RuntimeInsightsAgentReportDto filtered = RuntimeInsightsAgentView.list(report, "/api/orders", 2);
        assertThat(filtered.next())
                .as("a filtered list keeps its filter and asks for more rows rather than another query")
                .extracting(step -> step.command())
                .contains("bootui insights list --query /api/orders --limit 50");
    }

    @Test
    void anAnonymousAccessObservationNamesTheSecurityRulesOnlyWhereTheStackHasThem() {
        RuntimeObservationDetailDto anonymous = new RuntimeObservationDetailDto(
                true,
                null,
                observation(9, AnonymousDataReach.KIND, "GET /api/payroll/report", "an anonymous read"),
                List.of(),
                List.of(),
                0);

        assertThat(RuntimeInsightsAgentView.detail(anonymous, tool -> true).next())
                .extracting(step -> step.command())
                .containsExactly(
                        "bootui security config",
                        "bootui mappings --query /api/payroll/report",
                        "bootui request-profile r-9");
        assertThat(RuntimeInsightsAgentView.detail(anonymous, tool -> !tool.equals("get_spring_security"))
                        .next())
                .as("Quarkus has no get_spring_security, so it falls back to get_pentest_surface")
                .extracting(step -> step.command())
                .containsExactly(
                        "bootui mappings --query /api/payroll/report",
                        "bootui request-profile r-9",
                        "bootui pentest surface --query /api/payroll/report");
        assertThat(RuntimeInsightsAgentView.detail(
                                anonymous,
                                tool -> !tool.equals("get_spring_security") && !tool.equals("get_pentest_surface"))
                        .next())
                .extracting(step -> step.tool())
                .containsExactly("get_mappings", "get_request_profile");
    }

    @Test
    void anUnknownRunIdIsAToolErrorNamingThePreviousRunAndTheRunsStillKept() {
        String reason = RunComparisonService.unknownRunReason("run-1");
        RuntimeRunComparisonDto missing = new RuntimeRunComparisonDto(
                "NO_PREVIOUS_RUN",
                reason,
                new RuntimeRunRefDto("run-5", 5, 3, null, 12, "CURRENT"),
                null,
                List.of(
                        new RuntimeRunRefDto("run-4", 4, 1, 2L, 10, "KEPT"),
                        new RuntimeRunRefDto("run-3", 3, 0, 1L, 9, "KEPT")),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of());
        assertThatThrownBy(() -> RuntimeInsightsAgentView.comparison(missing, " run-1 ", null))
                .isInstanceOfSatisfying(McpToolClientException.class, refusal -> {
                    assertThat(refusal.status()).isEqualTo(404);
                    assertThat(refusal.getMessage())
                            .isEqualTo(reason + " Use the id previous for the newest kept run, or one of the kept"
                                    + " runs: run-4, run-3.");
                });
        assertThat(RuntimeInsightsAgentView.comparison(missing, "previous", null)
                        .status())
                .as("the default comparison is never an unknown id")
                .isEqualTo("NO_PREVIOUS_RUN");
    }

    @Test
    void aRunIdTheHistoryCannotAnswerStaysAComparisonThatNamesThePreviousRun() {
        RuntimeRunComparisonAgentDto unknown = RuntimeInsightsAgentView.comparison(
                new RuntimeRunComparisonDto(
                        "NO_PREVIOUS_RUN",
                        "No kept run has the id run-1.",
                        new RuntimeRunRefDto("run-5", 5, 3, null, 12, "CURRENT"),
                        null,
                        List.of(
                                new RuntimeRunRefDto("run-4", 4, 1, 2L, 10, "KEPT"),
                                new RuntimeRunRefDto("run-3", 3, 0, 1L, 9, "KEPT")),
                        List.of(),
                        List.of(),
                        List.of(),
                        null,
                        List.of(),
                        List.of()),
                "run-1",
                null);

        assertThat(unknown.next())
                .extracting(step -> step.command())
                .as("previous already selects run-4, the newest kept run")
                .containsExactly("bootui insights compare previous", "bootui insights compare run-3");
    }

    @Test
    void anAmbiguousOrUnknownImpactNamesTheCallsThatResolveIt() {
        io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto ambiguous =
                new io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto(
                        ChangeImpactService.AMBIGUOUS,
                        "`orders` names 2 nodes: name one of them.",
                        "orders",
                        null,
                        List.of("TABLE orders", "BEAN orders"),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of());
        assertThat(RuntimeInsightsAgentView.impact(ambiguous, null).next())
                .extracting(step -> step.command())
                .containsExactly("bootui insights impact 'TABLE orders'", "bootui insights impact 'BEAN orders'");

        io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto notFound =
                new io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto(
                        ChangeImpactService.NOT_FOUND,
                        "No route, bean, repository, table, cache, host, or method named `com.example.Orders#total`.",
                        "com.example.Orders#total",
                        null,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of());
        assertThat(RuntimeInsightsAgentView.impact(notFound, null).next())
                .extracting(step -> step.command())
                .containsExactly("bootui beans --query Orders", "bootui code inventory --query Orders");
    }

    @Test
    void aRouteQueryListsThatRoutesRowsFirstAndFollowsOneOfThemUp() {
        List<RuntimeObservationDto> observations = List.of(
                observation(1, RepeatedSelects.KIND, "GET /api/orders/{id}", "repeated a SELECT"),
                observation(2, RouteTimeBreakdown.KIND, "GET /api/orders/joined", "warm median 120 ms"),
                observation(3, RepeatedSelects.KIND, "GET /api/orders", "repeated a SELECT 20 times"),
                observation(4, ExceptionHotspots.KIND, "POST /api/orders", "recorded `X`"));
        RuntimeInsightsReportDto report = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", 1L, 2L, 100, 12, 0, 0),
                List.of(),
                List.of(),
                observations,
                List.of(),
                List.of(),
                0);

        RuntimeInsightsAgentReportDto list = RuntimeInsightsAgentView.list(report, "get /api/orders", 20);

        assertThat(list.observations())
                .extracting(observation -> observation.subject())
                .as("the route asked for exactly comes first; the rows that only contain it follow in report order")
                .containsExactly("GET /api/orders", "GET /api/orders/{id}", "GET /api/orders/joined");
        assertThat(list.next())
                .filteredOn(step -> "get_runtime_insight".equals(step.tool()))
                .singleElement()
                .satisfies(step -> assertThat(step.arguments()).containsEntry("id", RepeatedSelects.KIND + ":3"));
        assertThat(list.next())
                .filteredOn(step -> "get_request_profile".equals(step.tool()))
                .singleElement()
                .satisfies(step -> assertThat(step.arguments()).containsEntry("id", "r-3"));

        List<RuntimeObservationDto> insufficient = new ArrayList<>(observations);
        RuntimeObservationDto exact = observations.get(2);
        insufficient.set(
                2,
                new RuntimeObservationDto(
                        exact.id(),
                        exact.kind(),
                        exact.subject(),
                        "INSUFFICIENT",
                        exact.sentence(),
                        exact.eligible(),
                        exact.affected(),
                        exact.minimumTier(),
                        exact.whatToCheck(),
                        exact.exemplarRequestIds(),
                        exact.evidenceRows(),
                        exact.limitations(),
                        exact.listed(),
                        exact.unlistedReason()));
        RuntimeInsightsReportDto thin = new RuntimeInsightsReportDto(
                true, null, report.window(), List.of(), List.of(), insufficient, List.of(), List.of(), 0);
        RuntimeInsightsAgentReportDto thinList = RuntimeInsightsAgentView.list(thin, "GET /api/orders", 1);
        assertThat(thinList.insufficient()).isEqualTo(1);
        assertThat(thinList.partial()).isZero();
        assertThat(thinList.omitted()).isEqualTo(2);
        assertThat(thinList.next())
                .filteredOn(step -> "get_runtime_insight".equals(step.tool()))
                .singleElement()
                .as("the asked route's row is followed up even with too little evidence, never another route's")
                .satisfies(step -> assertThat(step.arguments()).containsEntry("id", RepeatedSelects.KIND + ":3"));

        List<RuntimeObservationDto> partial = new ArrayList<>(insufficient);
        partial.set(
                2,
                new RuntimeObservationDto(
                        exact.id(),
                        exact.kind(),
                        exact.subject(),
                        "PARTIAL",
                        exact.sentence(),
                        exact.eligible(),
                        exact.affected(),
                        exact.minimumTier(),
                        exact.whatToCheck(),
                        exact.exemplarRequestIds(),
                        exact.evidenceRows(),
                        exact.limitations(),
                        exact.listed(),
                        exact.unlistedReason()));
        RuntimeInsightsAgentReportDto partialList = RuntimeInsightsAgentView.list(
                new RuntimeInsightsReportDto(
                        true, null, report.window(), List.of(), List.of(), partial, List.of(), List.of(), 0),
                null,
                1);
        assertThat(partialList.partial()).isEqualTo(1);
        assertThat(partialList.insufficient()).isZero();

        assertThat(RuntimeInsightsAgentView.list(report, "GET /api/orders", 1).observations())
                .extracting(observation -> observation.subject())
                .as("a limit keeps the exact route's row")
                .containsExactly("GET /api/orders");
    }

    @Test
    void aMethodWhoseParametersMatchNoOverloadNamesTheOverloadsAndABareNameItsInventoryRows() {
        io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto overloads =
                new io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto(
                        ChangeImpactService.NOT_FOUND,
                        "No overload of `total` of `Orders` matches `(J)J`.",
                        "Orders#total(J)J",
                        null,
                        List.of("METHOD com.example.Orders#total(J)V"),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of());
        assertThat(RuntimeInsightsAgentView.impact(overloads, null).next())
                .extracting(step -> step.command())
                .containsExactly("bootui insights impact 'METHOD com.example.Orders#total(J)V'");

        io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto bare =
                new io.github.jdubois.bootui.core.dto.RuntimeChangeImpactDto(
                        ChangeImpactService.NOT_FOUND,
                        "No route, bean, repository, table, cache, host, or method named `total`.",
                        "total",
                        null,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of(),
                        0,
                        List.of());
        assertThat(RuntimeInsightsAgentView.impact(bare, null).next())
                .extracting(step -> step.command())
                .containsExactly("bootui beans --query total", "bootui code inventory --query total");
    }

    @Test
    void exercisedOwnerCountsAreCarriedOnlyWhenQueryingAllObservations() {
        java.util.Map<String, Long> owners = java.util.Map.of(
                RuntimeInsightsService.ownerDigest("GET /api/orders"), 4L,
                RuntimeInsightsService.anonymousOwnerDigest("GET /api/payroll"), 1L);
        RuntimeInsightsReportDto report = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", 1L, 2L, 10, 4, 0, 0, 0, false),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                0,
                owners);

        assertThat(RuntimeInsightsAgentView.list(report, null, null).exercisedOwnerCounts())
                .isEmpty();
        assertThat(RuntimeInsightsAgentView.list(report, "latency", null).exercisedOwnerCounts())
                .isEmpty();
        assertThat(RuntimeInsightsAgentView.list(report, "all", 50).exercisedOwnerCounts())
                .isEqualTo(owners);
    }

    private static RuntimeInsightsReportDto report() {
        List<RuntimeObservationDto> observations = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            observations.add(observation(i, RepeatedSelects.KIND, "GET /api/orders/" + i, "repeated a SELECT"));
        }
        observations.add(observation(8, RouteTimeBreakdown.KIND, "GET /api/slow", "warm median 120 ms"));
        observations.add(observation(9, AnonymousDataReach.KIND, "POST /api/debug", "an anonymous write"));
        observations.add(observation(
                10, ExceptionHotspots.KIND, "GET /api/boom", "recorded `X`, not observed in the previous run"));
        List<String> notExercised =
                IntStream.range(0, 10).mapToObj(i -> "GET /api/unused/" + i).toList();
        return new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", 1L, 2L, 100, 12, 0, 0),
                List.of(),
                List.of(
                        new RuntimeInsightCheckDto(RepeatedSelects.KIND, "Repeated SELECTs", "EVALUATED", 9, 8, null),
                        new RuntimeInsightCheckDto(
                                EventLoopBlocking.KIND,
                                "Blocking on event loops",
                                "NOT_APPLICABLE",
                                0,
                                0,
                                "Spring MVC serves requests on worker threads.")),
                observations,
                List.of(),
                notExercised,
                5);
    }

    private static RuntimeInsightsReportDto idleReport(List<RuntimeObservationDto> observations, long evicted) {
        return new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto("run-1", null, null, 40, 0, evicted, 0),
                List.of(),
                List.of(),
                observations,
                List.of(),
                List.of(),
                0);
    }

    private static RuntimeObservationDto observation(int i, String kind, String subject, String sentence) {
        return observation(i, kind, subject, sentence, List.of());
    }

    private static RuntimeObservationDto observation(
            int i, String kind, String subject, String sentence, List<String> limitations) {
        return new RuntimeObservationDto(
                kind + ":" + i,
                kind,
                subject,
                "OBSERVED",
                sentence,
                10,
                3,
                "REQUEST_ID",
                List.of("Check the call site.", "Then the join."),
                List.of("r-" + i, "r-x"),
                1,
                limitations,
                true,
                null);
    }

    private static RuntimeObservationDto unlisted(RuntimeObservationDto observation, String reason) {
        return new RuntimeObservationDto(
                observation.id(),
                observation.kind(),
                observation.subject(),
                observation.status(),
                observation.sentence(),
                observation.eligible(),
                observation.affected(),
                observation.minimumTier(),
                observation.whatToCheck(),
                observation.exemplarRequestIds(),
                observation.evidenceRows(),
                observation.limitations(),
                false,
                reason);
    }
}
