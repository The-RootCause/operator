package com.platform.langchain4j.observability.export;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Parses the {@code OTEL_EXPORTER_OTLP_HEADERS}-style {@code k=v,k2=v2} list. */
public final class OtlpHeaders {

    private OtlpHeaders() {
    }

    /**
     * Splits on ',' and then on the FIRST '=' (so base64 padding in a Basic auth value survives).
     * Values containing '%' are percent-decoded as the OTel spec describes; a literal space (common in
     * {@code Bearer <key>}) is kept as is. Blank entries are skipped; a key without '=' is rejected.
     */
    public static Map<String, String> parse(String raw) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return headers;
        }
        for (String entry : raw.split(",")) {
            if (entry.isBlank()) {
                continue;
            }
            int eq = entry.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("Malformed OTLP header entry (expected name=value): '"
                        + entry.trim().replaceAll("(?s)=.*", "") + "'");
            }
            String name = entry.substring(0, eq).trim();
            String value = entry.substring(eq + 1).trim();
            if (value.contains("%")) {
                try {
                    value = URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException ignored) {
                    // not actually percent-encoded; keep verbatim
                }
            }
            headers.put(name, value);
        }
        return headers;
    }
}
