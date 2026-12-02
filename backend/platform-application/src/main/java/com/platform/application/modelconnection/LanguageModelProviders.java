package com.platform.application.modelconnection;

import com.platform.application.modelconnection.ModelConnectionDtos.FieldSpec;
import com.platform.domain.Provider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Per-provider rules for language-model connections: which {@link Provider} the model rows run on,
 * preset base URLs, which connection fields are required, and the wizard field schema
 * ({@code GET /api/v1/model-connections/catalog/{provider}/fields}).
 *
 * <p>Catalog ids map to runtime providers as follows:
 * <ul>
 *   <li>The design's six (OPENAI, ANTHROPIC, AZURE_OPENAI, BEDROCK, VERTEX_AI, OPENAI_COMPATIBLE)
 *       each run on their own {@link Provider}.</li>
 *   <li>OLLAMA is its own catalog provider. Its rows keep {@link Provider#OLLAMA}, which talks to
 *       Ollama's OpenAI-compatible {@code /v1} endpoint, so there's no extra module. Connections
 *       wrapped by the migration keep provider OLLAMA.</li>
 *   <li>GOOGLE_AI_GEMINI, MISTRAL_AI, HUGGING_FACE and WATSONX map to their own LangChain4j
 *       modules.</li>
 *   <li>GROQ, DEEPSEEK, TOGETHER, OPENROUTER, FIREWORKS and GITHUB_MODELS are presets: rows run as
 *       {@link Provider#OPENAI_COMPATIBLE} with a prefilled, editable base URL. GitHub Models has
 *       no LangChain4j module in the 1.20.0 BOM, so it's a preset too.</li>
 * </ul>
 */
public final class LanguageModelProviders {

    /**
     * @param configProvider    the {@link Provider} model rows get
     * @param presetBaseUrl     default base URL (presets, Ollama, Hugging Face router, watsonx region); null = none
     * @param requiresKey       a credential is mandatory
     * @param baseUrlRequired   the user must supply a base URL / endpoint (no usable default)
     * @param usesBaseUrl       the connection stores a base URL at all
     * @param usesApiVersion    Azure api-version
     * @param usesRegion        Bedrock region / Vertex location
     * @param defaultRegion     default for {@code usesRegion}
     * @param usesCloudProject  GCP project id (Vertex) / watsonx project id
     * @param fields            wizard fields, in display order
     */
    public record Spec(String id, Provider configProvider, String presetBaseUrl, boolean requiresKey, boolean baseUrlRequired,
                       boolean usesBaseUrl, boolean usesApiVersion, boolean usesRegion, String defaultRegion,
                       boolean usesCloudProject, List<FieldSpec> fields) {
    }

    private static final List<String> BEDROCK_REGIONS = List.of("us-east-1", "us-east-2", "us-west-2", "eu-central-1",
            "eu-west-1", "eu-west-3", "ap-northeast-1", "ap-southeast-1", "ap-southeast-2", "ap-south-1");
    private static final List<String> VERTEX_LOCATIONS = List.of("us-central1", "us-east1", "us-east4", "us-west1",
            "europe-west1", "europe-west3", "europe-west4", "europe-west9", "asia-northeast1", "asia-southeast1", "global");
    private static final List<String> WATSONX_URLS = List.of("https://us-south.ml.cloud.ibm.com",
            "https://eu-de.ml.cloud.ibm.com", "https://eu-gb.ml.cloud.ibm.com", "https://jp-tok.ml.cloud.ibm.com",
            "https://au-syd.ml.cloud.ibm.com", "https://ca-tor.ml.cloud.ibm.com");

    private static final Map<String, Spec> SPECS = new LinkedHashMap<>();

    static {
        add(new Spec("OPENAI", Provider.OPENAI, null, true, false, true, false, false, null, false, List.of(
                key("secrets.OPENAI_KEY", true, "Pick an environment secret, or paste a key to save it as one."),
                new FieldSpec("baseUrl", "Base URL", "url", false, "https://api.openai.com/v1",
                        "Optional: a proxy or gateway in front of OpenAI.", null))));
        add(new Spec("ANTHROPIC", Provider.ANTHROPIC, null, true, false, false, false, false, null, false, List.of(
                key("secrets.ANTHROPIC_KEY", true, "Pick an environment secret, or paste a key to save it as one."))));
        add(new Spec("AZURE_OPENAI", Provider.AZURE_OPENAI, null, true, true, true, true, false, null, false, List.of(
                new FieldSpec("baseUrl", "Endpoint", "url", true, "https://my-resource.openai.azure.com",
                        "Your Azure OpenAI resource endpoint. Each model is a deployment name on it.", null),
                new FieldSpec("apiVersion", "API version", "text", false, "2024-10-21", "Azure OpenAI data-plane api-version.", null),
                key("secrets.AZURE_OPENAI_KEY", true, "Key 1 or Key 2 of the resource."))));
        add(new Spec("BEDROCK", Provider.BEDROCK, null, true, false, false, false, true, "us-east-1", false, List.of(
                new FieldSpec("region", "Region", "select", true, "us-east-1", "AWS region where the models are enabled.", BEDROCK_REGIONS),
                new FieldSpec("credentialRef", "AWS credentials", "text", true, "secrets.AWS_BEDROCK",
                        "A secret holding {\"accessKeyId\":\"…\",\"secretAccessKey\":\"…\"}.", null))));
        add(new Spec("VERTEX_AI", Provider.VERTEX_AI, null, false, false, false, false, true, "us-central1", true, List.of(
                new FieldSpec("cloudProject", "GCP project id", "text", true, "my-gcp-project", "The project Vertex AI is enabled in.", null),
                new FieldSpec("region", "Location", "select", true, "us-central1", "Vertex AI location.", VERTEX_LOCATIONS),
                new FieldSpec("credentialRef", "Service account key", "text", false, "secrets.GCP_SERVICE_ACCOUNT",
                        "A secret holding a service-account JSON key. Leave empty to use the server's Application Default Credentials.",
                        null))));
        add(new Spec("OPENAI_COMPATIBLE", Provider.OPENAI_COMPATIBLE, null, false, true, true, false, false, null, false, List.of(
                new FieldSpec("baseUrl", "Base URL", "url", true, "http://vllm:8000/v1",
                        "Any OpenAI-compatible /v1 endpoint: vLLM, LiteLLM, a corporate gateway.", null),
                key("secrets.GATEWAY_KEY", false, "Optional. Leave empty for endpoints without auth."))));
        // ---- extras ----
        add(new Spec("OLLAMA", Provider.OLLAMA, "http://localhost:11434/v1", false, false, true, false, false, null, false, List.of(
                new FieldSpec("baseUrl", "Ollama URL", "url", true, "http://host.docker.internal:11434/v1",
                        "Ollama server URL, reachable from the backend. The root (…:11434) and the OpenAI-compatible …/v1 both work.", null),
                key("secrets.OLLAMA_KEY", false, "Optional. Only if your Ollama sits behind an auth proxy."))));
        add(new Spec("GOOGLE_AI_GEMINI", Provider.GOOGLE_AI_GEMINI, null, true, false, false, false, false, null, false, List.of(
                key("secrets.GEMINI_API_KEY", true, "A Gemini API key from Google AI Studio."))));
        add(new Spec("MISTRAL_AI", Provider.MISTRAL_AI, null, true, false, false, false, false, null, false, List.of(
                key("secrets.MISTRAL_API_KEY", true, "A key from console.mistral.ai."))));
        add(new Spec("HUGGING_FACE", Provider.HUGGING_FACE, "https://router.huggingface.co/v1", true, false, true, false, false,
                null, false, List.of(
                        key("secrets.HF_TOKEN", true, "A Hugging Face access token with Inference Providers permission."),
                        new FieldSpec("baseUrl", "Router URL", "url", false, "https://router.huggingface.co/v1",
                                "OpenAI-compatible router, or your own Inference Endpoint's /v1 URL.", null))));
        add(new Spec("WATSONX", Provider.WATSONX, "https://us-south.ml.cloud.ibm.com", true, false, true, false, false, null, true,
                List.of(new FieldSpec("baseUrl", "Region URL", "select", true, "https://us-south.ml.cloud.ibm.com",
                                "watsonx.ai regional endpoint.", WATSONX_URLS),
                        new FieldSpec("cloudProject", "Project id", "text", true, "watsonx project id",
                                "The watsonx.ai project the models run in.", null),
                        key("secrets.WATSONX_API_KEY", true, "An IBM Cloud API key."))));
        preset("GROQ", "https://api.groq.com/openai/v1", "secrets.GROQ_API_KEY");
        preset("DEEPSEEK", "https://api.deepseek.com/v1", "secrets.DEEPSEEK_API_KEY");
        preset("TOGETHER", "https://api.together.xyz/v1", "secrets.TOGETHER_API_KEY");
        preset("OPENROUTER", "https://openrouter.ai/api/v1", "secrets.OPENROUTER_API_KEY");
        preset("FIREWORKS", "https://api.fireworks.ai/inference/v1", "secrets.FIREWORKS_API_KEY");
        preset("GITHUB_MODELS", "https://models.github.ai/inference", "secrets.GITHUB_MODELS_TOKEN");
    }

    private LanguageModelProviders() {
    }

    private static void add(Spec spec) {
        SPECS.put(spec.id(), spec);
    }

    private static void preset(String id, String baseUrl, String keyPlaceholder) {
        add(new Spec(id, Provider.OPENAI_COMPATIBLE, baseUrl, true, false, true, false, false, null, false, List.of(
                key(keyPlaceholder, true, "Pick an environment secret, or paste a key to save it as one."),
                new FieldSpec("baseUrl", "Base URL", "url", false, baseUrl, "Prefilled; change it only for a proxy.", null))));
    }

    private static FieldSpec key(String placeholder, boolean required, String help) {
        return new FieldSpec("credentialRef", "API key", "text", required, placeholder, help, null);
    }

    public static Optional<Spec> find(String id) {
        return Optional.ofNullable(SPECS.get(id));
    }

    public static Spec require(String id) {
        return find(id).orElseThrow(() -> new IllegalArgumentException("Unknown language-model provider: " + id));
    }

    /** All provider ids this backend implements (used by tests to keep the catalog in sync). */
    public static List<String> ids() {
        return List.copyOf(SPECS.keySet());
    }

    /** Preset ids whose discovery needs a non-{@code /models} list URL (see ModelDiscoveryClient). */
    static String discoveryPreset(String id) {
        return "GITHUB_MODELS".equals(id) ? id : null;
    }
}
