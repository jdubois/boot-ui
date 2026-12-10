package io.github.jdubois.bootui.engine.telemetry;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntSupplier;

/**
 * Dependency-free protobuf wire decoder for OTLP/HTTP {@code ExportTraceServiceRequest} payloads
 * ({@code opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest}).
 *
 * <p>Implements the exact proto3 wire semantics needed by BootUI's telemetry store — including
 * repeated singular-message merging, {@code AnyValue} {@code oneof} resolution, strict UTF-8
 * validation, unknown-field skipping, and a hard recursion limit matching {@code protobuf-java}'s
 * default ({@value #MAX_RECURSION_DEPTH}) — without pulling {@code opentelemetry-proto} or
 * {@code protobuf-java} onto consumer application classpaths.</p>
 */
public final class OtlpProtobufDecoder {

    /** Matches {@code com.google.protobuf.CodedInputStream}'s default recursion limit. */
    public static final int MAX_RECURSION_DEPTH = 100;

    private static final byte[] EMPTY_BYTES = new byte[0];

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_LEN = 2;
    private static final int WIRE_START_GROUP = 3;
    private static final int WIRE_END_GROUP = 4;
    private static final int WIRE_FIXED32 = 5;

    private final IntSupplier maxAttributeValueBytes;

    public OtlpProtobufDecoder(TelemetrySettings settings) {
        this(Objects.requireNonNull(settings, "settings")::maxAttributeValueBytes);
    }

    public OtlpProtobufDecoder(IntSupplier maxAttributeValueBytes) {
        this.maxAttributeValueBytes = Objects.requireNonNull(maxAttributeValueBytes, "maxAttributeValueBytes");
    }

    /**
     * Decodes a binary protobuf {@code ExportTraceServiceRequest} into normalized spans.
     *
     * @param body raw protobuf payload (may be {@code null} or empty)
     * @return decoded spans in wire order
     * @throws InvalidOtlpPayloadException if the payload is malformed, contains invalid UTF-8, or exceeds
     *     {@link #MAX_RECURSION_DEPTH}
     */
    public List<NormalizedSpan> decode(byte[] body) throws InvalidOtlpPayloadException {
        if (body == null || body.length == 0) {
            return List.of();
        }
        int maxAttrChars = maxAttributeValueBytes.getAsInt();
        Reader reader = new Reader(body, 0, body.length, maxAttrChars);
        List<NormalizedSpan> out = new ArrayList<>();
        reader.readExportRequest(out, 0);
        return out;
    }

    private static String spanKindToString(int kind) {
        return switch (kind) {
            case 1 -> "INTERNAL";
            case 2 -> "SERVER";
            case 3 -> "CLIENT";
            case 4 -> "PRODUCER";
            case 5 -> "CONSUMER";
            default -> "UNSPECIFIED";
        };
    }

    private static String statusCodeToString(int code) {
        return switch (code) {
            case 1 -> "OK";
            case 2 -> "ERROR";
            default -> "UNSET";
        };
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            int b = value & 0xFF;
            sb.append(Character.forDigit(b >>> 4, 16));
            sb.append(Character.forDigit(b & 0x0F, 16));
        }
        return sb.toString();
    }

    private static String emptyToNull(String value) {
        return (value == null || value.isEmpty()) ? null : value;
    }

    private record RawKeyValue(String key, RawAnyValue value) {}

    private record RawEvent(long timeUnixNano, String name, List<RawKeyValue> attributes) {}

    private static final class RawAnyValue {
        private static final int NONE = 0;
        private static final int STRING = 1;
        private static final int BOOL = 2;
        private static final int INT = 3;
        private static final int DOUBLE = 4;
        private static final int ARRAY = 5;
        private static final int KVLIST = 6;
        private static final int BYTES = 7;

        int kind = NONE;
        String stringValue;
        boolean boolValue;
        long intValue;
        double doubleValue;
        List<RawAnyValue> arrayValues;
        List<RawKeyValue> kvListValues;
        byte[] bytesValue;

        AttributeValue toAttributeValue(int maxAttrChars) {
            return switch (kind) {
                case STRING -> AttributeValue.ofString(TelemetryLimits.truncate(stringValue, maxAttrChars));
                case BOOL -> AttributeValue.ofBoolean(boolValue);
                case INT -> AttributeValue.ofNumber(intValue);
                case DOUBLE -> AttributeValue.ofNumber(doubleValue);
                case BYTES ->
                    AttributeValue.ofString(TelemetryLimits.truncate("0x" + bytesToHex(bytesValue), maxAttrChars));
                case ARRAY -> {
                    List<Object> items = new ArrayList<>(arrayValues.size());
                    for (RawAnyValue elem : arrayValues) {
                        AttributeValue converted = elem.toAttributeValue(maxAttrChars);
                        items.add(converted != null ? converted.value() : null);
                    }
                    yield AttributeValue.ofList(items);
                }
                case KVLIST -> {
                    Map<String, Object> nested = new LinkedHashMap<>();
                    for (RawKeyValue kv : kvListValues) {
                        AttributeValue converted =
                                kv.value() != null ? kv.value().toAttributeValue(maxAttrChars) : null;
                        nested.put(kv.key(), converted != null ? converted.value() : null);
                    }
                    yield new AttributeValue("map", nested);
                }
                default -> null;
            };
        }
    }

    private static final class Reader {
        private final byte[] buf;
        private final int maxAttrChars;
        private int pos;
        private int limit;

        Reader(byte[] buf, int pos, int limit, int maxAttrChars) {
            this.buf = buf;
            this.pos = pos;
            this.limit = limit;
            this.maxAttrChars = maxAttrChars;
        }

        private int pushLimit(int length, int depth) throws InvalidOtlpPayloadException {
            if (depth >= MAX_RECURSION_DEPTH) {
                throw new InvalidOtlpPayloadException(
                        "OTLP message exceeds maximum nesting depth of " + MAX_RECURSION_DEPTH);
            }
            int previous = this.limit;
            this.limit = this.pos + length;
            return previous;
        }

        private void popLimit(int previous) {
            this.limit = previous;
        }

        void readExportRequest(List<NormalizedSpan> out, int depth) throws InvalidOtlpPayloadException {
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    readResourceSpans(out, depth + 1);
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
        }

        private void readResourceSpans(List<NormalizedSpan> out, int depth) throws InvalidOtlpPayloadException {
            List<RawKeyValue> resourceAttributes = new ArrayList<>();
            List<int[]> scopeSpanSlices = new ArrayList<>();
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    readResource(resourceAttributes, depth + 1);
                    popLimit(prev);
                } else if (field == 2 && wire == WIRE_LEN) {
                    int len = readLength();
                    scopeSpanSlices.add(new int[] {pos, pos + len});
                    pos += len;
                } else if (field == 3 && wire == WIRE_LEN) {
                    readString();
                } else {
                    skipField(wire, field, depth);
                }
            }
            String serviceName = extractServiceName(resourceAttributes);
            int savedPos = pos;
            int savedLimit = limit;
            for (int[] slice : scopeSpanSlices) {
                if (depth + 1 > MAX_RECURSION_DEPTH) {
                    throw new InvalidOtlpPayloadException(
                            "OTLP message exceeds maximum nesting depth of " + MAX_RECURSION_DEPTH);
                }
                pos = slice[0];
                limit = slice[1];
                readScopeSpans(serviceName, out, depth + 1);
            }
            pos = savedPos;
            limit = savedLimit;
        }

        private void readResource(List<RawKeyValue> attributes, int depth) throws InvalidOtlpPayloadException {
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    attributes.add(readKeyValue(depth + 1));
                    popLimit(prev);
                } else if (field == 3 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    readEntityRef(depth + 1);
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
        }

        private void readEntityRef(int depth) throws InvalidOtlpPayloadException {
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if ((field >= 1 && field <= 4) && wire == WIRE_LEN) {
                    readString();
                } else {
                    skipField(wire, field, depth);
                }
            }
        }

        private void readScopeSpans(String serviceName, List<NormalizedSpan> out, int depth)
                throws InvalidOtlpPayloadException {
            String scopeName = "";
            List<int[]> spanSlices = new ArrayList<>();
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    String parsedName = readInstrumentationScope(depth + 1);
                    if (!parsedName.isEmpty()) {
                        scopeName = parsedName;
                    }
                    popLimit(prev);
                } else if (field == 2 && wire == WIRE_LEN) {
                    int len = readLength();
                    spanSlices.add(new int[] {pos, pos + len});
                    pos += len;
                } else if (field == 3 && wire == WIRE_LEN) {
                    readString();
                } else {
                    skipField(wire, field, depth);
                }
            }
            int savedPos = pos;
            int savedLimit = limit;
            for (int[] slice : spanSlices) {
                if (depth + 1 > MAX_RECURSION_DEPTH) {
                    throw new InvalidOtlpPayloadException(
                            "OTLP message exceeds maximum nesting depth of " + MAX_RECURSION_DEPTH);
                }
                pos = slice[0];
                limit = slice[1];
                out.add(readSpan(serviceName, scopeName, depth + 1));
            }
            pos = savedPos;
            limit = savedLimit;
        }

        private String readInstrumentationScope(int depth) throws InvalidOtlpPayloadException {
            String name = "";
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    name = readString();
                } else if (field == 2 && wire == WIRE_LEN) {
                    readString();
                } else if (field == 3 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    readKeyValue(depth + 1);
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
            return name;
        }

        private NormalizedSpan readSpan(String serviceName, String scopeName, int depth)
                throws InvalidOtlpPayloadException {
            byte[] traceId = EMPTY_BYTES;
            byte[] spanId = EMPTY_BYTES;
            byte[] parentSpanId = EMPTY_BYTES;
            String name = "";
            int kind = 0;
            long startNs = 0L;
            long endNs = 0L;
            List<RawKeyValue> attributes = new ArrayList<>();
            List<RawEvent> rawEvents = new ArrayList<>();
            String statusMessage = "";
            int statusCode = 0;

            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        if (wire == WIRE_LEN) {
                            traceId = readBytes();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 2 -> {
                        if (wire == WIRE_LEN) {
                            spanId = readBytes();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 3 -> {
                        if (wire == WIRE_LEN) {
                            readString();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 4 -> {
                        if (wire == WIRE_LEN) {
                            parentSpanId = readBytes();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 5 -> {
                        if (wire == WIRE_LEN) {
                            name = readString();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 6 -> {
                        if (wire == WIRE_VARINT) {
                            kind = (int) readVarint64();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 7 -> {
                        if (wire == WIRE_FIXED64) {
                            startNs = readFixed64();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 8 -> {
                        if (wire == WIRE_FIXED64) {
                            endNs = readFixed64();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 9 -> {
                        if (wire == WIRE_LEN) {
                            int len = readLength();
                            int prev = pushLimit(len, depth + 1);
                            attributes.add(readKeyValue(depth + 1));
                            popLimit(prev);
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 11 -> {
                        if (wire == WIRE_LEN) {
                            int len = readLength();
                            int prev = pushLimit(len, depth + 1);
                            rawEvents.add(readEvent(depth + 1));
                            popLimit(prev);
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 13 -> {
                        if (wire == WIRE_LEN) {
                            int len = readLength();
                            int prev = pushLimit(len, depth + 1);
                            readLink(depth + 1);
                            popLimit(prev);
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 15 -> {
                        if (wire == WIRE_LEN) {
                            int len = readLength();
                            int prev = pushLimit(len, depth + 1);
                            String[] statusMsgHolder = {statusMessage};
                            int[] statusCodeHolder = {statusCode};
                            readStatus(statusMsgHolder, statusCodeHolder, depth + 1);
                            statusMessage = statusMsgHolder[0];
                            statusCode = statusCodeHolder[0];
                            popLimit(prev);
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    default -> skipField(wire, field, depth);
                }
            }

            Map<String, AttributeValue> attrMap = toAttributeMap(attributes);
            List<NormalizedEvent> events = new ArrayList<>(rawEvents.size());
            for (RawEvent event : rawEvents) {
                events.add(new NormalizedEvent(
                        event.name(),
                        Math.max(0L, event.timeUnixNano() - startNs),
                        toAttributeMap(event.attributes())));
            }

            return new NormalizedSpan(
                    bytesToHex(traceId),
                    bytesToHex(spanId),
                    emptyToNull(bytesToHex(parentSpanId)),
                    truncate(name),
                    spanKindToString(kind),
                    truncate(serviceName),
                    truncate(scopeName),
                    startNs,
                    endNs,
                    statusCodeToString(statusCode),
                    truncate(statusMessage),
                    attrMap,
                    events);
        }

        private RawEvent readEvent(int depth) throws InvalidOtlpPayloadException {
            long timeNs = 0L;
            String name = "";
            List<RawKeyValue> attributes = new ArrayList<>();
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_FIXED64) {
                    timeNs = readFixed64();
                } else if (field == 2 && wire == WIRE_LEN) {
                    name = readString();
                } else if (field == 3 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    attributes.add(readKeyValue(depth + 1));
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
            return new RawEvent(timeNs, name, attributes);
        }

        private void readLink(int depth) throws InvalidOtlpPayloadException {
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 3 && wire == WIRE_LEN) {
                    readString();
                } else if (field == 4 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    readKeyValue(depth + 1);
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
        }

        private void readStatus(String[] messageHolder, int[] codeHolder, int depth)
                throws InvalidOtlpPayloadException {
            String msg = "";
            int code = 0;
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 2 && wire == WIRE_LEN) {
                    msg = readString();
                } else if (field == 3 && wire == WIRE_VARINT) {
                    code = (int) readVarint64();
                } else {
                    skipField(wire, field, depth);
                }
            }
            if (!msg.isEmpty()) {
                messageHolder[0] = msg;
            }
            if (code != 0) {
                codeHolder[0] = code;
            }
        }

        private RawKeyValue readKeyValue(int depth) throws InvalidOtlpPayloadException {
            String key = "";
            RawAnyValue value = null;
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    key = readString();
                } else if (field == 2 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    if (value == null) {
                        value = new RawAnyValue();
                    }
                    readAnyValueInto(value, depth + 1);
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
            return new RawKeyValue(key, value);
        }

        private void readAnyValueInto(RawAnyValue target, int depth) throws InvalidOtlpPayloadException {
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        if (wire == WIRE_LEN) {
                            target.kind = RawAnyValue.STRING;
                            target.stringValue = readString();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 2 -> {
                        if (wire == WIRE_VARINT) {
                            target.kind = RawAnyValue.BOOL;
                            target.boolValue = readVarint64() != 0L;
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 3 -> {
                        if (wire == WIRE_VARINT) {
                            target.kind = RawAnyValue.INT;
                            target.intValue = readVarint64();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 4 -> {
                        if (wire == WIRE_FIXED64) {
                            target.kind = RawAnyValue.DOUBLE;
                            target.doubleValue = Double.longBitsToDouble(readFixed64());
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 5 -> {
                        if (wire == WIRE_LEN) {
                            int len = readLength();
                            int prev = pushLimit(len, depth + 1);
                            if (target.kind != RawAnyValue.ARRAY || target.arrayValues == null) {
                                target.kind = RawAnyValue.ARRAY;
                                target.arrayValues = new ArrayList<>();
                            }
                            readArrayValueInto(target.arrayValues, depth + 1);
                            popLimit(prev);
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 6 -> {
                        if (wire == WIRE_LEN) {
                            int len = readLength();
                            int prev = pushLimit(len, depth + 1);
                            if (target.kind != RawAnyValue.KVLIST || target.kvListValues == null) {
                                target.kind = RawAnyValue.KVLIST;
                                target.kvListValues = new ArrayList<>();
                            }
                            readKvListValueInto(target.kvListValues, depth + 1);
                            popLimit(prev);
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 7 -> {
                        if (wire == WIRE_LEN) {
                            target.kind = RawAnyValue.BYTES;
                            target.bytesValue = readBytes();
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    case 8 -> {
                        if (wire == WIRE_VARINT) {
                            readVarint64();
                            target.kind = RawAnyValue.NONE;
                        } else {
                            skipField(wire, field, depth);
                        }
                    }
                    default -> skipField(wire, field, depth);
                }
            }
        }

        private void readArrayValueInto(List<RawAnyValue> values, int depth) throws InvalidOtlpPayloadException {
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    RawAnyValue element = new RawAnyValue();
                    readAnyValueInto(element, depth + 1);
                    values.add(element);
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
        }

        private void readKvListValueInto(List<RawKeyValue> values, int depth) throws InvalidOtlpPayloadException {
            while (pos < limit) {
                int tag = readTag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1 && wire == WIRE_LEN) {
                    int len = readLength();
                    int prev = pushLimit(len, depth + 1);
                    values.add(readKeyValue(depth + 1));
                    popLimit(prev);
                } else {
                    skipField(wire, field, depth);
                }
            }
        }

        private Map<String, AttributeValue> toAttributeMap(List<RawKeyValue> rawAttributes) {
            Map<String, AttributeValue> map = new LinkedHashMap<>(rawAttributes.size());
            for (RawKeyValue kv : rawAttributes) {
                AttributeValue value = kv.value() != null ? kv.value().toAttributeValue(maxAttrChars) : null;
                if (value != null) {
                    map.put(kv.key(), value);
                }
            }
            return map;
        }

        private static String extractServiceName(List<RawKeyValue> attributes) {
            for (RawKeyValue kv : attributes) {
                if ("service.name".equals(kv.key()) && kv.value() != null && kv.value().kind == RawAnyValue.STRING) {
                    String name = kv.value().stringValue;
                    if (name != null && !name.isBlank()) {
                        return name;
                    }
                }
            }
            return "unknown_service";
        }

        private String truncate(String value) {
            return TelemetryLimits.truncate(value, maxAttrChars);
        }

        private int readTag() throws InvalidOtlpPayloadException {
            long raw = readVarint64();
            if (raw <= 0L || (raw & ~0xFFFFFFFFL) != 0L || (raw >>> 3) == 0L) {
                throw new InvalidOtlpPayloadException("Invalid protobuf field tag");
            }
            return (int) raw;
        }

        private long readVarint64() throws InvalidOtlpPayloadException {
            long result = 0L;
            for (int shift = 0; shift < 64; shift += 7) {
                if (pos >= limit) {
                    throw new InvalidOtlpPayloadException("Truncated protobuf varint");
                }
                byte b = buf[pos++];
                if (shift == 63 && (b & 0xFE) != 0) {
                    throw new InvalidOtlpPayloadException("Malformed 64-bit protobuf varint");
                }
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
            }
            throw new InvalidOtlpPayloadException("Malformed protobuf varint");
        }

        private long readFixed64() throws InvalidOtlpPayloadException {
            if (limit - pos < 8) {
                throw new InvalidOtlpPayloadException("Truncated protobuf fixed64");
            }
            int p = pos;
            pos += 8;
            return (buf[p] & 0xFFL)
                    | ((buf[p + 1] & 0xFFL) << 8)
                    | ((buf[p + 2] & 0xFFL) << 16)
                    | ((buf[p + 3] & 0xFFL) << 24)
                    | ((buf[p + 4] & 0xFFL) << 32)
                    | ((buf[p + 5] & 0xFFL) << 40)
                    | ((buf[p + 6] & 0xFFL) << 48)
                    | ((buf[p + 7] & 0xFFL) << 56);
        }

        private int readLength() throws InvalidOtlpPayloadException {
            long len = readVarint64();
            if (len < 0L || len > limit - pos) {
                throw new InvalidOtlpPayloadException("Invalid length-delimited field length: " + len);
            }
            return (int) len;
        }

        private byte[] readBytes() throws InvalidOtlpPayloadException {
            int len = readLength();
            if (len == 0) {
                return EMPTY_BYTES;
            }
            byte[] copy = new byte[len];
            System.arraycopy(buf, pos, copy, 0, len);
            pos += len;
            return copy;
        }

        private String readString() throws InvalidOtlpPayloadException {
            int len = readLength();
            if (len == 0) {
                return "";
            }
            CharsetDecoder decoder = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            try {
                CharBuffer decoded = decoder.decode(ByteBuffer.wrap(buf, pos, len));
                pos += len;
                return decoded.toString();
            } catch (CharacterCodingException ex) {
                throw new InvalidOtlpPayloadException("Invalid UTF-8 in OTLP string field", ex);
            }
        }

        private void skipField(int wireType, int fieldNumber, int depth) throws InvalidOtlpPayloadException {
            switch (wireType) {
                case WIRE_VARINT -> readVarint64();
                case WIRE_FIXED64 -> {
                    if (limit - pos < 8) {
                        throw new InvalidOtlpPayloadException("Truncated protobuf fixed64");
                    }
                    pos += 8;
                }
                case WIRE_LEN -> {
                    int len = readLength();
                    pos += len;
                }
                case WIRE_START_GROUP -> {
                    if (depth >= MAX_RECURSION_DEPTH) {
                        throw new InvalidOtlpPayloadException(
                                "OTLP message exceeds maximum nesting depth of " + MAX_RECURSION_DEPTH);
                    }
                    while (true) {
                        if (pos >= limit) {
                            throw new InvalidOtlpPayloadException("Unclosed protobuf group");
                        }
                        int innerTag = readTag();
                        int innerField = innerTag >>> 3;
                        int innerWire = innerTag & 7;
                        if (innerWire == WIRE_END_GROUP) {
                            if (innerField != fieldNumber) {
                                throw new InvalidOtlpPayloadException("Mismatched protobuf end-group tag");
                            }
                            break;
                        }
                        skipField(innerWire, innerField, depth + 1);
                    }
                }
                case WIRE_FIXED32 -> {
                    if (limit - pos < 4) {
                        throw new InvalidOtlpPayloadException("Truncated protobuf fixed32");
                    }
                    pos += 4;
                }
                default -> throw new InvalidOtlpPayloadException("Invalid protobuf wire type: " + wireType);
            }
        }
    }
}
