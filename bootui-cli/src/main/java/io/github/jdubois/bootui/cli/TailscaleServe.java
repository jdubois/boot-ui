package io.github.jdubois.bootui.cli;

import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.client.JsonValue;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Owns only the foreground Tailscale process for one verified launch. Never resets daemon configuration. */
final class TailscaleServe implements AutoCloseable {
    private static final int LIMIT = 1024 * 1024;
    private final String executable;
    private final String host;
    private Process process;
    private boolean closed;

    TailscaleServe(String executable) throws IOException, InterruptedException {
        this.executable = executable;
        var status = read("status", "--json", "--peers=false");
        String dns = status.get("Self").get("DNSName").asString("");
        if (!"Running".equals(status.get("BackendState").asString(""))
                || !dns.matches("[a-z0-9-]+(?:\\.[a-z0-9-]+)+\\.ts\\.net\\.?")) {
            throw new IOException("Tailscale is not connected or has no usable MagicDNS name.");
        }
        host = dns.endsWith(".") ? dns.substring(0, dns.length() - 1) : dns;
        requireEmpty();
    }

    String host() {
        return host;
    }

    private JsonValue configuration() throws IOException, InterruptedException {
        return read("serve", "status", "--json");
    }

    private void requireEmpty() throws IOException, InterruptedException {
        var config = configuration();
        if (!config.isObject() || config.size() != 0) {
            throw new IOException(
                    "Refusing managed Serve: existing or unknown Serve/Funnel configuration. Check tailscale serve status.");
        }
    }

    synchronized String start(String base, String ui, String api) throws IOException, InterruptedException {
        if (closed || process != null || !base.startsWith("http://127.0.0.1:")) {
            throw new IOException(
                    "Managed Serve requires one verified IPv4 loopback HTTP application without restarts.");
        }
        if (!ui.equals(BootUiInstances.validateApiPath(ui)) || !api.startsWith(ui + "/")) {
            throw new IOException(
                    "Managed Serve requires the API under the BootUI path. Use separate manual mounts instead.");
        }
        // Serve strips the mount before forwarding, so restore it in the target as well.
        String target = "http://127.0.0.1:" + URI.create(base).getPort() + ui;
        requireEmpty();
        process = new ProcessBuilder(executable, "serve", "--https=8443", "--set-path=" + ui, target)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        process.getOutputStream().close();
        long start = System.nanoTime();
        while (!process.waitFor(200, TimeUnit.MILLISECONDS)
                && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
            var config = configuration();
            if (config.isObject() && config.size() == 0) continue;
            if (!matches(config, host, ui, target)) {
                throw new IOException("Unexpected Serve or Funnel configuration. Stopping this launch.");
            }
            return "https://" + host + ":8443" + ui + "/";
        }
        throw new IOException("Could not verify foreground Serve. Check Tailscale HTTPS permissions and port 8443.");
    }

    static boolean matches(JsonValue config, String host, String ui, String target) {
        var foreground = config.get("Foreground");
        if (config.size() != 1 || !foreground.isObject() || foreground.size() != 1) return false;
        var route = foreground.get(foreground.names().get(0));
        var tcp = route.get("TCP");
        var web = route.get("Web");
        var listener = tcp.get("8443");
        var site = web.get(host + ":8443");
        var handlers = site.get("Handlers");
        var mount = handlers.get(ui);
        return route.size() == 2
                && tcp.size() == 1
                && listener.size() == 1
                && listener.get("HTTPS").asBoolean(false)
                && web.size() == 1
                && site.size() == 1
                && handlers.size() == 1
                && mount.size() == 1
                && target.equals(mount.get("Proxy").asString(null));
    }

    synchronized void checkRunning() throws IOException {
        if (!closed && process != null && !process.isAlive())
            throw new IOException("Foreground Tailscale Serve stopped.");
    }

    // Only the launcher that owns the foreground process can stop it. Never target a shared port by name.
    synchronized String enableStop(Path work) throws IOException {
        if (closed || process == null || !process.isAlive())
            throw new IOException("No running foreground Serve route.");
        Files.createFile(work.resolve("serve-active"));
        return work.getFileName().toString().substring("bootui-run-".length());
    }

    static void requestStop(String id) throws IOException {
        if (!id.matches("[0-9]{1,20}")) throw new IOException("Use the run ID printed by bootui run --tailscale.");
        Path work = Path.of(System.getProperty("java.io.tmpdir"), "bootui-run-" + id);
        Path active = work.resolve("serve-active");
        if (!Files.isDirectory(work, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(active, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("No matching local BootUI Serve launch.");
        }
        Files.move(active, work.resolve("serve-stop"));
    }

    synchronized boolean stopRequested(Path work) {
        return !closed && process != null && Files.isRegularFile(work.resolve("serve-stop"), LinkOption.NOFOLLOW_LINKS);
    }

    private JsonValue read(String... args) throws IOException, InterruptedException {
        var command = new java.util.ArrayList<>(List.of(executable));
        command.addAll(List.of(args));
        Process query = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        try {
            query.getOutputStream().close();
            var reader = new FutureTask<>(() -> query.getInputStream().readNBytes(LIMIT + 1));
            Thread thread = new Thread(reader, "bootui-tailscale-status");
            thread.setDaemon(true);
            thread.start();
            byte[] bytes = reader.get(5, TimeUnit.SECONDS);
            if (bytes.length > LIMIT || !query.waitFor(1, TimeUnit.SECONDS) || query.exitValue() != 0) {
                throw new IOException("Cannot verify Tailscale status. Check the local Tailscale CLI.");
            }
            return JsonValue.parseStrict(new String(bytes, StandardCharsets.UTF_8));
        } catch (TimeoutException | ExecutionException | JsonParseException ex) {
            throw new IOException("Cannot read a valid Tailscale status within the limit.", ex);
        } finally {
            if (query.isAlive()) query.destroyForcibly();
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        if (process == null) return;
        process.destroy();
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                if (!process.waitFor(2, TimeUnit.SECONDS))
                    throw new IOException("Could not stop the managed Serve process.");
            }
            for (int attempt = 0; attempt < 3; attempt++) {
                var config = configuration();
                if (config.isObject() && config.size() == 0) return;
                Thread.sleep(150);
            }
            throw new IOException(
                    "Serve configuration is not empty. Inspect tailscale serve status before reusing the port.");
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Serve cleanup was interrupted. Check tailscale serve status.", interrupted);
        }
    }
}
