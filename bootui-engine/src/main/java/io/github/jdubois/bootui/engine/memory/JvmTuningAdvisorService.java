package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.GcCandidateDto;
import io.github.jdubois.bootui.core.dto.JvmMemoryPlanningNotesDto;
import io.github.jdubois.bootui.core.dto.JvmRunComparisonDto;
import io.github.jdubois.bootui.core.dto.JvmTuningAdvisorReport;
import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.RunHistory;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Shared, passive engine service behind {@code GET /bootui/api/jvm-tuning/advisor}, the
 * {@code get_jvm_tuning_advisor} MCP tool, and {@code bootui jvm advisor}.
 *
 * <p>Performs zero network calls, zero mutations, zero safepoint thread dumps, and zero heap histograms.</p>
 */
public final class JvmTuningAdvisorService {

    private final JvmWorkloadEvidenceCollector evidenceCollector;
    private final JvmMemoryPlanningEvaluator planningEvaluator;
    private final JvmGcAdvisor gcAdvisor;
    private final JvmRunComparator runComparator;
    private final ExposurePolicy exposurePolicy;
    private final Supplier<JvmGcAdvisor.LiveRuntimeFacts> liveRuntimeSupplier;
    private final Supplier<JvmMemoryPlanningEvaluator.PlanningInputs> planningInputsSupplier;

    public JvmTuningAdvisorService(
            RuntimeJournal journal, JournalAggregates aggregates, ExposurePolicy exposurePolicy) {
        this(
                new JvmWorkloadEvidenceCollector(journal, aggregates),
                new JvmMemoryPlanningEvaluator(),
                new JvmGcAdvisor(),
                new JvmRunComparator(journal, aggregates, RunHistory.shared()),
                exposurePolicy,
                JvmGcAdvisor.LiveRuntimeFacts::captureLive,
                () -> JvmMemoryPlanningEvaluator.PlanningInputs.captureLive(ContainerMemoryLimitDetector.standard()));
    }

    public JvmTuningAdvisorService(
            JvmWorkloadEvidenceCollector evidenceCollector,
            JvmMemoryPlanningEvaluator planningEvaluator,
            JvmGcAdvisor gcAdvisor,
            JvmRunComparator runComparator,
            ExposurePolicy exposurePolicy,
            Supplier<JvmGcAdvisor.LiveRuntimeFacts> liveRuntimeSupplier,
            Supplier<JvmMemoryPlanningEvaluator.PlanningInputs> planningInputsSupplier) {
        this.evidenceCollector = evidenceCollector;
        this.planningEvaluator = planningEvaluator;
        this.gcAdvisor = gcAdvisor;
        this.runComparator = runComparator;
        this.exposurePolicy = exposurePolicy == null ? JvmInputArgumentMasking.MASKED_BY_DEFAULT : exposurePolicy;
        this.liveRuntimeSupplier = liveRuntimeSupplier;
        this.planningInputsSupplier = planningInputsSupplier;
    }

    /** Evaluates the advisor report from raw HTTP query parameter strings, rejecting malformed numbers cleanly. */
    public JvmTuningAdvisorReport advise(
            String targetJavaVersion,
            String targetJvmVendor,
            String cpuCores,
            String memoryBudgetMb,
            String objective,
            String latencySloMs) {
        return advise(
                parseOptionalInt("targetJavaVersion", targetJavaVersion),
                targetJvmVendor,
                parseOptionalInt("cpuCores", cpuCores),
                parseOptionalLong("memoryBudgetMb", memoryBudgetMb),
                objective,
                parseOptionalLong("latencySloMs", latencySloMs));
    }

    /** Evaluates the advisor report from structured HTTP query parameters. */
    public JvmTuningAdvisorReport advise(
            Integer targetJavaVersion,
            String targetJvmVendor,
            Integer cpuCores,
            Long memoryBudgetMb,
            String objective,
            Long latencySloMs) {
        return advise(new JvmGcAdvisor.AdvisorInputs(
                targetJavaVersion, targetJvmVendor, cpuCores, memoryBudgetMb, objective, latencySloMs));
    }

    /** Evaluates the advisor report from an optional MCP/CLI {@code key:value} query string. */
    public JvmTuningAdvisorReport adviseFromQuery(String query) {
        return advise(parseQuery(query));
    }

    public JvmTuningAdvisorReport advise(JvmGcAdvisor.AdvisorInputs rawInputs) {
        JvmGcAdvisor.AdvisorInputs inputs = rawInputs == null ? JvmGcAdvisor.AdvisorInputs.NONE : rawInputs;
        JvmGcAdvisor.LiveRuntimeFacts live = liveRuntimeSupplier.get();
        JvmWorkloadEvidenceDto workload = evidenceCollector.collect();
        JvmMemoryPlanningEvaluator.PlanningInputs planningInputs = planningInputsSupplier.get();
        JvmMemoryPlanningNotesDto planning =
                planningEvaluator.evaluate(planningInputs, inputs.memoryBudgetMb(), workload);
        List<GcCandidateDto> candidates = gcAdvisor.evaluateCandidates(live, inputs, planning, workload);
        boolean currentSteadyStateQualified = workload != null
                && workload.steadyStateReached()
                && workload.steadyStateRequestCount() >= JvmRunComparator.MIN_WARM_SAMPLES_FOR_WINNER;
        JvmRunComparisonDto comparison =
                runComparator.compare(inputs.objective(), inputs.latencySloMs(), currentSteadyStateQualified);

        boolean nativeRuntimeWithoutTarget = live.nativeImageCode() != null
                && !live.nativeImageCode().isBlank()
                && inputs.targetJavaVersion() == null
                && inputs.targetJvmVendor() == null;
        String status = nativeRuntimeWithoutTarget ? "UNAVAILABLE" : "AVAILABLE";
        String unavailableReason = nativeRuntimeWithoutTarget
                ? "Running inside a GraalVM Native Image executable; HotSpot JVM runtime collector and heap flags do"
                        + " not apply unless targetJavaVersion or targetJvmVendor is supplied for a JVM deployment."
                : null;

        List<String> guidance = buildGuidance(inputs.objective(), workload, planning, comparison);

        return new JvmTuningAdvisorReport(
                status,
                unavailableReason,
                live.javaFeatureVersion(),
                live.jvmVendor(),
                live.vmName(),
                live.availableProcessors(),
                inputs.targetJavaVersion(),
                inputs.targetJvmVendor(),
                inputs.cpuCores(),
                inputs.memoryBudgetMb(),
                inputs.objective(),
                inputs.latencySloMs(),
                JvmInputArgumentMasking.mask(live.rawInputArguments(), exposurePolicy),
                planning,
                workload,
                candidates,
                comparison,
                guidance,
                JvmDevelopmentAdvisor.advise(live, inputs, workload));
    }

    /**
     * Parses optional whitespace-separated {@code key:value} qualifiers accepted by {@code get_jvm_tuning_advisor} and
     * {@code bootui jvm advisor}: {@code jdk:<n>}, {@code vendor:<name>}, {@code cores:<n>}, {@code memory:<mib>},
     * {@code objective:<latency|throughput|footprint|balanced|development>}, and {@code slo:<ms>}.
     */
    public static JvmGcAdvisor.AdvisorInputs parseQuery(String query) {
        if (query == null || query.isBlank()) {
            return JvmGcAdvisor.AdvisorInputs.NONE;
        }
        Integer jdk = null;
        String vendor = null;
        Integer cores = null;
        Long memory = null;
        String objective = null;
        Long slo = null;

        for (String token : query.strip().split("\\s+")) {
            if (token.isEmpty()) {
                continue;
            }
            int sep = token.indexOf(':');
            if (sep < 0) {
                sep = token.indexOf('=');
            }
            if (sep <= 0 || sep + 1 >= token.length()) {
                String upper = token.toUpperCase(Locale.ROOT);
                if (upper.equals("LATENCY")
                        || upper.equals("THROUGHPUT")
                        || upper.equals("FOOTPRINT")
                        || upper.equals("BALANCED")
                        || upper.equals("DEVELOPMENT")) {
                    objective = upper;
                    continue;
                }
                throw new IllegalArgumentException("Unrecognized advisor query token '"
                        + token
                        + "'. Expected key:value qualifiers: jdk:<version>, vendor:<name>, cores:<count>,"
                        + " memory:<mib>, objective:<latency|throughput|footprint|balanced|development>, slo:<ms>.");
            }
            String key = token.substring(0, sep).toLowerCase(Locale.ROOT);
            String value = token.substring(sep + 1);
            switch (key) {
                case "jdk", "java", "targetjavaversion" -> jdk = parseInt(key, value);
                case "vendor", "targetjvmvendor" -> vendor = value;
                case "cores", "cpu", "cpucores" -> cores = parseInt(key, value);
                case "memory", "memorymb", "memorybudgetmb" -> memory = parseLong(key, value);
                case "objective" -> objective = value;
                case "slo", "latencysloms" -> slo = parseLong(key, value);
                default ->
                    throw new IllegalArgumentException("Unknown advisor query qualifier '"
                            + key
                            + "'. Supported qualifiers: jdk, vendor, cores, memory, objective, slo.");
            }
        }
        return new JvmGcAdvisor.AdvisorInputs(jdk, vendor, cores, memory, objective, slo);
    }

    private static Integer parseOptionalInt(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.strip());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(name + " must be an integer (got '" + raw + "').");
        }
    }

    private static Long parseOptionalLong(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(name + " must be an integer (got '" + raw + "').");
        }
    }

    private static int parseInt(String key, String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(
                    "Qualifier '" + key + "' requires an integer value (got '" + value + "').");
        }
    }

    private static long parseLong(String key, String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(
                    "Qualifier '" + key + "' requires an integer value (got '" + value + "').");
        }
    }

    private static List<String> buildGuidance(
            String objective,
            JvmWorkloadEvidenceDto workload,
            JvmMemoryPlanningNotesDto planning,
            JvmRunComparisonDto comparison) {
        List<String> steps = new ArrayList<>();
        if (JvmGcAdvisor.OBJECTIVE_DEVELOPMENT.equals(objective)) {
            steps.add("Development suggestions are for local runs only; keep them out of production and container"
                    + " launch options.");
            steps.add("To measure a launch flag, stop the JVM, restart it with the flag changed, and compare time to"
                    + " ready; DevTools restarts and live reloads cannot be compared with cold JVM starts.");
            if (comparison != null && "NO_BASELINE".equals(comparison.status())) {
                steps.add("To compare runs across JVM restarts, set bootui.runtime-journal.baseline-file (for example"
                        + " target/bootui-baseline.bin).");
            }
            return List.copyOf(steps);
        }
        steps.add("Benchmark collector or heap changes before adopting them in production; startup flags always"
                + " require a JVM restart.");
        if (planning != null && !planning.budgetFeasible()) {
            steps.add("Fix the memory budget first: the target budget cannot fit non-heap reservations and required"
                    + " heap headroom.");
        }
        if (workload == null || !workload.steadyStateReached() || workload.steadyStateRequestCount() < 20) {
            steps.add("Run representative traffic after the 15 s warmup window (at least 20 requests, optionally with"
                    + " Runtime Insights > Profile resources) before switching collectors.");
        }
        if (comparison != null && "NO_BASELINE".equals(comparison.status())) {
            steps.add("To compare two collectors across restarts, set bootui.runtime-journal.baseline-file (for"
                    + " example target/bootui-baseline.bin), run your workload, stop cleanly, and restart with the new"
                    + " flag.");
        }
        return List.copyOf(steps);
    }
}
