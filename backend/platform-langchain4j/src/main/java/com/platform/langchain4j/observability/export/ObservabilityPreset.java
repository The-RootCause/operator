package com.platform.langchain4j.observability.export;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Known OTLP destinations: a default endpoint/protocol plus the headers the vendor expects. Purely
 * a convenience — every preset is plain OTLP, and {@code endpoint}/{@code headers} given explicitly
 * always win. Endpoints and header formats were checked against each vendor's docs on 2026-11-26
 * (URLs in {@link #docsUrl()}).
 */
public enum ObservabilityPreset {

    BRAINTRUST("braintrust", "Braintrust",
            "https://api.braintrust.dev/otel/v1/traces", OtlpProtocol.HTTP_PROTOBUF,
            List.of(new HeaderHint("Authorization", "Bearer <BRAINTRUST_API_KEY>", true),
                    new HeaderHint("x-bt-parent", "project_name:<project> or project_id:<id>", true)),
            "https://docs.braintrust.dev/integrations/sdk-integrations/opentelemetry"),

    PHOENIX("phoenix", "Arize Phoenix",
            "http://localhost:6006/v1/traces", OtlpProtocol.HTTP_PROTOBUF,
            List.of(new HeaderHint("Authorization", "Bearer <PHOENIX_API_KEY> (only when auth is enabled)", false),
                    new HeaderHint("x-project-name", "<phoenix project> (Phoenix 15.5+; else openinference.project.name)", false)),
            "https://arize.com/docs/phoenix/tracing/concepts-tracing/otel-openinference/exporter"),

    ARIZE("arize", "Arize AX",
            "https://otlp.arize.com/v1/traces", OtlpProtocol.HTTP_PROTOBUF,
            List.of(new HeaderHint("space_id", "<ARIZE_SPACE_ID>", true),
                    new HeaderHint("api_key", "<ARIZE_API_KEY>", true)),
            "https://arize.com/docs/ax/concepts/otel-openinference/exporter"),

    LANGFUSE("langfuse", "Langfuse",
            "https://cloud.langfuse.com/api/public/otel/v1/traces", OtlpProtocol.HTTP_PROTOBUF,
            List.of(new HeaderHint("Authorization", "Basic base64(<pk-lf-...>:<sk-lf-...>)", true),
                    new HeaderHint("x-langfuse-ingestion-version", "4 (recommended; avoids delayed ingestion)", false)),
            "https://langfuse.com/integrations/native/opentelemetry"),

    HONEYCOMB("honeycomb", "Honeycomb",
            "https://api.honeycomb.io/v1/traces", OtlpProtocol.HTTP_PROTOBUF,
            List.of(new HeaderHint("x-honeycomb-team", "<HONEYCOMB_API_KEY> (EU: api.eu1.honeycomb.io)", true)),
            "https://docs.honeycomb.io/send-data/opentelemetry/"),

    /**
     * Default = a Datadog Agent / Collector OTLP receiver. Agentless intake (preview): set the
     * site-specific endpoint from Datadog's docs plus {@code dd-api-key}; for LLM Observability also
     * {@code dd-otlp-source=llmobs}. Datadog's OTLP intake does not accept gRPC.
     */
    DATADOG("datadog", "Datadog",
            "http://localhost:4318/v1/traces", OtlpProtocol.HTTP_PROTOBUF,
            List.of(new HeaderHint("dd-api-key", "<DD_API_KEY> (agentless intake only)", false),
                    new HeaderHint("dd-otlp-source", "llmobs (LLM Observability, agentless only)", false)),
            "https://docs.datadoghq.com/llm_observability/instrumentation/otel_instrumentation/"),

    OTLP("otlp", "Generic OTLP collector",
            "http://localhost:4318/v1/traces", OtlpProtocol.HTTP_PROTOBUF,
            List.of(),
            "https://opentelemetry.io/docs/specs/otel/protocol/exporter/");

    /** A header the vendor expects; {@code placeholder} documents the value format. */
    public record HeaderHint(String name, String placeholder, boolean required) {
    }

    private final String id;
    private final String label;
    private final String defaultEndpoint;
    private final OtlpProtocol defaultProtocol;
    private final List<HeaderHint> headers;
    private final String docsUrl;

    ObservabilityPreset(String id, String label, String defaultEndpoint, OtlpProtocol defaultProtocol,
                        List<HeaderHint> headers, String docsUrl) {
        this.id = id;
        this.label = label;
        this.defaultEndpoint = defaultEndpoint;
        this.defaultProtocol = defaultProtocol;
        this.headers = headers;
        this.docsUrl = docsUrl;
    }

    public String id() {
        return id;
    }

    public String label() {
        return label;
    }

    public String defaultEndpoint() {
        return defaultEndpoint;
    }

    public OtlpProtocol defaultProtocol() {
        return defaultProtocol;
    }

    public List<HeaderHint> headers() {
        return headers;
    }

    public String docsUrl() {
        return docsUrl;
    }

    /** Whether the vendor's OTLP intake accepts gRPC (Langfuse and Datadog do not; Braintrust is undocumented). */
    public boolean supportsGrpc() {
        return this == PHOENIX || this == ARIZE || this == HONEYCOMB || this == OTLP;
    }

    /** Whether a per-destination {@code openinference.project.name} resource attribute is meaningful. */
    public boolean usesProjectNameResource() {
        return this == PHOENIX || this == ARIZE;
    }

    /** Case-insensitive lookup by {@link #id()}; blank → empty. */
    public static Optional<ObservabilityPreset> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String wanted = id.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values()).filter(p -> p.id.equals(wanted)).findFirst();
    }
}
