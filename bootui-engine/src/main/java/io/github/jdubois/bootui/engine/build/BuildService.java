package io.github.jdubois.bootui.engine.build;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.BuildAdvisorReport;
import io.github.jdubois.bootui.core.dto.BuildRuleResultDto;
import io.github.jdubois.bootui.core.dto.MavenBuildReport;
import io.github.jdubois.bootui.engine.action.ActionOperations;
import io.github.jdubois.bootui.engine.action.SingleFlightAction;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.support.SeverityOrder;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

public class BuildService {
    private static final String SCOPE =
            "Local Maven declarations only. No Maven execution, user settings or remote resolution.";
    private final Path directory;
    private final Map<String, String> environment;
    private final SingleFlightAction admission = new SingleFlightAction();
    private final SecretMasker masker = new SecretMasker();
    private final AdvisorScanState<BuildAdvisorReport> state = new AdvisorScanState<>(
            BuildAdvisorReport::withViolationDetails,
            () -> Arrays.stream(MavenDoctorRules.values())
                    .map(MavenDoctorRules::id)
                    .toList());

    public BuildService() {
        this(Path.of(""), System.getenv());
    }

    BuildService(Path directory, Map<String, String> environment) {
        this.directory = directory;
        this.environment = environment;
    }

    public boolean available() {
        return MavenWorkspace.find(directory) != null;
    }

    public void setViolationRetentionLimit(IntSupplier limit) {
        state.setRetentionLimit(limit);
    }

    public MavenBuildReport report() {
        Path root = MavenWorkspace.find(directory);
        try {
            return MavenBuildHistory.read(root == null ? null : MavenWorkspace.historyDirectory(root, environment));
        } catch (IOException | java.nio.file.InvalidPathException unavailable) {
            return new MavenBuildReport(false, "Cannot access this project's build history.", List.of());
        }
    }

    public BuildAdvisorReport lastReport() {
        return state.currentReport(() -> report(
                "NOT_SCANNED",
                "Run build checks to review Maven configuration.",
                null,
                List.of(),
                AdvisorEvidenceDto.unknown()));
    }

    public AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        return state.ruleViolations(ruleId, scanId, offset, limit);
    }

    public BuildAdvisorReport scan() {
        return admission.run(ActionOperations.BUILD_ADVISOR_SCAN, () -> {
            var collector = state.collector();
            try {
                var scan = MavenDoctorScanner.scan(MavenWorkspace.find(directory));
                var rules = scan.rules().stream()
                        .map(result -> {
                            var rule = result.rule();
                            var details = result.details().stream()
                                    .map(value ->
                                            masker.shouldMask(value, value) ? "Redacted Maven declaration" : value)
                                    .toList();
                            int count = "VIOLATION".equals(result.status()) ? details.size() : 0;
                            if (count > 0) collector.record(rule.id(), count, details, value -> value);
                            return new BuildRuleResultDto(
                                    rule.id(),
                                    rule.title,
                                    rule.category,
                                    rule.severity,
                                    rule.description,
                                    result.status(),
                                    count,
                                    details.stream().limit(5).toList(),
                                    rule.recommendation,
                                    rule.url,
                                    false,
                                    result.snippet(),
                                    result.followUpSnippets());
                        })
                        .toList();
                boolean complete = scan.limitations().isEmpty();
                return state.publish(
                        report(
                                complete ? "SCANNED" : "PARTIAL",
                                "Maven projects checked: " + scan.projects(),
                                System.currentTimeMillis(),
                                rules,
                                new AdvisorEvidenceDto(true, complete, scan.limitations())),
                        collector);
            } catch (IOException failure) {
                String message =
                        "Cannot read Maven inputs. Check XML syntax, file sizes, permissions and symbolic links.";
                return state.publish(
                        report(
                                "FAILED",
                                message,
                                System.currentTimeMillis(),
                                List.of(),
                                new AdvisorEvidenceDto(false, false, List.of(message))),
                        collector);
            }
        });
    }

    public BuildAdvisorReport applyDismissals(BuildAdvisorReport report, Set<String> dismissed) {
        if (dismissed.isEmpty()) return report;
        var scan = report.scan();
        return report(
                        scan.status(),
                        scan.message(),
                        scan.scannedAt(),
                        report.rules().stream()
                                .map(r -> r.withDismissed(dismissed.contains(r.id())))
                                .toList(),
                        report.evidence())
                .withViolationDetails(report.violationDetails());
    }

    private static BuildAdvisorReport report(
            String status, String message, Long time, List<BuildRuleResultDto> rules, AdvisorEvidenceDto evidence) {
        int evaluated =
                (int) rules.stream().filter(r -> !"SKIPPED".equals(r.status())).count();
        var results = rules.stream().filter(r -> "VIOLATION".equals(r.status())).toList();
        var counts = SeverityOrder.occurrenceCounts(
                results, r -> !r.dismissed(), BuildRuleResultDto::severity, BuildRuleResultDto::violationCount);
        int violations = counts.values().stream().mapToInt(Integer::intValue).sum();
        return new BuildAdvisorReport(
                true,
                SCOPE,
                evaluated,
                violations,
                counts.entrySet().stream()
                        .map(e -> new BuildAdvisorReport.SeverityCount(e.getKey(), e.getValue()))
                        .toList(),
                new BuildAdvisorReport.Scan("Maven", status, message, time, evaluated, violations),
                results,
                List.of(),
                evidence,
                null,
                rules);
    }
}
