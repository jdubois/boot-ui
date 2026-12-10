package io.github.jdubois.bootui.autoconfigure.otlp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.ByteString;
import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.engine.telemetry.AttributeValue;
import io.github.jdubois.bootui.engine.telemetry.InvalidOtlpPayloadException;
import io.github.jdubois.bootui.engine.telemetry.NormalizedEvent;
import io.github.jdubois.bootui.engine.telemetry.NormalizedSpan;
import io.github.jdubois.bootui.engine.telemetry.OtlpProtobufDecoder;
import io.github.jdubois.bootui.engine.telemetry.TelemetryLimits;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.ArrayValue;
import io.opentelemetry.proto.common.v1.EntityRef;
import io.opentelemetry.proto.common.v1.InstrumentationScope;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.common.v1.KeyValueList;
import io.opentelemetry.proto.resource.v1.Resource;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OtlpSpanDecoderTests {

    private static ExportTraceServiceRequest requestWithAttribute(String value) {
        Span span = Span.newBuilder()
                .setTraceId(ByteString.copyFrom(hexToBytes("0123456789abcdef0123456789abcdef")))
                .setSpanId(ByteString.copyFrom(hexToBytes("1111111111111111")))
                .setName("large span")
                .setStartTimeUnixNano(1L)
                .setEndTimeUnixNano(2L)
                .addAttributes(KeyValue.newBuilder()
                        .setKey("large")
                        .setValue(AnyValue.newBuilder().setStringValue(value).build())
                        .build())
                .build();
        ResourceSpans resourceSpans = ResourceSpans.newBuilder()
                .setResource(Resource.newBuilder().build())
                .addScopeSpans(ScopeSpans.newBuilder().addSpans(span).build())
                .build();
        return ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(resourceSpans)
                .build();
    }

    private static byte[] hexToBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    void decoderClampsConfiguredAttributeValueLengthAndReadsLiveUpdates() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        properties.getTelemetry().setMaxAttributeValueBytes(Integer.MAX_VALUE);
        OtlpSpanDecoder decoder = new OtlpSpanDecoder(properties.getTelemetry());
        String value = "x".repeat(TelemetryLimits.HARD_MAX_ATTRIBUTE_VALUE_CHARS + 128);

        List<NormalizedSpan> spans = decoder.decode(requestWithAttribute(value).toByteArray());

        String decoded = spans.get(0).attributes().get("large").asString();
        assertThat(decoded).hasSizeLessThan(value.length());
        assertThat(decoded).contains("truncated 128 chars");

        properties.getTelemetry().setMaxAttributeValueBytes(80);
        List<NormalizedSpan> liveUpdated =
                decoder.decode(requestWithAttribute("y".repeat(200)).toByteArray());
        assertThat(liveUpdated.get(0).attributes().get("large").asString()).contains("truncated 120 chars");
    }

    @Test
    void decodesAllAttributeKindsEventsLinksKindsAndStatusesMatchingProtobufOracle() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        OtlpSpanDecoder decoder = new OtlpSpanDecoder(properties.getTelemetry());

        Span span = Span.newBuilder()
                .setTraceId(ByteString.copyFrom(hexToBytes("0123456789abcdef0123456789abcdef")))
                .setSpanId(ByteString.copyFrom(hexToBytes("1111111111111111")))
                .setParentSpanId(ByteString.copyFrom(hexToBytes("2222222222222222")))
                .setTraceState("vendor=val")
                .setFlags(0x0101)
                .setName("checkout")
                .setKind(Span.SpanKind.SPAN_KIND_PRODUCER)
                .setStartTimeUnixNano(1_000_000_000L)
                .setEndTimeUnixNano(1_250_000_000L)
                .setStatus(Status.newBuilder()
                        .setCode(Status.StatusCode.STATUS_CODE_ERROR)
                        .setMessage("timeout")
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("emptyString")
                        .setValue(AnyValue.newBuilder().setStringValue("").build())
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("unsetValue")
                        .setValue(AnyValue.newBuilder().build())
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("flag")
                        .setValue(AnyValue.newBuilder().setBoolValue(true).build())
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("negativeInt")
                        .setValue(AnyValue.newBuilder()
                                .setIntValue(Long.MIN_VALUE)
                                .build())
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("ratio")
                        .setValue(AnyValue.newBuilder().setDoubleValue(-42.5).build())
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("rawBytes")
                        .setValue(AnyValue.newBuilder()
                                .setBytesValue(ByteString.copyFrom(new byte[] {(byte) 0xDE, (byte) 0xAD}))
                                .build())
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("list")
                        .setValue(AnyValue.newBuilder()
                                .setArrayValue(ArrayValue.newBuilder()
                                        .addValues(AnyValue.newBuilder().setStringValue("a"))
                                        .addValues(AnyValue.newBuilder())
                                        .addValues(AnyValue.newBuilder().setIntValue(7)))
                                .build())
                        .build())
                .addAttributes(KeyValue.newBuilder()
                        .setKey("map")
                        .setValue(AnyValue.newBuilder()
                                .setKvlistValue(KeyValueList.newBuilder()
                                        .addValues(KeyValue.newBuilder()
                                                .setKey("nested")
                                                .setValue(AnyValue.newBuilder().setBoolValue(false))))
                                .build())
                        .build())
                .addEvents(Span.Event.newBuilder()
                        .setName("retry")
                        .setTimeUnixNano(1_050_000_000L)
                        .addAttributes(KeyValue.newBuilder()
                                .setKey("attempt")
                                .setValue(AnyValue.newBuilder().setIntValue(2))))
                .addEvents(Span.Event.newBuilder().setName("clock-skew").setTimeUnixNano(900_000_000L))
                .addLinks(Span.Link.newBuilder()
                        .setTraceId(ByteString.copyFrom(hexToBytes("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")))
                        .setSpanId(ByteString.copyFrom(hexToBytes("bbbbbbbbbbbbbbbb")))
                        .setTraceState("ls=1"))
                .build();

        ExportTraceServiceRequest req = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setSchemaUrl("https://opentelemetry.io/schemas/1.21.0")
                        .setResource(Resource.newBuilder()
                                .addAttributes(KeyValue.newBuilder()
                                        .setKey("service.name")
                                        .setValue(AnyValue.newBuilder().setStringValue("orders")))
                                .addEntityRefs(EntityRef.newBuilder()
                                        .setType("service")
                                        .addIdKeys("service.name")))
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .setSchemaUrl("https://opentelemetry.io/schemas/1.21.0")
                                .setScope(InstrumentationScope.newBuilder()
                                        .setName("orders.tracer")
                                        .setVersion("1.0"))
                                .addSpans(span)))
                .build();

        List<NormalizedSpan> decoded = decoder.decode(req.toByteArray());
        assertThat(decoded).hasSize(1);
        NormalizedSpan out = decoded.get(0);
        assertThat(out.traceId()).isEqualTo("0123456789abcdef0123456789abcdef");
        assertThat(out.spanId()).isEqualTo("1111111111111111");
        assertThat(out.parentSpanId()).isEqualTo("2222222222222222");
        assertThat(out.name()).isEqualTo("checkout");
        assertThat(out.kind()).isEqualTo("PRODUCER");
        assertThat(out.serviceName()).isEqualTo("orders");
        assertThat(out.scope()).isEqualTo("orders.tracer");
        assertThat(out.startEpochNanos()).isEqualTo(1_000_000_000L);
        assertThat(out.endEpochNanos()).isEqualTo(1_250_000_000L);
        assertThat(out.statusCode()).isEqualTo("ERROR");
        assertThat(out.statusMessage()).isEqualTo("timeout");

        Map<String, AttributeValue> attrs = out.attributes();
        assertThat(attrs.get("emptyString").asString()).isEqualTo("");
        assertThat(attrs).doesNotContainKey("unsetValue");
        assertThat(attrs.get("flag").value()).isEqualTo(true);
        assertThat(attrs.get("negativeInt").value()).isEqualTo(Long.MIN_VALUE);
        assertThat(attrs.get("ratio").value()).isEqualTo(-42.5);
        assertThat(attrs.get("rawBytes").asString()).isEqualTo("0xdead");
        assertThat(attrs.get("list").value()).isEqualTo(Arrays.asList("a", null, 7L));
        assertThat(attrs.get("map").value()).isEqualTo(Map.of("nested", false));

        assertThat(out.events())
                .extracting(NormalizedEvent::name, NormalizedEvent::timeOffsetNanos)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("retry", 50_000_000L),
                        org.assertj.core.groups.Tuple.tuple("clock-skew", 0L));
    }

    @Test
    void mergesConcatenatedSingularMessagesAndSkipsUnknownWireFields() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        OtlpSpanDecoder decoder = new OtlpSpanDecoder(properties.getTelemetry());

        // Concatenating two serialized ResourceSpans messages inside one ResourceSpans exercises
        // proto3 repeated singular-message merging (Resource, Scope, Status).
        ResourceSpans part1 = ResourceSpans.newBuilder()
                .setResource(Resource.newBuilder()
                        .addAttributes(KeyValue.newBuilder()
                                .setKey("host.name")
                                .setValue(AnyValue.newBuilder().setStringValue("node-1"))))
                .build();
        ResourceSpans part2 = ResourceSpans.newBuilder()
                .setResource(Resource.newBuilder()
                        .addAttributes(KeyValue.newBuilder()
                                .setKey("service.name")
                                .setValue(AnyValue.newBuilder().setStringValue("merged-service"))))
                .addScopeSpans(ScopeSpans.newBuilder()
                        .setScope(InstrumentationScope.newBuilder().setName("merged-scope"))
                        .addSpans(Span.newBuilder()
                                .setTraceId(ByteString.copyFrom(hexToBytes("0123456789abcdef0123456789abcdef")))
                                .setSpanId(ByteString.copyFrom(hexToBytes("1111111111111111")))
                                .setName("op")
                                .setKindValue(99)
                                .setStatus(Status.newBuilder().setCodeValue(1))))
                .build();

        ByteArrayOutputStream combinedResourceSpans = new ByteArrayOutputStream();
        combinedResourceSpans.write(part1.toByteArray());
        combinedResourceSpans.write(part2.toByteArray());
        // Append an unknown group (field 50: start-group 0x93 0x03, varint field 1 = 5, end-group 0x94 0x03)
        combinedResourceSpans.write(new byte[] {(byte) 0x93, 0x03, 0x08, 0x05, (byte) 0x94, 0x03});

        byte[] rsBytes = combinedResourceSpans.toByteArray();
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        req.write(0x0A); // field 1 (resource_spans), wire type 2 (LEN)
        writeVarint(req, rsBytes.length);
        req.write(rsBytes);

        List<NormalizedSpan> spans = decoder.decode(req.toByteArray());
        assertThat(spans).hasSize(1);
        assertThat(spans.get(0).serviceName()).isEqualTo("merged-service");
        assertThat(spans.get(0).scope()).isEqualTo("merged-scope");
        assertThat(spans.get(0).kind()).isEqualTo("UNSPECIFIED");
        assertThat(spans.get(0).statusCode()).isEqualTo("OK");
    }

    @Test
    void rejectsMalformedWireInvalidUtf8AndExcessiveNestingWithoutStackOverflow() throws Exception {
        BootUiProperties properties = new BootUiProperties();
        OtlpSpanDecoder decoder = new OtlpSpanDecoder(properties.getTelemetry());

        // Zero field number
        assertThatThrownBy(() -> decoder.decode(new byte[] {0x00})).isInstanceOf(InvalidOtlpPayloadException.class);
        // Invalid wire type 6
        assertThatThrownBy(() -> decoder.decode(new byte[] {0x0E})).isInstanceOf(InvalidOtlpPayloadException.class);
        // Truncated length-delimited payload
        assertThatThrownBy(() -> decoder.decode(new byte[] {0x0A, 0x05, 0x01}))
                .isInstanceOf(InvalidOtlpPayloadException.class);
        // Invalid UTF-8 in ResourceSpans.schema_url (field 3 = 0x1A, length 2, 0xC0 0xAF)
        byte[] badUtf8 = new byte[] {0x0A, 0x04, 0x1A, 0x02, (byte) 0xC0, (byte) 0xAF};
        assertThatThrownBy(() -> decoder.decode(badUtf8))
                .isInstanceOf(InvalidOtlpPayloadException.class)
                .hasMessageContaining("UTF-8");

        // Deeply nested AnyValue.array_value > MAX_RECURSION_DEPTH (must fail cleanly, never StackOverflowError)
        byte[] nested = "leaf".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream leafAny = new ByteArrayOutputStream();
        leafAny.write(0x0A);
        writeVarint(leafAny, nested.length);
        leafAny.writeBytes(nested);
        byte[] currentAny = leafAny.toByteArray();
        for (int i = 0; i < OtlpProtobufDecoder.MAX_RECURSION_DEPTH; i++) {
            ByteArrayOutputStream arrayVal = new ByteArrayOutputStream();
            arrayVal.write(0x0A); // ArrayValue.values = 1
            writeVarint(arrayVal, currentAny.length);
            arrayVal.writeBytes(currentAny);
            byte[] arrayBytes = arrayVal.toByteArray();

            ByteArrayOutputStream outerAny = new ByteArrayOutputStream();
            outerAny.write(0x2A); // AnyValue.array_value = 5 (5 << 3 | 2 = 0x2A)
            writeVarint(outerAny, arrayBytes.length);
            outerAny.writeBytes(arrayBytes);
            currentAny = outerAny.toByteArray();
        }
        ByteArrayOutputStream kv = new ByteArrayOutputStream();
        kv.write(new byte[] {0x0A, 0x01, 'k', 0x12});
        writeVarint(kv, currentAny.length);
        kv.writeBytes(currentAny);
        ByteArrayOutputStream res = new ByteArrayOutputStream();
        res.write(0x0A);
        writeVarint(res, kv.size());
        res.writeBytes(kv.toByteArray());
        ByteArrayOutputStream rs = new ByteArrayOutputStream();
        rs.write(0x0A);
        writeVarint(rs, res.size());
        rs.writeBytes(res.toByteArray());
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        req.write(0x0A);
        writeVarint(req, rs.size());
        req.writeBytes(rs.toByteArray());

        byte[] deepPayload = req.toByteArray();
        assertThatThrownBy(() -> decoder.decode(deepPayload))
                .isInstanceOf(InvalidOtlpPayloadException.class)
                .hasMessageContaining("nesting depth");
    }

    private static void writeVarint(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }
}
