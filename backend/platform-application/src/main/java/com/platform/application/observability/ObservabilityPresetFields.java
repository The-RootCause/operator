package com.platform.application.observability;

import com.platform.langchain4j.observability.export.ObservabilityPreset;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The wizard's per-preset metadata (docs/integrations-contract.md §6): tagline, regions and the
 * labelled credential fields, plus how those fields become vendor headers and back.
 *
 * <p>Secret field values are never stored on their own: they live only inside the (encrypted)
 * header they build, and are recovered from it with {@link #readFromHeaders} (e.g. a Langfuse
 * {@code publicKey} change without a new {@code secretKey} decodes the stored Basic header and reuses
 * its secret part). Non-secret values live in the row's {@code settings}.
 */
public final class ObservabilityPresetFields {

    public static final String KIND_SECRET = "secret";
    public static final String KIND_TEXT = "text";
    public static final String KIND_SELECT = "select";
    /** {@code settings} key of the chosen region. */
    public static final String REGION_KEY = "region";
    static final String PROJECT_NAME_RESOURCE = "openinference.project.name";

    public record Option(String value, String label) {
    }

    public record Region(String id, String label, String endpoint) {
    }

    /** {@code header}: for a secret field, the header its value is stored in ("set" ⇔ that header is stored). */
    public record Field(String key, String label, String kind, boolean required, String placeholder, String help,
                        List<Option> options, String defaultValue, String header) {
        public boolean secret() {
            return KIND_SECRET.equals(kind);
        }
    }

    public record Spec(String tagline, List<Region> regions, List<Field> fields, boolean freeHeaders,
                       List<String> managedHeaders) {
        public Optional<Field> field(String key) {
            return fields.stream().filter(f -> f.key().equals(key)).findFirst();
        }

        public Optional<Region> region(String id) {
            return regions.stream().filter(r -> r.id().equals(id)).findFirst();
        }
    }

    private ObservabilityPresetFields() {
    }

    private static Field secret(String key, String label, boolean required, String placeholder, String help, String header) {
        return new Field(key, label, KIND_SECRET, required, placeholder, help, null, null, header);
    }

    private static Field text(String key, String label, boolean required, String placeholder, String help) {
        return new Field(key, label, KIND_TEXT, required, placeholder, help, null, null, null);
    }

    public static Spec spec(ObservabilityPreset preset) {
        return switch (preset) {
            case BRAINTRUST -> new Spec("Evals and LLM tracing", List.of(), List.of(
                    secret("apiKey", "API key", true, "sk-…", "Braintrust → Settings → API keys.", "Authorization"),
                    new Field("parentKind", "Log to", KIND_SELECT, true, null, "Where Braintrust files the traces.",
                            List.of(new Option("project_name", "Project name"), new Option("project_id", "Project ID")), "project_name", null),
                    text("parent", "Project", true, "my-project", "The Braintrust project name or id (sent as x-bt-parent).")),
                    false, List.of("Authorization", "x-bt-parent"));
            case PHOENIX -> new Spec("Open-source LLM tracing", List.of(), List.of(
                    secret("apiKey", "API key", false, "Phoenix API key", "Only needed when Phoenix authentication is enabled.", "Authorization"),
                    text("projectName", "Project name", false, "default",
                            "Phoenix project for these traces. Defaults to this platform project's name.")),
                    false, List.of("Authorization", "x-project-name"));
            case ARIZE -> new Spec("LLM observability and evals", List.of(), List.of(
                    text("spaceId", "Space ID", true, "U3BhY2U6…", "Arize AX → Space settings → Space ID."),
                    secret("apiKey", "API key", true, "Arize API key", "Arize AX → Space settings → API keys.", "api_key"),
                    text("projectName", "Project name", false, "support-bot",
                            "Arize project for these traces. Defaults to this platform project's name.")),
                    false, List.of("space_id", "api_key"));
            case LANGFUSE -> new Spec("Open-source LLM engineering platform", List.of(
                    new Region("eu", "EU (cloud.langfuse.com)", "https://cloud.langfuse.com/api/public/otel/v1/traces"),
                    new Region("us", "US (us.cloud.langfuse.com)", "https://us.cloud.langfuse.com/api/public/otel/v1/traces")),
                    List.of(
                            text("publicKey", "Public key", true, "pk-lf-…", "Langfuse → Project settings → API keys."),
                            secret("secretKey", "Secret key", true, "sk-lf-…", "Shown once, when the key pair is created.", "Authorization")),
                    false, List.of("Authorization", "x-langfuse-ingestion-version"));
            case HONEYCOMB -> new Spec("Observability for distributed systems", List.of(
                    new Region("us", "US (api.honeycomb.io)", "https://api.honeycomb.io/v1/traces"),
                    new Region("eu", "EU (api.eu1.honeycomb.io)", "https://api.eu1.honeycomb.io/v1/traces")),
                    List.of(
                            secret("apiKey", "API key", true, "Ingest key", "Honeycomb → Environment settings → API keys (an ingest key).", "x-honeycomb-team"),
                            text("dataset", "Dataset", false, "support-bot",
                                    "Classic environments only; newer environments name the dataset after the service.")),
                    false, List.of("x-honeycomb-team", "x-honeycomb-dataset"));
            case DATADOG -> new Spec("LLM Observability and APM", List.of(), List.of(
                    secret("apiKey", "API key", false, "DD API key",
                            "Agentless intake only. Leave empty when sending to a Datadog Agent or Collector.", "dd-api-key"),
                    new Field("product", "Send to", KIND_SELECT, false, null, "LLM Observability or APM traces.",
                            List.of(new Option("llmobs", "LLM Observability"), new Option("apm", "APM")), "llmobs", null)),
                    false, List.of("dd-api-key", "dd-otlp-source", "DD-LLMObs-Enabled"));
            case OTLP -> new Spec("Any OpenTelemetry collector", List.of(), List.of(), true, List.of());
        };
    }

    /**
     * Vendor headers built from the complete field values (secrets in plaintext). Only the
     * {@link Spec#managedHeaders()} are ever produced; a missing optional value yields no header.
     */
    public static Map<String, String> buildHeaders(ObservabilityPreset preset, Map<String, String> v) {
        Map<String, String> h = new LinkedHashMap<>();
        switch (preset) {
            case BRAINTRUST -> {
                put(h, "Authorization", bearer(v.get("apiKey")));
                if (present(v.get("parent"))) {
                    String kind = present(v.get("parentKind")) ? v.get("parentKind") : "project_name";
                    h.put("x-bt-parent", kind + ":" + v.get("parent"));
                }
            }
            case PHOENIX -> {
                put(h, "Authorization", bearer(v.get("apiKey")));
                put(h, "x-project-name", v.get("projectName"));
            }
            case ARIZE -> {
                put(h, "space_id", v.get("spaceId"));
                put(h, "api_key", v.get("apiKey"));
            }
            case LANGFUSE -> {
                if (present(v.get("publicKey")) && present(v.get("secretKey"))) {
                    h.put("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                            (v.get("publicKey") + ":" + v.get("secretKey")).getBytes(StandardCharsets.UTF_8)));
                }
                h.put("x-langfuse-ingestion-version", "4");
            }
            case HONEYCOMB -> {
                put(h, "x-honeycomb-team", v.get("apiKey"));
                put(h, "x-honeycomb-dataset", v.get("dataset"));
            }
            case DATADOG -> {
                put(h, "dd-api-key", v.get("apiKey"));
                if (!"apm".equals(v.get("product"))) {
                    h.put("dd-otlp-source", "llmobs");
                    h.put("DD-LLMObs-Enabled", "true");
                }
            }
            case OTLP -> {
            }
        }
        return h;
    }

    /**
     * Field values recoverable from stored plaintext headers (header names match
     * case-insensitively): every secret, plus non-secret values a V9_1 row only has as a header.
     */
    public static Map<String, String> readFromHeaders(ObservabilityPreset preset, Map<String, String> headers) {
        Map<String, String> v = new LinkedHashMap<>();
        switch (preset) {
            case BRAINTRUST -> {
                put(v, "apiKey", stripScheme(header(headers, "Authorization"), "Bearer"));
                String parent = header(headers, "x-bt-parent");
                if (parent != null) {
                    int colon = parent.indexOf(':');
                    if (colon > 0 && (parent.startsWith("project_name:") || parent.startsWith("project_id:"))) {
                        v.put("parentKind", parent.substring(0, colon));
                        put(v, "parent", parent.substring(colon + 1));
                    }
                }
            }
            case PHOENIX -> {
                put(v, "apiKey", stripScheme(header(headers, "Authorization"), "Bearer"));
                put(v, "projectName", header(headers, "x-project-name"));
            }
            case ARIZE -> {
                put(v, "spaceId", header(headers, "space_id"));
                put(v, "apiKey", header(headers, "api_key"));
            }
            case LANGFUSE -> {
                String basic = stripScheme(header(headers, "Authorization"), "Basic");
                if (basic != null) {
                    try {
                        String decoded = new String(Base64.getDecoder().decode(basic), StandardCharsets.UTF_8);
                        int colon = decoded.indexOf(':');
                        if (colon > 0) {
                            v.put("publicKey", decoded.substring(0, colon));
                            put(v, "secretKey", decoded.substring(colon + 1));
                        }
                    } catch (IllegalArgumentException ignored) {
                        // Not base64: nothing recoverable.
                    }
                }
            }
            case HONEYCOMB -> {
                put(v, "apiKey", header(headers, "x-honeycomb-team"));
                put(v, "dataset", header(headers, "x-honeycomb-dataset"));
            }
            case DATADOG -> {
                put(v, "apiKey", header(headers, "dd-api-key"));
                if (header(headers, "dd-otlp-source") == null && !headers.isEmpty()) {
                    v.put("product", "apm");
                }
            }
            case OTLP -> {
            }
        }
        return v;
    }

    /**
     * Per-destination resource attributes: {@code openinference.project.name} for Phoenix / Arize,
     * from the {@code projectName} field, else the platform project's name.
     */
    public static Map<String, String> resourceAttributes(ObservabilityPreset preset, Map<String, String> settings,
                                                         String platformProjectName) {
        Map<String, String> resource = new LinkedHashMap<>();
        if (preset != null && preset.usesProjectNameResource()) {
            String name = settings == null ? null : settings.get("projectName");
            if (!present(name)) {
                name = platformProjectName;
            }
            if (present(name)) {
                resource.put(PROJECT_NAME_RESOURCE, name);
            }
        }
        return resource;
    }

    static String header(Map<String, String> headers, String name) {
        if (headers == null) {
            return null;
        }
        return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue)
                .filter(ObservabilityPresetFields::present).findFirst().orElse(null);
    }

    private static String stripScheme(String value, String scheme) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.regionMatches(true, 0, scheme + " ", 0, scheme.length() + 1)) {
            String rest = trimmed.substring(scheme.length() + 1).trim();
            return rest.isEmpty() ? null : rest;
        }
        return null;
    }

    private static String bearer(String token) {
        return present(token) ? "Bearer " + token : null;
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (present(value)) {
            map.put(key, value);
        }
    }

    static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
