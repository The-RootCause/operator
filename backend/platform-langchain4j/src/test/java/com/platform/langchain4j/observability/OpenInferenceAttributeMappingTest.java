package com.platform.langchain4j.observability;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;

import static com.platform.langchain4j.observability.CapturingSpanExporter.lng;
import static com.platform.langchain4j.observability.CapturingSpanExporter.str;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LLM-span mapping onto OpenInference keys (messages, tool calls, tools, token counts, content off). */
class OpenInferenceAttributeMappingTest {

    private final CapturingSpanExporter exporter = new CapturingSpanExporter();
    private final SdkTracerProvider provider = CapturingSpanExporter.provider(exporter);

    @AfterEach
    void close() {
        provider.close();
    }

    private SpanData runTurn(boolean captureContent) {
        TracingChatModelListener listener = new TracingChatModelListener(
                provider.get("test"), new AgentInvocationSpanRegistry(), new OpenInferenceSpans(captureContent));
        ToolSpecification weather = ToolSpecification.builder()
                .name("get_weather").description("Weather for a city")
                .parameters(JsonObjectSchema.builder().addStringProperty("city").required("city").build())
                .build();
        ChatRequest request = ChatRequest.builder()
                .modelName("llama3.2")
                .temperature(0.2)
                .maxOutputTokens(256)
                .messages(List.of(
                        SystemMessage.from("You are helpful"),
                        UserMessage.from("Weather in Bern?"),
                        AiMessage.from(List.of(ToolExecutionRequest.builder().id("call_1").name("get_weather")
                                .arguments("{\"city\":\"Bern\"}").build())),
                        ToolExecutionResultMessage.from("call_1", "get_weather", "{\"tempC\":4}")))
                .toolSpecifications(List.of(weather))
                .build();
        listener.onRequest(new ChatModelRequestContext(request, ModelProvider.OLLAMA, new HashMap<>()));
        ChatResponse response = ChatResponse.builder()
                .aiMessage(AiMessage.from("It is 4°C in Bern."))
                .tokenUsage(new TokenUsage(120, 12))
                .finishReason(FinishReason.STOP)
                .build();
        listener.onResponse(new ChatModelResponseContext(response, request, ModelProvider.OLLAMA, new HashMap<>()));
        return exporter.named("llama3.2");
    }

    @Test
    void llmSpanUsesOpenInferenceKeys() {
        SpanData span = runTurn(true);

        assertEquals("LLM", str(span, "openinference.span.kind"));
        assertEquals("llama3.2", str(span, "llm.model_name"));
        assertEquals("ollama", str(span, "llm.provider"));
        assertNull(str(span, "llm.system"), "ollama is not a well-known llm.system value");
        assertTrue(str(span, "llm.invocation_parameters").contains("\"temperature\":0.2"));

        assertEquals("system", str(span, "llm.input_messages.0.message.role"));
        assertEquals("You are helpful", str(span, "llm.input_messages.0.message.content"));
        assertEquals("user", str(span, "llm.input_messages.1.message.role"));
        assertEquals("Weather in Bern?", str(span, "llm.input_messages.1.message.content"));
        assertEquals("assistant", str(span, "llm.input_messages.2.message.role"));
        assertEquals("call_1", str(span, "llm.input_messages.2.message.tool_calls.0.tool_call.id"));
        assertEquals("get_weather", str(span, "llm.input_messages.2.message.tool_calls.0.tool_call.function.name"));
        assertEquals("{\"city\":\"Bern\"}", str(span, "llm.input_messages.2.message.tool_calls.0.tool_call.function.arguments"));
        assertEquals("tool", str(span, "llm.input_messages.3.message.role"));
        assertEquals("call_1", str(span, "llm.input_messages.3.message.tool_call_id"));
        assertEquals("get_weather", str(span, "llm.input_messages.3.message.name"));

        assertEquals("assistant", str(span, "llm.output_messages.0.message.role"));
        assertEquals("It is 4°C in Bern.", str(span, "llm.output_messages.0.message.content"));
        assertEquals("It is 4°C in Bern.", str(span, "output.value"));
        assertEquals("text/plain", str(span, "output.mime_type"));
        assertEquals("application/json", str(span, "input.mime_type"));
        assertNotNull(str(span, "input.value"));

        String schema = str(span, "llm.tools.0.tool.json_schema");
        assertTrue(schema.contains("\"name\":\"get_weather\"") && schema.contains("\"city\""), schema);

        assertEquals(120L, lng(span, "llm.token_count.prompt"));
        assertEquals(12L, lng(span, "llm.token_count.completion"));
        assertEquals(132L, lng(span, "llm.token_count.total"));
        assertEquals("stop", str(span, "llm.finish_reason"));
    }

    @Test
    void captureContentOffKeepsOnlyMetadataAndTokenCounts() {
        SpanData span = runTurn(false);

        span.getAttributes().forEach((key, value) ->
                assertTrue(!OpenInferenceAttributes.isContentKey(key.getKey()), "content attribute leaked: " + key));
        assertNull(str(span, "input.value"));
        assertNull(str(span, "output.value"));
        assertNull(str(span, "llm.input_messages.1.message.content"));
        assertEquals("LLM", str(span, "openinference.span.kind"));
        assertEquals("llama3.2", str(span, "llm.model_name"));
        assertEquals(132L, lng(span, "llm.token_count.total"));
        assertNotNull(str(span, "llm.tools.0.tool.json_schema"), "tool schemas are metadata");
    }

    @Test
    void platformProviderWinsOverLangChain4jsOpenAiCompatibleClient() {
        TracingChatModelListener listener = new TracingChatModelListener(
                provider.get("test"), new AgentInvocationSpanRegistry(), new OpenInferenceSpans(true));
        ChatRequest request = ChatRequest.builder().modelName("qwen2.5:3b").messages(List.of(UserMessage.from("hi"))).build();
        var forOllama = listener.forConversation(java.util.UUID.randomUUID(), "OLLAMA");
        // Ollama runs through OpenAiChatModel, so LangChain4j reports OPEN_AI here.
        forOllama.onRequest(new ChatModelRequestContext(request, ModelProvider.OPEN_AI, new HashMap<>()));
        forOllama.onResponse(new ChatModelResponseContext(ChatResponse.builder().aiMessage(AiMessage.from("yo")).build(),
                request, ModelProvider.OPEN_AI, new HashMap<>()));
        SpanData span = exporter.named("qwen2.5:3b");
        assertEquals("ollama", str(span, "llm.provider"));
        assertNull(str(span, "llm.system"));
    }

    @Test
    void anthropicAndOpenAiMapToWellKnownSystems() {
        assertEquals("anthropic", OpenInferenceSpans.system(ModelProvider.ANTHROPIC));
        assertEquals("openai", OpenInferenceSpans.system(ModelProvider.OPEN_AI));
        assertEquals("azure", OpenInferenceSpans.provider(ModelProvider.AZURE_OPEN_AI));
        assertEquals("openai", OpenInferenceSpans.system(ModelProvider.AZURE_OPEN_AI));
        assertEquals("aws", OpenInferenceSpans.provider(ModelProvider.AMAZON_BEDROCK));
    }
}
