package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.langchain4j.assembly.Assistant;
import com.platform.langchain4j.variables.VariableResolver;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectToolChatModelTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static DirectToolOptions options(String runtimeDirectTool) throws Exception {
        return AgentRuntimeOptions.parse(JSON.readTree("{\"directTool\": " + runtimeDirectTool + "}")).directTool();
    }

    private static DirectToolChatModel model(DirectToolOptions options, JsonNode state) {
        JsonNode input = JSON.createObjectNode().put("message", "I need a person").put("reason", "angry customer");
        return new DirectToolChatModel(options, input,
                (template, in) -> VariableResolver.render(template, in, state, JSON.createObjectNode()));
    }

    @Test
    void firstCallStreamsExactlyOneToolCallThroughEveryCallback() throws Exception {
        DirectToolChatModel model = model(options("""
                {"tool": "request_human_handoff",
                 "arguments": {"reason": "{{input.reason}}", "summary": "{{input.message}}", "priority": 2},
                 "message": "ok"}"""), JSON.createObjectNode());
        List<String> calls = new ArrayList<>();
        List<Object> payloads = new ArrayList<>();
        model.chat(ChatRequest.builder().messages(UserMessage.from("I need a person")).build(), new StreamingChatResponseHandler() {
            @Override
            public void onPartialToolCall(PartialToolCall partialToolCall) {
                calls.add("partialToolCall");
                payloads.add(partialToolCall);
            }

            @Override
            public void onCompleteToolCall(CompleteToolCall completeToolCall) {
                calls.add("completeToolCall");
                payloads.add(completeToolCall);
            }

            @Override
            public void onPartialResponse(String partialResponse) {
                calls.add("partialResponse");
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                calls.add("completeResponse");
                payloads.add(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                calls.add("error:" + error);
            }
        });
        assertEquals(List.of("partialToolCall", "completeToolCall", "completeResponse"), calls);
        ToolExecutionRequest request = ((CompleteToolCall) payloads.get(1)).toolExecutionRequest();
        assertEquals("request_human_handoff", request.name());
        JsonNode args = JSON.readTree(request.arguments());
        assertEquals("angry customer", args.get("reason").asText());
        assertEquals("I need a person", args.get("summary").asText());
        assertEquals(2, args.get("priority").asInt());
        ChatResponse response = (ChatResponse) payloads.get(2);
        assertEquals(FinishReason.TOOL_EXECUTION, response.finishReason());
        assertEquals(List.of(request), response.aiMessage().toolExecutionRequests());
        assertEquals(0, response.tokenUsage().totalTokenCount());
        assertEquals(request.id(), ((PartialToolCall) payloads.get(0)).id());
    }

    @Test
    void secondCallRendersTheMessageWithTheToolResult() throws Exception {
        DirectToolChatModel model = model(options("""
                {"tool": "lookup", "message": "Ticket {{input.toolResult.ticket}} opened."}"""), JSON.createObjectNode());
        ToolExecutionRequest call = ToolExecutionRequest.builder().id("1").name("lookup").arguments("{}").build();
        StringBuilder text = new StringBuilder();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        model.chat(ChatRequest.builder().messages(
                UserMessage.from("hi"),
                dev.langchain4j.data.message.AiMessage.from(List.of(call)),
                ToolExecutionResultMessage.from(call, "{\"ticket\": \"T-7\"}")).build(), new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                text.append(partialResponse);
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                done.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }
        });
        assertEquals("Ticket T-7 opened.", text.toString());
        assertEquals(FinishReason.STOP, done.get().finishReason());
        assertEquals("Ticket T-7 opened.", done.get().aiMessage().text());
    }

    /**
     * End to end through a real AiServices with concurrent tool execution (what AgentAssemblerImpl
     * builds): the tool starts from onCompleteToolCall, runs once, and the switch picks the reply from
     * state — the regression for the tool-only-turn NPE.
     */
    @Test
    void runsAToolOnlyTurnThroughAiServicesWithConcurrentToolsAndASwitchMessage() throws Exception {
        DirectToolOptions options = options("""
                {"tool": "request_human_handoff", "arguments": {"reason": "{{input.reason}}"},
                 "message": {"select": "{{state.language}}", "cases": {"de": "Ein Kollege uebernimmt gleich."},
                             "default": "A colleague will take over shortly."}}""");
        List<String> toolArguments = new CopyOnWriteArrayList<>();
        ToolSpecification spec = ToolSpecification.builder().name("request_human_handoff")
                .parameters(JsonObjectSchema.builder().addStringProperty("reason").build()).build();
        ToolExecutor executor = (request, memoryId) -> {
            toolArguments.add(request.arguments());
            return "{\"status\": \"requested\"}";
        };
        for (String language : List.of("de", "it")) {
            toolArguments.clear();
            DirectToolChatModel model = model(options, JSON.createObjectNode().put("language", language));
            Assistant assistant = AiServices.builder(Assistant.class)
                    .streamingChatModel(model)
                    .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
                    .tools(Map.of(spec, executor))
                    .executeToolsConcurrently(Executors.newFixedThreadPool(2))
                    .build();
            StringBuilder text = new StringBuilder();
            List<ToolExecution> executed = new CopyOnWriteArrayList<>();
            CompletableFuture<ChatResponse> done = new CompletableFuture<>();
            assistant.chat("I need a person")
                    .onPartialResponse(text::append)
                    .onToolExecuted(executed::add)
                    .onCompleteResponse(done::complete)
                    .onError(done::completeExceptionally)
                    .start();
            ChatResponse response = done.get(10, TimeUnit.SECONDS);
            assertEquals(1, executed.size(), "exactly one tool call");
            assertEquals(1, toolArguments.size());
            assertTrue(toolArguments.get(0).contains("angry customer"));
            String expected = language.equals("de") ? "Ein Kollege uebernimmt gleich." : "A colleague will take over shortly.";
            assertEquals(expected, text.toString());
            assertEquals(expected, response.aiMessage().text());
        }
    }
}
