package io.github.jdubois.bootui.standalone;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.engine.mcp.McpCallStart;
import io.github.jdubois.bootui.engine.mcp.McpCancellation;
import io.github.jdubois.bootui.engine.mcp.McpDispatchOutcome;
import io.github.jdubois.bootui.engine.mcp.McpDispatcher;
import io.github.jdubois.bootui.engine.mcp.McpEra;
import io.github.jdubois.bootui.engine.mcp.McpExchange;
import io.github.jdubois.bootui.engine.mcp.McpExchange.Plan;
import io.github.jdubois.bootui.engine.mcp.McpPayloadReader;
import io.github.jdubois.bootui.engine.mcp.McpProgressToken;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.engine.mcp.McpRequestHeaders;
import io.github.jdubois.bootui.engine.mcp.McpStreamSink;
import io.github.jdubois.bootui.engine.mcp.McpStreamingCall;
import io.github.jdubois.bootui.engine.progress.ProgressEvent;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** JDK HTTP binding for the engine's per-request MCP protocol. The caller owns the exchange. */
final class StandaloneMcpTransport implements AutoCloseable {
    private static final String JSON = "application/json";
    private static final long STREAM_GRACE_MILLIS = 10_000;
    private static final StandaloneMcpResponse PARSE_FAILURE = new StandaloneMcpResponse(JsonValue.NULL, McpEra.LEGACY);

    private final McpDispatcher dispatcher;
    private final int maxPayloadBytes;
    private final int maxResponseBytes;
    private final long streamWaitMillis;
    private final Map<McpCancellation, Runnable> active = new ConcurrentHashMap<>();
    private volatile boolean closed;

    StandaloneMcpTransport(McpDispatcher dispatcher, int maxPayloadBytes, int maxResponseBytes, long timeoutMillis) {
        this.dispatcher = dispatcher;
        this.maxPayloadBytes = maxPayloadBytes;
        this.maxResponseBytes = maxResponseBytes;
        this.streamWaitMillis = Math.min(Long.MAX_VALUE - STREAM_GRACE_MILLIS, timeoutMillis) + STREAM_GRACE_MILLIS;
    }

    void handle(HttpExchange exchange, boolean enabled) throws IOException {
        // The common handler sets a JSON default; bodyless responses have no representation.
        exchange.getResponseHeaders().remove("Content-Type");
        if (!"POST".equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", "POST");
            exchange.sendResponseHeaders(405, -1);
            return;
        }
        var headers = exchange.getRequestHeaders();
        var types = headers.get("Content-Type");
        if (types == null
                || types.size() != 1
                || !JSON.equalsIgnoreCase(types.get(0).split(";", 2)[0].trim())) {
            exchange.sendResponseHeaders(415, -1);
            return;
        }
        StandaloneMcpRequest request;
        try {
            byte[] bytes = McpPayloadReader.read(exchange.getRequestBody(), maxPayloadBytes);
            String json = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            request = new StandaloneMcpRequest(JsonValue.parseStrict(json));
        } catch (McpPayloadReader.PayloadTooLargeException tooLarge) {
            parseError(exchange, 413, "Request payload exceeds limit");
            return;
        } catch (JsonParseException | CharacterCodingException invalid) {
            parseError(exchange, 400, "Invalid JSON-RPC request");
            return;
        } catch (IllegalArgumentException unreadable) {
            parseError(exchange, 400, "Could not read request payload");
            return;
        }

        var mirrors = new McpRequestHeaders(
                headers.get(McpProtocol.PROTOCOL_VERSION_HEADER),
                headers.get(McpProtocol.METHOD_HEADER),
                headers.get(McpProtocol.NAME_HEADER));
        var plan = McpExchange.plan(request.envelope(), mirrors, enabled);
        if (plan instanceof Plan.Accept) {
            exchange.sendResponseHeaders(202, -1);
        } else if (plan instanceof Plan.Reject reject) {
            reject(exchange, request.id(), reject);
        } else if (plan instanceof Plan.Disabled disabled) {
            var response = new StandaloneMcpResponse(request.id(), disabled.era());
            byte[] error = response.error(disabled.code(), McpProtocol.SERVER_DISABLED_MESSAGE, null);
            send(exchange, 200, error, response.fallback());
        } else {
            dispatch(exchange, request, (Plan.Dispatch) plan);
        }
    }

    private void parseError(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, PARSE_FAILURE.error(McpProtocol.PARSE_ERROR, message, null), PARSE_FAILURE.fallback());
    }

    private void reject(HttpExchange exchange, JsonValue id, Plan.Reject reject) throws IOException {
        var echo =
                switch (reject.idEcho()) {
                    case NULL -> JsonValue.NULL;
                    case AS_SENT -> id;
                    case READABLE -> id.isString() || id.isNumber() ? id : JsonValue.NULL;
                };
        var response = new StandaloneMcpResponse(echo, reject.era());
        var data = new LinkedHashMap<String, Object>();
        if (reject.hasVersionData()) {
            data.put("supported", reject.supportedVersions());
            data.put("requested", reject.requestedVersion());
        }
        send(exchange, reject.httpStatus(), response.error(reject.code(), reject.message(), data), response.fallback());
    }

    private void dispatch(HttpExchange exchange, StandaloneMcpRequest request, Plan.Dispatch plan) throws IOException {
        var response = new StandaloneMcpResponse(request.id(), plan.serve().era());
        byte[] fallback = response.fallback();
        if (!request.id().isNull() && !McpExchange.canAnswer(fallback.length, maxResponseBytes)) {
            dispatcher.runtimeStats().recordResponseLimitRefusal();
            exchange.sendResponseHeaders(McpExchange.RESPONSE_BUDGET_REFUSAL_STATUS, -1);
            return;
        }
        var cancellation = new McpCancellation();
        active.put(cancellation, cancellation::cancel);
        try {
            if (closed) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            McpCallStart start;
            try {
                var accept = exchange.getRequestHeaders().get(McpProtocol.ACCEPT_HEADER);
                start = dispatcher.start(
                        request.parse(plan.serve()), McpProtocol.acceptsEventStream(accept), cancellation);
            } catch (RuntimeException | Error failure) {
                send(exchange, 200, response.internalError("starting a request", failure), fallback);
                return;
            }
            if (start instanceof McpCallStart.Stream stream) {
                var sink = new Stream(exchange, stream.call(), response, fallback);
                active.put(cancellation, sink::abort);
                if (closed) sink.abort();
                else sink.serve();
                return;
            }
            var outcome = ((McpCallStart.Immediate) start).outcome();
            if (outcome instanceof McpDispatchOutcome.NoResponse) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            int status = McpProtocol.httpStatus(response.era(), outcome);
            send(exchange, status, response.render(outcome, dispatcher.serverVersion()), fallback);
        } finally {
            active.remove(cancellation);
        }
    }

    private void send(HttpExchange exchange, int status, byte[] body, byte[] fallback) throws IOException {
        var budget = McpExchange.responseBudget(body.length, fallback.length, maxResponseBytes);
        if (budget != McpExchange.ResponseBudget.FITS) {
            dispatcher.runtimeStats().recordResponseLimitRefusal();
            if (budget == McpExchange.ResponseBudget.REFUSE) {
                exchange.sendResponseHeaders(McpExchange.RESPONSE_BUDGET_REFUSAL_STATUS, -1);
                return;
            }
            body = fallback;
            status = 200;
        }
        exchange.getResponseHeaders().set("Content-Type", JSON);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        closed = true;
        active.values().forEach(Runnable::run);
    }

    /** The engine writes on one thread. Keep the handler alive until the writer finishes or the backstop fires. */
    private final class Stream implements McpStreamSink {
        private final HttpExchange exchange;
        private final McpStreamingCall call;
        private final StandaloneMcpResponse response;
        private final byte[] fallback;
        private final CountDownLatch done = new CountDownLatch(1);
        private Thread writer;
        private boolean aborted;

        Stream(HttpExchange exchange, McpStreamingCall call, StandaloneMcpResponse response, byte[] fallback) {
            this.exchange = exchange;
            this.call = call;
            this.response = response;
            this.fallback = fallback;
        }

        void serve() throws IOException {
            try {
                exchange.getResponseHeaders().set("Content-Type", McpProtocol.EVENT_STREAM_MEDIA_TYPE);
                exchange.getResponseHeaders().set(McpProtocol.ACCEL_BUFFERING_HEADER, "no");
                exchange.sendResponseHeaders(200, 0);
                call.start(this);
                done.await(streamWaitMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                if (done.getCount() != 0) abort();
            }
        }

        synchronized void abort() {
            aborted = true;
            call.cancel();
            // A client that stopped reading can leave the JDK channel blocked even after the tool ended.
            if (writer != null) writer.interrupt();
            done.countDown();
        }

        @Override
        public void progress(McpProgressToken token, ProgressEvent event) throws IOException {
            byte[] data = StandaloneMcpResponse.progress(token, event);
            if (McpExchange.progressFits(data.length, maxResponseBytes)) {
                write(McpProtocol.sseDataFrame(new String(data, UTF_8)));
            } else {
                dispatcher.runtimeStats().recordProgressDropped();
            }
        }

        @Override
        public void heartbeat() throws IOException {
            write(McpProtocol.SSE_HEARTBEAT);
        }

        @Override
        public void complete(McpDispatchOutcome outcome) throws IOException {
            byte[] data = response.render(outcome, dispatcher.serverVersion());
            if (!McpExchange.canAnswer(data.length, maxResponseBytes)) {
                // The fallback with this exact id was admitted before dispatch.
                dispatcher.runtimeStats().recordResponseLimitRefusal();
                data = fallback;
            }
            write(McpProtocol.sseDataFrame(new String(data, UTF_8)));
        }

        private void write(String frame) throws IOException {
            synchronized (this) {
                if (aborted) throw new IOException("MCP stream closed");
                writer = Thread.currentThread();
            }
            try {
                var output = exchange.getResponseBody();
                output.write(frame.getBytes(UTF_8));
                output.flush();
            } finally {
                synchronized (this) {
                    writer = null;
                }
            }
        }

        @Override
        public void close() {
            done.countDown();
        }
    }
}
