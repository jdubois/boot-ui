package io.github.jdubois.bootui.engine.telemetry;

/**
 * Thrown when an incoming OTLP/HTTP trace payload violates protobuf wire framing, UTF-8 string
 * encoding, or nesting bounds.
 */
public final class InvalidOtlpPayloadException extends Exception {

    public InvalidOtlpPayloadException(String message) {
        super(message);
    }

    public InvalidOtlpPayloadException(String message, Throwable cause) {
        super(message, cause);
    }
}
