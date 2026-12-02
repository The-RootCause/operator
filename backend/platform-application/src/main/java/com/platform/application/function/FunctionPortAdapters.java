package com.platform.application.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.config.FunctionsProperties;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.function.engine.FunctionLlmPort;
import com.platform.application.function.engine.FunctionPorts;
import com.platform.application.function.engine.FunctionSecretPort;
import com.platform.application.function.engine.FunctionStatePort;
import com.platform.application.function.engine.FunctionToolPort;
import com.platform.application.function.engine.FunctionWebhookPort;
import com.platform.application.modelconfig.ModelConfigQueryService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.application.outbound.PinnedHttpFetcher;
import com.platform.application.tool.ToolTestRunService;
import com.platform.application.webhook.WebhookUrlPolicy;
import com.platform.domain.ModelConfig;
import com.platform.domain.ToolKind;
import com.platform.langchain4j.assembly.ChatModelFactory;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The real implementations of the engine's ports ({@link FunctionPorts}):
 * <ul>
 *   <li><b>llm</b>: the model config (raw {@code ModelConfig.id}, the form agents use in their YAML
 *       {@code model}) must be a chat-capable config of the environment's project (or platform-wide);
 *       the key is resolved exactly like a chat turn ({@link ModelCredentialResolver}); the model is
 *       built by the shared non-streaming {@link ChatModelFactory#createChatModel}, so it carries the
 *       same {@code TracingChatModelListener} (LLM span under the run's CHAIN span). With an
 *       {@code output.schema}, the native JSON-schema response format is used when the built model
 *       advertises {@link Capability#RESPONSE_FORMAT_JSON_SCHEMA}; otherwise (and as a fallback when
 *       the provider rejects it) the engine's instruction + extraction path does the work. The engine
 *       always validates against the schema itself.</li>
 *   <li><b>call_tool</b>: an existing HTTP/JAVASCRIPT tool of the environment by slug, run through
 *       {@link ToolTestRunService} — the same executors, tool-level param bindings and secret
 *       redaction as the tool test-run — inside a TOOL span.</li>
 *   <li><b>webhook</b>: {@link PinnedHttpFetcher#send} under {@link WebhookUrlPolicy} (SSRF-safe,
 *       IP-pinned, no redirects).</li>
 *   <li><b>set_state</b>: {@link ConversationStateService#validate} + {@code merge} (actor stamped on
 *       the STATE_UPDATE rows, one audit row).</li>
 *   <li><b>secrets</b>: {@link CredentialRefResolver} ({@code secrets.KEY} = a secret environment variable).</li>
 * </ul>
 */
@Component
public class FunctionPortAdapters {

    private static final Logger log = LoggerFactory.getLogger(FunctionPortAdapters.class);

    private final ModelConfigRepository modelConfigRepository;
    private final EnvironmentRepository environmentRepository;
    private final ModelCredentialResolver modelCredentialResolver;
    private final ChatModelFactory chatModelFactory;
    private final ToolRepository toolRepository;
    private final ToolTestRunService toolTestRunService;
    private final ConversationStateService conversationStateService;
    private final CredentialRefResolver credentialRefResolver;
    private final FunctionTracing tracing;
    private final ObjectMapper objectMapper;
    private final PinnedHttpFetcher webhookClient;

    public FunctionPortAdapters(ModelConfigRepository modelConfigRepository, EnvironmentRepository environmentRepository,
                                ModelCredentialResolver modelCredentialResolver, ChatModelFactory chatModelFactory,
                                ToolRepository toolRepository, ToolTestRunService toolTestRunService,
                                ConversationStateService conversationStateService,
                                CredentialRefResolver credentialRefResolver, FunctionTracing tracing,
                                WebhookUrlPolicy webhookUrlPolicy, ObjectMapper objectMapper,
                                FunctionsProperties properties) {
        this.modelConfigRepository = modelConfigRepository;
        this.environmentRepository = environmentRepository;
        this.modelCredentialResolver = modelCredentialResolver;
        this.chatModelFactory = chatModelFactory;
        this.toolRepository = toolRepository;
        this.toolTestRunService = toolTestRunService;
        this.conversationStateService = conversationStateService;
        this.credentialRefResolver = credentialRefResolver;
        this.tracing = tracing;
        this.objectMapper = objectMapper;
        this.webhookClient = new PinnedHttpFetcher(webhookUrlPolicy,
                Timeout.ofMilliseconds(properties.webhookTimeout().toMillis()), properties.webhookMaxResponseBytes());
    }

    public FunctionPorts ports() {
        return new FunctionPorts(this::complete, this::callTool, this::sendWebhook, this::mergeState, this::resolveSecret);
    }

    // ------------------------------------------------------------------------------------- llm

    /** The model config a function step may use in {@code environmentId}, if any. */
    public Optional<ModelConfigEntity> usableModelConfig(UUID environmentId, String modelConfigRef) {
        return modelConfig(environmentId, modelConfigRef).filter(ModelConfigQueryService::isChatCapable);
    }

    /**
     * The model config {@code modelConfigRef} (an id or a slug) names for this environment's project —
     * the project's own, else a platform-wide one — whatever its kind. {@link #usableModelConfig} keeps
     * only chat-capable ones.
     */
    public Optional<ModelConfigEntity> modelConfig(UUID environmentId, String modelConfigRef) {
        UUID projectId = environmentRepository.findById(environmentId).map(EnvironmentEntity::getProjectId).orElse(null);
        String ref = modelConfigRef == null ? "" : modelConfigRef.trim();
        UUID id;
        try {
            id = UUID.fromString(ref);
        } catch (IllegalArgumentException e) {
            // A slug (function.yaml's portable form, audit #3): the project's own config, else a platform-wide one.
            if (ref.isEmpty()) {
                return Optional.empty();
            }
            Optional<ModelConfigEntity> bySlug = projectId == null ? Optional.empty()
                    : modelConfigRepository.findByProjectIdAndSlug(projectId, ref);
            return bySlug.isPresent() ? bySlug : modelConfigRepository.findByProjectIdIsNullAndSlug(ref);
        }
        return modelConfigRepository.findById(id)
                .filter(mc -> mc.getProjectId() == null || mc.getProjectId().equals(projectId));
    }

    FunctionLlmPort.Response complete(FunctionLlmPort.Request request) {
        ModelConfigEntity entity = usableModelConfig(request.environmentId(), request.modelConfigRef())
                .orElseThrow(() -> new IllegalArgumentException(
                        "model config '" + request.modelConfigRef() + "' is not a chat model of this project"));
        String apiKey;
        try {
            apiKey = modelCredentialResolver.resolveApiKey(entity, request.environmentId());
        } catch (ModelCredentialResolver.ModelUnavailableException e) {
            throw new IllegalArgumentException("model '" + entity.getModelName() + "' is unavailable: " + e.getMessage());
        }
        ChatModel model = chatModelFactory.createChatModel(toDomain(entity), apiKey);

        List<ChatMessage> messages = new ArrayList<>();
        for (FunctionLlmPort.Message m : request.messages()) {
            switch (m.role()) {
                case "system" -> messages.add(SystemMessage.from(m.text()));
                case "assistant" -> messages.add(AiMessage.from(m.text()));
                default -> messages.add(UserMessage.from(m.text()));
            }
        }
        boolean nativeSchema = request.jsonSchema() != null && supportsJsonSchema(model);
        ChatResponse response;
        try {
            response = model.chat(buildRequest(messages, request, nativeSchema));
        } catch (RuntimeException e) {
            if (!nativeSchema) {
                throw sanitizedModelError(entity, e);
            }
            // Some providers advertise json_schema but reject a given schema: fall back to
            // instruction-only (the engine already instructed the model and validates the reply).
            log.debug("Native JSON-schema response format rejected by {}; retrying without it", entity.getModelName(), e);
            try {
                response = model.chat(buildRequest(messages, request, false));
            } catch (RuntimeException retry) {
                throw sanitizedModelError(entity, retry);
            }
        }
        String text = response.aiMessage() == null ? "" : response.aiMessage().text();
        Integer in = response.tokenUsage() == null ? null : response.tokenUsage().inputTokenCount();
        Integer out = response.tokenUsage() == null ? null : response.tokenUsage().outputTokenCount();
        return new FunctionLlmPort.Response(text == null ? "" : text, in, out, entity.getModelName());
    }

    private static boolean supportsJsonSchema(ChatModel model) {
        try {
            return model.supportedCapabilities() != null
                    && model.supportedCapabilities().contains(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private ChatRequest buildRequest(List<ChatMessage> messages, FunctionLlmPort.Request request, boolean nativeSchema) {
        var params = ChatRequestParameters.builder();
        if (request.temperature() != null) {
            params.temperature(request.temperature());
        }
        if (request.maxTokens() != null) {
            params.maxOutputTokens(request.maxTokens());
        }
        if (nativeSchema) {
            params.responseFormat(ResponseFormat.builder()
                    .type(ResponseFormatType.JSON)
                    .jsonSchema(JsonSchema.builder()
                            .name("output")
                            .rootElement(JsonRawSchema.from(request.jsonSchema().toString()))
                            .build())
                    .build());
        }
        return ChatRequest.builder().messages(messages).parameters(params.build()).build();
    }

    /** Never surfaces a provider exception message (it can carry hosts, keys, request ids). */
    private static IllegalArgumentException sanitizedModelError(ModelConfigEntity entity, RuntimeException e) {
        log.warn("Function llm step: model {} call failed", entity.getModelName(), e);
        return new IllegalArgumentException("model '" + entity.getModelName() + "' call failed ("
                + e.getClass().getSimpleName() + ")");
    }

    private static ModelConfig toDomain(ModelConfigEntity entity) {
        return new ModelConfig(entity.getId(), entity.getProjectId(), entity.getProvider(), entity.getModelName(),
                entity.getParams(), entity.getApiKeyId(), entity.getFallbackModelConfigId(), entity.getMaxRetries(),
                entity.getRetryInitialDelayMs(), entity.getRetryBackoffMultiplier());
    }

    // -------------------------------------------------------------------------------- call_tool

    public Optional<ToolEntity> callableTool(UUID environmentId, String slug) {
        return toolRepository.findByEnvironmentIdAndSlug(environmentId, slug);
    }

    JsonNode callTool(UUID environmentId, UUID conversationId, String toolSlug, JsonNode args) {
        ToolEntity tool = callableTool(environmentId, toolSlug)
                .orElseThrow(() -> new IllegalArgumentException("tool '" + toolSlug + "' does not exist in this environment"));
        if (tool.getKind() != ToolKind.HTTP && tool.getKind() != ToolKind.JAVASCRIPT) {
            throw new IllegalArgumentException("tool '" + toolSlug + "' is a " + tool.getKind()
                    + " tool; functions can call HTTP and JAVASCRIPT tools");
        }
        return tracing.tool(toolSlug, args == null ? "{}" : args.toString(), () -> {
            ToolTestRunService.TestRunResult result = toolTestRunService.run(tool.getKind(), tool.getJsonSchema(),
                    tool.getImplementationBinding(), tool.getParamBindings(), args, environmentId, conversationId);
            if (!result.success()) {
                throw new IllegalArgumentException("tool '" + toolSlug + "' failed: "
                        + (result.error() == null ? "unknown error" : result.error()));
            }
            Object output = result.output();
            if (output instanceof String s) {
                try {
                    return objectMapper.readTree(s);
                } catch (Exception notJson) {
                    return (JsonNode) TextNode.valueOf(s);
                }
            }
            return objectMapper.valueToTree(output);
        }, JsonNode::toString);
    }

    // ---------------------------------------------------------------------------------- webhook

    FunctionWebhookPort.Response sendWebhook(String method, String url, Map<String, String> headers, JsonNode body) {
        Map<String, String> effective = new LinkedHashMap<>();
        if (headers != null) {
            effective.putAll(headers);
        }
        String payload = null;
        String contentType = null;
        if (body != null && !body.isNull() && !body.isMissingNode() && !"GET".equalsIgnoreCase(method)) {
            payload = body.isTextual() ? body.asText() : body.toString();
            contentType = body.isTextual() ? "text/plain; charset=UTF-8" : "application/json; charset=UTF-8";
        }
        PinnedHttpFetcher.Fetched fetched;
        try {
            fetched = webhookClient.send(method == null ? "POST" : method, url, effective, payload, contentType);
        } catch (OutboundUrlPolicy.BlockedOutboundTargetException e) {
            throw new IllegalArgumentException(e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid webhook URL");
        } catch (IllegalStateException e) {
            log.info("Function webhook to {} failed: {}", hostOf(url), e.toString());
            throw new IllegalArgumentException("webhook request failed (" + e.getMessage() + ")");
        }
        JsonNode responseBody;
        String raw = fetched.body() == null ? "" : fetched.body();
        try {
            responseBody = raw.isBlank() ? null : objectMapper.readTree(raw);
        } catch (Exception notJson) {
            responseBody = TextNode.valueOf(raw.length() > 10_000 ? raw.substring(0, 10_000) : raw);
        }
        return new FunctionWebhookPort.Response(fetched.status(), responseBody);
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (RuntimeException e) {
            return "(invalid)";
        }
    }

    // -------------------------------------------------------------------------------- set_state

    JsonNode mergeState(UUID conversationId, UUID environmentId, JsonNode values, String actor) {
        if (conversationId == null) {
            throw new IllegalArgumentException("set_state needs a transcript (this run has none)");
        }
        Map<String, JsonNode> validated = conversationStateService.validate(environmentId, values, "values");
        Map<String, JsonNode> after = conversationStateService.merge(conversationId, validated, ActorType.SYSTEM, actor);
        return conversationStateService.toJson(after);
    }

    // ---------------------------------------------------------------------------------- secrets

    Optional<String> resolveSecret(UUID environmentId, String key) {
        CredentialRefResolver.Resolution resolution = credentialRefResolver.resolve("secrets." + key, environmentId);
        return resolution.ok() && resolution.value() != null ? Optional.of(resolution.value()) : Optional.empty();
    }
}
