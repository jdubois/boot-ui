package io.github.jdubois.bootui.engine.build;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.BuildAdvisorReport;
import io.github.jdubois.bootui.core.dto.BuildRuleResultDto;
import io.github.jdubois.bootui.core.dto.MavenBuildReport;
import io.github.jdubois.bootui.core.dto.MavenWorkspaceDto;
import io.github.jdubois.bootui.engine.action.ActionOperations;
import io.github.jdubois.bootui.engine.action.SingleFlightAction;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.support.SeverityOrder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

public class BuildService {
    private static final String SCOPE =
            "Local Maven declarations only. No Maven execution, user settings or remote resolution.";
    private static final String UNKNOWN_PROJECT =
            "Cannot identify this Maven checkout. Check the parent POMs or set BOOTUI_MAVEN_ROOT and restart.";
    private final Path directory;
    private final Map<String, String> environment;
    private Checkout current;
    private IntSupplier retention;
    private final SingleFlightAction admission = new SingleFlightAction();
    private final SecretMasker masker = new SecretMasker();

    private record Checkout(
            Path root,
            Path realRoot,
            Path history,
            MavenWorkspaceDto workspace,
            AdvisorScanState<BuildAdvisorReport> state) {}

    public BuildService() {
        this(Path.of(""), System.getenv());
    }

    BuildService(Path directory, Map<String, String> environment) {
        this.directory = directory;
        this.environment = environment;
    }

    public boolean available() {
        return unavailableReason() == null;
    }

    public String unavailableReason() {
        return MavenWorkspace.problem(directory, environment);
    }

    // A change in reactor membership must detach the old scan and its paged findings together.
    private synchronized Checkout checkout() throws IOException {
        var selection = MavenWorkspace.find(directory, environment);
        if (selection == null) throw new IOException(UNKNOWN_PROJECT);
        Path selected = selection.root();
        Path realRoot = selected.toRealPath();
        if (current != null && environment.containsKey(MavenWorkspace.ROOT) && !current.realRoot.equals(realRoot))
            throw new IOException(UNKNOWN_PROJECT);
        String pom = environment.containsKey(MavenWorkspace.ROOT)
                ? "BOOTUI_MAVEN_ROOT/pom.xml"
                : MavenWorkspace.startDirectory(directory, environment)
                        .toAbsolutePath()
                        .normalize()
                        .relativize(selected.resolve("pom.xml"))
                        .toString()
                        .replace('\\', '/');
        boolean windows = java.io.File.separatorChar == '\\';
        String wrapper = windows ? "mvnw.cmd" : "mvnw";
        String command = Files.isRegularFile(selected.resolve(wrapper), LinkOption.NOFOLLOW_LINKS)
                ? (windows ? ".\\mvnw.cmd" : "./mvnw")
                : "mvn";
        Path history;
        try {
            history = MavenWorkspace.historyDirectory(realRoot, environment);
        } catch (IOException | InvalidPathException unavailable) {
            // Unusable history must not prevent an independent offline scan.
            history = null;
        }
        var workspace = new MavenWorkspaceDto(
                pom,
                MavenWorkspace.checkoutId(realRoot),
                history == null ? null : MavenWorkspace.historyId(history),
                command,
                selection.notice());
        if (current == null || !realRoot.equals(current.realRoot) || !workspace.equals(current.workspace)) {
            var state = new AdvisorScanState<BuildAdvisorReport>(
                    BuildAdvisorReport::withViolationDetails,
                    () -> Arrays.stream(MavenDoctorRules.values())
                            .map(MavenDoctorRules::id)
                            .toList());
            if (retention != null) state.setRetentionLimit(retention);
            current = new Checkout(selected, realRoot, history, workspace, state);
        }
        return current;
    }

    public synchronized void setViolationRetentionLimit(IntSupplier limit) {
        if (current != null) current.state.setRetentionLimit(limit);
        retention = limit;
    }

    public MavenBuildReport report() {
        try {
            Checkout checkout = checkout();
            if (checkout.history == null)
                return new MavenBuildReport(
                        false,
                        "Cannot access the BootUI history folder. Check BOOTUI_HOME and remove links to other folders.",
                        List.of(),
                        checkout.workspace);
            var history = MavenBuildHistory.read(checkout.history);
            return new MavenBuildReport(history.available(), history.message(), history.builds(), checkout.workspace);
        } catch (IOException unavailable) {
            return new MavenBuildReport(false, UNKNOWN_PROJECT, List.of());
        }
    }

    public BuildAdvisorReport lastReport() {
        try {
            Checkout checkout = checkout();
            return checkout.state.currentReport(() -> report(
                    "NOT_SCANNED",
                    "Run build checks to review Maven configuration.",
                    null,
                    List.of(),
                    AdvisorEvidenceDto.unknown(),
                    checkout.workspace));
        } catch (IOException unavailable) {
            return failed(null);
        }
    }

    public AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        try {
            return checkout().state.ruleViolations(ruleId, scanId, offset, limit);
        } catch (IOException unavailable) {
            throw new AdvisorViolationException(409, UNKNOWN_PROJECT);
        }
    }

    public BuildAdvisorReport scan() {
        return admission.run(ActionOperations.BUILD_ADVISOR_SCAN, () -> {
            Checkout checkout;
            try {
                checkout = checkout();
            } catch (IOException unavailable) {
                return failed(null);
            }
            var collector = checkout.state.collector();
            try {
                var scan = MavenDoctorScanner.scan(checkout.root);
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
                return checkout.state.publish(
                        report(
                                complete ? "SCANNED" : "PARTIAL",
                                "Maven projects checked: " + scan.projects(),
                                System.currentTimeMillis(),
                                rules,
                                new AdvisorEvidenceDto(true, complete, scan.limitations()),
                                checkout.workspace),
                        collector);
            } catch (IOException failure) {
                return checkout.state.publish(failed(checkout.workspace), collector);
            }
        });
    }

    private static BuildAdvisorReport failed(MavenWorkspaceDto workspace) {
        String message = workspace == null
                ? UNKNOWN_PROJECT
                : "Cannot read Maven inputs. Check XML syntax, file sizes, permissions and symbolic links.";
        return report(
                "FAILED",
                message,
                System.currentTimeMillis(),
                List.of(),
                new AdvisorEvidenceDto(false, false, List.of(message)),
                workspace);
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
                        report.evidence(),
                        report.workspace())
                .withViolationDetails(report.violationDetails());
    }

    private static BuildAdvisorReport report(
            String status,
            String message,
            Long time,
            List<BuildRuleResultDto> rules,
            AdvisorEvidenceDto evidence,
            MavenWorkspaceDto workspace) {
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
                rules,
                workspace);
    }
}
