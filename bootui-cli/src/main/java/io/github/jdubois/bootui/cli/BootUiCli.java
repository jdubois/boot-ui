package io.github.jdubois.bootui.cli;

import io.github.jdubois.bootui.client.BootUiClient;
import io.github.jdubois.bootui.client.BootUiClientOptions;
import java.io.PrintWriter;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;

public final class BootUiCli {

    private BootUiCli() {}

    public static void main(String[] args) {
        PrintWriter out = new PrintWriter(System.out, true, java.nio.charset.StandardCharsets.UTF_8);
        PrintWriter err = new PrintWriter(System.err, true, java.nio.charset.StandardCharsets.UTF_8);
        int exitCode = run(args, System.getenv(), System.console() != null, out, err);
        out.flush();
        err.flush();
        System.exit(exitCode);
    }

    public static int run(
            String[] args, Map<String, String> environment, boolean terminal, PrintWriter out, PrintWriter err) {
        return run(args, environment, terminal, out, err, BootUiClient::new, BootUiClient::direct);
    }

    static int run(
            String[] args,
            Map<String, String> environment,
            boolean terminal,
            PrintWriter out,
            PrintWriter err,
            Function<BootUiClientOptions, BootUiClient> clients) {
        return run(args, environment, terminal, out, err, clients, clients);
    }

    static int run(
            String[] args,
            Map<String, String> environment,
            boolean terminal,
            PrintWriter out,
            PrintWriter err,
            Function<BootUiClientOptions, BootUiClient> clients,
            Function<BootUiClientOptions, BootUiClient> directClients) {
        // Everything after the explicit separator belongs to Maven, including its own @files and switches.
        if (args.length >= 3 && args[0].equals("maven") && args[1].equals("observe") && args[2].equals("--")) {
            return MavenCommand.observe(Arrays.copyOfRange(args, 3, args.length), out, err);
        }
        CliContext context =
                new CliContext(ToolManifest.bundled(), environment, terminal, out, err, clients, directClients);
        CliEngine.Spec root = CommandTree.build(context).version("bootui " + version());

        UpdateCheck[] updateCheck = new UpdateCheck[1];
        int exitCode = CliEngine.execute(
                root, args, environment, out, err, ignored -> context.options().verbose(), () -> {
                    updateCheck[0] = UpdateCheck.create(version(), environment, updateCheckTerminal(args, terminal));
                    updateCheck[0].startRefreshIfDue();
                });
        if (updateCheck[0] != null) {
            updateCheck[0].report(err);
            updateCheck[0].awaitRefresh();
        }
        return exitCode;
    }

    static String version() {
        String version = BootUiCli.class.getPackage().getImplementationVersion();
        return version == null ? "dev" : version;
    }

    static boolean updateCheckTerminal(String[] args, boolean terminal) {
        return terminal
                && !Arrays.asList(args).contains("ci")
                && Arrays.stream(args).noneMatch(argument -> argument.startsWith("@"));
    }
}
