package com.platform.domain;

/**
 * Supported LLM providers, referenced by {@link ModelConfig} and provider-scoped API keys.
 *
 * <p>{@code OLLAMA} vs {@code OPENAI_COMPATIBLE}: both talk to an OpenAI-compatible {@code /v1}
 * HTTP endpoint, but {@code OLLAMA} is a convenience preset with a default local base URL
 * ({@code http://localhost:11434/v1}) used when {@code ModelConfig.params().baseUrl} is absent,
 * while {@code OPENAI_COMPATIBLE} is the generic "any OpenAI-API-compatible endpoint" option
 * (vLLM, Together, Groq, a corporate LLM gateway, etc.) that always requires an explicit
 * {@code baseUrl} — there is no default for it.
 */
public enum Provider {
    OPENAI,
    ANTHROPIC,
    AZURE_OPENAI,
    BEDROCK,
    OLLAMA,
    OPENAI_COMPATIBLE,
    /**
     * Google Vertex AI. Chat goes through {@code langchain4j-vertex-ai-gemini}, embeddings through
     * {@code langchain4j-vertex-ai}. {@code params.project} and {@code params.location} are
     * required; the "key" is an optional service-account JSON (absent = Application Default
     * Credentials).
     */
    VERTEX_AI,
    /** Gemini API with an API key ({@code langchain4j-google-ai-gemini}). */
    GOOGLE_AI_GEMINI,
    /** Mistral AI ({@code langchain4j-mistral-ai}): chat + embeddings. */
    MISTRAL_AI,
    /**
     * Hugging Face. Chat goes through HF's OpenAI-compatible router
     * ({@code https://router.huggingface.co/v1}, same code path as OPENAI_COMPATIBLE: streaming and
     * tools work); embeddings through {@code langchain4j-hugging-face}'s feature-extraction client.
     */
    HUGGING_FACE,
    /** IBM watsonx.ai ({@code langchain4j-watsonx}). {@code params.baseUrl} = regional URL, {@code params.project} = watsonx project id. */
    WATSONX
}
