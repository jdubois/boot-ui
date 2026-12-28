package io.github.jdubois.bootui.cli;

import io.github.jdubois.bootui.client.BootUiClient;
import io.github.jdubois.bootui.client.BootUiClientException;
import io.github.jdubois.bootui.client.BootUiClientOptions;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

final class RunCommand {
    private final CliContext context;
    private boolean noAgent;
    private boolean noMcp;
    private boolean tailscale;
    private boolean noTailscale;
    private String off;

    private RunCommand(CliContext context) {
        this.context = context;
    }

    static void add(CliContext context, CliEngine.Spec root) {
        RunCommand run = new RunCommand(context);
        root.addSubcommand(CliEngine.Spec.command("run", run::launch)
                .standardHelpOptions()
                .description(
                        "Launch a trusted Spring Boot 4 or Quarkus web application from source.",
                        "Run in the application module, not the Maven aggregator or a Gradle multi-project build.",
                        "Runs project build code. Enables the BootUI Java agent and local MCP server by default",
                        "for this launch only. No profile changes or build edits. Ctrl+C stops the application.")
                .footer(
                        "",
                        "No file arguments. For an executable Spring Boot 4 web JAR or WAR, use the Docker image jdubois/bootui-spring-runner.",
                        "https://www.julien-dubois.com/boot-ui/setup/environments#run-an-existing-spring-boot-jar-without-changing-its-build")
                .addOption(CliEngine.Option.flag(
                        "--no-agent", "Disable BootUI Java instrumentation.", value -> run.noAgent = value))
                .addOption(
                        CliEngine.Option.flag("--no-mcp", "Keep the local MCP server off.", value -> run.noMcp = value))
                .addOption(CliEngine.Option.flag(
                        "--tailscale",
                        "Share the entire dev app via foreground Tailscale Serve on HTTPS 8443. Requires configured access and allowed users.",
                        value -> run.tailscale = value))
                .addOption(CliEngine.Option.flag(
                        "--no-tailscale",
                        "Keep Tailscale access off for this launch, without changing routes.",
                        value -> run.noTailscale = value))
                .addOption(CliEngine.Option.string(
                        "--off",
                        "<run-id>",
                        "Ask a running local launcher to stop its own Serve route.",
                        value -> run.off = value)));
    }

    private int launch() throws IOException, InterruptedException {
        if (context.options().hasExplicitUrl()
                || context.options().hasExplicitApiPath()
                || context.options().app() != null
                || context.options().explicitJson()
                || context.options().resolvedToken(java.util.Map.of()) != null) {
            throw new IOException(
                    "The local run command accepts only --no-agent, --no-mcp, --tailscale, --no-tailscale or --off.");
        }
        if (off != null) {
            if (tailscale || noTailscale || noAgent || noMcp)
                throw new IOException("Use bootui run --off <run-id> by itself.");
            TailscaleServe.requestStop(off);
            context.out().println("Requested Serve cleanup. Check the original launch terminal for confirmation.");
            return 0;
        }
        if (tailscale && noTailscale) {
            throw new IOException("Choose either --tailscale or --no-tailscale, not both.");
        }
        Path project = Path.of("").toAbsolutePath();
        String tool = buildTool(project);
        for (String variable : List.of(
                "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "MAVEN_OPTS", "MAVEN_ARGS", "GRADLE_OPTS")) {
            String value = context.environment().getOrDefault(variable, "");
            MavenRun.checkJvmArgs(value);
            if (value.contains("bootui-agent") || value.contains("spring-boot.")) {
                throw new IOException(
                        "Remove existing BootUI agent or classpath options from " + variable + " before launching.");
            }
        }
        PrintWriter out = context.out();
        out.printf(
                "BootUI run: Java agent %s; local MCP %s.%nThis launch runs project code with your permissions.%n%n",
                noAgent ? "disabled" : "requested (--no-agent to disable)",
                noMcp ? "disabled" : "requested (--no-mcp to disable)");
        out.flush();
        try (Launch launch = new Launch(project, tool, noAgent, noMcp, out)) {
            if (tailscale) {
                out.println(
                        "Tailscale Serve will share the entire application, not only BootUI. Restrict port 8443 to your own devices.");
                launch.serve = new TailscaleServe("tailscale");
            }
            launch.vetoTailscale = noTailscale;
            List<String> command = tool.equals("mvn") ? MavenRun.prepare(launch) : GradleRun.prepare(launch);
            return launch.run(command);
        }
    }

    static String buildTool(Path project) throws IOException {
        boolean maven = Files.isRegularFile(project.resolve("pom.xml"));
        boolean gradle = Files.isRegularFile(project.resolve("build.gradle"))
                || Files.isRegularFile(project.resolve("build.gradle.kts"));
        if (!maven && !gradle) {
            throw new IOException(
                    "BootUI found no pom.xml, build.gradle or build.gradle.kts here.\n"
                            + "Change to the application module containing the build file and run 'bootui run' again.\n"
                            + "Only have a Spring Boot 4 executable JAR or WAR? See 'bootui run --help' for the Docker runner.");
        }
        var settings = new java.util.HashMap<>(System.getenv());
        settings.remove("BOOTUI_RUN_DIRECTORY");
        var choice = BuildTool.detect(project, settings);
        if (choice.problem() != null) throw new IOException(choice.problem());
        if (choice.pinned()
                && !project.toRealPath().startsWith(choice.directory().toRealPath()))
            throw new IOException("The selected build root does not contain the launch project.");
        if (choice.tool() == BuildTool.MAVEN ? !maven : !gradle)
            throw new IOException("The selected build tool does not match this application module.");
        return choice.tool() == BuildTool.MAVEN ? "mvn" : "gradle";
    }

    static final class Launch implements AutoCloseable {
        final Path project;
        final Path mavenBase;
        private final List<String> executable;
        private final PrintWriter out;
        private final Thread shutdown;
        private Process child;
        private TailscaleServe serve;
        private ProcessHandle sharedApplication;
        private boolean vetoTailscale;
        private MavenObservation observation;
        private final Path launchRoot;
        private final boolean mavenLaunch;
        private volatile List<ProcessHandle> owned = List.of();
        private boolean closed;
        final Path work;
        final Path marker;
        final boolean agent;
        final boolean mcp;

        Launch(Path project, String tool, boolean noAgent, boolean noMcp, PrintWriter out) throws IOException {
            this(project, tool, noAgent, noMcp, out, null);
        }

        Launch(Path project, String tool, boolean noAgent, boolean noMcp, PrintWriter out, String requested)
                throws IOException {
            this.project = project;
            this.out = out;
            this.agent = !noAgent;
            this.mcp = !noMcp;
            boolean maven = tool.equals("mvn");
            mavenLaunch = maven && requested == null;
            launchRoot = mavenLaunch && Files.isRegularFile(project.resolve("pom.xml"), LinkOption.NOFOLLOW_LINKS)
                    ? MavenCommand.commandRoot(project, System.getenv(), out)
                    : null;
            mavenBase = mavenLaunch ? MavenRun.baseDirectory(project) : project;
            boolean windows =
                    System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
            executable = requested == null
                    ? executable(mavenBase, tool, windows)
                    : observedExecutable(project, requested, windows);
            work = Files.createTempDirectory("bootui-run-");
            marker = work.resolve("launch");
            shutdown = new Thread(this::close, "bootui-run-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
        }

        static List<String> observedExecutable(Path project, String requested, boolean windows) {
            boolean system = requested.equals("mvn") || requested.equals("mvn.cmd");
            String command = system
                    ? "mvn"
                    : project.resolve(windows ? "mvnw.cmd" : "mvnw").toString();
            return windows ? List.of("cmd.exe", "/d", "/v:off", "/c", system ? "mvn.cmd" : command) : List.of(command);
        }

        static List<String> executable(Path project, String tool, boolean windows) {
            String suffix = windows ? (tool.equals("mvn") ? ".cmd" : ".bat") : "";
            String wrapper = tool + "w" + suffix;
            boolean present = Files.exists(project.resolve(wrapper), LinkOption.NOFOLLOW_LINKS);
            if (windows) {
                return List.of(
                        "cmd.exe",
                        "/d",
                        "/v:off",
                        "/c",
                        present ? project.resolve(wrapper).toString() : tool + suffix);
            }
            return List.of(present ? project.resolve(wrapper).toString() : tool);
        }

        String mavenCommand() {
            boolean windows = executable.get(0).equals("cmd.exe");
            String command = executable.get(executable.size() - 1);
            if (!Path.of(command).isAbsolute()) return command;
            Path relative = project.relativize(Path.of(command));
            return relative.getParent() == null ? (windows ? ".\\" : "./") + relative : relative.toString();
        }

        static void checkWrapperArguments(boolean windows, List<String> arguments) throws IOException {
            if (windows && arguments.stream().anyMatch(argument -> argument.matches("(?s).*[&|<>^%!\"()\\r\\n].*"))) {
                throw new IOException(
                        "Cannot safely pass shell metacharacters to a Windows build wrapper. Use simple paths or the development starter.");
            }
        }

        private synchronized Process start(List<String> arguments) throws IOException {
            if (closed) {
                throw new IOException("BootUI launch cancelled.");
            }
            List<String> command = new ArrayList<>(executable);
            // A direct run/dev goal must start a process even after a cache hit. Leave observed commands untouched.
            if (mavenLaunch) command.add("-Dmaven.build.cache.cacheSingleGoal=false");
            command.addAll(arguments);
            checkWrapperArguments(executable.get(0).equals("cmd.exe"), command);
            ProcessBuilder builder =
                    new ProcessBuilder(command).directory(project.toFile()).inheritIO();
            if (arguments.contains("-f")) {
                // Maven 3 launchers honor this; Maven 4 uses the private .mvn beside the alternate POM.
                builder.environment().putIfAbsent("MAVEN_BASEDIR", mavenBase.toString());
            }
            if (Files.isDirectory(marker)) {
                builder.environment().remove(BuildTool.MAVEN.launchKey);
                builder.environment().remove(BuildTool.GRADLE.launchKey);
                var tool = mavenLaunch ? BuildTool.MAVEN : BuildTool.GRADLE;
                builder.environment()
                        .put(tool.launchKey, project.toAbsolutePath().toString());
                builder.environment()
                        .put("BOOTUI_RUN_DIRECTORY", marker.toRealPath().toString());
            }
            try {
                child = builder.start();
            } catch (IOException failure) {
                Path program = Path.of(executable.get(executable.size() - 1));
                String hint = program.isAbsolute()
                        ? "Check that the project wrapper exists and is executable. BootUI will not bypass a broken wrapper."
                        : "Install the build tool on PATH or restore the project wrapper.";
                throw new IOException("BootUI could not start " + program.getFileName() + ". " + hint, failure);
            }
            return child;
        }

        void resolve(List<String> arguments) throws IOException, InterruptedException {
            Process build = start(arguments);
            if (build.waitFor() != 0) {
                String next = mavenLaunch
                        ? "Check Maven's first error above. If a sibling dependency is missing, run Maven install from the project root, then retry from the app module."
                        : "Check Gradle's 'What went wrong' above. Verify the project builds with its usual Gradle task before retrying.";
                throw new IOException(
                        "BootUI could not prepare the application (exit " + build.exitValue() + ").\n" + next);
            }
        }

        int observe(List<String> arguments) throws IOException, InterruptedException {
            observation = MavenObservation.begin(
                    project,
                    MavenCommand.commandRoot(project, System.getenv(), out),
                    work,
                    arguments,
                    out,
                    executable.get(0).equals("cmd.exe"));
            return finish(start(observation.arguments(arguments)).waitFor());
        }

        private synchronized int finish(int code) {
            if (observation != null) {
                try {
                    observation.finish(
                            closed || code == 130 || code == 143 ? "INTERRUPTED" : code == 0 ? "SUCCESS" : "FAILED",
                            out);
                } catch (IOException failure) {
                    out.println("Cannot finalize Maven observation. Maven exited with status " + code + ".");
                }
            }
            return code;
        }

        int run(List<String> arguments) throws IOException, InterruptedException {
            if (launchRoot != null) {
                MavenCommand.preflight(launchRoot, out);
                try {
                    observation = MavenObservation.begin(
                            project,
                            launchRoot,
                            work,
                            arguments,
                            out,
                            executable.get(0).equals("cmd.exe"));
                    arguments = observation.arguments(arguments);
                    out.println("Recording launch timings for Maven Dashboard.");
                } catch (IOException unavailable) {
                    out.println("Build observation unavailable: " + unavailable.getMessage());
                }
            }
            Path meta = Files.createDirectories(marker.resolve("META-INF"));
            String constraint =
                    serve != null ? "tailscale=" + serve.host() + "\n" : vetoTailscale ? "tailscale=OFF\n" : "";
            Files.writeString(
                    meta.resolve("bootui-run.properties"),
                    "launcherPid=" + ProcessHandle.current().pid() + "\nagent=" + agent + "\nmcp=" + mcp + "\n"
                            + constraint);
            Process build = start(arguments);
            Path ready = work.resolve("bootui-ready.properties");
            long started = System.nanoTime();
            boolean warned = false;
            boolean acknowledged = false;
            while (!build.waitFor(acknowledged ? 1000 : 200, TimeUnit.MILLISECONDS)) {
                if (sharedApplication != null && !sharedApplication.isAlive()) {
                    throw new IOException("The application shared by this launch exited. Stopping Serve.");
                }
                if (serve != null && serve.stopRequested(work)) {
                    serve.close();
                    sharedApplication = null;
                    out.println(
                            "Stopped this launch's Serve route. The access setting stays locked until the application exits.");
                    out.flush();
                }
                if (serve != null) serve.checkRunning();
                if (!acknowledged) {
                    owned = build.descendants().toList();
                }
                if (Files.isRegularFile(ready, LinkOption.NOFOLLOW_LINKS)) {
                    Path current =
                            Files.move(ready, work.resolve("current.properties"), StandardCopyOption.REPLACE_EXISTING);
                    report(current, build);
                    acknowledged = true;
                }
                if (!acknowledged
                        && !warned
                        && System.nanoTime() - started >= Duration.ofMinutes(3).toNanos()) {
                    warned = true;
                    out.println(
                            "BootUI is still unverified. Waiting for the build and application startup. Ctrl+C stops this run.");
                }
            }
            if (build.exitValue() == 0 && !acknowledged && !Files.exists(ready)) {
                finish(1);
                throw new IOException(
                        "The build exited without launching BootUI. Check that the selected module's run task starts a web server and was not skipped or restored from cache.");
            }
            return finish(build.exitValue());
        }

        private void report(Path ready, Process build) throws IOException, InterruptedException {
            Properties status = new Properties();
            try (InputStream in = Files.newInputStream(ready, LinkOption.NOFOLLOW_LINKS)) {
                status.load(in);
            }
            long pid = Long.parseLong(status.getProperty("pid"));
            owned = build.descendants().toList();
            if (owned.stream().noneMatch(process -> process.pid() == pid)) {
                throw new IOException("BootUI acknowledgement did not come from the launched application.");
            }
            if ((serve != null && !"LOCKED".equals(status.getProperty("tailscale")))
                    || (vetoTailscale && !"VETOED".equals(status.getProperty("tailscale")))) {
                throw new IOException(
                        "BootUI did not confirm the requested Tailscale policy. Check the configuration and integration version.");
            }
            if ("false".equals(status.getProperty("active"))) {
                String reason =
                        switch (status.getProperty("reason", "")) {
                            case "QUARKUS_LAUNCH_REFUSED" ->
                                throw new IOException(
                                        "Quarkus launch refused. Check bootui.enabled, profiles and local-only access settings.");
                            case "EXPLICIT_OFF" ->
                                "bootui.enabled is OFF. For local development, check the setting in the active configuration.";
                            case "DISABLED_PROFILE" ->
                                "A disabled profile is in use. Restart with only the intended local development profiles.";
                            case "INVALID_CONFIGURATION" ->
                                "Invalid bootui.enabled setting. Use AUTO for normal development activation.";
                            default ->
                                "No eligible development profile. Check the active and default profiles against bootui.enabled-profiles.";
                        };
                out.println("BootUI is inactive. " + reason + "\nThe application can still run. Ctrl+C stops it.");
                return;
            }
            if (!"true".equals(status.getProperty("active"))
                    || !status.getProperty("mcp", "").matches("true|false")
                    || !status.getProperty("agent", "").matches("[A-Z_]{1,40}")) {
                throw new IOException("Invalid BootUI launch status. Check the starter version.");
            }
            String state = status.getProperty("agent", "unverified");
            boolean enabled = "true".equals(status.getProperty("mcp"));
            if ((!mcp && enabled) || (!agent && "ARMED".equals(state))) {
                throw new IOException(
                        "The application did not honor the requested BootUI opt-out. Check existing agent and MCP settings.");
            }
            out.println("Java agent: " + (agent ? state : "disabled"));
            String base = BootUiInstances.validateLoopbackBaseUrl(status.getProperty("baseUrl"));
            String api = BootUiInstances.validateApiPath(status.getProperty("apiPath"));
            String ui = BootUiInstances.validateApiPath(status.getProperty("uiPath"));
            String id = status.getProperty("instanceId");
            if (base == null || api == null || ui == null || id == null || !id.matches("[a-zA-Z0-9_-]{1,64}")) {
                if (serve != null) throw new IOException("Cannot share an unverified BootUI application.");
                out.println("BootUI URL unverified. Check local discovery and the application's startup log.");
                out.println("MCP: " + (enabled ? "enabled, URL unverified" : "disabled"));
                return;
            }
            Duration timeout = Duration.ofSeconds(5);
            if (serve != null) {
                var uri = java.net.URI.create(base);
                if (!"http".equals(uri.getScheme()))
                    throw new IOException("Managed Serve requires a local HTTP listener.");
                base = "http://127.0.0.1:" + uri.getPort();
            }
            try {
                BootUiInstances.verifyLoopbackAndHandshake(
                        base, api, id, "launched application", timeout, BootUiClient::direct);
                try (BootUiClient client = BootUiClient.direct(new BootUiClientOptions(base, api, null, timeout))) {
                    client.catalogBounded(4 * 1024 * 1024);
                    client.verifyConsole(ui);
                    out.println("Console: " + base + ui + "/");
                    out.println("API: " + base + api + " (instance " + id + ")");
                    if (enabled) {
                        client.verifyMcp();
                    }
                    out.println("MCP: " + (enabled ? "enabled at " + base + api + "/mcp" : "disabled"));
                    if (serve != null) {
                        sharedApplication = owned.stream()
                                .filter(process -> process.pid() == pid && process.isAlive())
                                .findFirst()
                                .orElseThrow(
                                        () -> new IOException("The verified application exited before Serve started."));
                        out.println("Tailscale: " + serve.start(base, ui));
                        out.println("Stop sharing: bootui run --off " + serve.enableStop(work));
                    }
                }
            } catch (BootUiClientException unverified) {
                if (serve != null) throw new IOException("Cannot share an unverified BootUI application.", unverified);
                out.println("BootUI startup could not be verified. Check local access, TLS, paths and panel settings.");
                out.println("MCP: " + (enabled ? "enabled, connection unverified" : "disabled"));
            }
            out.println("Ctrl+C stops this run.");
            out.flush();
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (serve != null) {
                try {
                    serve.close();
                } catch (IOException failure) {
                    out.println("Cannot confirm Serve cleanup. Check tailscale serve status before reusing this port. "
                            + failure.getMessage());
                }
            }
            if (child != null) {
                // Retain the verified fork even if its wrapper has already exited and it has been reparented.
                var children = new LinkedHashSet<>(owned);
                child.descendants().forEach(children::add);
                children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroy);
                if (child.isAlive()) {
                    child.destroy();
                }
                try {
                    child.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                if (child.isAlive()) {
                    child.destroyForcibly();
                }
            }
            if (observation != null) {
                try {
                    observation.finish("INTERRUPTED", out);
                } catch (IOException failure) {
                    out.println("Could not finalize the Maven build observation.");
                }
            }
            try (Stream<Path> files = Files.walk(work)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException failure) {
                out.println("Cannot clean launch directory " + work + ": " + failure.getMessage());
            }
            if (Thread.currentThread() != shutdown) {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdown);
                } catch (IllegalStateException shuttingDown) {
                    // The hook is already scheduled and will observe the closed state.
                }
            }
        }
    }
}
