package io.github.jdubois.bootui.standalone;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.engine.cli.CliService;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.support.BootUiThreads;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** One listener's discovery file. The shutdown hook owns no server, worker or application state. */
final class StandaloneLease implements AutoCloseable {
    private static final int MAX_LEASE_BYTES = 16 * 1024;

    private Path file;
    private String runId;
    private Thread hook;

    void publish(StandaloneSettings settings, StandaloneHandler handler, String baseUrl) {
        var source = settings.source();
        if (!handler.cliEnabled() || !source.flag("bootui.cli.instance-discovery.enabled", true)) return;

        // The CLI ignores files over 16 KiB. Reserve room for the bounded application name and metadata.
        if (settings.apiPath().length() > MAX_LEASE_BYTES - 1024) return;
        Path directory = instancesDirectory(source);
        if (directory == null) return;
        directory = directory.toAbsolutePath().normalize();
        var run = handler.run();
        runId = run.id();
        // The engine's instance id (and therefore the filename) is shared with any framework in this JVM.
        synchronized (CliService.class) {
            if (!Files.notExists(directory.resolve(RunIdentity.instanceId() + ".json"), NOFOLLOW_LINKS)) return;
            file = CliService.writeInstanceLease(
                    run, settings.applicationName(), "Plain Java", baseUrl, settings.apiPath(), directory.toString());
        }
        if (file == null) return;

        try {
            hook = BootUiThreads.newDaemonThread("bootui-lease-cleanup", this::delete, BootUiThreads.ENGINE_LOADER);
            Runtime.getRuntime().addShutdownHook(hook);
        } catch (IllegalStateException | SecurityException unavailable) {
            // Already shutting down, or the host disallows hooks. Don't leave an unowned lease.
            hook = null;
            delete();
        }
    }

    private static Path instancesDirectory(StandaloneSettings.Source source) {
        String configured = source.get("bootui.cli.instances-dir", "");
        if (configured.isBlank()) configured = source.get("bootui.cli.instance-discovery.instances-dir", "");
        if (!configured.isBlank()) return Path.of(configured.trim());
        String home = source.environment().apply("BOOTUI_HOME");
        if (home != null && !home.isBlank()) return Path.of(home.trim(), "instances");
        String userHome = source.properties().apply("user.home");
        return userHome == null || userHome.isBlank() ? null : Path.of(userHome.trim(), ".bootui", "instances");
    }

    @Override
    public void close() {
        if (hook != null) {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException | SecurityException unavailable) {
                // The hook may already be running alongside an explicit close.
            }
        }
        delete();
    }

    private void delete() {
        synchronized (CliService.class) {
            if (file == null) return;
            if (owned(file)) CliService.deleteInstanceLease(file);
            file = null;
        }
    }

    private boolean owned(Path current) {
        try {
            // A framework may have replaced our file since publication. Only unlink our own run.
            if (!Files.isRegularFile(current, NOFOLLOW_LINKS)) return false;
            byte[] bytes;
            try (var in = Files.newInputStream(current, NOFOLLOW_LINKS)) {
                bytes = in.readNBytes(MAX_LEASE_BYTES + 1);
            }
            if (bytes.length > MAX_LEASE_BYTES) return false;
            var lease = JsonValue.parseStrict(new String(bytes, UTF_8));
            return runId.equals(lease.get("runId").asString(null));
        } catch (IOException | JsonParseException | SecurityException unavailable) {
            System.getLogger(StandaloneLease.class.getName())
                    .log(
                            System.Logger.Level.DEBUG,
                            "Could not verify ownership of the BootUI discovery lease",
                            unavailable);
            return false;
        }
    }
}
