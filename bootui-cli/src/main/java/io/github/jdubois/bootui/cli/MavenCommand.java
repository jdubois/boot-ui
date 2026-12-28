package io.github.jdubois.bootui.cli;

import io.github.jdubois.bootui.client.JsonValue;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MavenCommand {
    private static final String USAGE = "Usage: bootui maven observe -- ./mvnw verify";

    private MavenCommand() {}

    static void add(CliContext context, CliEngine.Spec root) {
        var maven = CliEngine.Spec.group("maven")
                .standardHelpOptions()
                .description("Inspect a local Maven checkout or observe a trusted build.");
        addDoctor(context, maven, BuildTool.MAVEN);
        maven.addSubcommand(CliEngine.Spec.command("observe", () -> {
                    context.err().println(USAGE);
                    return ExitCodes.ERROR;
                })
                .standardHelpOptions()
                .description(USAGE, "Executes project code and records a private build timeline."));
        root.addSubcommand(maven);
    }

    static void addDoctor(CliContext context, CliEngine.Spec group, BuildTool tool) {
        var doctor = CliEngine.Spec.command("doctor", () -> doctor(context, tool));
        CommandTree.configure(context, doctor);
        group.addSubcommand(doctor.description(
                "Check local declarations without running " + tool.title + ". Use --json for the full rule catalog."));
    }

    private static int doctor(CliContext context, BuildTool tool) throws IOException {
        var selection = commandProject(Path.of(""), context.environment(), context.err(), tool);
        Path root = selection.root();
        var report = tool.scan(root, selection.notice());
        String checkoutId = MavenWorkspace.checkoutId(root);
        if (context.options().explicitJson()) {
            context.out()
                    .println(JsonValue.object(Map.of(
                                    "projects", JsonValue.of(report.projects()),
                                    "checkoutId", JsonValue.of(checkoutId),
                                    "limitations", strings(report.limitations()),
                                    "rules",
                                            JsonValue.array(report.rules().stream()
                                                    .map(MavenCommand::json)
                                                    .toList())))
                            .toJson());
        } else {
            context.out().println(tool.title + " checkout: " + checkoutId + " (" + root.resolve(tool.file(root)) + ")");
            context.out()
                    .printf(
                            tool.title + ": %d local projects, %d findings, %d optional tips. No " + tool.title
                                    + " execution.%n",
                            report.projects(),
                            report.findings().size(),
                            report.rules().stream()
                                    .filter(item -> item.status().equals("TIP"))
                                    .count());
            for (var item : report.rules()) {
                if (item.details().isEmpty()) continue;
                var rule = item.rule();
                context.out()
                        .printf(
                                "%s %s: %s%n",
                                item.status().equals("TIP") ? "TIP" : item.severity(),
                                rule.id(),
                                rule.title() + (rule.heuristic() ? " (heuristic)" : ""));
                item.details().forEach(detail -> context.out().println("  " + detail));
                context.out().printf("  %s%n%s%n", rule.recommendation(), item.snippet());
                item.followUpSnippets().forEach((label, text) -> context.out().printf("  %s:%n%s%n", label, text));
                context.out().println("  " + rule.url());
            }
            report.limitations().forEach(note -> context.out().println("Limit: " + note));
        }
        return 0;
    }

    private static JsonValue strings(List<String> values) {
        return JsonValue.array(values.stream().map(JsonValue::of).toList());
    }

    private static JsonValue json(BuildDoctor.Result result) {
        var rule = result.rule();
        Map<String, JsonValue> values = new LinkedHashMap<>();
        values.put("id", JsonValue.of(rule.id()));
        values.put("name", JsonValue.of(rule.title()));
        values.put("category", JsonValue.of(rule.category()));
        values.put("severity", JsonValue.of(result.severity()));
        if (rule.heuristic()) values.put("heuristic", JsonValue.of(true));
        values.put("status", JsonValue.of(result.status()));
        values.put("details", strings(result.details()));
        values.put("description", JsonValue.of(rule.description()));
        values.put("recommendation", JsonValue.of(rule.recommendation()));
        values.put("snippet", JsonValue.of(result.snippet()));
        Map<String, JsonValue> followUps = new LinkedHashMap<>();
        result.followUpSnippets().forEach((label, text) -> followUps.put(label, JsonValue.of(text)));
        values.put("followUpSnippets", JsonValue.object(followUps));
        values.put("learnMoreUrl", JsonValue.of(rule.url()));
        return JsonValue.object(values);
    }

    // An explicit choice can bridge a profile-only reactor but must never redirect an unrelated checkout.
    static Path commandRoot(Path project, Map<String, String> environment, PrintWriter diagnostics) throws IOException {
        return commandProject(project, environment, diagnostics, BuildTool.MAVEN)
                .root();
    }

    private static MavenWorkspace.Selection commandProject(
            Path project, Map<String, String> environment, PrintWriter diagnostics, BuildTool tool) throws IOException {
        var settings = new LinkedHashMap<>(environment);
        settings.putIfAbsent(BuildTool.CHOICE, tool.name().toLowerCase(java.util.Locale.ROOT));
        settings.remove("BOOTUI_RUN_DIRECTORY");
        var choice = BuildTool.detect(project, settings);
        if (choice.problem() != null) throw new IOException(choice.problem());
        if (choice.tool() != tool) throw new IOException("Build tool conflicts with BOOTUI_BUILD_TOOL.");
        if (choice.pinned()) {
            if (tool.file(project) != null
                    && project.toRealPath().startsWith(choice.directory().toRealPath()))
                return new MavenWorkspace.Selection(choice.directory(), null);
            throw new IOException(tool.rootKey + " does not match this " + tool.title
                    + " project. Run from the selected root or unset it.");
        }
        var selection = tool == BuildTool.MAVEN ? MavenWorkspace.explicitRoot(project) : GradleWorkspace.find(project);
        if (selection == null) throw new IOException("Select a local Maven project with a pom.xml.");
        if (tool == BuildTool.MAVEN && selection.notice() != null) diagnostics.println(selection.notice());
        return selection;
    }

    static void preflight(Path root, PrintWriter out) {
        try {
            var report = MavenDoctorScanner.scan(root);
            for (var item : report.findings()) {
                if ("HIGH".equals(item.severity()))
                    out.println(item.rule().id() + ": " + item.rule().title());
            }
            out.println("Maven: run 'bootui maven doctor' for local checks.");
        } catch (IOException failure) {
            out.println("Maven checks unavailable. Run 'bootui maven doctor' to diagnose the project.");
        }
    }

    static int observe(String[] args, PrintWriter out, PrintWriter err) {
        if (args.length < 2
                || !Set.of("./mvnw", "mvn", "mvn.cmd", "mvnw.cmd", ".\\mvnw.cmd", "./mvnw.cmd")
                        .contains(args[0])) {
            err.println(USAGE);
            return ExitCodes.ERROR;
        }
        var arguments = Arrays.asList(args).subList(1, args.length);
        if (arguments.stream()
                .anyMatch(
                        a -> a.startsWith("-f") && !Set.of("-fae", "-ff", "-fn").contains(a)
                                || a.startsWith("--file")
                                || a.startsWith("@"))) {
            err.println("Observe from the Maven project directory without alternate POMs or argument files.");
            return ExitCodes.ERROR;
        }
        try (var launch = new RunCommand.Launch(Path.of("").toAbsolutePath(), "mvn", true, true, out, args[0])) {
            return launch.observe(arguments);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            err.println("Maven observation interrupted.");
        } catch (IOException failure) {
            err.println("Cannot observe Maven: " + failure.getMessage());
        }
        return ExitCodes.ERROR;
    }
}
