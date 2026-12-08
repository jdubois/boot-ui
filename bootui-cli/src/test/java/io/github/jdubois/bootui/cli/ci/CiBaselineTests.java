package io.github.jdubois.bootui.cli.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.client.JsonWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CiBaselineTests {

    @Test
    void runtimeFindingIsFixedOnlyWhenOwnerWasExercisedInCompleteWindowAndCheckEvaluated(@TempDir Path dir)
            throws IOException {
        CiBaseline.Entry nPlusOneOrders =
                CiBaseline.runtimeInsightFinding("repeated-selects:orders", "repeated-selects", "GET /api/orders");
        CiBaseline.Entry anonPayroll = CiBaseline.runtimeInsightFinding(
                "anonymous-data-reach:payroll", "anonymous-data-reach", "GET /api/payroll");
        CiBaseline.Entry slowRoute = CiBaseline.runtimeInsightFinding(
                "route-time-breakdown:GET /api/slow", "route-time-breakdown", "GET /api/slow");

        Path baselineFile = dir.resolve("baseline.json");
        CiBaseline initial = CiBaseline.of(List.of(nPlusOneOrders, anonPayroll, slowRoute));
        CiBaseline.write(baselineFile, initial);
        assertThat(Files.readString(baselineFile))
                .as("raw route strings are never persisted in baseline.json")
                .doesNotContain("/api/orders")
                .doesNotContain("/api/payroll");

        CiBaseline loaded = CiBaseline.read(baselineFile);
        assertThat(loaded.sha256()).isEqualTo(initial.sha256());

        // Case 1: GET /api/orders was exercised (3 requests) with complete window & evaluated check -> FIXED.
        // GET /api/payroll was NOT exercised (0 requests) -> INCONCLUSIVE (OWNER_NOT_EXERCISED).
        // GET /api/slow ran only 2 times (< 6 needed for warm breakdown) -> INCONCLUSIVE (INSUFFICIENT_EVIDENCE).
        CiBaseline.RunEvidence evidence = new CiBaseline.RunEvidence(
                List.of(),
                Set.of("architecture"),
                true,
                Set.of("repeated-selects", "anonymous-data-reach", "route-time-breakdown"),
                Set.of(),
                Set.of(),
                Map.of(
                        CiBaseline.ownerDigest("GET /api/orders"), 3L,
                        CiBaseline.ownerDigest("GET /api/slow"), 2L),
                false,
                0,
                false,
                Set.of());

        CiBaseline.Comparison comparison = CiBaseline.compare(loaded, evidence);
        assertThat(comparison.fixedCount()).isEqualTo(1);
        assertThat(comparison.inconclusiveCount()).isEqualTo(2);
        assertThat(comparison.newCount()).isZero();
        assertThat(comparison.presentCount()).isZero();

        Map<String, CiBaseline.Outcome> byRule = Map.of(
                comparison.outcomes().get(0).entry().ruleId(),
                        comparison.outcomes().get(0),
                comparison.outcomes().get(1).entry().ruleId(),
                        comparison.outcomes().get(1),
                comparison.outcomes().get(2).entry().ruleId(),
                        comparison.outcomes().get(2));
        assertThat(byRule.get("repeated-selects").state()).isEqualTo(CiBaseline.FIXED);
        assertThat(byRule.get("anonymous-data-reach").state()).isEqualTo(CiBaseline.INCONCLUSIVE);
        assertThat(byRule.get("anonymous-data-reach").reason()).isEqualTo("OWNER_NOT_EXERCISED");
        assertThat(byRule.get("route-time-breakdown").state()).isEqualTo(CiBaseline.INCONCLUSIVE);
        assertThat(byRule.get("route-time-breakdown").reason()).isEqualTo("INSUFFICIENT_EVIDENCE");

        // Only FIXED leaves the updated baseline; INCONCLUSIVE entries stay tracked!
        assertThat(comparison.updatedBaseline().entries())
                .extracting(CiBaseline.Entry::ruleId)
                .containsExactlyInAnyOrder("anonymous-data-reach", "route-time-breakdown");

        // Authenticated-only traffic on GET /api/payroll leaves anonymous-data-reach INCONCLUSIVE;
        // an anonymous request (anonymousOwnerDigest) marks it FIXED!
        CiBaseline.RunEvidence authOnlyOnPayroll = new CiBaseline.RunEvidence(
                List.of(),
                Set.of("architecture"),
                true,
                Set.of("anonymous-data-reach"),
                Set.of(),
                Set.of(),
                Map.of(CiBaseline.ownerDigest("GET /api/payroll"), 5L),
                false,
                0,
                false,
                Set.of());
        assertThat(CiBaseline.compare(CiBaseline.of(List.of(anonPayroll)), authOnlyOnPayroll)
                        .inconclusiveCount())
                .isEqualTo(1);

        CiBaseline.RunEvidence anonExercisedOnPayroll = new CiBaseline.RunEvidence(
                List.of(),
                Set.of("architecture"),
                true,
                Set.of("anonymous-data-reach"),
                Set.of(),
                Set.of(),
                Map.of(
                        CiBaseline.ownerDigest("GET /api/payroll"), 1L,
                        CiBaseline.anonymousOwnerDigest("GET /api/payroll"), 1L),
                false,
                0,
                false,
                Set.of());
        assertThat(CiBaseline.compare(CiBaseline.of(List.of(anonPayroll)), anonExercisedOnPayroll)
                        .fixedCount())
                .isEqualTo(1);
    }

    @Test
    void incompleteWindowOrInsufficientObservationOrSkippedAdvisorNeverMarksFixed() {
        CiBaseline.Entry hibernateFinding = CiBaseline.advisorFinding(
                "hibernate", "HIB-ID-006", CiPolicy.Severity.HIGH, "v1:unit=app|entity=Order|member=id");
        CiBaseline.Entry archFinding =
                CiBaseline.advisorFinding("architecture", "ARCH-PKG-001", CiPolicy.Severity.HIGH, null);
        CiBaseline.Entry sinkRouteFinding =
                CiBaseline.securitySinkFinding("SQL text", "route", "GET /api/search", "com.acme.SearchRepo#find", "q");
        CiBaseline.Entry nPlusOne =
                CiBaseline.runtimeInsightFinding("repeated-selects:orders", "repeated-selects", "GET /api/orders");

        CiBaseline baseline = CiBaseline.of(List.of(hibernateFinding, archFinding, sinkRouteFinding, nPlusOne));

        // Architecture assessed whole app (FIXED); Hibernate was SKIPPED (INCONCLUSIVE);
        // repeated-selects emitted INSUFFICIENT row (INCONCLUSIVE);
        // security-sinks route only received 1 request (< 2 needed for 2-value confirmation -> INCONCLUSIVE),
        // plus a brand-new security finding (NEW).
        CiBaseline.Entry newSecFinding =
                CiBaseline.advisorFinding("security", "SEC-AI-001", CiPolicy.Severity.CRITICAL, null);

        CiBaseline.RunEvidence partialRun = new CiBaseline.RunEvidence(
                List.of(newSecFinding),
                Set.of("architecture", "security"),
                true,
                Set.of("repeated-selects"),
                Set.of(),
                Set.of(CiBaseline.runtimeInsightFingerprint("repeated-selects:orders")),
                Map.of(
                        CiBaseline.ownerDigest("GET /api/orders"), 1L,
                        CiBaseline.ownerDigest("GET /api/search"), 1L),
                true,
                1,
                true,
                Set.of("com.acme.SearchRepo#find"));

        CiBaseline.Comparison comparison = CiBaseline.compare(baseline, partialRun);
        assertThat(comparison.newCount()).isEqualTo(1);
        assertThat(comparison.fixedCount()).isEqualTo(1);
        assertThat(comparison.inconclusiveCount()).isEqualTo(3);

        // Now exercise GET /api/search >= 2 times with executed method & complete sink capture -> FIXED;
        // unless Code Inventory proves the method did NOT execute -> INCONCLUSIVE!
        CiBaseline.RunEvidence methodNotExecuted = new CiBaseline.RunEvidence(
                List.of(),
                Set.of("architecture", "hibernate"),
                false,
                Set.of(),
                Set.of(),
                Set.of(),
                Map.of(CiBaseline.ownerDigest("GET /api/search"), 3L),
                true,
                3,
                true,
                Set.of());
        CiBaseline.Comparison unexecutedCode =
                CiBaseline.compare(CiBaseline.of(List.of(sinkRouteFinding)), methodNotExecuted);
        assertThat(unexecutedCode.inconclusiveCount()).isEqualTo(1);
        assertThat(unexecutedCode.outcomes().get(0).reason()).isEqualTo("OWNER_NOT_EXERCISED");

        CiBaseline.RunEvidence methodAndRouteExercised = new CiBaseline.RunEvidence(
                List.of(),
                Set.of(),
                false,
                Set.of(),
                Set.of(),
                Set.of(),
                Map.of(CiBaseline.ownerDigest("GET /api/search"), 2L),
                true,
                2,
                true,
                Set.of("com.acme.SearchRepo#find"));
        assertThat(CiBaseline.compare(CiBaseline.of(List.of(sinkRouteFinding)), methodAndRouteExercised)
                        .fixedCount())
                .isEqualTo(1);

        // A Database Advisor rule reported as skipped in diagnostics stays INCONCLUSIVE (RULE_NOT_EVALUATED).
        CiBaseline.Entry skippedDbRule =
                CiBaseline.advisorFinding("database-advisor", "DB-MYSQL-001", CiPolicy.Severity.MEDIUM, null);
        CiBaseline.RunEvidence dbWithSkippedRule = new CiBaseline.RunEvidence(
                List.of(),
                Set.of("database-advisor"),
                Set.of("database-advisor:DB-MYSQL-001"),
                false,
                Set.of(),
                Set.of(),
                Set.of(),
                Map.of(),
                false,
                0,
                false,
                Set.of());
        CiBaseline.Comparison dbComparison =
                CiBaseline.compare(CiBaseline.of(List.of(skippedDbRule)), dbWithSkippedRule);
        assertThat(dbComparison.inconclusiveCount()).isEqualTo(1);
        assertThat(dbComparison.outcomes().get(0).reason()).isEqualTo("RULE_NOT_EVALUATED");
    }

    @Test
    void bundleEvaluatorAndSarifEnforceExactBaselineDigestAndReportInconclusiveNotes(@TempDir Path dir)
            throws IOException {
        Path policyPath = dir.resolve("policy.json");
        Files.writeString(policyPath, """
                {
                  "schemaVersion": 1,
                  "advisors": {
                    "architecture": {"required": true, "failOn": "high"}
                  }
                }
                """);
        CiPolicy policy = CiPolicy.read(policyPath);

        CiBaseline.Entry existingArch =
                CiBaseline.advisorFinding("architecture", "ARCH-PKG-001", CiPolicy.Severity.HIGH, null);
        CiBaseline.Entry unexercisedInsight =
                CiBaseline.runtimeInsightFinding("repeated-selects:orders", "repeated-selects", "GET /api/orders");
        CiBaseline baseline = CiBaseline.of(List.of(existingArch, unexercisedInsight));
        Path baselinePath = dir.resolve("baseline.json");
        CiBaseline.write(baselinePath, baseline);

        CiBaseline.Comparison comparison = CiBaseline.compare(
                baseline,
                new CiBaseline.RunEvidence(
                        List.of(existingArch),
                        Set.of("architecture"),
                        false,
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Map.of(),
                        false,
                        0,
                        false,
                        Set.of()));
        assertThat(comparison.hasNewViolation(policy)).isFalse();
        assertThat(comparison.presentCount()).isEqualTo(1);
        assertThat(comparison.inconclusiveCount()).isEqualTo(1);

        JsonValue bundle = JsonValue.object(Map.ofEntries(
                Map.entry("schemaVersion", JsonValue.of(2)),
                Map.entry("assessmentId", JsonValue.of("run-1")),
                Map.entry("status", JsonValue.of("PASS")),
                Map.entry("frameworkName", JsonValue.of("Spring Boot")),
                Map.entry("bootUiVersion", JsonValue.of("2.7.0")),
                Map.entry("instanceId", JsonValue.of("0123abcd")),
                Map.entry("runId", JsonValue.of("0123456789abcdef0123456789abcdef")),
                Map.entry("policySha256", JsonValue.of(policy.sha256())),
                Map.entry(
                        "advisors",
                        JsonValue.array(List.of(JsonValue.object(Map.ofEntries(
                                Map.entry("name", JsonValue.of("architecture")),
                                Map.entry("required", JsonValue.of(true)),
                                Map.entry("status", JsonValue.of("ASSESSED")),
                                Map.entry("reason", JsonValue.NULL),
                                Map.entry("findingCount", JsonValue.of(1)),
                                Map.entry("rulesSkipped", JsonValue.of(0)),
                                Map.entry("rulesEvaluated", JsonValue.of(10)),
                                Map.entry("subjectsAnalyzed", JsonValue.of(5)),
                                Map.entry("usable", JsonValue.of(true)),
                                Map.entry("coverageComplete", JsonValue.of(true)),
                                Map.entry("limitations", JsonValue.array(List.of())),
                                Map.entry(
                                        "findings",
                                        JsonValue.array(List.of(JsonValue.object(Map.of(
                                                "ruleId", JsonValue.of("ARCH-PKG-001"),
                                                "severity", JsonValue.of("HIGH"),
                                                "count", JsonValue.of(1))))))))))),
                Map.entry("errors", JsonValue.array(List.of())),
                Map.entry("baseline", comparison.toJson())));

        Path bundlePath = dir.resolve("bundle.json");
        Files.writeString(bundlePath, JsonWriter.pretty(bundle) + "\n");

        // Without --baseline, a baselined bundle is refused fail-closed!
        assertThat(CiBundleEvaluator.evaluate(bundlePath, "run-1", policyPath).exitCode())
                .isEqualTo(1);
        // With the matching --baseline, existing HIGH finding passes (0 new violations)!
        assertThat(CiBundleEvaluator.evaluate(bundlePath, "run-1", policyPath, baselinePath)
                        .exitCode())
                .isZero();

        JsonValue sarif = CiSarif.from(bundle, policy);
        assertThat(sarif.get("runs")
                        .get(0)
                        .get("properties")
                        .get("baseline")
                        .get("inconclusive")
                        .asLong(-1))
                .isEqualTo(1);
        assertThat(sarif.get("runs")
                        .get(0)
                        .get("invocations")
                        .get(0)
                        .get("toolExecutionNotifications")
                        .toJson())
                .contains("BOOTUI-BASELINE-INCONCLUSIVE");

        // Corrupt baseline file is rejected strictly.
        Path invalid = dir.resolve("bad-baseline.json");
        Files.writeString(invalid, "{\"schemaVersion\":1,\"entries\":[{\"fingerprint\":\"bad\"}]}");
        assertThatThrownBy(() -> CiBaseline.read(invalid)).isInstanceOf(IllegalArgumentException.class);

        // Tampered bundle claiming an empty baseline comparison while advisors report a finding is rejected!
        CiBaseline emptyBaseline = CiBaseline.of(List.of());
        Path emptyBaselinePath = dir.resolve("empty-baseline.json");
        CiBaseline.write(emptyBaselinePath, emptyBaseline);
        JsonValue forged = JsonValue.object(Map.ofEntries(
                Map.entry("schemaVersion", JsonValue.of(2)),
                Map.entry("assessmentId", JsonValue.of("run-1")),
                Map.entry("status", JsonValue.of("PASS")),
                Map.entry("frameworkName", JsonValue.of("Spring Boot")),
                Map.entry("bootUiVersion", JsonValue.of("2.7.0")),
                Map.entry("instanceId", JsonValue.of("0123abcd")),
                Map.entry("runId", JsonValue.of("0123456789abcdef0123456789abcdef")),
                Map.entry("policySha256", JsonValue.of(policy.sha256())),
                Map.entry("advisors", bundle.get("advisors")),
                Map.entry("errors", JsonValue.array(List.of())),
                Map.entry(
                        "baseline",
                        CiBaseline.compare(
                                        emptyBaseline,
                                        new CiBaseline.RunEvidence(
                                                List.of(),
                                                Set.of("architecture"),
                                                false,
                                                Set.of(),
                                                Set.of(),
                                                Set.of(),
                                                Map.of(),
                                                false,
                                                0,
                                                false,
                                                Set.of()))
                                .toJson())));
        Path forgedPath = dir.resolve("forged.json");
        Files.writeString(forgedPath, JsonWriter.pretty(forged) + "\n");
        assertThat(CiBundleEvaluator.evaluate(forgedPath, "run-1", policyPath, emptyBaselinePath)
                        .exitCode())
                .isEqualTo(1);
    }
}
