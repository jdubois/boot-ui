package io.github.jdubois.bootui.engine.security;

import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.core.dto.SecurityScanStatusDto;
import io.github.jdubois.bootui.core.dto.SecuritySeverityCountDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorFindingIdentity;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolation;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import io.github.jdubois.bootui.engine.support.SeverityOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class TlsGroupRule {
    public static final String ID = "SEC-TLS-001";
    public static final String NAME = "No recognized hybrid ML-KEM group in the default JSSE named groups";
    public static final String SEVERITY = "INFO";

    private TlsGroupRule() {}

    public static SecurityReport append(
            SecurityReport report, TlsGroupObservation observation, AdvisorViolationCollector collector) {
        if (observation == null || observation == TlsGroupObservation.UNKNOWN) {
            return report;
        }
        var old = report.scan();
        String message = old.message();
        String status = old.status();
        int evaluated = report.rulesEvaluated();
        int count = report.violationsFound();
        List<SecurityRuleResultDto> results = report.results();
        List<SecuritySeverityCountDto> severities = report.severityCounts();
        if (!observation.assessed()) {
            message += " Could not read the default JSSE named groups; hybrid TLS key exchange was not assessed.";
        } else {
            evaluated++;
            collector.markConcluded(ID, AdvisorViolationCollector.ALL_SCOPES);
            if (observation.missingHybrid()) {
                results = new ArrayList<>(results);
                results.add(finding(observation == TlsGroupObservation.ABSENT_WITH_PROPERTY, collector));
                results.sort(Comparator.comparingInt((SecurityRuleResultDto r) -> SeverityOrder.rank(r.severity()))
                        .thenComparing(Comparator.comparingInt(SecurityRuleResultDto::violationCount)
                                .reversed())
                        .thenComparing(SecurityRuleResultDto::id));
                count++;
                severities = SeverityOrder.occurrenceCounts(
                                results,
                                r -> !r.dismissed(),
                                SecurityRuleResultDto::severity,
                                SecurityRuleResultDto::violationCount)
                        .entrySet()
                        .stream()
                        .map(e -> new SecuritySeverityCountDto(e.getKey(), e.getValue()))
                        .toList();
                if ("DISABLED".equals(status)) {
                    status = "PARTIAL";
                }
            }
        }
        var scan = new SecurityScanStatusDto(
                old.analyzer(), status, message, old.scannedAt(), evaluated, old.filterChainsAnalyzed(), count);
        return new SecurityReport(
                report.localOnly(),
                report.disclaimer(),
                report.filterChains(),
                report.filterChainsAnalyzed(),
                evaluated,
                count,
                severities,
                scan,
                results,
                report.analysisErrors(),
                report.evidence(),
                report.violationDetails());
    }

    private static SecurityRuleResultDto finding(boolean propertySet, AdvisorViolationCollector collector) {
        String detail = "The default JSSE list contains no recognized hybrid ML-KEM group for TLS 1.3."
                + (propertySet ? " The jdk.tls.namedGroups system property is set." : "");
        var violation = AdvisorViolation.of(detail, AdvisorFindingIdentity.of("v1", "scope=app", "jsse=default"));
        collector.record(ID, 1, List.of(violation), value -> value, 1);
        return new SecurityRuleResultDto(
                ID,
                NAME,
                "Transport",
                SEVERITY,
                "Hybrid key exchange helps protect recorded traffic against future quantum attacks. The default JSSE "
                        + "group list does not show enabled protocols or negotiated groups. Per-connection settings, "
                        + "native TLS engines and TLS termination at a proxy or load balancer can differ.",
                "VIOLATION",
                1,
                List.of(detail),
                "Check whether your JDK or TLS provider offers hybrid key exchange for TLS 1.3."
                        + (propertySet ? " Review jdk.tls.namedGroups for unnecessary restrictions." : ""),
                "https://openjdk.org/jeps/527");
    }
}
