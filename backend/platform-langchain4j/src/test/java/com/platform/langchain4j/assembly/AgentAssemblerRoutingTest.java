package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Agent;
import com.platform.domain.ModelConfig;
import com.platform.domain.SubagentEdge;
import com.platform.domain.SubagentEdgeMode;
import com.platform.domain.SyncStatus;
import com.platform.langchain4j.ExecutionContext;
import com.platform.langchain4j.observability.AgentInvocationCompletedListener;
import com.platform.langchain4j.observability.AgentInvocationErrorListener;
import com.platform.langchain4j.observability.AgentInvocationSpanRegistry;
import com.platform.langchain4j.observability.AgentInvocationStartedListener;
import com.platform.langchain4j.prompt.PromptLayer;
import com.platform.langchain4j.prompt.PromptSection;
import com.platform.langchain4j.routing.TurnRouting;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full {@link AgentAssemblerImpl#assemble} with a scripted model: transfer edges become
 * {@code transfer_to_<slug>} tools that end the hop immediately (no second model call), DELEGATE edges
 * stay {@code delegate_to_*}, {@code return_to_caller} appears only with a caller, and the system prompt
 * carries inherited layers + the routing section.
 */
class AgentAssemblerRoutingTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Streams one call to {@code toolName} on the first request, text on any later one; records requests. */
    private static class ScriptedModel implements StreamingChatModel {
        final List<ChatRequest> requests = new CopyOnWriteArrayList<>();
        final String toolName;

        ScriptedModel(String toolName) {
            this.toolName = toolName;
        }

        @Override
        public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
            requests.add(request);
            if (requests.size() == 1 && toolName != null) {
                handler.onPartialResponse("One moment. ");
                ToolExecutionRequest call = ToolExecutionRequest.builder().id("c1").name(toolName)
                        .arguments("{\"reason\":\"billing question\"}").build();
                handler.onCompleteToolCall(new CompleteToolCall(0, call));
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("One moment. ", List.of(call)))
                        .finishReason(FinishReason.TOOL_EXECUTION).build());
            } else {
                handler.onPartialResponse("should not be reached");
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("should not be reached")).build());
            }
        }
    }

    private static Agent agent(String slug, String shared, String guardrails) {
        return new Agent(UUID.randomUUID(), UUID.randomUUID(), slug, "agents/" + slug + "/agent.yaml", slug, null,
                "You are " + slug + ".", shared, guardrails, UUID.randomUUID(), null, null, null, null, null,
                SyncStatus.CLEAN, Instant.now(), Instant.now(), null);
    }

    private static AgentAssemblerImpl assembler(ScriptedModel model) {
        ChatModelFactory factory = new ChatModelFactory() {
            @Override
            public ChatModel createChatModel(ModelConfig modelConfig, String decryptedApiKey) {
                throw new UnsupportedOperationException();
            }

            @Override
            public StreamingChatModel createStreamingChatModel(ModelConfig modelConfig, String decryptedApiKey) {
                return model;
            }
        };
        AgentInvocationSpanRegistry registry = new AgentInvocationSpanRegistry();
        return new AgentAssemblerImpl(factory, null, null, null,
                new AgentInvocationStartedListener(registry, io.opentelemetry.api.OpenTelemetry.noop().getTracer("t"), new com.platform.langchain4j.observability.OpenInferenceSpans(true), null),
                new AgentInvocationCompletedListener(registry, new com.platform.langchain4j.observability.OpenInferenceSpans(true)), new AgentInvocationErrorListener(registry),
                null, registry, null, null, com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty(), com.platform.langchain4j.TestProviders.empty());
    }

    @Test
    void transferToolEndsTheHopImmediatelyAndRecordsTheDecision() throws Exception {
        Agent root = agent("root", "Root shared.", "Root guardrail.");
        Agent self = agent("frontdesk", "Desk shared.", null);
        Agent billing = agent("billing", null, null);
        Agent research = agent("research", null, null);
        ScriptedModel model = new ScriptedModel("transfer_to_billing");
        List<TurnRouting.RoutingDecision> decisions = new CopyOnWriteArrayList<>();
        TurnRouting routing = new TurnRouting(decisions::add, root, JSON.createObjectNode().put("reason", "from root"),
                List.of(new PromptSection("routing", "## Conversation routing\nTransferred to you.", true)));
        AssemblyRequest request = new AssemblyRequest(self, null, "", List.of(), List.of(), Map.of(), null,
                MessageWindowChatMemory.withMaxMessages(10),
                List.of(new DelegatableChild(billing, new SubagentEdge(self.id(), billing.id(), true, true, true,
                                "{{input.reason}} money", null, SubagentEdgeMode.TRANSFER)),
                        new DelegatableChild(research, new SubagentEdge(self.id(), research.id(), true, true, true, null, null, SubagentEdgeMode.DELEGATE))),
                r -> { throw new UnsupportedOperationException(); },
                new ExecutionContext(Map.of()).withAncestorLayer(PromptLayer.of(root)), UUID.randomUUID(), Map.of(),
                Map.of(), routing, null);

        Assistant assistant = assembler(model).assemble(request);
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        StringBuilder text = new StringBuilder();
        assistant.chat("I was double charged").onPartialResponse(text::append)
                .onCompleteResponse(done::complete).onError(done::completeExceptionally).start();
        done.get(10, TimeUnit.SECONDS);

        assertEquals(1, model.requests.size(), "immediate return: no second model call after the transfer");
        assertEquals(1, decisions.size());
        TurnRouting.Transfer transfer = assertInstanceOf(TurnRouting.Transfer.class, decisions.get(0));
        assertEquals(billing.id(), transfer.target().id());
        assertEquals("billing question", transfer.reason());

        ChatRequest first = model.requests.get(0);
        List<String> tools = first.toolSpecifications().stream().map(ToolSpecification::name).toList();
        assertTrue(tools.contains("transfer_to_billing"));
        assertTrue(tools.contains("delegate_to_research"));
        assertTrue(tools.contains("return_to_caller"));
        assertFalse(tools.contains("delegate_to_billing"));
        String system = ((SystemMessage) first.messages().get(0)).text();
        assertEquals("""
                You are frontdesk.

                ## Shared instructions
                Root shared.

                Desk shared.

                ## Guardrails
                Root guardrail.

                ## Conversation routing
                Transferred to you.""", system);
    }

    @Test
    void withoutRoutingTransferEdgesAreNotOfferedAndThereIsNoReturnTool() throws Exception {
        Agent self = agent("child", null, null);
        Agent billing = agent("billing", null, null);
        ScriptedModel model = new ScriptedModel(null);
        AssemblyRequest request = new AssemblyRequest(self, null, "", List.of(), List.of(), Map.of(), null,
                MessageWindowChatMemory.withMaxMessages(10),
                List.of(new DelegatableChild(billing, new SubagentEdge(self.id(), billing.id(), true, true, true,
                        null, null, SubagentEdgeMode.TRANSFER))),
                r -> null, new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), UUID.randomUUID(), Map.of(), Map.of(), null, null);
        Assistant assistant = assembler(model).assemble(request);
        CompletableFuture<Object> done = new CompletableFuture<>();
        assistant.chat("hi").onPartialResponse(t -> { }).onCompleteResponse(done::complete)
                .onError(done::complete).start();
        done.get(10, TimeUnit.SECONDS);
        List<String> tools = model.requests.get(0).toolSpecifications().stream().map(ToolSpecification::name).toList();
        assertTrue(tools.isEmpty(), "got " + tools);
    }

    @Test
    void directToolAgentNeedsNoModelFactoryAndFailsClearlyWhenItsToolIsMissing() {
        JsonNode runtime = JSON.createObjectNode().set("directTool",
                JSON.createObjectNode().put("tool", "request_human_handoff").put("message", "Bye"));
        Agent agent = new Agent(UUID.randomUUID(), UUID.randomUUID(), "handoff", "agents/handoff/agent.yaml", "Handoff",
                null, null, null, null, null, null, null, runtime, null, null, SyncStatus.CLEAN, Instant.now(), Instant.now(), null);
        AssemblyRequest request = new AssemblyRequest(agent, null, "", List.of(), List.of(), Map.of(), null,
                MessageWindowChatMemory.withMaxMessages(10), List.of(), r -> null, new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH),
                UUID.randomUUID(), Map.of(), Map.of(), null, null);
        assertTrue(request.isDirectTool());
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> assembler(new ScriptedModel("x") {
                    @Override
                    public void doChat(ChatRequest r, StreamingChatResponseHandler h) {
                        calls.incrementAndGet();
                    }
                }).assemble(request));
        assertTrue(e.getMessage().contains("request_human_handoff"));
        assertEquals(0, calls.get());
    }
}
