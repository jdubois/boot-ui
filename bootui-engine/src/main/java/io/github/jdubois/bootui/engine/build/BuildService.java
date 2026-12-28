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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

public class BuildService {
    private static final String SCOPE =
            "Local Maven declarations only. No Maven execution, user settings or remote resolution.";
    private static final String UNKNOWN_PROJECT =
            "Cannot identify this checkout. Check BOOTUI_MAVEN_ROOT or BOOTUI_GRADLE_ROOT and restart.";
    private final Path directory;
    private final Map<String, String> environment;
    private Checkout current;
    private IntSupplier retention;
    private final SingleFlightAction admission = new SingleFlightAction();
    private final SecretMasker masker = new SecretMasker();

    private record Checkout(
            BuildTool tool,
            Path root,
            Path realRoot,
            Path history,
            MavenWorkspaceDto workspace,
            AdvisorScanState<BuildAdvisorReport> state) {}

    public BuildService() {
        this(Path.of(""), System.getenv());
    }

    public BuildService(Path directory, Map<String, String> environment) {
        this.directory = directory;
        this.environment = Map.copyOf(environment);
    }

    public boolean available() {
        return unavailableReason() == null;
    }

    public String unavailableReason() {
        return BuildTool.detect(directory, environment).problem();
    }

    public boolean dashboardAvailable() {
        return dashboardUnavailableReason() == null;
    }

    public String dashboardUnavailableReason() {
        var choice = BuildTool.detect(directory, environment);
        return choice.tool() == BuildTool.GRADLE
                ? "Maven Dashboard is unavailable for Gradle projects."
                : choice.problem();
    }

    public String advisorTitle() {
        var tool = BuildTool.detect(directory, environment).tool();
        return tool == null ? "Build" : tool.title + " Build";
    }

    // A change in reactor membership must detach the old scan and its paged findings together.
    private synchronized Checkout checkout() throws IOException {
        var choice = BuildTool.detect(directory, environment);
        if (choice.problem() != null) throw new IOException(choice.problem());
        var tool = choice.tool();
        var selection = choice.pinned()
                ? new MavenWorkspace.Selection(choice.directory(), null)
                : tool == BuildTool.GRADLE
                        ? GradleWorkspace.find(choice.directory())
                        : MavenWorkspace.explicitRoot(choice.directory());
        if (selection == null) throw new IOException(UNKNOWN_PROJECT);
        Path selected = selection.root();
        Path realRoot = selected.toRealPath();
        if (current != null && choice.pinned() && !current.realRoot.equals(realRoot))
            throw new IOException(UNKNOWN_PROJECT);
        String file = tool.file(selected);
        if (file == null) throw new IOException(UNKNOWN_PROJECT);
        String buildFile = choice.pinned()
                ? tool.rootKey + "/" + file
                : choice.directory()
                        .relativize(selected.resolve(file))
                        .toString()
                        .replace('\\', '/');
        boolean windows = java.io.File.separatorChar == '\\';
        boolean maven = tool == BuildTool.MAVEN;
        String wrapper = maven ? (windows ? "mvnw.cmd" : "mvnw") : (windows ? "gradlew.bat" : "gradlew");
        String command = Files.isRegularFile(selected.resolve(wrapper), LinkOption.NOFOLLOW_LINKS)
                ? (windows ? ".\\" : "./") + wrapper
                : maven ? "mvn" : "gradle";
        Path history;
        try {
            history = maven ? MavenWorkspace.historyDirectory(realRoot, environment) : null;
        } catch (IOException | InvalidPathException unavailable) {
            // Unusable history must not prevent an independent offline scan.
            history = null;
        }
        var workspace = new MavenWorkspaceDto(
                maven ? buildFile : null,
                MavenWorkspace.checkoutId(realRoot),
                history == null ? null : MavenWorkspace.historyId(history),
                command,
                selection.notice(),
                tool.name(),
                buildFile);
        if (current == null || !realRoot.equals(current.realRoot) || !workspace.equals(current.workspace)) {
            var state =
                    new AdvisorScanState<BuildAdvisorReport>(BuildAdvisorReport::withViolationDetails, tool::ruleIds);
            if (retention != null) state.setRetentionLimit(retention);
            current = new Checkout(tool, selected, realRoot, history, workspace, state);
        }
        return current;
    }

    public synchronized void setViolationRetentionLimit(IntSupplier limit) {
        if (current != null) current.state.setRetentionLimit(limit);
        retention = limit;
    }

    public MavenBuildReport report() {
        try {
            String reason = dashboardUnavailableReason();
            if (reason != null) return new MavenBuildReport(false, reason, List.of());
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
                    "Run build checks to review " + checkout.tool.title + " configuration.",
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
                var scan = checkout.tool.scan(checkout.root, checkout.workspace.notice());
                var rules = scan.rules().stream()
                        .map(result -> {
                            var rule = result.rule();
                            var details = result.details().stream()
                                    .map(value -> maskedEvidence(checkout.tool, value))
                                    .toList();
                            int count = "VIOLATION".equals(result.status()) ? details.size() : 0;
                            if (count > 0) collector.record(rule.id(), count, details, value -> value);
                            return new BuildRuleResultDto(
                                    rule.id(),
                                    rule.title(),
                                    rule.category(),
                                    result.severity(),
                                    rule.description(),
                                    result.status(),
                                    count,
                                    details.stream().limit(5).toList(),
                                    rule.recommendation(),
                                    rule.url(),
                                    false,
                                    result.snippet(),
                                    result.followUpSnippets(),
                                    rule.heuristic());
                        })
                        .toList();
                boolean complete = scan.limitations().isEmpty();
                return checkout.state.publish(
                        report(
                                complete ? "SCANNED" : "PARTIAL",
                                checkout.tool.title + " projects checked: " + scan.projects(),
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

    private String maskedEvidence(BuildTool tool, String evidence) {
        if (!masker.shouldMask(evidence, evidence)) return evidence;
        // Gradle's credential labels are fixed; keep the independently sanitized source location.
        int location = evidence.indexOf(": ");
        if (tool == BuildTool.GRADLE && location > 0) {
            String source = evidence.substring(0, location);
            if (!masker.shouldMask(source, source)) return source + ": redacted declaration";
        }
        return "Redacted " + tool.title + " declaration";
    }

    private static BuildAdvisorReport failed(MavenWorkspaceDto workspace) {
        String message = workspace == null
                ? UNKNOWN_PROJECT
                : "GRADLE".equals(workspace.tool())
                        ? "Cannot read Gradle inputs. Check syntax, scan limits, permissions and symbolic links."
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
        boolean gradle = workspace != null && "GRADLE".equals(workspace.tool());
        return new BuildAdvisorReport(
                true,
                gradle
                        ? "Local Gradle declarations only. No build execution, user settings or remote resolution."
                        : SCOPE,
                evaluated,
                violations,
                counts.entrySet().stream()
                        .map(e -> new BuildAdvisorReport.SeverityCount(e.getKey(), e.getValue()))
                        .toList(),
                new BuildAdvisorReport.Scan(gradle ? "Gradle" : "Maven", status, message, time, evaluated, violations),
                results,
                List.of(),
                evidence,
                null,
                rules,
                workspace);
    }
}
