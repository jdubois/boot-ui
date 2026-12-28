package io.github.jdubois.bootui.engine.cli;

import io.github.jdubois.bootui.engine.javaagent.AgentBridgeAccess;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;
import java.util.Set;

/** Per-invocation handshake shared by the adapters; only the immutable input belongs on a watched classpath. */
public record LaunchSignal(Path directory, boolean agent, boolean mcp, String tailscale) {
    public static final String MARKER = "META-INF/bootui-run.properties";

    public LaunchSignal(Path directory, boolean agent, boolean mcp) {
        this(directory, agent, mcp, null);
    }

    public static LaunchSignal read(Path directory) throws IOException {
        Path marker = directory.resolve(MARKER);
        if (!directory.isAbsolute() || directory.getParent() == null || !directory.equals(directory.toRealPath())) {
            throw new IllegalArgumentException("Invalid launch directory");
        }
        Properties values = new Properties() {
            @Override
            public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate launch setting");
                }
                return super.put(key, value);
            }
        };
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(marker.getParent())
                || Files.size(marker) > 1024) {
            throw new IllegalArgumentException("Invalid launch file");
        }
        try (var in = Files.newInputStream(marker, LinkOption.NOFOLLOW_LINKS)) {
            values.load(in);
        }
        String tailscale = values.getProperty("tailscale");
        if (!values.keySet()
                        .equals(
                                tailscale == null
                                        ? Set.of("launcherPid", "agent", "mcp")
                                        : Set.of("launcherPid", "agent", "mcp", "tailscale"))
                || (tailscale != null
                        && !tailscale.equals("OFF")
                        && !tailscale.matches("[a-z0-9-]+(?:\\.[a-z0-9-]+)+\\.ts\\.net"))
                || !values.getProperty("launcherPid").matches("[1-9][0-9]{0,18}")
                || !values.getProperty("agent").matches("true|false")
                || !values.getProperty("mcp").matches("true|false")) {
            throw new IllegalArgumentException("Invalid launch settings");
        }
        long launcherPid = Long.parseLong(values.getProperty("launcherPid"));
        ProcessHandle current = ProcessHandle.current();
        ProcessHandle parent = current.parent().orElse(null);
        while (parent != null && parent.pid() != launcherPid) {
            parent = parent.parent().orElse(null);
        }
        if (parent == null || !parent.isAlive()) {
            throw new IllegalArgumentException("No live bootui run launcher");
        }
        // A child JVM inheriting the application classpath must not inherit its opt-in. DevTools restarts
        // in the original JVM may reuse it.
        Path owner = directory.resolveSibling("bootui-run.pid");
        String pid = Long.toString(current.pid());
        try {
            Files.writeString(owner, pid, StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException ex) {
            if (!Files.isRegularFile(owner, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(owner) > 19
                    || !pid.equals(Files.readString(owner))) {
                throw new IllegalArgumentException("Launch signal belongs to another JVM");
            }
        }
        if ("false".equals(values.getProperty("agent"))
                && AgentBridgeAccess.locate().present()) {
            throw new IllegalStateException(
                    "An existing BootUI Java agent conflicts with --no-agent. Remove it from the application's JVM options.");
        }
        return new LaunchSignal(
                directory,
                Boolean.parseBoolean(values.getProperty("agent")),
                Boolean.parseBoolean(values.getProperty("mcp")),
                tailscale);
    }

    public void ready(boolean active, Properties status) {
        status.setProperty("pid", Long.toString(ProcessHandle.current().pid()));
        status.setProperty("active", Boolean.toString(active));
        try {
            Path pending = Files.createTempFile(directory.getParent(), ".bootui-ready-", ".tmp");
            try {
                try (var out = Files.newOutputStream(pending)) {
                    status.store(out, null);
                }
                Files.move(
                        pending,
                        directory.resolveSibling("bootui-ready.properties"),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Could not report readiness to bootui run", ex);
        }
    }
}
