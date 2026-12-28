package io.github.jdubois.bootui.standalone;

import com.sun.net.httpserver.HttpServer;
import io.github.jdubois.bootui.engine.support.BootUiThreads;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** The explicitly enabled, development-only console in a plain Java process. */
public final class BootUi implements AutoCloseable {
    private static BootUi active;

    private final HttpServer server;
    private final ExecutorService workers;
    private final StandaloneHandler handler;
    private final URI url;

    private BootUi(HttpServer server, ExecutorService workers, StandaloneHandler handler, URI url) {
        this.server = server;
        this.workers = workers;
        this.handler = handler;
        this.url = url;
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

    static synchronized BootUi start(StandaloneSettings settings) throws IOException {
        if (!settings.enabled()) {
            return new BootUi(null, null, null, null);
        }
        if (active != null) {
            throw new IllegalStateException("The standalone BootUI console is already running");
        }
        if (System.getProperty("org.graalvm.nativeimage.imagecode") != null
                || ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                        .anyMatch(arg -> arg.startsWith("-XX:AOTCache=") || arg.startsWith("-XX:AOTCacheOutput="))) {
            throw new IllegalStateException("Standalone BootUI requires a development JVM without an AOT cache");
        }
        var workers = new ThreadPoolExecutor(
                2,
                2,
                0,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16),
                BootUiThreads.daemonFactory("bootui-http-", BootUi.class.getClassLoader()),
                new ThreadPoolExecutor.CallerRunsPolicy());
        HttpServer server = HttpServer.create();
        StandaloneHandler handler = null;
        boolean started = false;
        try {
            handler = new StandaloneHandler(settings);
            server.setExecutor(workers);
            server.createContext("/", handler);
            server.bind(new InetSocketAddress("127.0.0.1", settings.port()), 16);
            var bound = server.getAddress();
            URI url = URI.create(
                    "http://" + bound.getAddress().getHostAddress() + ":" + bound.getPort() + settings.path() + "/");
            startDispatcher(server);
            if (settings.showBanner()) {
                System.getLogger(BootUi.class.getName()).log(System.Logger.Level.INFO, "BootUI is available at " + url);
            }
            active = new BootUi(server, workers, handler, url);
            started = true;
            return active;
        } finally {
            if (!started) {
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
                server.stop(0);
                workers.shutdownNow();
                active = null;
                handler.close();
            }
        }
    }
}
