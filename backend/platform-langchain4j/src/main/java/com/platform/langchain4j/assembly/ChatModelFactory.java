package com.platform.langchain4j.assembly;

import com.platform.domain.ModelConfig;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;

import java.util.UUID;

/**
 * Builds a live LangChain4j chat model from a {@link ModelConfig} and an already-decrypted API
 * key. Never fetches or decrypts a key itself — that's {@code platform-application}'s
 * {@code ApiKeyService} job; this module only consumes the result.
 *
 * <p>Deviation from the original spec: the spec names the return type
 * {@code dev.langchain4j.model.chat.ChatLanguageModel}. That interface (and
 * {@code StreamingChatLanguageModel}) was renamed to {@link ChatModel}/{@link StreamingChatModel}
 * back in the {@code 1.0.0-beta5}/{@code rc1} era and remains {@link ChatModel}/
 * {@link StreamingChatModel} as of the {@code 1.20.0} BOM line this build now resolves (see the
 * root {@code build.gradle.kts} comment) — the old {@code ChatLanguageModel}/
 * {@code StreamingChatLanguageModel} names no longer exist in any currently-published artifact. A
 * second method, {@link #createStreamingChatModel}, was added so {@link AgentAssembler} can build a
 * {@code TokenStream}-based {@code Assistant} (see that class for why real streaming was kept
 * instead of falling back to synchronous chat).
 */
public interface ChatModelFactory {

    ChatModel createChatModel(ModelConfig modelConfig, String decryptedApiKey);

    StreamingChatModel createStreamingChatModel(ModelConfig modelConfig, String decryptedApiKey);

    /**
     * Same as {@link #createChatModel(ModelConfig, String)}, but LLM-call trace spans are parented
     * explicitly on {@code conversationId}'s running agent invocation rather than on ambient OTel
     * context (which is lost across LangChain4j's tool/streaming thread hops). Used by agent assembly.
     */
    default ChatModel createChatModel(ModelConfig modelConfig, String decryptedApiKey, UUID conversationId) {
        return createChatModel(modelConfig, decryptedApiKey);
    }

    /** Streaming counterpart of {@link #createChatModel(ModelConfig, String, java.util.UUID)}. */
    default StreamingChatModel createStreamingChatModel(ModelConfig modelConfig, String decryptedApiKey, UUID conversationId) {
        return createStreamingChatModel(modelConfig, decryptedApiKey);
    }
}
