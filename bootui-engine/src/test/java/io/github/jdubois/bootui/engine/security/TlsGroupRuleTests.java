package io.github.jdubois.bootui.engine.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.staticsecurity.StaticSecurityAdvisorService;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLParameters;
import org.junit.jupiter.api.Test;

class TlsGroupRuleTests {
    @Test
    void recognizesWholeHybridNamesRegardlessOfOrderAndDoesNotInferSupportFromSubstrings() {
        for (String hybrid : List.of("x25519MLKEM768", "SecP256r1MLKEM768", "SecP384r1MLKEM1024", "MLKEM512X25519")) {
            assertThat(TlsGroupObservation.classify(new String[] {"secp256r1", "vendor-ML-KEM", hybrid}, () -> {
                        throw new AssertionError("A hybrid needs no property lookup");
                    }))
                    .isEqualTo(TlsGroupObservation.HYBRID);
        }
        assertThat(TlsGroupObservation.classify(null, () -> true)).isEqualTo(TlsGroupObservation.UNKNOWN);
        for (String name : new String[] {null, "", " ", "vendor-X25519MLKEM768", "newML-KEM512"}) {
            assertThat(TlsGroupObservation.classify(new String[] {"x25519", name}, () -> false))
                    .isEqualTo(TlsGroupObservation.UNKNOWN);
        }
        assertThat(TlsGroupObservation.classify(new String[0], () -> true))
                .isEqualTo(TlsGroupObservation.ABSENT_WITH_PROPERTY);
        assertThat(TlsGroupObservation.classify(new String[] {"MLKEM768"}, () -> false))
                .isEqualTo(TlsGroupObservation.ABSENT);
        assertThat(TlsGroupObservation.classify(new String[] {"x25519"}, () -> {
                    throw new SecurityException();
                }))
                .isEqualTo(TlsGroupObservation.ABSENT);
    }

    @Test
    void isolatedJsseDefaultsAreReadWithoutPoisoningTheTestJvm() throws Exception {
        boolean supported = Arrays.stream(SSLParameters.class.getMethods())
                .anyMatch(method -> method.getName().equals("getNamedGroups"));
        assertProbe("secp256r1", supported ? TlsGroupObservation.ABSENT_WITH_PROPERTY : TlsGroupObservation.UNKNOWN);
        assertProbe("not-a-real-group", supported ? TlsGroupObservation.FAILED : TlsGroupObservation.UNKNOWN);
    }

    private static void assertProbe(String groups, TlsGroupObservation expected) throws Exception {
        var process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Djdk.tls.namedGroups=" + groups,
                        "-cp",
                        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                        TlsGroupRuleTests.class.getName())
                .redirectErrorStream(true)
                .start();
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
            String output =
                    new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(process.exitValue()).as(output).isZero();
            assertThat(output).contains(expected + ":" + expected);
        } finally {
            process.destroyForcibly();
        }
    }

    public static void main(String[] args) {
        System.out.println(TlsGroupObservation.inspect() + ":" + TlsGroupObservation.inspect());
    }

    @Test
    void onlyAnExplicitScanCollectsAndRetainsOneDismissibleUnscoredFinding() {
        var scanner = new StaticSecurityAdvisorService(() -> null, Clock.systemUTC());
        var calls = new AtomicInteger();
        scanner.setTlsGroupsSupplier(() -> {
            calls.incrementAndGet();
            return TlsGroupObservation.ABSENT_WITH_PROPERTY;
        });
        assertThat(scanner.report().scan().status()).isEqualTo("NOT_SCANNED");
        assertThat(calls).hasValue(0);
        var report = scanner.scan();
        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.evidence().usable()).isFalse();
        assertThat(report.rulesEvaluated()).isOne();
        assertThat(report.scan().rulesEvaluated()).isOne();
        assertThat(report.violationsFound()).isOne();
        assertThat(report.scan().violationsFound()).isOne();
        assertThat(report.results()).singleElement().satisfies(finding -> {
            assertThat(finding.id()).isEqualTo(TlsGroupRule.ID);
            assertThat(finding.severity()).isEqualTo("INFO");
            assertThat(finding.violationCount()).isOne();
            assertThat(finding.recommendation()).contains("jdk.tls.namedGroups");
            var page = scanner.ruleViolations(
                    finding.id(), report.violationDetails().scanId(), 0, 10);
            assertThat(page.violations()).isEqualTo(finding.sampleViolations());
        });
        var dismissed = scanner.applyDismissals(scanner.report(), Set.of(TlsGroupRule.ID));
        assertThat(dismissed.violationsFound()).isZero();
        assertThat(dismissed.severityCounts()).allMatch(bucket -> bucket.count() == 0);
        assertThat(scanner.report().violationDetails().total()).isOne();
        assertThat(calls).hasValue(1);
    }

    @Test
    void onlyAConclusiveReadCanResolveAFinding() {
        var state = new AdvisorScanState<SecurityReport>(
                        SecurityReport::withViolationDetails, () -> List.of(TlsGroupRule.ID))
                .trackingChanges();
        var base = new StaticSecurityAdvisorService(() -> null, Clock.systemUTC()).scan();
        var first = publish(state, base, TlsGroupObservation.ABSENT);
        assertThat(first.results().get(0).toString()).doesNotContain("jdk.tls.namedGroups");
        var same = publish(state, base, TlsGroupObservation.ABSENT_WITH_PROPERTY);
        assertThat(same.violationDetails().changes().newCount()).isZero();
        for (var outcome : List.of(TlsGroupObservation.UNKNOWN, TlsGroupObservation.FAILED)) {
            var unknown = publish(state, base, outcome);
            assertThat(unknown.violationDetails().changes().resolvedCount()).isZero();
            assertThat(unknown.evidence()).isEqualTo(base.evidence());
            assertThat(unknown.analysisErrors()).isEmpty();
            assertThat(unknown.rulesEvaluated()).isZero();
            if (outcome == TlsGroupObservation.FAILED) {
                assertThat(unknown.scan().message()).contains("Could not read the default JSSE named groups");
            }
        }
        var present = publish(state, base, TlsGroupObservation.HYBRID);
        assertThat(present.rulesEvaluated()).isOne();
        assertThat(present.results()).isEmpty();
        assertThat(present.violationDetails().changes().resolvedCount()).isOne();
    }

    private static SecurityReport publish(
            AdvisorScanState<SecurityReport> state, SecurityReport base, TlsGroupObservation observation) {
        var collector = state.collector();
        return state.publish(TlsGroupRule.append(base, observation, collector), collector);
    }
}
