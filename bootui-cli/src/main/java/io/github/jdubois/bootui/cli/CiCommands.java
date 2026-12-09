package io.github.jdubois.bootui.cli;

import io.github.jdubois.bootui.cli.ci.CiAssessmentRunner;
import io.github.jdubois.bootui.cli.ci.CiBundleEvaluator;
import io.github.jdubois.bootui.cli.ci.CiCollection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Adds the explicitly client-side {@code ci} orchestration commands, outside the MCP projection. */
final class CiCommands {

    private CiCommands() {}

    static void add(CliContext context, CliEngine.Spec root) {
        CliEngine.Spec ci = newGroup(
                "ci", "Assess one explicitly selected live local Spring Boot or Quarkus application or saved bundle.");
        ci.addSubcommand(attach(context));
        ci.addSubcommand(assess(context));
        ci.addSubcommand(check(context));
        ci.addSubcommand(sarif(context));
        ci.addSubcommand(prepareContexts(context));
        ci.addSubcommand(checkContexts(context));
        root.addSubcommand(ci);
    }

    private static CliEngine.Spec sarif(CliContext context) {
        SarifCmd command = new SarifCmd(context);
        CliEngine.Spec spec = CliEngine.Spec.command("sarif", command)
                .description(
                        "Convert a saved CI assessment bundle.json into a location-independent SARIF 2.1.0 report.");
        configure(spec);
        spec.addOption(pathOption("--input", "<file>", "Saved CI bundle JSON.", true, value -> command.input = value));
        spec.addOption(
                pathOption("--output", "<file>", "Output SARIF 2.1.0 file.", true, value -> command.output = value));
        return spec;
    }

    private static final class SarifCmd implements Callable<Integer> {
        private final CliContext context;
        private Path input;
        private Path output;

        SarifCmd(CliContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            try {
                if (Files.isSymbolicLink(input)) {
                    throw new IOException("Refusing to read symbolic link bundle: " + input);
                }
                long size = Files.size(input);
                if (size > 16L * 1024 * 1024) {
                    throw new IOException("Bundle exceeds 16 MiB SARIF conversion limit.");
                }
                String raw = Files.readString(input, java.nio.charset.StandardCharsets.UTF_8);
                io.github.jdubois.bootui.client.JsonValue bundle =
                        io.github.jdubois.bootui.client.JsonValue.parseStrict(raw);
                io.github.jdubois.bootui.cli.ci.CiSarif.write(
                        output, io.github.jdubois.bootui.cli.ci.CiSarif.fromCiBundle(bundle, BootUiCli.version()));
                context.out().println("Wrote SARIF 2.1.0 report to " + output);
                return ExitCodes.SUCCESS;
            } catch (RuntimeException | IOException ex) {
                context.err().println("Failed to write SARIF report: " + ex.getMessage());
                return ExitCodes.ERROR;
            }
        }
    }

    private static CliEngine.Spec attach(CliContext context) {
        Attach command = new Attach(context);
        CliEngine.Spec spec = CliEngine.Spec.command("attach", command)
                .description(
                        "Preflight a local Spring Boot or Quarkus development application and atomically create an identity witness; runs no scans.")
                .footer(
                        "",
                        "Attach before the workload. Runtime gates require a fresh evidence floor. The witness does not prove that tests exercise this process.");
        configure(spec);
        spec.addOption(url(command.url));
        spec.addOption(apiPath(command.apiPath));
        spec.addOption(timeout(command.timeoutSeconds));
        spec.addOption(stringOption(
                "--assessment-id",
                "<id>",
                "Unique identifier for this CI assessment.",
                true,
                value -> command.assessmentId = value));
        spec.addOption(
                pathOption("--policy", "<file>", "Strict JSON policy file.", true, value -> command.policy = value));
        spec.addOption(pathOption(
                "--output",
                "<file>",
                "New witness file outside cleanable build output.",
                true,
                value -> command.output = value));
        return spec;
    }

    private static CliEngine.Spec check(CliContext context) {
        Check command = new Check(context);
        CliEngine.Spec spec = CliEngine.Spec.command("check", command)
                .description(
                        "Revalidate a saved assessment bundle against its exact policy without contacting the application.")
                .footer(
                        "",
                        "Exit codes: 0 pass, 1 invalid or not assessed, 3 proven threshold violation. Errors take precedence.");
        configure(spec);
        spec.addOption(pathOption("--input", "<file>", "Saved CI bundle JSON.", true, value -> command.input = value));
        spec.addOption(stringOption(
                "--assessment-id",
                "<id>",
                "Expected assessment identifier.",
                true,
                value -> command.assessmentId = value));
        spec.addOption(pathOption(
                "--policy",
                "<file>",
                "The strict JSON policy used for collection.",
                true,
                value -> command.policy = value));
        spec.addOption(pathOption(
                "--baseline",
                "<file>",
                "Optional CI baseline JSON used when the bundle was assessed.",
                false,
                value -> command.baseline = value));
        return spec;
    }

    private static CliEngine.Spec assess(CliContext context) {
        Assess command = new Assess(context);
        CliEngine.Spec spec = CliEngine.Spec.command("assess", command)
                .description(
                        "Verify the pre-workload witness, run selected advisor scans and opt-in runtime observation gates, and write bounded JSON, Markdown, JUnit, and location-independent SARIF.")
                .footer(
                        "",
                        "Exit codes: 0 pass, 1 not assessed/error, 3 proven threshold violation. Errors take precedence.");
        configure(spec);
        spec.addOption(url(command.url));
        spec.addOption(apiPath(command.apiPath));
        spec.addOption(timeout(command.timeoutSeconds));
        spec.addOption(stringOption(
                "--assessment-id",
                "<id>",
                "The same unique identifier used by attach.",
                true,
                value -> command.assessmentId = value));
        spec.addOption(pathOption(
                "--policy",
                "<file>",
                "The same strict JSON policy used by attach.",
                true,
                value -> command.policy = value));
        spec.addOption(pathOption(
                "--witness",
                "<file>",
                "Witness file created by bootui ci attach.",
                true,
                value -> command.witness = value));
        spec.addOption(pathOption(
                "--output-dir",
                "<directory>",
                "Fresh directory for bundle.json, summary.md, junit.xml, and sarif.json.",
                true,
                value -> command.outputDirectory = value));
        spec.addOption(pathOption(
                "--sarif",
                "<file>",
                "Optional SARIF 2.1.0 output file converted from the assessed bundle.",
                false,
                value -> command.sarif = value));
        spec.addOption(pathOption(
                "--baseline",
                "<file>",
                "Optional CI baseline JSON to compare findings against (new, present, fixed, inconclusive).",
                false,
                value -> command.baseline = value));
        spec.addOption(pathOption(
                "--write-baseline",
                "<file>",
                "Optional output file for the seed or updated CI baseline (only fixed findings are removed).",
                false,
                value -> command.writeBaseline = value));
        return spec;
    }

    private static CliEngine.Spec prepareContexts(CliContext context) {
        PrepareContexts command = new PrepareContexts(context);
        CliEngine.Spec spec = CliEngine.Spec.command("prepare-contexts", command)
                .description("Prepare a fresh expected-window evidence root and print its plan SHA-256.")
                .footer("", "Retain the printed digest independently of the writable evidence root.");
        configure(spec);
        spec.addOption(pathOption(
                "--root",
                "<directory>",
                "New absolute evidence root outside cleanable output.",
                true,
                value -> command.root = value));
        spec.addOption(stringOption(
                "--assessment-id",
                "<id>",
                "Unique identifier for this run.",
                true,
                value -> command.assessmentId = value));
        spec.addOption(pathOption(
                "--policy",
                "<file>",
                "Strict JSON policy applied to every window.",
                true,
                value -> command.policy = value));
        spec.addOption(stringOption(
                "--contexts",
                "<ids>",
                "Comma-separated expected window IDs.",
                true,
                value -> command.contexts = value));
        return spec;
    }

    private static CliEngine.Spec checkContexts(CliContext context) {
        CheckContexts command = new CheckContexts(context);
        CliEngine.Spec spec = CliEngine.Spec.command("check-contexts", command)
                .description("Check every expected collection window offline after all producers have finished.")
                .footer(
                        "",
                        "Exit codes: 0 pass, 1 incomplete/error, 3 proven threshold violation. Errors take precedence.");
        configure(spec);
        spec.addOption(pathOption(
                "--root", "<directory>", "Prepared absolute evidence root.", true, value -> command.root = value));
        spec.addOption(stringOption(
                "--assessment-id", "<id>", "Expected run identifier.", true, value -> command.assessmentId = value));
        spec.addOption(stringOption(
                "--plan-sha256",
                "<sha256>",
                "Independently retained prepared-plan digest.",
                true,
                value -> command.planSha256 = value));
        return spec;
    }

    private static CliEngine.Spec newGroup(String name, String description) {
        return CliEngine.Spec.group(name).description(description).standardHelpOptions();
    }

    private static void configure(CliEngine.Spec spec) {
        spec.standardHelpOptions();
    }

    private static CliEngine.Option url(String[] target) {
        return CliEngine.Option.string(
                List.of("--url"),
                "<url>",
                true,
                null,
                "Explicit HTTP(S) URL with a literal loopback address and port.",
                value -> target[0] = value);
    }

    private static CliEngine.Option apiPath(String[] target) {
        return CliEngine.Option.string(
                List.of("--api-path"),
                "<path>",
                false,
                "/bootui/api",
                "BootUI API path; default /bootui/api.",
                value -> target[0] = value);
    }

    private static CliEngine.Option timeout(int[] target) {
        return CliEngine.Option.typed(
                List.of("--timeout"),
                "<seconds>",
                false,
                "60",
                "Per-request timeout in seconds (1-180); total collection budget is three minutes.",
                value -> {
                    try {
                        int seconds = Integer.parseInt(value);
                        if (seconds < 1 || seconds > 180) {
                            throw new CliEngine.ConversionException("must be between 1 and 180 seconds");
                        }
                        return seconds;
                    } catch (NumberFormatException invalid) {
                        throw new CliEngine.ConversionException("'" + value + "' is not a number of seconds");
                    }
                },
                value -> target[0] = value);
    }

    private static CliEngine.Option stringOption(
            String name, String label, String description, boolean required, Consumer<String> target) {
        return CliEngine.Option.string(List.of(name), label, required, null, description, target);
    }

    private static CliEngine.Option pathOption(
            String name, String label, String description, boolean required, Consumer<Path> target) {
        return CliEngine.Option.path(name, label, required, description, target);
    }

    private static final class Attach implements Callable<Integer> {

        private final CliContext context;
        private final String[] url = new String[1];
        private final String[] apiPath = {"/bootui/api"};
        private final int[] timeoutSeconds = {60};
        private String assessmentId;
        private Path policy;
        private Path output;

        Attach(CliContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            CiAssessmentRunner runner =
                    new CiAssessmentRunner(url[0], apiPath[0], timeoutSeconds[0], assessmentId, policy, output, null);
            int result = runner.attach();
            if (result == 0) {
                context.out().println("BootUI target attached; no scans were run.");
            } else {
                context.err()
                        .println("BootUI attach failed: " + runner.attachFailureCode()
                                + "; do not assess with this witness unless attach succeeds.");
            }
            return result;
        }
    }

    private static final class Assess implements Callable<Integer> {

        private final CliContext context;
        private final String[] url = new String[1];
        private final String[] apiPath = {"/bootui/api"};
        private final int[] timeoutSeconds = {60};
        private String assessmentId;
        private Path policy;
        private Path witness;
        private Path outputDirectory;
        private Path sarif;
        private Path baseline;
        private Path writeBaseline;

        Assess(CliContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            int result = new CiAssessmentRunner(
                            url[0],
                            apiPath[0],
                            timeoutSeconds[0],
                            assessmentId,
                            policy,
                            witness,
                            outputDirectory,
                            baseline,
                            writeBaseline)
                    .assess();
            if ((result == 0 || result == 3) && sarif != null) {
                try {
                    Path generated = outputDirectory
                            .resolve("sarif.json")
                            .toAbsolutePath()
                            .normalize();
                    Path target = sarif.toAbsolutePath().normalize();
                    if (!generated.equals(target)) {
                        String raw = Files.readString(generated, java.nio.charset.StandardCharsets.UTF_8);
                        io.github.jdubois.bootui.cli.ci.CiSarif.write(
                                sarif, io.github.jdubois.bootui.client.JsonValue.parseStrict(raw));
                    }
                } catch (RuntimeException | IOException ex) {
                    context.err().println("BootUI assessment failed to write SARIF report: " + ex.getMessage());
                    return ExitCodes.ERROR;
                }
            }
            if (result == 0) {
                context.out().println("BootUI assessment passed; bounded reports are ready.");
            } else if (result == 3) {
                context.err().println("BootUI assessment found a policy-threshold violation; reports are ready.");
            } else if (outputDirectory != null && Files.isRegularFile(outputDirectory.resolve("bundle.json"))) {
                context.err().println("BootUI assessment could not be completed; inspect the bounded reports.");
            } else {
                context.err().println("BootUI assessment could not be completed; no valid reports were written.");
            }
            return result;
        }
    }

    private static final class Check implements Callable<Integer> {

        private final CliContext context;
        private Path input;
        private String assessmentId;
        private Path policy;
        private Path baseline;

        Check(CliContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            CiBundleEvaluator.Result result;
            try {
                result = CiBundleEvaluator.evaluate(input, assessmentId, policy, baseline);
            } catch (IOException failure) {
                context.err().println("BootUI offline bundle could not be read or verified.");
                return ExitCodes.ERROR;
            }
            if (result.exitCode() == ExitCodes.SUCCESS) {
                context.out().println("BootUI offline assessment passed.");
            } else if (result.exitCode() == ExitCodes.THRESHOLD) {
                context.err().println("BootUI offline assessment found a policy-threshold violation.");
            } else {
                context.err().println("BootUI offline bundle is invalid or the assessment was not completed.");
            }
            return result.exitCode();
        }
    }

    private static final class PrepareContexts implements Callable<Integer> {

        private final CliContext context;
        private Path root;
        private Path policy;
        private String assessmentId;
        private String contexts;

        PrepareContexts(CliContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            try {
                String digest =
                        CiCollection.prepare(root, assessmentId, policy, Arrays.asList(contexts.split(",", -1)));
                context.out().println(digest);
                return ExitCodes.SUCCESS;
            } catch (IOException | IllegalArgumentException | SecurityException invalid) {
                context.err()
                        .println("BootUI could not prepare a fresh expected-context plan: " + invalid.getMessage());
                return ExitCodes.ERROR;
            }
        }
    }

    private static final class CheckContexts implements Callable<Integer> {

        private final CliContext context;
        private Path root;
        private String assessmentId;
        private String planSha256;

        CheckContexts(CliContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            CiCollection.Result result = CiCollection.check(root, planSha256, assessmentId);
            for (CiCollection.ContextResult window : result.contexts()) {
                String evidencePath = "PASS".equals(window.status()) || "VIOLATION".equals(window.status())
                        ? " (reports: " + CiCollection.evidenceDirectory(root, window.contextId()) + ")"
                        : "";
                context.out()
                        .println(window.contextId() + ": " + window.status()
                                + (window.errorCode().isEmpty() ? "" : " (" + window.errorCode() + ")")
                                + evidencePath);
            }
            for (String error : result.errors()) {
                context.err().println("BootUI collection error: " + error);
            }
            return result.exitCode();
        }
    }
}
