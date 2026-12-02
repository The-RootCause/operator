package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.langchain4j.cache.PromptCacheConfig;
import com.platform.langchain4j.cache.PromptCacheHttpClientBuilder;
import com.platform.langchain4j.observability.TracingChatModelListener;
import com.platform.langchain4j.util.JsonNodes;
import com.platform.langchain4j.util.OllamaUrls;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.anthropic.AnthropicStreamingChatModel;
import dev.langchain4j.model.bedrock.BedrockCachePointPlacement;
import dev.langchain4j.model.bedrock.BedrockChatModel;
import dev.langchain4j.model.bedrock.BedrockChatRequestParameters;
import dev.langchain4j.model.bedrock.BedrockStreamingChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.CacheTTL;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Maps {@link ModelConfig#provider()} to a concrete LangChain4j chat model.
 *
 * <p>Provider coverage:
 * <ul>
 *   <li>{@code OPENAI}, {@code OLLAMA}, {@code OPENAI_COMPATIBLE}, {@code AZURE_OPENAI} — all four
 *       share ONE code path: a plain {@link OpenAiChatModel}/{@link OpenAiStreamingChatModel}
 *       builder, since all four speak the OpenAI Chat Completions HTTP shape. They differ only in
 *       {@code baseUrl}/auth-header construction, resolved by {@link #resolveOpenAiCompatibleTarget}
 *       into an {@link OpenAiCompatibleTarget} before the shared builder call:
 *       <ul>
 *         <li>{@code OPENAI} — no {@code baseUrl} override (the client's own
 *             {@code api.openai.com} default), plain {@code Authorization: Bearer} auth via
 *             {@code .apiKey(...)}.
 *         <li>{@code OLLAMA} — {@code baseUrl} defaults to {@code http://localhost:11434/v1}
 *             (Ollama's own OpenAI-compatible endpoint) when {@code params.baseUrl} is absent; a
 *             blank/missing API key is replaced with a placeholder bearer value (Ollama doesn't
 *             check it).
 *         <li>{@code OPENAI_COMPATIBLE} — same mechanism as {@code OLLAMA} but for any other
 *             OpenAI-API-compatible endpoint (vLLM, Together, Groq, a corporate gateway); no
 *             default {@code baseUrl} — {@code params.baseUrl} is required.
 *         <li>{@code AZURE_OPENAI} — <b>feasibility was verified directly against the pinned
 *             {@code langchain4j-open-ai:1.20.0} jar's real builder/client source</b> (downloaded
 *             {@code langchain4j-open-ai-1.20.0-sources.jar} from Maven Central and read it, not
 *             assumed from general LangChain4j knowledge) before this was implemented:
 *             <ul>
 *               <li>{@code OpenAiChatModelBuilder#customHeaders(Map<String,String>)} exists and is
 *                   merged on top of (never replacing) the client's own default headers by
 *                   {@code DefaultOpenAiClient.buildRequestHeaders()} — used here to inject Azure's
 *                   real {@code api-key: <key>} header. {@code .apiKey(...)} is deliberately never
 *                   called for Azure (left {@code null}), because
 *                   {@code DefaultOpenAiClient}'s constructor only ever adds the
 *                   {@code Authorization: Bearer <key>} default header {@code if (builder.apiKey !=
 *                   null)} — so simply not setting it is suficient to suppress OpenAI's own bearer
 *                   scheme entirely, with zero risk of Azure receiving a stray Authorization header.
 *               <li>{@code OpenAiChatModelBuilder#customQueryParams(Map<String,String>)} exists and
 *                   is appended to every request's URL by {@code DefaultOpenAiClient}/
 *                   {@code HttpRequest.Builder#buildUrl} (real query-string building, correctly
 *                   URL-encoded, {@code ?}/{@code &} chosen based on whether the base URL already
 *                   has a query string) — used here for Azure's required {@code api-version} param.
 *               <li>{@code HttpRequest.Builder#url(String baseUrl, String path)} strips one
 *                   trailing {@code /} off {@code baseUrl}, strips one leading {@code /} off
 *                   {@code path}, and joins them with exactly one {@code /} — and
 *                   {@code DefaultOpenAiClient.chatCompletion} always calls it with the fixed path
 *                   {@code "chat/completions"}. So embedding Azure's deployment-specific path
 *                   segment directly into the configured {@code baseUrl} (i.e.
 *                   {@code {endpoint}/openai/deployments/{deployment}}) produces exactly Azure's
 *                   real, documented URL shape once {@code "/chat/completions"} is appended:
 *                   {@code https://{resource}.openai.azure.com/openai/deployments/{deployment}/chat/completions}.
 *             </ul>
 *             Given all three hooks exist and compose exactly the way Azure's contract needs, full
 *             unification was feasible and is what's implemented — no separate
 *             {@code AzureOpenAiChatModel}/{@code AzureOpenAiStreamingChatModel} usage remains, and
 *             the {@code langchain4j-azure-open-ai} dependency has been removed from this module's
 *             {@code build.gradle.kts}. {@code params.baseUrl} is still the Azure resource
 *             "endpoint" (e.g. {@code https://<resource>.openai.azure.com}) and {@code modelName}
 *             is still the Azure "deployment name" — unchanged UI/wire contract from before this
 *             refactor. {@code params.apiVersion} is a new optional param (default
 *             {@value #DEFAULT_AZURE_API_VERSION}, a real documented Azure OpenAI GA API version)
 *             for when a deployment needs a different one. The pre-existing
 *             {@code maxCompletionTokens}-not-{@code maxTokens} / only-send-{@code temperature}
 *             -when-explicit quirks (see {@link #buildOpenAiCompatibleModel} javadoc) are preserved
 *             exactly, gated on the one remaining {@code if (provider == AZURE_OPENAI)} branch this
 *             class still needs for Azure's request-parameter differences (not URL/header — those
 *             are fully data-driven via {@link OpenAiCompatibleTarget}).
 *       </ul>
 *   <li><b>Prompt caching</b> ({@code params.promptCache}, see {@link PromptCacheConfig}): only when
 *       enabled does a model get the native Anthropic cache flags and/or a
 *       {@link PromptCacheHttpClientBuilder}; with it off nothing about the builder changes, so the
 *       request bytes are exactly those of a model without the setting.
 *   <li>{@code ANTHROPIC} — real, genuinely separate implementation (Anthropic's Messages API is not
 *       OpenAI-Chat-Completions-shaped) against {@code langchain4j-anthropic}. Untouched by this
 *       unification.
 *   <li>{@code BEDROCK} — real, genuinely separate implementation (AWS SigV4/IAM request signing,
 *       not a bearer-token REST API) against {@code langchain4j-bedrock}, <b>verified published at
 *       1.20.0</b> — the same line as this build's pinned {@code langchain4j-bom} — via the
 *       artifact's real {@code maven-metadata.xml} on Maven Central (the same "don't trust
 *       search.maven.org's index, read the real metadata" verification this class already documents
 *       for {@code langchain4j-azure-open-ai}). See {@link #parseBedrockCredentials} for the
 *       deliberate credential-storage design (a JSON blob reusing {@code api_keys.value}'s existing
 *       single-string encrypted column, since Bedrock needs an access-key-id + secret-access-key
 *       pair rather than one key) and its known frontend UX gap.
 * </ul>
 */
@Component
public class ChatModelFactoryImpl implements ChatModelFactory {

    private static final double DEFAULT_TEMPERATURE = 0.7;
    private static final int DEFAULT_MAX_TOKENS = 1024;
    private static final String DEFAULT_OLLAMA_BASE_URL = "http://localhost:11434/v1";
    private static final String OLLAMA_PLACEHOLDER_API_KEY = "ollama";
    /**
     * A real, documented Azure OpenAI Chat Completions GA API version, used only when
     * {@code params.apiVersion} is absent. Overridable per model config since Azure regularly ships
     * newer versions and a given deployment may require one specifically.
     */
    private static final String DEFAULT_AZURE_API_VERSION = "2024-10-21";
    private static final String DEFAULT_BEDROCK_REGION = "us-east-1";
    static final String HUGGING_FACE_ROUTER_BASE_URL = "https://router.huggingface.co/v1";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final TracingChatModelListener tracingChatModelListener;

    public ChatModelFactoryImpl(TracingChatModelListener tracingChatModelListener) {
        this.tracingChatModelListener = tracingChatModelListener;
    }

    @Override
    public ChatModel createChatModel(ModelConfig modelConfig, String decryptedApiKey) {
        return createChatModel(modelConfig, decryptedApiKey, null);
    }

    @Override
    public ChatModel createChatModel(ModelConfig modelConfig, String decryptedApiKey, UUID conversationId) {
        double temperature = JsonNodes.asDouble(modelConfig.params(), "temperature", DEFAULT_TEMPERATURE);
        int maxTokens = JsonNodes.asInt(modelConfig.params(), "maxTokens", DEFAULT_MAX_TOKENS);
        List<ChatModelListener> listeners = tracingListeners(conversationId, modelConfig);

        return switch (modelConfig.provider()) {
            case OPENAI, OLLAMA, OPENAI_COMPATIBLE, AZURE_OPENAI ->
                    buildOpenAiCompatibleModel(modelConfig, decryptedApiKey, temperature, maxTokens, listeners);
            case ANTHROPIC -> {
                AnthropicChatModel.AnthropicChatModelBuilder builder = AnthropicChatModel.builder()
                        .apiKey(decryptedApiKey)
                        .modelName(modelConfig.modelName())
                        .temperature(temperature)
                        .maxTokens(maxTokens)
                        .timeout(timeoutOf(modelConfig))
                        .listeners(listeners);
                PromptCacheConfig cache = PromptCacheConfig.fromParams(modelConfig.params());
                if (cache.enabled()) {
                    // Native breakpoints on the last system block and the last tool; the rewriter
                    // adds the TTL and the automatic (conversation-tail) breakpoint.
                    builder.cacheSystemMessages(true)
                            .cacheTools(true)
                            .httpClientBuilder(PromptCacheHttpClientBuilder.forConfig(cache, PromptCacheConfig.Mode.ANTHROPIC));
                }
                yield builder.build();
            }
            case BEDROCK -> buildBedrockModel(modelConfig, decryptedApiKey, temperature, maxTokens, listeners);
            case HUGGING_FACE -> buildOpenAiCompatibleModel(modelConfig, decryptedApiKey, temperature, maxTokens, listeners);
            case GOOGLE_AI_GEMINI -> ExtraProviderModels.googleAiGemini(modelConfig, decryptedApiKey, temperature, maxTokens,
                    timeoutOf(modelConfig), listeners);
            case MISTRAL_AI -> ExtraProviderModels.mistral(modelConfig, decryptedApiKey, temperature, maxTokens,
                    timeoutOf(modelConfig), listeners);
            case VERTEX_AI -> ExtraProviderModels.vertexGemini(modelConfig, decryptedApiKey, temperature, maxTokens, listeners);
            case WATSONX -> ExtraProviderModels.watsonx(modelConfig, decryptedApiKey, temperature, maxTokens,
                    timeoutOf(modelConfig), listeners);
        };
    }

    @Override
    public StreamingChatModel createStreamingChatModel(ModelConfig modelConfig, String decryptedApiKey) {
        return createStreamingChatModel(modelConfig, decryptedApiKey, null);
    }

    /** No listener at all when tracing isn't wired (unit tests construct this with a null/mock listener). */
    private List<ChatModelListener> tracingListeners(UUID conversationId, ModelConfig modelConfig) {
        if (tracingChatModelListener == null) {
            return List.of();
        }
        // The platform provider, not LangChain4j's ModelProvider: OLLAMA/OPENAI_COMPATIBLE/AZURE all
        // run through OpenAiChatModel here and would otherwise be reported as openai.
        ChatModelListener listener = tracingChatModelListener.forConversation(conversationId,
                modelConfig != null && modelConfig.provider() != null ? modelConfig.provider().name() : null);
        return List.of(listener != null ? listener : tracingChatModelListener);
    }

    @Override
    public StreamingChatModel createStreamingChatModel(ModelConfig modelConfig, String decryptedApiKey, UUID conversationId) {
        double temperature = JsonNodes.asDouble(modelConfig.params(), "temperature", DEFAULT_TEMPERATURE);
        int maxTokens = JsonNodes.asInt(modelConfig.params(), "maxTokens", DEFAULT_MAX_TOKENS);
        List<ChatModelListener> listeners = tracingListeners(conversationId, modelConfig);

        return switch (modelConfig.provider()) {
            case OPENAI, OLLAMA, OPENAI_COMPATIBLE, AZURE_OPENAI ->
                    buildOpenAiCompatibleStreamingModel(modelConfig, decryptedApiKey, temperature, maxTokens, listeners);
            case ANTHROPIC -> {
                AnthropicStreamingChatModel.AnthropicStreamingChatModelBuilder builder = AnthropicStreamingChatModel.builder()
                        .apiKey(decryptedApiKey)
                        .modelName(modelConfig.modelName())
                        .temperature(temperature)
                        .maxTokens(maxTokens)
                        .timeout(timeoutOf(modelConfig))
                        .listeners(listeners);
                PromptCacheConfig cache = PromptCacheConfig.fromParams(modelConfig.params());
                if (cache.enabled()) {
                    // Native breakpoints on the last system block and the last tool; the rewriter
                    // adds the TTL and the automatic (conversation-tail) breakpoint.
                    builder.cacheSystemMessages(true)
                            .cacheTools(true)
                            .httpClientBuilder(PromptCacheHttpClientBuilder.forConfig(cache, PromptCacheConfig.Mode.ANTHROPIC));
                }
                yield builder.build();
            }
            case BEDROCK -> buildBedrockStreamingModel(modelConfig, decryptedApiKey, temperature, maxTokens, listeners);
            case HUGGING_FACE -> buildOpenAiCompatibleStreamingModel(modelConfig, decryptedApiKey, temperature, maxTokens, listeners);
            case GOOGLE_AI_GEMINI -> ExtraProviderModels.googleAiGeminiStreaming(modelConfig, decryptedApiKey, temperature,
                    maxTokens, timeoutOf(modelConfig), listeners);
            case MISTRAL_AI -> ExtraProviderModels.mistralStreaming(modelConfig, decryptedApiKey, temperature, maxTokens,
                    timeoutOf(modelConfig), listeners);
            case VERTEX_AI -> ExtraProviderModels.vertexGeminiStreaming(modelConfig, decryptedApiKey, temperature, maxTokens,
                    listeners);
            case WATSONX -> ExtraProviderModels.watsonxStreaming(modelConfig, decryptedApiKey, temperature, maxTokens,
                    timeoutOf(modelConfig), listeners);
        };
    }

    /**
     * The resolved {@code baseUrl}/auth shape for the shared OpenAI-Chat-Completions builder path —
     * see {@link #resolveOpenAiCompatibleTarget}. {@code apiKeyForBuilder} is deliberately
     * {@code null} for {@code AZURE_OPENAI} (see class javadoc: omitting {@code .apiKey(...)} is
     * what suppresses the default {@code Authorization: Bearer} header); {@code customHeaders}/
     * {@code customQueryParams} are {@code null} (not just empty) for every other provider, so the
     * caller can skip the builder call entirely rather than passing an empty map.
     */
    private record OpenAiCompatibleTarget(
            String baseUrl,
            String apiKeyForBuilder,
            Map<String, String> customHeaders,
            Map<String, String> customQueryParams) {
    }

    private static OpenAiCompatibleTarget resolveOpenAiCompatibleTarget(ModelConfig modelConfig, String decryptedApiKey) {
        if (modelConfig.provider() == Provider.AZURE_OPENAI) {
            String endpoint = requireBaseUrl(modelConfig);
            String deploymentBaseUrl = stripTrailingSlash(endpoint) + "/openai/deployments/" + modelConfig.modelName();
            String apiVersion = JsonNodes.asText(modelConfig.params(), "apiVersion", DEFAULT_AZURE_API_VERSION);
            return new OpenAiCompatibleTarget(
                    deploymentBaseUrl,
                    null,
                    Map.of("api-key", decryptedApiKey == null ? "" : decryptedApiKey),
                    Map.of("api-version", apiVersion));
        }
        if (modelConfig.provider() == Provider.OLLAMA) {
            String baseUrl = OllamaUrls.openAiBase(
                    JsonNodes.asText(modelConfig.params(), "baseUrl", DEFAULT_OLLAMA_BASE_URL));
            return new OpenAiCompatibleTarget(baseUrl, blankToPlaceholder(decryptedApiKey), null, null);
        }
        if (modelConfig.provider() == Provider.OPENAI_COMPATIBLE) {
            return new OpenAiCompatibleTarget(requireBaseUrl(modelConfig), decryptedApiKey, null, null);
        }
        if (modelConfig.provider() == Provider.HUGGING_FACE) {
            // HF's OpenAI-compatible router (streaming + tool calls), not the legacy TGI client.
            return new OpenAiCompatibleTarget(JsonNodes.asText(modelConfig.params(), "baseUrl", HUGGING_FACE_ROUTER_BASE_URL),
                    decryptedApiKey, null, null);
        }
        // OPENAI: plain bearer auth; params.baseUrl optionally points at a proxy/gateway.
        return new OpenAiCompatibleTarget(JsonNodes.asText(modelConfig.params(), "baseUrl", null), decryptedApiKey, null, null);
    }

    /**
     * {@code maxCompletionTokens}, not {@code maxTokens}, and {@code temperature} sent only when
     * explicitly present in {@code modelConfig.params()} — Azure/OpenAI-reasoning-tier quirks
     * confirmed live against a real {@code gpt-5.6-sol} Azure deployment (see git history predating
     * this unification): {@code max_tokens} is rejected outright in favor of
     * {@code max_completion_tokens}, and a non-default {@code temperature} (including this class's
     * own {@code DEFAULT_TEMPERATURE}) is rejected for reasoning-tier models. This is the one
     * genuine per-provider behavior difference left after unification — deliberately still gated on
     * a plain {@code if (provider == AZURE_OPENAI)}, not a separate model-building method; every
     * other provider keeps sending {@code maxTokens}/{@code temperature} unconditionally, exactly as
     * before this refactor.
     */
    private static ChatModel buildOpenAiCompatibleModel(
            ModelConfig modelConfig, String decryptedApiKey, double temperature, int maxTokens,
            List<ChatModelListener> listeners) {
        OpenAiCompatibleTarget target = resolveOpenAiCompatibleTarget(modelConfig, decryptedApiKey);
        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
                .modelName(modelConfig.modelName())
                .timeout(timeoutOf(modelConfig))
                .listeners(listeners);
        if (target.baseUrl() != null) {
            builder.baseUrl(target.baseUrl());
        }
        if (target.apiKeyForBuilder() != null) {
            builder.apiKey(target.apiKeyForBuilder());
        }
        if (target.customHeaders() != null) {
            builder.customHeaders(target.customHeaders());
        }
        if (target.customQueryParams() != null) {
            builder.customQueryParams(target.customQueryParams());
        }
        PromptCacheConfig cache = PromptCacheConfig.fromParams(modelConfig.params());
        if (cache.rewritesRequests(modelConfig.provider())) {
            builder.httpClientBuilder(PromptCacheHttpClientBuilder.forConfig(cache, PromptCacheConfig.modeFor(modelConfig.provider())));
        }
        if (modelConfig.provider() == Provider.AZURE_OPENAI) {
            builder.maxCompletionTokens(maxTokens);
            if (hasExplicitTemperature(modelConfig)) {
                builder.temperature(temperature);
            }
        } else {
            builder.maxTokens(maxTokens);
            builder.temperature(temperature);
        }
        return builder.build();
    }

    /** Streaming twin of {@link #buildOpenAiCompatibleModel} — same target resolution, same quirks. */
    private static StreamingChatModel buildOpenAiCompatibleStreamingModel(
            ModelConfig modelConfig, String decryptedApiKey, double temperature, int maxTokens,
            List<ChatModelListener> listeners) {
        OpenAiCompatibleTarget target = resolveOpenAiCompatibleTarget(modelConfig, decryptedApiKey);
        OpenAiStreamingChatModel.OpenAiStreamingChatModelBuilder builder = OpenAiStreamingChatModel.builder()
                .modelName(modelConfig.modelName())
                .timeout(timeoutOf(modelConfig))
                .listeners(listeners);
        if (target.baseUrl() != null) {
            builder.baseUrl(target.baseUrl());
        }
        if (target.apiKeyForBuilder() != null) {
            builder.apiKey(target.apiKeyForBuilder());
        }
        if (target.customHeaders() != null) {
            builder.customHeaders(target.customHeaders());
        }
        if (target.customQueryParams() != null) {
            builder.customQueryParams(target.customQueryParams());
        }
        PromptCacheConfig cache = PromptCacheConfig.fromParams(modelConfig.params());
        if (cache.rewritesRequests(modelConfig.provider())) {
            builder.httpClientBuilder(PromptCacheHttpClientBuilder.forConfig(cache, PromptCacheConfig.modeFor(modelConfig.provider())));
        }
        if (modelConfig.provider() == Provider.AZURE_OPENAI) {
            builder.maxCompletionTokens(maxTokens);
            if (hasExplicitTemperature(modelConfig)) {
                builder.temperature(temperature);
            }
        } else {
            builder.maxTokens(maxTokens);
            builder.temperature(temperature);
        }
        return builder.build();
    }

    /**
     * Per-request timeout. {@code params.timeoutSeconds} is written by a language-model connection's
     * "Limits for every request" (contract v2 §1); absent = {@link #DEFAULT_TIMEOUT}, which is
     * LangChain4j's own 60 s default for these clients, so configs without the param behave as before.
     */
    static Duration timeoutOf(ModelConfig modelConfig) {
        int seconds = JsonNodes.asInt(modelConfig.params(), "timeoutSeconds", 0);
        return seconds > 0 ? Duration.ofSeconds(seconds) : DEFAULT_TIMEOUT;
    }

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

    private static boolean hasExplicitTemperature(ModelConfig modelConfig) {
        return modelConfig.params() != null && modelConfig.params().hasNonNull("temperature");
    }

    private static String blankToPlaceholder(String decryptedApiKey) {
        return decryptedApiKey == null || decryptedApiKey.isBlank() ? OLLAMA_PLACEHOLDER_API_KEY : decryptedApiKey;
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    /**
     * Unlike {@code OLLAMA}, {@code OPENAI_COMPATIBLE}/{@code AZURE_OPENAI} have no default base
     * URL/endpoint — a caller must always say which endpoint.
     */
    private static String requireBaseUrl(ModelConfig modelConfig) {
        String baseUrl = JsonNodes.asText(modelConfig.params(), "baseUrl", null);
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException(
                    modelConfig.provider() + " model config requires a non-blank params.baseUrl (no default "
                            + "exists for this provider, unlike OLLAMA)");
        }
        return baseUrl;
    }

    // ---- BEDROCK: genuinely separate path (AWS SigV4/IAM, not a bearer-token REST API) ----

    /**
     * AWS access-key-id/secret-access-key pair (+ region) parsed out of the JSON blob stored in
     * {@code api_keys.value} for a BEDROCK-provider key. See {@link #parseBedrockCredentials}'s
     * javadoc for the full design rationale.
     */
    private record BedrockCredentials(String accessKeyId, String secretAccessKey, String region) {
    }

    /**
     * <b>Deliberate reuse-not-redesign credential-storage choice</b>: {@code api_keys.value} (via
     * {@code ApiKeyService}, AES-256-GCM encrypted) is a single plaintext string column, built for
     * one bearer-style provider key. Bedrock needs two secrets (an AWS access-key-id and
     * secret-access-key) plus a region, not one. Rather than adding a schema change for this one
     * provider, the existing single-string column is reused unchanged: the stored value is a JSON
     * object {@code {"accessKeyId":"...","secretAccessKey":"...","region":"..."}}, decrypted exactly
     * like every other provider's key (same {@code ApiKeyService.decrypt}), then parsed back out
     * here. {@code region} is optional and defaults to {@value #DEFAULT_BEDROCK_REGION}.
     *
     * <p><b>Known UX gap (frontend, out of scope for this pass)</b>: the API-key-creation form's
     * plain "Value" text field has no Bedrock-specific affordance — a user creating a Bedrock key
     * must hand-type/paste a raw JSON blob into what's otherwise a single-secret text box. A
     * follow-up frontend pass should special-case {@code provider === "BEDROCK"} with three separate
     * fields (access key id / secret access key / region) that get JSON-encoded client-side before
     * hitting the same {@code POST /api/v1/.../api-keys} endpoint — no backend change needed for
     * that follow-up, since this method already treats the stored value as this JSON shape.
     */
    private static BedrockCredentials parseBedrockCredentials(String decryptedApiKey) {
        if (decryptedApiKey == null || decryptedApiKey.isBlank()) {
            throw new IllegalArgumentException(
                    "BEDROCK model config requires an api key whose value is a JSON object "
                            + "{\"accessKeyId\":\"...\",\"secretAccessKey\":\"...\",\"region\":\"...\"}");
        }
        JsonNode node;
        try {
            node = OBJECT_MAPPER.readTree(decryptedApiKey);
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "BEDROCK api key value is not valid JSON - expected an object shaped "
                            + "{\"accessKeyId\":\"...\",\"secretAccessKey\":\"...\",\"region\":\"...\"}", e);
        }
        String accessKeyId = JsonNodes.asText(node, "accessKeyId", null);
        String secretAccessKey = JsonNodes.asText(node, "secretAccessKey", null);
        if (accessKeyId == null || accessKeyId.isBlank() || secretAccessKey == null || secretAccessKey.isBlank()) {
            throw new IllegalArgumentException(
                    "BEDROCK api key JSON must set non-blank \"accessKeyId\" and \"secretAccessKey\" fields");
        }
        String region = JsonNodes.asText(node, "region", DEFAULT_BEDROCK_REGION);
        return new BedrockCredentials(accessKeyId, secretAccessKey, region);
    }

    private static StaticCredentialsProvider credentialsProviderFor(BedrockCredentials credentials) {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(credentials.accessKeyId(), credentials.secretAccessKey()));
    }

    /**
     * Temperature + max tokens, plus prompt caching when {@code params.promptCache} is on and the
     * model supports Converse cache points. LangChain4j 1.20.0's Bedrock module has it natively:
     * {@code BedrockChatRequestParameters.promptCaching(BedrockCachePointPlacement, CacheTTL)} adds a
     * {@code cachePoint} block to the Converse request. {@code AFTER_SYSTEM} is used: in Converse the
     * prefix is tools, then system, so a cache point after the system prompt covers both (the module
     * takes one placement per request). The TTL is sent only for Claude models and only when it is
     * 1 hour (no TTL = the 5-minute default, the same bytes as before the TTL option existed).
     */
    static BedrockChatRequestParameters bedrockRequestParameters(ModelConfig modelConfig, double temperature, int maxTokens) {
        BedrockChatRequestParameters.Builder builder = BedrockChatRequestParameters.builder()
                .temperature(temperature)
                .maxOutputTokens(maxTokens);
        PromptCacheConfig cache = PromptCacheConfig.fromParams(modelConfig.params());
        if (cache.enabled() && supportsBedrockCachePoints(modelConfig.modelName())) {
            CacheTTL ttl =
                    cache.ttl() == PromptCacheConfig.Ttl.ONE_HOUR && isBedrockClaude(modelConfig.modelName())
                            ? CacheTTL.VALUE_1_H
                            : null;
            builder.promptCaching(BedrockCachePointPlacement.AFTER_SYSTEM, ttl);
        }
        return builder.build();
    }

    /**
     * Bedrock prompt caching is limited to Anthropic Claude and Amazon Nova models (AWS docs, and the
     * {@code BedrockCachePointPlacement} javadoc); other models would reject a {@code cachePoint}.
     * Model ids may carry a cross-region inference prefix ({@code us.}, {@code eu.}, {@code global.}).
     */
    static boolean supportsBedrockCachePoints(String modelId) {
        return isBedrockClaude(modelId) || (modelId != null && modelId.toLowerCase(Locale.ROOT).contains("amazon.nova"));
    }

    private static boolean isBedrockClaude(String modelId) {
        return modelId != null && modelId.toLowerCase(Locale.ROOT).contains("anthropic.claude");
    }

    private static ChatModel buildBedrockModel(
            ModelConfig modelConfig, String decryptedApiKey, double temperature, int maxTokens,
            List<ChatModelListener> listeners) {
        BedrockCredentials credentials = parseBedrockCredentials(decryptedApiKey);
        Region region = Region.of(JsonNodes.asText(modelConfig.params(), "region", credentials.region()));
        StaticCredentialsProvider credentialsProvider = credentialsProviderFor(credentials);

        BedrockRuntimeClient client = BedrockRuntimeClient.builder()
                .region(region)
                .credentialsProvider(credentialsProvider)
                .build();
        BedrockRuntimeAsyncClient asyncClient = BedrockRuntimeAsyncClient.builder()
                .region(region)
                .credentialsProvider(credentialsProvider)
                .build();

        BedrockChatRequestParameters requestParameters = bedrockRequestParameters(modelConfig, temperature, maxTokens);

        return BedrockChatModel.builder()
                // Explicit access-key/secret-key clients, NOT AWS's own DefaultCredentialsProvider
                // (env/instance-profile/etc.) — this platform stores per-model-config credentials in
                // Postgres, so every Bedrock call must use exactly the caller-supplied pair, never
                // whatever ambient AWS identity the backend process happens to run under.
                .client(client)
                .asyncClient(asyncClient)
                .region(region)
                .modelId(modelConfig.modelName())
                .defaultRequestParameters(requestParameters)
                .listeners(listeners)
                .build();
    }

    private static StreamingChatModel buildBedrockStreamingModel(
            ModelConfig modelConfig, String decryptedApiKey, double temperature, int maxTokens,
            List<ChatModelListener> listeners) {
        BedrockCredentials credentials = parseBedrockCredentials(decryptedApiKey);
        Region region = Region.of(JsonNodes.asText(modelConfig.params(), "region", credentials.region()));
        StaticCredentialsProvider credentialsProvider = credentialsProviderFor(credentials);

        BedrockRuntimeAsyncClient asyncClient = BedrockRuntimeAsyncClient.builder()
                .region(region)
                .credentialsProvider(credentialsProvider)
                .build();

        BedrockChatRequestParameters requestParameters = bedrockRequestParameters(modelConfig, temperature, maxTokens);

        return BedrockStreamingChatModel.builder()
                .client(asyncClient)
                .region(region)
                .modelId(modelConfig.modelName())
                .defaultRequestParameters(requestParameters)
                .listeners(listeners)
                .build();
    }
}
