package io.github.jdubois.bootui.engine.staticsecurity;

import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import java.util.ArrayList;
import java.util.List;

/** Shared finding metadata kept outside runtime rule evaluation so it cannot make runtime evidence usable. */
public final class StaticSecurityAnalysisRule {

    private static final String DETAIL =
            "No recognized static security analyzer declaration was found in the inspected local project files.";

    private StaticSecurityAnalysisRule() {}

    public static SecurityRuleResultDto finding(AdvisorViolationCollector collector) {
        if (collector != null) {
            String identity = io.github.jdubois.bootui.engine.advisor.AdvisorFindingIdentity.of(
                    "v1", "scope=app", "rule=" + StaticSecurityAnalysisDetector.RULE_ID);
            collector.record(
                    StaticSecurityAnalysisDetector.RULE_ID,
                    1,
                    List.of(io.github.jdubois.bootui.engine.advisor.AdvisorViolation.of(DETAIL, identity)),
                    value -> value,
                    10);
        }
        return new SecurityRuleResultDto(
                StaticSecurityAnalysisDetector.RULE_ID,
                "No local static security analysis declared",
                "Static analysis",
                "INFO",
                DETAIL + " External Maven parents, Gradle applied scripts or convention plugins, and "
                        + "organization-managed CI configuration are not resolved. BootUI does not run analyzers or "
                        + "verify execution.",
                "VIOLATION",
                1,
                List.of(DETAIL),
                "For Maven, add com.github.spotbugs:spotbugs-maven-plugin with the "
                        + "com.h3xstream.findsecbugs:findsecbugs-plugin detector and run ./mvnw spotbugs:spotbugs. "
                        + "For Gradle, apply com.github.spotbugs, add "
                        + "com.h3xstream.findsecbugs:findsecbugs-plugin to spotbugsPlugins, and run "
                        + "./gradlew spotbugsMain. Alternatively declare Semgrep, SonarQube, or CodeQL in supported "
                        + "local configuration. BootUI does not install or run analyzers.",
                "https://find-sec-bugs.github.io/");
    }

    public static List<SecurityRuleResultDto> evaluate(
            StaticSecurityAnalysisDetector.Inspection inspection, AdvisorViolationCollector collector) {
        if (inspection == null) {
            return List.of();
        }
        if (collector != null) {
            if (inspection.evaluated()) {
                collector.markConcluded(StaticSecurityAnalysisDetector.RULE_ID, AdvisorViolationCollector.ALL_SCOPES);
            }
            if (inspection.spotBugsEvaluated()) {
                collector.markConcluded(SpotBugsAnalyzerVersionRule.RULE_ID, AdvisorViolationCollector.ALL_SCOPES);
            }
        }
        if (inspection.state() == StaticSecurityAnalysisDetector.State.NOT_CONFIGURED) {
            return List.of(finding(collector));
        }
        if (inspection.state() == StaticSecurityAnalysisDetector.State.CONFIGURED
                && inspection.spotBugsCompatibility().isPresent()) {
            return List.of(SpotBugsAnalyzerVersionRule.finding(
                    collector, inspection.spotBugsCompatibility().get()));
        }
        return List.of();
    }

    public static AdvisorEvidenceDto addAssessmentLimitation(AdvisorEvidenceDto evidence) {
        List<String> limitations = new ArrayList<>(evidence.limitations());
        limitations.add("Static analyzer configuration could not be assessed from bounded local files.");
        return new AdvisorEvidenceDto(evidence.usable(), false, limitations);
    }
}
