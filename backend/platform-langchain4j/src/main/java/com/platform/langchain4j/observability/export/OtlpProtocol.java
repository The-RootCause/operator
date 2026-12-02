package com.platform.langchain4j.observability.export;

import java.util.Locale;

/** The two OTLP transports this platform exports with ({@code OTEL_EXPORTER_OTLP_PROTOCOL} names). */
public enum OtlpProtocol {
    HTTP_PROTOBUF("http/protobuf"),
    GRPC("grpc");

    private final String wireName;

    OtlpProtocol(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    /** Accepts {@code http/protobuf}, {@code http}, {@code grpc} (any case); blank → {@code null}. */
    public static OtlpProtocol parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "http/protobuf", "http", "http_protobuf", "http-protobuf" -> HTTP_PROTOBUF;
            case "grpc" -> GRPC;
            default -> throw new IllegalArgumentException(
                    "Unsupported OTLP protocol '" + value + "' (use http/protobuf or grpc)");
        };
    }
}
