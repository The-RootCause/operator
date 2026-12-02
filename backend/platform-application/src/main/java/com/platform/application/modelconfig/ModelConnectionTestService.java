package com.platform.application.modelconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.apikey.ApiKeyService;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.langchain4j.assembly.ChatModelFactory;
import dev.langchain4j.model.chat.ChatModel;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Makes a real, minimal test call against a provider/model to verify a {@link ModelConfig} (saved
 * or not-yet-saved) actually works, before the user commits to saving it. Never persists anything
 * — the {@link ModelConfig} it builds is a throwaway in-memory value object, and the resolved
 * plaintext key never leaves this method.
 */
@Service
public class ModelConnectionTestService {

    private static final String TEST_PROMPT = "Reply with the single word: ok";
    private static final int MAX_MESSAGE_LENGTH = 300;

    private final ChatModelFactory chatModelFactory;
    private final ApiKeyService apiKeyService;
    private final ObjectMapper objectMapper;

    public ModelConnectionTestService(
            ChatModelFactory chatModelFactory, ApiKeyService apiKeyService, ObjectMapper objectMapper) {
        this.chatModelFactory = chatModelFactory;
        this.apiKeyService = apiKeyService;
        this.objectMapper = objectMapper;
    }

    /**
     * @param plaintextApiKey  a raw, not-yet-saved key typed into a form (used as-is, never
     *                         persisted); mutually exclusive with {@code existingApiKeyId}
     * @param existingApiKeyId id of an already-saved, encrypted api key row to decrypt and use;
     *                         mutually exclusive with {@code plaintextApiKey}
     */
    public ModelTestResult test(
            Provider provider, String modelName, JsonNode params, String plaintextApiKey, UUID existingApiKeyId) {
        String resolvedApiKey = existingApiKeyId != null ? apiKeyService.decrypt(existingApiKeyId) : plaintextApiKey;
        if (resolvedApiKey == null) {
            resolvedApiKey = "";
        }

        ModelConfig ephemeralModelConfig = new ModelConfig(UUID.randomUUID(), null, provider, modelName, params, null,
                null, ModelConfig.DEFAULT_MAX_RETRIES, ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS,
                ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER);

        long startedAt = System.nanoTime();
        try {
            ChatModel chatModel = chatModelFactory.createChatModel(ephemeralModelConfig, resolvedApiKey);
            chatModel.chat(TEST_PROMPT);
            long latencyMs = (System.nanoTime() - startedAt) / 1_000_000;
            return new ModelTestResult(true, "Connection successful", latencyMs);
        } catch (Exception e) {
            return new ModelTestResult(false, humanReadableMessage(e), null);
        }
    }

    /**
     * Provider SDKs (Anthropic, OpenAI, ...) commonly stuff the raw HTTP error response body —
     * JSON shaped like {@code {"error":{"message":"..."}}} or
     * {@code {"type":"error","error":{"message":"..."}}} — verbatim into the exception message.
     * Pull out just the human-readable {@code message} field when that's what happened, so the UI
     * never has to render a raw JSON blob; cap the result either way so a truly unexpected/huge
     * message can't blow up the response.
     */
    private String humanReadableMessage(Exception e) {
        String raw = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage()
                : e.getClass().getSimpleName();
        String message = extractNestedErrorMessage(raw).orElse(raw);
        return message.length() > MAX_MESSAGE_LENGTH ? message.substring(0, MAX_MESSAGE_LENGTH) + "…" : message;
    }

    private Optional<String> extractNestedErrorMessage(String raw) {
        int jsonStart = raw.indexOf('{');
        if (jsonStart < 0) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(raw.substring(jsonStart));
            JsonNode error = node.path("error");
            JsonNode messageNode = error.isMissingNode() ? node.path("message") : error.path("message");
            return messageNode.isTextual() ? Optional.of(messageNode.asText()) : Optional.empty();
        } catch (Exception parseFailure) {
            return Optional.empty();
        }
    }

    public record ModelTestResult(boolean success, String message, Long latencyMs) {
    }
}
