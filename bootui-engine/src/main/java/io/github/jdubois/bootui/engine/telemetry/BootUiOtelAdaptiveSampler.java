package io.github.jdubois.bootui.engine.telemetry;

import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.EarlyRequestSampling;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.CorrelationContextProvider;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Rate-adaptive OpenTelemetry root {@link Sampler} aligned with BootUI's whole-request journal sampling ({@code #1876}).
 *
 * <p>Installed only when BootUI's local development defaults own OpenTelemetry sampling (never overriding host-supplied
 * sampling configuration or custom {@link Sampler} beans). Below the journal's sampling threshold, 100 % of spans are
 * sampled; above it, routine unsampled HTTP requests return {@link SamplingResult#drop()} so their server and child
 * spans are not allocated or exported, while sharing the exact per-request decision with the correlation filter through
 * {@link BootUiCorrelation} / {@link EarlyRequestSampling}.</p>
 */
public final class BootUiOtelAdaptiveSampler implements Sampler {

    private static final AttributeKey<String> HTTP_REQUEST_METHOD = AttributeKey.stringKey("http.request.method");
    private static final AttributeKey<String> LEGACY_HTTP_METHOD = AttributeKey.stringKey("http.method");
    private static final AttributeKey<String> URL_PATH = AttributeKey.stringKey("url.path");
    private static final AttributeKey<String> LEGACY_HTTP_TARGET = AttributeKey.stringKey("http.target");

    private final Supplier<RuntimeEventSink> journal;
    private final CorrelationContextProvider correlation;
    private final Predicate<String> skipPath;
    private final Sampler delegate;

    private BootUiOtelAdaptiveSampler(
            Supplier<RuntimeEventSink> journal,
            CorrelationContextProvider correlation,
            Predicate<String> skipPath,
            Sampler delegate) {
        this.journal = Objects.requireNonNull(journal, "journal must not be null");
        this.correlation = correlation == null ? BootUiCorrelation::current : correlation;
        this.skipPath = skipPath == null ? ignored -> false : skipPath;
        this.delegate = delegate;
    }

    /**
     * A {@code ParentBased} sampler whose root decisions align with {@code journal}'s adaptive whole-request sampler,
     * preserving remote and local parent trace decisions.
     */
    public static Sampler parentBased(
            Supplier<RuntimeEventSink> journal, CorrelationContextProvider correlation, Predicate<String> skipPath) {
        return Sampler.parentBased(new BootUiOtelAdaptiveSampler(journal, correlation, skipPath, null));
    }

    /**
     * Wraps an existing framework {@link Sampler} (such as Quarkus's {@code ParentBased} + {@code DropTargetsSampler}),
     * applying adaptive request sampling only when {@code delegate} would record a root {@link SpanKind#SERVER} span.
     */
    public static Sampler wrapping(
            Sampler delegate,
            Supplier<RuntimeEventSink> journal,
            CorrelationContextProvider correlation,
            Predicate<String> skipPath) {
        Objects.requireNonNull(delegate, "delegate must not be null");
        return new BootUiOtelAdaptiveSampler(journal, correlation, skipPath, delegate);
    }

    @Override
    public SamplingResult shouldSample(
            Context parentContext,
            String traceId,
            String name,
            SpanKind spanKind,
            Attributes attributes,
            List<LinkData> parentLinks) {
        if (delegate != null) {
            if (parentContext != null
                    && Span.fromContext(parentContext).getSpanContext().isValid()) {
                return delegate.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks);
            }
            SamplingResult base =
                    delegate.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks);
            if (base == null || base.getDecision() != SamplingDecision.RECORD_AND_SAMPLE) {
                return base == null ? SamplingResult.drop() : base;
            }
        }
        try {
            CorrelationContext current = correlation.current();
            if (current.bootUi()) {
                return SamplingResult.recordAndSample();
            }
            if (current.requestId() != null) {
                return current.sampled() ? SamplingResult.recordAndSample() : SamplingResult.drop();
            }
            if (spanKind != SpanKind.SERVER) {
                return SamplingResult.recordAndSample();
            }
            EarlyRequestSampling.Decision early = EarlyRequestSampling.peek();
            if (early != null) {
                if (early.bootUi()) {
                    return SamplingResult.recordAndSample();
                }
                return early.sampled() ? SamplingResult.recordAndSample() : SamplingResult.drop();
            }
            String path = attribute(attributes, URL_PATH, LEGACY_HTTP_TARGET);
            if (path != null && skipPath.test(path)) {
                return SamplingResult.recordAndSample();
            }
            RuntimeEventSink sink = journal.get();
            if (sink == null) {
                return SamplingResult.recordAndSample();
            }
            String method = attribute(attributes, HTTP_REQUEST_METHOD, LEGACY_HTTP_METHOD);
            boolean sampled = sink.sampleRequest(method, path);
            EarlyRequestSampling.record(method, path, sampled);
            return sampled ? SamplingResult.recordAndSample() : SamplingResult.drop();
        } catch (RuntimeException ex) {
            return SamplingResult.recordAndSample();
        }
    }

    private static String attribute(
            Attributes attributes, AttributeKey<String> primary, AttributeKey<String> fallback) {
        if (attributes == null) {
            return null;
        }
        String value = attributes.get(primary);
        if (value != null && !value.isBlank()) {
            return value;
        }
        value = attributes.get(fallback);
        return value != null && !value.isBlank() ? value : null;
    }

    @Override
    public String getDescription() {
        return delegate == null
                ? "BootUiOtelAdaptiveSampler"
                : "BootUiOtelAdaptiveSampler{" + delegate.getDescription() + "}";
    }
}
