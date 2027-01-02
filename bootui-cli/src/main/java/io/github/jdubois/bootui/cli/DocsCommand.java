package io.github.jdubois.bootui.cli;

import io.github.jdubois.bootui.client.JsonValue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

/** Documentation is read directly from the release's resources, never from the working directory or network. */
final class DocsCommand implements Callable<Integer> {
    record Topic(String id, String file, String title, String description) {
        String content() throws IOException {
            try (var stream = DocsCommand.class.getResourceAsStream("/bootui-docs/" + file)) {
                if (stream == null) {
                    throw new IOException("Bundled documentation is missing: " + file);
                }
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        }

        JsonValue json() {
            Map<String, JsonValue> values = new LinkedHashMap<>();
            values.put("id", JsonValue.of(id));
            values.put("title", JsonValue.of(title));
            values.put("description", JsonValue.of(description));
            values.put("file", JsonValue.of(file));
            return JsonValue.object(values);
        }
    }

    static final List<Topic> TOPICS = topics();
    private final CliContext context;
    private String topic;
    private String search;

    private DocsCommand(CliContext context) {
        this.context = context;
    }

    static void add(CliContext context, CliEngine.Spec root) {
        DocsCommand command = new DocsCommand(context);
        CliEngine.Spec spec = CliEngine.Spec.command("docs", command);
        CommandTree.configure(context, spec);
        spec.description(
                        "List, read, or search this CLI version's bundled documentation. No application or network is needed.",
                        "Pages are raw Markdown, even when piped; --json explicitly selects structured output.")
                .footer("Examples: bootui docs cli", "          bootui docs --search \"blocking sensor\" --json");
        spec.positional(new CliEngine.Positional("<topic>", false, "", value -> command.topic = value));
        spec.addOption(CliEngine.Option.string(
                "--search",
                "<text>",
                "Case-insensitive literal search; prints file and one-based source line.",
                value -> command.search = value));
        root.addSubcommand(spec);
    }

    @Override
    public Integer call() throws IOException {
        if (topic != null && search != null) {
            throw new IllegalArgumentException("Choose a topic or --search, not both.");
        }
        Map<String, JsonValue> result = new LinkedHashMap<>();
        result.put("version", JsonValue.of(BootUiCli.version()));
        boolean json = context.options().explicitJson();
        if (search != null) {
            if (search.isBlank()) {
                throw new IllegalArgumentException("--search must not be blank.");
            }
            String needle = search.toLowerCase(Locale.ROOT);
            List<JsonValue> matches = new ArrayList<>();
            for (Topic page : TOPICS) {
                List<String> lines = page.content().lines().toList();
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (line.toLowerCase(Locale.ROOT).contains(needle)) {
                        Map<String, JsonValue> match = new LinkedHashMap<>();
                        match.put("topic", JsonValue.of(page.id()));
                        match.put("file", JsonValue.of(page.file()));
                        match.put("line", JsonValue.of(i + 1L));
                        match.put("text", JsonValue.of(line));
                        matches.add(JsonValue.object(match));
                        if (!json) {
                            context.out().println(page.file() + ":" + (i + 1) + ":" + line);
                        }
                    }
                }
            }
            result.put("query", JsonValue.of(search));
            result.put("matches", JsonValue.array(matches));
        } else if (topic != null) {
            Topic page = TOPICS.stream()
                    .filter(value -> value.id().equals(topic))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Unknown documentation topic: " + topic + ". Run 'bootui docs' to list topics."));
            String content = page.content();
            result.put("topic", JsonValue.of(page.id()));
            result.put("file", JsonValue.of(page.file()));
            result.put("content", JsonValue.of(content));
            if (!json) {
                context.out().print(content);
            }
        } else {
            result.put(
                    "topics", JsonValue.array(TOPICS.stream().map(Topic::json).toList()));
            if (!json) {
                context.out().println("Bundled documentation for bootui " + BootUiCli.version() + ":");
                for (Topic page : TOPICS) {
                    context.out().println(page.id() + " - " + page.description());
                }
            }
        }
        if (json) {
            context.out().println(JsonValue.object(result).toJson());
        }
        context.out().flush();
        return ExitCodes.SUCCESS;
    }

    private static List<Topic> topics() {
        List<Topic> topics = new ArrayList<>();
        topics.add(new Topic("cli", "CLI.md", "Command line", "CLI installation, commands, output, and exit codes"));
        topics.add(
                new Topic("properties", "PROPERTIES.md", "Properties", "Configuration properties and safety controls"));
        topics.add(new Topic("setup", "SETUP.md", "Setup", "Application installation and activation"));
        topics.add(new Topic(
                "setup-activation",
                "setup/activation.md",
                "Activation and safety",
                "Activation rules, localhost guard, and value exposure"));
        topics.add(new Topic(
                "setup-webflux",
                "setup/webflux.md",
                "Spring WebFlux setup",
                "Spring WebFlux setup and reactive runtime behavior"));
        topics.add(new Topic(
                "setup-quarkus",
                "setup/quarkus.md",
                "Quarkus setup",
                "Quarkus 3 and Quarkus 4 setup, dev mode, and native console"));
        topics.add(new Topic(
                "setup-standalone",
                "setup/standalone.md",
                "Plain Java setup",
                "Plain Java development entry point, activation, and local discovery"));
        topics.add(new Topic(
                "setup-java-agent",
                "setup/java-agent.md",
                "Java agent setup",
                "Attaching the optional BootUI Java agent"));
        topics.add(new Topic(
                "setup-build-tools",
                "setup/build-tools.md",
                "Maven and Gradle setup",
                "Maven and Gradle project detection, offline checks, and Maven build recordings"));
        topics.add(new Topic(
                "setup-environments",
                "setup/environments.md",
                "Non-standard runtimes",
                "Docker, WSL, dev containers, port forwarding, and custom mounts"));
        topics.add(new Topic(
                "setup-troubleshooting",
                "setup/troubleshooting.md",
                "Troubleshooting",
                "Diagnosing missing panels, 403s, and startup issues"));
        topics.add(new Topic(
                "ai-agents", "AI-AGENTS.md", "AI agents", "Agent skills, MCP tools, and diagnostic workflows"));
        topics.add(new Topic("ci", "CI.md", "Continuous integration", "CI setup and assessment workflows"));
        topics.add(new Topic(
                "ci-framework-tests",
                "ci/framework-tests.md",
                "Framework-managed CI tests",
                "CiCollection lifecycle windows for @SpringBootTest and @QuarkusTest"));
        topics.add(new Topic(
                "ci-reference",
                "ci/reference.md",
                "CI reference",
                "Strict CI policy schema, CLI options, exit codes, and SARIF/baseline contracts"));
        topics.add(new Topic(
                "framework-support",
                "FRAMEWORK-SUPPORT.md",
                "Framework support",
                "Capability availability by application stack"));
        for (String feature : List.of(
                "advisors",
                "configuration",
                "database",
                "developer-tools",
                "diagnostics",
                "java-agent",
                "live-activity",
                "runtime",
                "runtime-insights",
                "scorecard",
                "security",
                "services")) {
            topics.add(new Topic(
                    feature, "features/" + feature + ".md", feature, "Feature guide: " + feature.replace('-', ' ')));
        }
        topics.add(new Topic("features", "features/README.md", "Features", "Panel groups and shared behavior"));
        for (String check : List.of(
                "ARCHITECTURE",
                "BUILD",
                "CRAC-READINESS",
                "DATABASE-ADVISOR",
                "GRAALVM-READINESS",
                "HIBERNATE",
                "JVM-TUNING",
                "MEMORY",
                "PENTEST",
                "QUARKUS-ADVISOR",
                "QUARKUS",
                "REST-API",
                "SECURITY",
                "SPRING",
                "VULNERABILITIES")) {
            String id = check.toLowerCase(Locale.ROOT) + "-checks";
            topics.add(new Topic(
                    id,
                    check + "-CHECKS.md",
                    check + " checks",
                    "Check reference: " + check.toLowerCase(Locale.ROOT).replace('-', ' ')));
        }
        return List.copyOf(topics);
    }
}
