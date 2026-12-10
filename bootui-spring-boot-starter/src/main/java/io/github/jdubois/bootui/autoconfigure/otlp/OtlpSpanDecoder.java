package io.github.jdubois.bootui.autoconfigure.otlp;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.engine.telemetry.InvalidOtlpPayloadException;
import io.github.jdubois.bootui.engine.telemetry.NormalizedSpan;
import io.github.jdubois.bootui.engine.telemetry.OtlpProtobufDecoder;
import java.util.List;
import java.util.Objects;

/**
 * Decodes OTLP/HTTP protobuf trace payloads into a flat list of
 * {@link NormalizedSpan} instances suitable for the BootUI telemetry store.
 */
public final class OtlpSpanDecoder {

    private final OtlpProtobufDecoder delegate;

    public OtlpSpanDecoder(BootUiProperties.Telemetry config) {
        Objects.requireNonNull(config, "config");
        this.delegate = new OtlpProtobufDecoder(config::getMaxAttributeValueBytes);
    }

    public List<NormalizedSpan> decode(byte[] body) throws InvalidOtlpPayloadException {
        return delegate.decode(body);
    }
}
