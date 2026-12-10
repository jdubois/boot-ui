package io.github.jdubois.bootui.autoconfigure.activity;

import io.github.jdubois.bootui.autoconfigure.activity.RequestCorrelationRegistry.RequestCorrelation;
import io.github.jdubois.bootui.autoconfigure.web.BootUiMounts;
import io.github.jdubois.bootui.autoconfigure.web.HttpExchangeTraceRegistry;
import io.github.jdubois.bootui.autoconfigure.web.HttpExchangeTraceRegistry.HttpExchangeTrace;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.EarlyRequestSampling;
import io.github.jdubois.bootui.engine.correlation.RequestIds;
import io.github.jdubois.bootui.engine.correlation.RequestPhase;
import io.github.jdubois.bootui.engine.correlation.RequestPhases;
import io.github.jdubois.bootui.engine.javaagent.AgentCodePaths;
import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RequestTiming;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.resources.ResourceUsage;
import io.github.jdubois.bootui.engine.resources.SegmentMeter;
import io.github.jdubois.bootui.engine.web.RequestSlowThreshold;
import io.github.jdubois.bootui.spi.CorrelationContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.UrlPathHelper;

/**
 * Records, for every application request, which worker thread served it, its wall-clock window, and the
 * distributed-trace id active at completion. The thread/window record feeds {@link
 * RequestCorrelationRegistry}; the trace record feeds {@link HttpExchangeTraceRegistry}, because
 * Actuator's {@code HttpExchange} model has no trace-id field of its own. Together they let the
 * per-request profiler and Live Flow correlate downstream evidence without relying on an inbound
 * propagation header.
 *
 * <p>It is intentionally a thin wrapper around the filter chain: it reads the current thread name, two
 * timestamps and two request attributes, and never mutates the request or response, so it cannot alter
 * application behaviour.
 * BootUI's own endpoints are skipped (their requests are hidden from the activity feed anyway), and
 * async/error re-dispatches are skipped so each logical request is recorded exactly once on its main
 * dispatch. A request whose handler went asynchronous publishes its journal event only once its async context
 * completes, with the status it answered and its whole duration.</p>
 *
 * <p>It also gives each request BootUI's own request id ({@code docs/PLAN-v2.md} §5.1) and makes its
 * {@link CorrelationContext} current on the serving thread while the chain runs, so every event recorded for the
 * request, including the exchange Actuator records on the same thread, carries that id with or without tracing. The
 * context is kept as a request attribute and made current again on an async redispatch, which may run on another
 * thread, and on the container's error dispatch, such as {@code /error}; neither is recorded again. A request the
 * error dispatch serves on its own, without a first dispatch through this filter, stays unowned.</p>
 */
public final class RequestCorrelationFilter extends OncePerRequestFilter {

    private final RequestCorrelationRegistry registry;
    private final HttpExchangeTraceRegistry traceRegistry;
    private final String bootUiPath;
    private final String bootUiApiPath;
    private final long requestSlowThresholdMs;
    private final RequestPhases phases;

    public RequestCorrelationFilter(
            RequestCorrelationRegistry registry, HttpExchangeTraceRegistry traceRegistry, String bootUiPath) {
        this(registry, traceRegistry, bootUiPath, null, RequestSlowThreshold.DEFAULT_MILLIS);
    }

    /**
     * @param bootUiPath {@code bootui.path}
     * @param bootUiApiPath {@code bootui.api-path}
     * @param requestSlowThresholdMs {@code bootui.activity.request-slow-threshold-ms}, so a slow request's trace
     *     record is retained as long as its exchange
     */
    public RequestCorrelationFilter(
            RequestCorrelationRegistry registry,
            HttpExchangeTraceRegistry traceRegistry,
            String bootUiPath,
            String bootUiApiPath,
            long requestSlowThresholdMs) {
        this(registry, traceRegistry, bootUiPath, bootUiApiPath, requestSlowThresholdMs, null);
    }

    /**
     * @param phases the phase markers of recent requests, begun here for each request; {@code null} tracks none
     */
    public RequestCorrelationFilter(
            RequestCorrelationRegistry registry,
            HttpExchangeTraceRegistry traceRegistry,
            String bootUiPath,
            String bootUiApiPath,
            long requestSlowThresholdMs,
            RequestPhases phases) {
        this.phases = phases;
        this.registry = registry;
        this.traceRegistry = traceRegistry;
        this.bootUiPath = bootUiPath;
        this.bootUiApiPath = bootUiApiPath;
        this.requestSlowThresholdMs = requestSlowThresholdMs;
    }

    private volatile RuntimeEventSink journal = RuntimeEventSink.NONE;
    private volatile BooleanSupplier exposeRequestIdHeader = () -> false;
    private volatile Predicate<String> trustedSource = ignored -> false;
    private volatile Function<HttpServletRequest, String> peerAddress = RequestCorrelationFilter::rawRemoteAddr;

    /**
     * Installs the runtime journal ({@code docs/PLAN-v2.md} §5.2), which receives one {@code HTTP} event per request
     * when its response completes, after its last async cycle for a request that went asynchronous. {@code null} restores the default, which publishes nothing.
     */
    public void setRuntimeEventSink(RuntimeEventSink journal) {
        this.journal = journal == null ? RuntimeEventSink.NONE : journal;
    }

    /**
     * Configures opt-in {@link RequestIds#RESPONSE_HEADER} emission on trusted-peer application responses.
     *
     * @param exposeRequestIdHeader live check for whether {@code bootui.http-exchanges.expose-request-id-header}
     *     and the {@code http-exchanges} panel are both enabled
     * @param trustedSource live check for whether the request's raw peer address is a trusted loopback/local source
     */
    public void setRequestIdHeaderExposure(BooleanSupplier exposeRequestIdHeader, Predicate<String> trustedSource) {
        setRequestIdHeaderExposure(exposeRequestIdHeader, trustedSource, RequestCorrelationFilter::rawRemoteAddr);
    }

    /** Shares the access guard's native transport provenance for opt-in header admission. */
    public void setRequestIdHeaderExposure(
            BooleanSupplier exposeRequestIdHeader,
            Predicate<String> trustedSource,
            Function<HttpServletRequest, String> peerAddress) {
        this.exposeRequestIdHeader = exposeRequestIdHeader == null ? () -> false : exposeRequestIdHeader;
        this.trustedSource = trustedSource == null ? ignored -> false : trustedSource;
        this.peerAddress = peerAddress == null ? ignored -> null : peerAddress;
    }

    /** The request attribute marking a request whose values the BootUI agent's request value holder holds. */
    static final String REQUEST_VALUES_ATTRIBUTE = RequestCorrelationFilter.class.getName() + ".requestValues";

    /** The request attribute holding the request's {@link CorrelationContext}, for its async redispatches. */
    public static final String CORRELATION_ATTRIBUTE = RequestCorrelationFilter.class.getName() + ".correlation";

    /** The request attribute marking a request one of whose async redispatches threw. */
    static final String ASYNC_DISPATCH_FAILED_ATTRIBUTE = RequestCorrelationFilter.class.getName() + ".asyncFailed";

    /** The request attribute holding the ownership state of {@link RequestIds#RESPONSE_HEADER} across dispatches. */
    static final String REQUEST_ID_HEADER_ATTRIBUTE = RequestCorrelationFilter.class.getName() + ".requestIdHeader";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isAsyncDispatch(request) || request.getDispatcherType() == DispatcherType.ERROR) {
            HttpServletResponse effectiveResponse = wrapForRequestIdHeaderOnRedispatch(request, response);
            boolean threw = true;
            try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(asyncContext(request))) {
                chain.doFilter(request, effectiveResponse);
                threw = false;
            } finally {
                if (threw && isAsyncDispatch(request)) {
                    // The request's HTTP event, published once its async cycle completes, is a 500 like Actuator's.
                    request.setAttribute(ASYNC_DISPATCH_FAILED_ATTRIBUTE, Boolean.TRUE);
                }
            }
            return;
        }
        if (isBootUiRequest(request)) {
            EarlyRequestSampling.clear();
            // BootUI's own request: never recorded, and the work it does, such as a panel's SQL, stays out of the
            // runtime journal (docs/PLAN-v2.md §5.2).
            request.setAttribute(CORRELATION_ATTRIBUTE, CorrelationContext.BOOTUI);
            try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(CorrelationContext.BOOTUI)) {
                chain.doFilter(request, response);
            }
            return;
        }
        String appPath = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        boolean sampled = EarlyRequestSampling.consumeOrSample(journal, request.getMethod(), appPath);
        CorrelationContext correlation = CorrelationContext.forRequest(RequestIds.next(), sampled);
        request.setAttribute(CORRELATION_ATTRIBUTE, correlation);
        HttpServletResponse effectiveResponse =
                wrapForRequestIdHeaderIfAllowed(request, response, correlation.requestId());
        if (sampled && phases != null) {
            phases.begin(correlation.requestId());
        }
        if (sampled && journal.records(JournalSource.RESOURCES)) {
            SegmentMeter.shared().begin(correlation.requestId());
        }
        try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(correlation)) {
            if (!sampled) {
                recordAround(request, effectiveResponse, chain, correlation);
                return;
            }
            // The BootUI agent's code-paths fragment of this request on this thread (docs/PLAN-v2.md M5-4a): opened
            // inside the scope, so it captures the request, and flushed before the scope closes.
            AgentCodePaths.begin();
            AgentCodePaths.phase(RequestPhase.FILTERS);
            try {
                recordAround(request, effectiveResponse, chain, correlation);
            } finally {
                try {
                    markAssemblyOnlyIfAsync(request, correlation);
                    endRequestValues(request, correlation);
                } finally {
                    AgentCodePaths.end();
                }
            }
        }
    }

    private HttpServletResponse wrapForRequestIdHeaderIfAllowed(
            HttpServletRequest request, HttpServletResponse response, String requestId) {
        try {
            if (!exposeRequestIdHeader.getAsBoolean()
                    || !trustedSource.test(peerAddress.apply(request))
                    || response.containsHeader(RequestIds.RESPONSE_HEADER)) {
                return response;
            }
            RequestIdHeaderState state = new RequestIdHeaderState(requestId);
            request.setAttribute(REQUEST_ID_HEADER_ATTRIBUTE, state);
            return new RequestIdHeaderResponse(response, state);
        } catch (RuntimeException ex) {
            return response;
        }
    }

    private static HttpServletResponse wrapForRequestIdHeaderOnRedispatch(
            HttpServletRequest request, HttpServletResponse response) {
        if (response instanceof RequestIdHeaderResponse) {
            return response;
        }
        Object attr = request.getAttribute(REQUEST_ID_HEADER_ATTRIBUTE);
        if (attr instanceof RequestIdHeaderState state) {
            return new RequestIdHeaderResponse(response, state);
        }
        return response;
    }

    /**
     * Unwraps any {@link ServletRequestWrapper} (such as Spring's {@code ForwardedHeaderFilter}) so the
     * trusted-source check always inspects the underlying socket peer address rather than a forwarded header.
     */
    public static String rawRemoteAddr(HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper && wrapper.getRequest() != null) {
            current = wrapper.getRequest();
        }
        if (current != null
                && current.getAttribute(io.github.jdubois.bootui.autoconfigure.safety.ServletPeerAddress.ATTRIBUTE)
                        instanceof String peer) {
            return peer;
        }
        return current == null ? null : current.getRemoteAddr();
    }

    private static final class RequestIdHeaderState {

        private final String requestId;
        private boolean applicationOwned;

        private RequestIdHeaderState(String requestId) {
            this.requestId = requestId;
        }
    }

    /**
     * Installs {@link RequestIds#RESPONSE_HEADER} before the filter chain runs so streaming and committed
     * responses carry it, while letting any downstream filter or handler replace it via {@code setHeader}
     * or {@code addHeader} without producing duplicate header values.
     */
    private static final class RequestIdHeaderResponse extends HttpServletResponseWrapper {

        private final RequestIdHeaderState state;

        private RequestIdHeaderResponse(HttpServletResponse response, RequestIdHeaderState state) {
            super(response);
            this.state = state;
            synchronized (state) {
                if (!state.applicationOwned && !response.containsHeader(RequestIds.RESPONSE_HEADER)) {
                    super.setHeader(RequestIds.RESPONSE_HEADER, state.requestId);
                }
            }
        }

        @Override
        public boolean containsHeader(String name) {
            synchronized (state) {
                if (isRequestIdHeader(name) && !state.applicationOwned) {
                    return false;
                }
                return super.containsHeader(name);
            }
        }

        @Override
        public void setHeader(String name, String value) {
            synchronized (state) {
                if (isRequestIdHeader(name)) {
                    state.applicationOwned = true;
                }
                super.setHeader(name, value);
            }
        }

        @Override
        public void addHeader(String name, String value) {
            synchronized (state) {
                if (isRequestIdHeader(name) && !state.applicationOwned) {
                    state.applicationOwned = true;
                    super.setHeader(name, value);
                    return;
                }
                super.addHeader(name, value);
            }
        }

        @Override
        public void reset() {
            synchronized (state) {
                super.reset();
                state.applicationOwned = false;
                super.setHeader(RequestIds.RESPONSE_HEADER, state.requestId);
            }
        }

        @Override
        public void resetBuffer() {
            synchronized (state) {
                super.resetBuffer();
                if (!state.applicationOwned && !super.containsHeader(RequestIds.RESPONSE_HEADER)) {
                    super.setHeader(RequestIds.RESPONSE_HEADER, state.requestId);
                }
            }
        }

        private static boolean isRequestIdHeader(String name) {
            return RequestIds.RESPONSE_HEADER.equalsIgnoreCase(name);
        }
    }

    /**
     * Marks the request's code-paths tree assembly only when its handler only started async processing (a
     * {@code Callable}, {@code DeferredResult}, {@code CompletableFuture}, or reactive type): its tree times that, not
     * the work, which finishes on another thread ({@code docs/PLAN-v2.md} §5.14, M5-4b). Never throws, so neither the
     * fragment's end nor the chain's own exception is lost: a request the container already recycled answers
     * {@code isAsyncStarted()} with an exception.
     */
    static void markAssemblyOnlyIfAsync(HttpServletRequest request, CorrelationContext correlation) {
        try {
            if (AgentCodePaths.bound() && request.isAsyncStarted()) {
                AgentCodePaths.assemblyOnly(correlation.requestId());
            }
        } catch (RuntimeException ex) {
            // Code paths are diagnostics only; the request's outcome stays its own.
        }
    }

    /**
     * Removes the request's values from the BootUI agent's request value holder where its response really completes
     * ({@code docs/PLAN-v2.md} §5.16, M5-6b): here for a synchronous request, and when the async cycle completes, fails,
     * or times out for one that started async processing, so no value outlives the response. Only for a request
     * whose values were pushed ({@link #REQUEST_VALUES_ATTRIBUTE}), whatever the setting is now. Never throws, so neither the fragment's end nor the chain's own exception is lost.
     */
    static void endRequestValues(HttpServletRequest request, CorrelationContext correlation) {
        String requestId = correlation.requestId();
        try {
            if (request.getAttribute(REQUEST_VALUES_ATTRIBUTE) == null) {
                return;
            }
            if (request.isAsyncStarted()) {
                request.getAsyncContext().addListener(new RequestValuesEnd(requestId));
                return;
            }
        } catch (RuntimeException ex) {
            // A request the container already recycled, or an async cycle that already ended: end the values now.
        }
        AgentRequestValues.end(requestId);
    }

    /** Ends a request's values once its async cycle is over. */
    private record RequestValuesEnd(String requestId) implements AsyncListener {

        @Override
        public void onComplete(AsyncEvent event) {
            AgentRequestValues.end(requestId);
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            AgentRequestValues.end(requestId);
        }

        @Override
        public void onError(AsyncEvent event) {
            AgentRequestValues.end(requestId);
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // A new cycle of the same request: the values stay until it ends, with this listener registered again.
            event.getAsyncContext().addListener(this);
        }
    }

    /**
     * Runs {@code completion} now, or, when {@code async}, once the request's async context completes and its response
     * was written ({@code AsyncListener.onComplete}, which also follows a timeout or an error), so a {@code Callable},
     * {@code DeferredResult}, or streaming request completes with its final status. It runs exactly once, however many
     * async cycles the request goes through. Never throws.
     */
    static void whenComplete(HttpServletRequest request, boolean async, Runnable completion) {
        if (async) {
            try {
                request.getAsyncContext().addListener(new AsyncCompletion(completion));
                return;
            } catch (RuntimeException ex) {
                // A request the container already completed or recycled: its completion is now, as best effort.
            }
        }
        completion.run();
    }

    /** Runs a request's completion once, when its last async cycle completes. */
    private static final class AsyncCompletion implements AsyncListener {

        private final AtomicBoolean done = new AtomicBoolean();
        private final Runnable completion;

        AsyncCompletion(Runnable completion) {
            this.completion = completion;
        }

        @Override
        public void onComplete(AsyncEvent event) {
            if (done.compareAndSet(false, true)) {
                completion.run();
            }
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            // onComplete follows, once the timeout's response was written.
        }

        @Override
        public void onError(AsyncEvent event) {
            // onComplete follows, once the error's response was written.
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // A new async cycle of the same request: this listener is not carried over by the container.
            event.getAsyncContext().addListener(this);
        }
    }

    /** Whether the handler started async processing, so the response completes on a later dispatch. Never throws. */
    private static boolean asyncStarted(HttpServletRequest request) {
        try {
            return request.isAsyncStarted();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * The status an async request answered once its async cycle completed: {@code 500} when one of its redispatches
     * threw, as Actuator classifies a throwing chain, else the response's. Never throws.
     */
    private static int completedStatus(HttpServletRequest request, HttpServletResponse response) {
        try {
            if (Boolean.TRUE.equals(request.getAttribute(ASYNC_DISPATCH_FAILED_ATTRIBUTE))) {
                return 500;
            }
            return response.getStatus();
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static CorrelationContext asyncContext(HttpServletRequest request) {
        Object attribute = request.getAttribute(CORRELATION_ATTRIBUTE);
        return attribute instanceof CorrelationContext context ? context : CorrelationContext.NONE;
    }

    private void recordAround(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain, CorrelationContext correlation)
            throws ServletException, IOException {
        String requestId = correlation.requestId();
        long startNanos = System.nanoTime();
        long start = System.currentTimeMillis();
        String thread = Thread.currentThread().getName();
        String method = request.getMethod();
        String path = request.getRequestURI();
        boolean threw = true;
        try {
            chain.doFilter(request, response);
            threw = false;
        } finally {
            long end = System.currentTimeMillis();
            boolean sampled = correlation.sampled();
            String traceId = sampled ? currentTraceId() : null;
            String routeTemplate = routeTemplate(request);
            // Classified exactly as Actuator's servlet HttpExchangesFilter records the exchange: 500 whenever the
            // chain throws, so the trace record and the exchange agree on whether it is reserved. Actuator records an
            // async request's exchange here too, on its first dispatch, so its trace record is kept now.
            int status = threw ? 500 : response.getStatus();
            boolean failedOrSlow = RequestSlowThreshold.isFailedOrSlow(status, end - start, requestSlowThresholdMs);
            if (!sampled && failedOrSlow) {
                traceId = currentTraceId();
            }
            if (sampled || failedOrSlow) {
                registry.record(new RequestCorrelation(start, end, thread, method, path, routeTemplate, traceId));
            }
            String decodedPath = decodedPath(path);
            // Ends the request's measurement (docs/PLAN-v2.md §5.11): an async request's later dispatches run on other
            // threads and are not measured.
            ResourceUsage resources = sampled ? SegmentMeter.shared().take(requestId) : null;
            if (sampled || failedOrSlow) {
                traceRegistry.record(
                        new HttpExchangeTrace(start, end, method, decodedPath, traceId, routeTemplate, requestId),
                        failedOrSlow);
            }
            // An async request answers on a later dispatch, so its handler is still running: its timeline ends, and its
            // HTTP event is published with the status it answered and its whole duration, only once its async context
            // completes. Work it handed over and that ends before then did not run after the response.
            boolean async = !threw && asyncStarted(request);
            String finalTraceId = traceId;
            whenComplete(request, async, () -> {
                if (sampled && phases != null) {
                    phases.end(requestId);
                }
                long durationNanos = System.nanoTime() - startNanos;
                int completedStatus = async ? completedStatus(request, response) : status;
                boolean completedFailedOrSlow = async
                        ? RequestSlowThreshold.isFailedOrSlow(
                                completedStatus, durationNanos / 1_000_000L, requestSlowThresholdMs)
                        : failedOrSlow;
                if (!sampled && !completedFailedOrSlow) {
                    journal.recordUnsampledRequest(
                            method, decodedPath, routeTemplate, null, completedStatus, start, durationNanos, requestId);
                    return;
                }
                publish(
                        correlation,
                        start,
                        durationNanos,
                        finalTraceId,
                        thread,
                        completedFailedOrSlow,
                        new HttpPayload(
                                method,
                                decodedPath,
                                routeTemplate,
                                sampled && phases != null ? phases.operationOf(requestId) : null,
                                completedStatus,
                                resources,
                                sampled
                                        ? RequestTiming.of(
                                                startNanos, phases == null ? null : phases.markers(requestId))
                                        : null,
                                async,
                                sampled));
            });
        }
    }

    /** Publishes a request's HTTP event under its own correlation, on whichever thread completed it. Never throws. */
    private void publish(
            CorrelationContext correlation,
            long start,
            long durationNanos,
            String traceId,
            String thread,
            boolean failedOrSlow,
            HttpPayload payload) {
        try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(correlation)) {
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    start,
                    durationNanos,
                    correlation,
                    traceId,
                    thread,
                    null,
                    failedOrSlow,
                    payload));
        } catch (RuntimeException ex) {
            // Publishing never disturbs the request it observes.
        }
    }

    private String decodedPath(String path) {
        if (path == null) {
            return null;
        }
        try {
            return URI.create(path).getPath();
        } catch (IllegalArgumentException ex) {
            return path;
        }
    }

    /**
     * The handler pattern Spring MVC matched for this request, such as {@code /api/orders/{id}}, read from
     * the attribute the handler mapping publishes. Returns {@code null} when no handler matched (a 404, a
     * static resource, a request rejected before routing) — a route BootUI cannot name is reported as
     * unknown rather than guessed at from the raw path. Fully guarded: this filter must never alter the
     * outcome of a request.
     */
    private String routeTemplate(HttpServletRequest request) {
        try {
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            if (pattern == null) {
                return null;
            }
            String template = pattern.toString().trim();
            return template.isEmpty() ? null : template;
        } catch (RuntimeException | NoClassDefFoundError ex) {
            return null;
        }
    }

    private String currentTraceId() {
        try {
            return MDC.get("traceId");
        } catch (RuntimeException | NoClassDefFoundError ex) {
            return null;
        }
    }

    /**
     * Skips BootUI's own requests, matched on the decoded path below the context path exactly as BootUI's recording
     * filter matches them, so, while {@code bootui.monitoring.exclude-self} is on, this filter's trace records and the
     * recorded exchanges cover the same requests. With it off, BootUI's own exchanges are recorded and shown without a
     * server trace id or route template, as before.
     */
    private boolean isBootUiRequest(HttpServletRequest request) {
        if (io.github.jdubois.bootui.engine.pentesting.AiAssistantFileExposure.isSelfProbe(
                rawRemoteAddr(request),
                request.getMethod(),
                request.getRequestURI(),
                request.getHeader(
                        io.github.jdubois.bootui.engine.pentesting.AiAssistantFileExposure.SELF_PROBE_HEADER))) {
            return true;
        }
        return BootUiMounts.contains(
                UrlPathHelper.defaultInstance.getPathWithinApplication(request), bootUiPath, bootUiApiPath);
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }
}
