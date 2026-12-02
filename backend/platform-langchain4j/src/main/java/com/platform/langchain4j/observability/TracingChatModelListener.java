package com.platform.langchain4j.observability;

import com.platform.langchain4j.cache.PromptCacheUsage;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.*;

/**
 * A LangChain4j {@link ChatModelListener} (attached to every chat model {@code ChatModelFactoryImpl}
 * builds) that emits one OpenInference {@code LLM} span per model call: model/provider/system,
 * invocation parameters, flattened input/output messages (incl. tool calls), the offered tools'
 * JSON schemas and token counts.
 */
@Component
public class TracingChatModelListener implements ChatModelListener {

    private static final Logger log = LoggerFactory.getLogger(TracingChatModelListener.class);
    private static final String SPAN_NAME = "llm.chat";

    private final Tracer tracer;
    private final AgentInvocationSpanRegistry registry;
    private final OpenInferenceSpans spans;
    private final Map<ChatRequest, ActiveSpan> activeSpans = new ConcurrentHashMap<>();

    public TracingChatModelListener(Tracer tracer, AgentInvocationSpanRegistry registry, OpenInferenceSpans spans) {
        this.tracer = tracer;
        this.registry = registry;
        this.spans = spans;
    }

    /**
     * A listener for one conversation's chat models that parents every LLM span explicitly on that
     * conversation's currently running agent invocation (top of
     * {@link AgentInvocationSpanRegistry}'s per-conversation stack), not on ambient
     * {@code Context.current()}: the LLM call after a tool result runs on the streaming client's /
     * tool executor's thread, where the ambient context is empty (parenting on it would make every
     * post-tool generation its own root trace).
     */
    public ChatModelListener forConversation(UUID conversationId) {
        return forConversation(conversationId, null);
    }

    /**
     * As {@link #forConversation(UUID)}, reporting {@code llm.provider}/{@code llm.system} from the
     * platform's own provider name ({@code com.platform.domain.Provider#name()}) when given.
     */
    public ChatModelListener forConversation(UUID conversationId, String platformProvider) {
        if ((conversationId == null || registry == null) && platformProvider == null) {
            return this;
        }
        TracingChatModelListener owner = this;
        return new ChatModelListener() {
            @Override
            public void onRequest(ChatModelRequestContext requestContext) {
                Context parent = conversationId == null || registry == null ? null : registry.parentContextForConversation(conversationId);
                owner.startSpan(requestContext, parent != null ? parent : Context.current(), platformProvider);
            }

            @Override
            public void onResponse(ChatModelResponseContext responseContext) {
                owner.onResponse(responseContext);
            }

            @Override
            public void onError(ChatModelErrorContext errorContext) {
                owner.onError(errorContext);
            }
        };
    }

    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        startSpan(requestContext, Context.current(), null);
    }

    private void startSpan(ChatModelRequestContext requestContext, Context parentContext, String platformProvider) {
        ChatRequest request = requestContext.chatRequest();
        String spanName = request.modelName() != null ? request.modelName() : SPAN_NAME;
        Span span = tracer.spanBuilder(spanName)
                .setParent(parentContext)
                .setSpanKind(SpanKind.CLIENT)
                .startSpan();
        if (span.isRecording()) {
            try {
                populateRequestAttributes(span, request, requestContext.modelProvider(), platformProvider);
            } catch (RuntimeException e) {
                log.warn("Failed to record chat-model request attributes for tracing", e);
            }
        }
        activeSpans.put(request, new ActiveSpan(span));
    }

    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        ActiveSpan active = activeSpans.remove(responseContext.chatRequest());
        if (active == null) {
            log.debug("No active tracing span found for a chat-model response — onRequest may not have fired");
            return;
        }
        try {
            if (active.span().isRecording()) {
                populateResponseAttributes(active.span(), responseContext.chatResponse());
            }
            active.span().setStatus(StatusCode.OK);
        } catch (RuntimeException e) {
            log.warn("Failed to record chat-model response attributes for tracing", e);
        } finally {
            active.span().end();
        }
    }

    @Override
    public void onError(ChatModelErrorContext errorContext) {
        ActiveSpan active = activeSpans.remove(errorContext.chatRequest());
        if (active == null) {
            log.debug("No active tracing span found for a chat-model error — onRequest may not have fired");
            return;
        }
        try {
            active.span().recordException(errorContext.error());
            active.span().setStatus(StatusCode.ERROR, String.valueOf(errorContext.error().getMessage()));
        } finally {
            active.span().end();
        }
    }

    private void populateRequestAttributes(Span span, ChatRequest request, ModelProvider modelProvider,
                                           String platformProvider) {
        spans.kind(span, KIND_LLM);
        span.setAttribute(LLM_MODEL_NAME, request.modelName() != null ? request.modelName() : "unknown");
        boolean known = platformProvider != null && OpenInferenceSpans.isKnownPlatformProvider(platformProvider);
        String provider = known ? OpenInferenceSpans.providerOfPlatform(platformProvider) : OpenInferenceSpans.provider(modelProvider);
        if (provider != null) {
            span.setAttribute(LLM_PROVIDER, provider);
        }
        String system = known ? OpenInferenceSpans.systemOfPlatform(platformProvider) : OpenInferenceSpans.system(modelProvider);
        if (system != null) {
            span.setAttribute(LLM_SYSTEM, system);
        }

        Map<String, Object> invocationParams = new LinkedHashMap<>();
        if (request.temperature() != null) {
            invocationParams.put("temperature", request.temperature());
        }
        if (request.maxOutputTokens() != null) {
            invocationParams.put("max_tokens", request.maxOutputTokens());
        }
        if (request.topP() != null) {
            invocationParams.put("top_p", request.topP());
        }
        if (request.topK() != null) {
            invocationParams.put("top_k", request.topK());
        }
        span.setAttribute(LLM_INVOCATION_PARAMETERS, OpenInferenceSpans.json(invocationParams));

        spans.tools(span, request.toolSpecifications());
        List<ChatMessage> messages = request.messages();
        spans.messages(span, LLM_INPUT_MESSAGES, messages);
        if (spans.captureContent()) {
            spans.input(span, OpenInferenceSpans.json(Map.of("messages", simpleMessages(messages))), MIME_JSON);
        }
    }

    private void populateResponseAttributes(Span span, ChatResponse response) {
        if (response.finishReason() != null) {
            span.setAttribute("llm.finish_reason", response.finishReason().name().toLowerCase());
        }
        AiMessage aiMessage = response.aiMessage();
        if (aiMessage != null) {
            spans.messages(span, LLM_OUTPUT_MESSAGES, List.of(aiMessage));
            if (aiMessage.text() != null && !aiMessage.hasToolExecutionRequests()) {
                spans.output(span, aiMessage.text(), MIME_TEXT);
            } else {
                spans.output(span, OpenInferenceSpans.json(simpleMessages(List.of(aiMessage)).get(0)), MIME_JSON);
            }
        }
        TokenUsage tokenUsage = response.tokenUsage();
        if (tokenUsage != null) {
            setTokenCounts(span, tokenUsage);
        }
    }

    /**
     * {@code llm.token_count.*}. With prompt-cache counts present, {@code prompt_details.cache_read}
     * / {@code cache_write} are set and {@code prompt} is the whole prompt (OpenInference counts the
     * cached parts as a subset of it), which for Anthropic/Bedrock means adding them back to the
     * uncached {@code input_tokens}. Without cache counts, exactly the attributes as before.
     */
    static void setTokenCounts(Span span, TokenUsage tokenUsage) {
        PromptCacheUsage cache =
                PromptCacheUsage.from(tokenUsage);
        Integer prompt = cache.present() && cache.promptTotal() != null ? cache.promptTotal() : tokenUsage.inputTokenCount();
        if (prompt != null) {
            span.setAttribute(LLM_TOKEN_COUNT_PROMPT, prompt.longValue());
        }
        if (tokenUsage.outputTokenCount() != null) {
            span.setAttribute(LLM_TOKEN_COUNT_COMPLETION, tokenUsage.outputTokenCount().longValue());
        }
        if (cache.present() && prompt != null) {
            long output = tokenUsage.outputTokenCount() == null ? 0 : tokenUsage.outputTokenCount();
            span.setAttribute(LLM_TOKEN_COUNT_TOTAL, prompt + output);
        } else if (tokenUsage.totalTokenCount() != null) {
            span.setAttribute(LLM_TOKEN_COUNT_TOTAL, tokenUsage.totalTokenCount().longValue());
        }
        if (cache.cacheRead() != null) {
            span.setAttribute(OpenInferenceAttributes.LLM_TOKEN_COUNT_PROMPT_CACHE_READ, cache.cacheRead().longValue());
        }
        if (cache.cacheWrite() != null) {
            span.setAttribute(OpenInferenceAttributes.LLM_TOKEN_COUNT_PROMPT_CACHE_WRITE, cache.cacheWrite().longValue());
        }
    }

    /** {@code {role, content, tool_calls?, tool_call_id?}} maps for the JSON {@code input.value}. */
    private static List<Map<String, Object>> simpleMessages(List<? extends ChatMessage> messages) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (messages == null) {
            return result;
        }
        for (ChatMessage message : messages) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", OpenInferenceSpans.role(message.type()));
            String content = OpenInferenceSpans.contentOf(message);
            if (content != null) {
                m.put("content", content);
            }
            if (message instanceof ToolExecutionResultMessage r && r.id() != null) {
                m.put("tool_call_id", r.id());
            }
            if (message instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                m.put("tool_calls", ai.toolExecutionRequests().stream().map(t -> {
                    Map<String, Object> call = new LinkedHashMap<>();
                    call.put("id", t.id());
                    call.put("function", Map.of("name", String.valueOf(t.name()), "arguments", String.valueOf(t.arguments())));
                    return call;
                }).toList());
            }
            result.add(m);
        }
        return result;
    }

    private record ActiveSpan(Span span) {
        private ActiveSpan {
            Objects.requireNonNull(span);
        }
    }
}
