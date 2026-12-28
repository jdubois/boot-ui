package io.github.jdubois.bootui.standalone;

import io.github.jdubois.bootui.engine.correlation.RequestIds;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.safety.BootUiInternalMount;
import io.github.jdubois.bootui.engine.web.CapturedHttpExchange;
import io.github.jdubois.bootui.engine.web.HttpExchangeBuffer;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Register once, for REQUEST dispatches only, in a development Servlet application instead of calling
 * {@link BootUi#start()}. The container owns the filter and the lifetime of its separate loopback console.
 */
public final class BootUiServletFilter implements Filter {
    private static final Set<String> METHODS =
            Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "CONNECT");
    private BootUi console;
    private volatile HttpExchangeBuffer buffer;

    @Override
    public void init(FilterConfig config) throws ServletException {
        var settings = StandaloneSettings.system(true);
        if (!settings.enabled()) return;
        var http = StandaloneHttp.create(settings);
        try {
            console = BootUi.start(settings, http);
            if (settings.isEnabled(BootUiPanels.HTTP_EXCHANGES)) buffer = http.buffer();
        } catch (IOException failure) {
            throw new ServletException("Could not start the BootUI loopback console", failure);
        }
    }

    @Override
    public void destroy() {
        buffer = null;
        if (console != null) console.close();
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var destination = buffer;
        if (!(request instanceof HttpServletRequest http)
                || !(response instanceof HttpServletResponse result)
                || request.getDispatcherType() != DispatcherType.REQUEST) {
            chain.doFilter(request, response);
            return;
        }
        var mapping = http.getHttpServletMapping();
        String pattern = mapping == null ? null : mapping.getPattern();
        // Welcome files and extension mappings need not have a DEFAULT mapping match.
        if (!BootUiInternalMount.covers(pattern) && reserved(http.getServletPath(), http.getPathInfo())) {
            result.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (destination == null || pattern == null || pattern.length() > 512) {
            chain.doFilter(request, response);
            return;
        }
        String method = http.getMethod();
        var sample = new Sample(
                destination,
                method != null && METHODS.contains(method) ? method : "OTHER",
                pattern.isEmpty() ? "/" : pattern);
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            if (request.isAsyncStarted()) {
                try {
                    request.getAsyncContext().addListener(sample, request, result);
                } catch (IllegalStateException alreadyComplete) {
                    sample.finish(result.getStatus());
                }
            } else sample.finish(completed ? result.getStatus() : 500);
        }
    }

    static boolean reserved(String servletPath, String pathInfo) {
        return BootUiInternalMount.covers(servletPath == null || servletPath.isEmpty() ? pathInfo : servletPath);
    }

    private static final class Sample implements AsyncListener {
        private final HttpExchangeBuffer destination;
        private final Instant timestamp = Instant.now();
        private final long start = System.nanoTime();
        private final String method;
        private final String pattern;
        private final String requestId = RequestIds.next();
        private final AtomicBoolean done = new AtomicBoolean();

        Sample(HttpExchangeBuffer destination, String method, String pattern) {
            this.destination = destination;
            this.method = method;
            this.pattern = pattern;
        }

        void finish(int status) {
            if (!done.compareAndSet(false, true)) return;
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            try {
                destination.record(new CapturedHttpExchange(
                        timestamp,
                        method,
                        new URI(null, null, pattern, null),
                        status,
                        elapsed,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        pattern,
                        requestId));
            } catch (java.net.URISyntaxException invalid) {
                System.getLogger(BootUiServletFilter.class.getName())
                        .log(System.Logger.Level.WARNING, "BootUI skipped an invalid servlet mapping");
            }
        }

        @Override
        public void onComplete(AsyncEvent event) {
            finish(((HttpServletResponse) event.getSuppliedResponse()).getStatus());
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            event.getAsyncContext().addListener(this, event.getSuppliedRequest(), event.getSuppliedResponse());
        }

        // The application may recover from errors or timeouts; only completion carries the final status.
        @Override
        public void onError(AsyncEvent event) {}

        @Override
        public void onTimeout(AsyncEvent event) {}
    }
}
