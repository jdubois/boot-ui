package io.github.jdubois.bootui.standalone;

import com.sun.net.httpserver.HttpServer;
import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.javaagent.AgentBridgeAccess;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.engine.support.BootUiThreads;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** The explicitly enabled, development-only console in a plain Java process. */
public final class BootUi implements AutoCloseable {
    private static BootUi active;

    private final HttpServer server;
    private final ExecutorService workers;
    private final StandaloneHandler handler;
    private final URI url;
    private final StandaloneLease lease;

    private BootUi(
            HttpServer server, ExecutorService workers, StandaloneHandler handler, URI url, StandaloneLease lease) {
        this.server = server;
        this.workers = workers;
        this.handler = handler;
        this.url = url;
        this.lease = lease;
    }

    /**
     * Starts one loopback listener per class loader. Use in a development entry point only.
     * An inactive handle has an empty {@link #url()} and is safe to close.
     *
     * @throws IllegalArgumentException if enabled with invalid settings
     * @throws IllegalStateException if already running or the runtime is unsupported
     * @throws IOException if the UI cannot be loaded or the listener cannot start
     */
    public static BootUi start() throws IOException {
        return start(StandaloneSettings.system());
    }

    /** Entry point for the CLI's isolated child JVM, not a classpath activation hook. */
    public static BootUi startForLaunch(Path marker) throws IOException {
        if (!StandaloneSettings.isolated() || !marker.toString().equals(System.getenv("BOOTUI_RUN_DIRECTORY")))
            throw new IllegalArgumentException("Expected the bootui run launch directory.");
        var launch = LaunchSignal.read(marker);
        var settings = StandaloneSettings.launched(launch);
        var console = start(settings);
        boolean reported = false;
        try {
            var status = new Properties();
            if (settings.enabled()) {
                status.setProperty("baseUrl", "http://" + console.url.getRawAuthority());
                status.setProperty("apiPath", settings.apiPath());
                status.setProperty("uiPath", settings.path());
                status.setProperty("instanceId", RunIdentity.instanceId());
                status.setProperty("mcp", Boolean.toString(console.handler.mcpEnabled()));
                status.setProperty("agent", AgentBridgeAccess.locate().present() ? "DORMANT" : "NOT_ATTACHED");
            } else {
                status.setProperty("reason", "STANDALONE_DISABLED");
            }
            launch.ready(settings.enabled(), status);
            reported = true;
            return console;
        } finally {
            if (!reported) console.close();
        }
    }

    static BootUi start(StandaloneSettings settings) throws IOException {
        return start(settings, null);
    }

    static synchronized BootUi start(StandaloneSettings settings, StandaloneHttp http) throws IOException {
        if (!settings.enabled()) {
            return new BootUi(null, null, null, null, null);
        }
        if (active != null) {
            throw new IllegalStateException("The standalone BootUI console is already running");
        }
        if (System.getProperty("org.graalvm.nativeimage.imagecode") != null
                || ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                        .anyMatch(arg -> arg.startsWith("-XX:AOTCache=") || arg.startsWith("-XX:AOTCacheOutput="))) {
            throw new IllegalStateException("Standalone BootUI requires a development JVM without an AOT cache");
        }
        // Blocking tool calls must not queue cancellation and status requests behind the calls they control.
        var workers = new ThreadPoolExecutor(
                0,
                2 * McpProtocol.DEFAULT_MAX_CONCURRENT_CALLS + 2,
                30,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                BootUiThreads.daemonFactory("bootui-http-", BootUi.class.getClassLoader()),
                new ThreadPoolExecutor.CallerRunsPolicy());
        HttpServer server = HttpServer.create();
        StandaloneHandler handler = null;
        var lease = new StandaloneLease();
        boolean started = false;
        try {
            handler = new StandaloneHandler(settings, http);
            server.setExecutor(workers);
            server.createContext("/", handler);
            server.bind(new InetSocketAddress("127.0.0.1", settings.port()), 16);
            var bound = server.getAddress();
            String baseUrl = "http://" + bound.getAddress().getHostAddress() + ":" + bound.getPort();
            URI url = URI.create(baseUrl + settings.path() + "/");
            startDispatcher(server);
            lease.publish(settings, handler, baseUrl);
            if (settings.showBanner() && settings.source().launch() == null) {
                String banner = "BootUI is available at " + url;
                // Premain must not initialize the host's logging formatter or its default time zone.
                if (StandaloneSettings.isolated()) System.err.println("[BootUI agent] " + banner);
                else System.getLogger(BootUi.class.getName()).log(System.Logger.Level.INFO, banner);
            }
            active = new BootUi(server, workers, handler, url, lease);
            started = true;
            return active;
        } finally {
            if (!started) {
                lease.close();
                server.stop(0);
                workers.shutdownNow();
                if (handler != null) handler.close();
            }
        }
    }

    // HttpServer's dispatcher inherits the daemon flag of the thread that calls start(), not of the executor.
    private static void startDispatcher(HttpServer server) throws IOException {
        try {
            CompletableFuture.runAsync(
                            server::start,
                            task -> BootUiThreads.newDaemonThread(
                                            "bootui-listener", task, BootUi.class.getClassLoader())
                                    .start())
                    .join();
        } catch (CompletionException ex) {
            throw new IOException("Could not start BootUI", ex.getCause());
        }
    }

    /** Actual browser URL, including the assigned port, or empty when not enabled. */
    public Optional<URI> url() {
        return Optional.ofNullable(url);
    }

    @Override
    public void close() {
        synchronized (BootUi.class) {
            if (active == this) {
                lease.close();
                server.stop(0);
                workers.shutdownNow();
                active = null;
                handler.close();
            }
        }
    }
}
