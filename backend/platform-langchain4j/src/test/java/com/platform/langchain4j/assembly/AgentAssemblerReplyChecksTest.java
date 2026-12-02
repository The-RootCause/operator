package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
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
import com.platform.langchain4j.observability.TraceRecorderPort;
import com.platform.langchain4j.routing.TurnRouting;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full {@link AgentAssemblerImpl#assemble} with a scripted streaming model: draft-safe streaming (a secret
 * in the draft never reaches the stream), unchanged chunking without reply checks, reply checks with a
 * corrective re-prompt (only the approved text streams, tokens add up, a GUARDRAIL row is recorded, the
 * customer's raw message decides the language), and the routing-hop interplay.
 */
class AgentAssemblerReplyChecksTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    // Obviously fake, but credential-shaped so SecretLeakageOutputGuardrail matches it.
    private static final String FAKE_SECRET = "sk-test-FAKEFAKEFAKEFAKEFAKEFAKE0000";

    /** One scripted model call: streamed chunks, an optional tool call, token usage. */
    record Step(List<String> chunks, ToolExecutionRequest toolCall, TokenUsage usage) {
        static Step text(int in, int out, String... chunks) {
            return new Step(List.of(chunks), null, new TokenUsage(in, out));
        }
    }

    static final class Scripted implements StreamingChatModel {
        final Deque<Step> steps = new ArrayDeque<>();
        final List<ChatRequest> requests = new CopyOnWriteArrayList<>();

        Scripted(Step... steps) {
            this.steps.addAll(List.of(steps));
        }

        @Override
        public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
            requests.add(request);
            Step step = steps.poll();
            if (step == null) {
                handler.onError(new IllegalStateException("no scripted step left"));
                return;
            }
            step.chunks().forEach(handler::onPartialResponse);
            String text = String.join("", step.chunks());
            if (step.toolCall() != null) {
                handler.onCompleteToolCall(new CompleteToolCall(0, step.toolCall()));
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(text.isEmpty() ? AiMessage.from(List.of(step.toolCall())) : AiMessage.from(text, List.of(step.toolCall())))
                        .tokenUsage(step.usage()).finishReason(FinishReason.TOOL_EXECUTION).build());
            } else {
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(text))
                        .tokenUsage(step.usage()).finishReason(FinishReason.STOP).build());
            }
        }
    }

    record Row(UUID agentId, UUID parentTraceId, TraceRecorderPort.SpanKind kind, JsonNode input, JsonNode output) {
    }

    private static Agent agent(String slug, JsonNode runtime) {
        return new Agent(UUID.randomUUID(), UUID.randomUUID(), slug, "agents/" + slug + "/agent.yaml", slug, null,
                "You are " + slug + ".", null, null, UUID.randomUUID(), null, null, runtime, null, null,
                SyncStatus.CLEAN, Instant.now(), Instant.now(), null);
    }

    private static AgentAssemblerImpl assembler(Scripted model, List<Row> rows) {
        return assembler(model, rows, null);
    }

    private static AgentAssemblerImpl assembler(Scripted model, List<Row> rows, BuiltinToolProvider builtinTool) {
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
        TraceRecorderPort recorder = (conversationId, agentId, parentTraceId, kind, input, output, latencyMs, error, startedAt) ->
                rows.add(new Row(agentId, parentTraceId, kind, input, output));
        return new AgentAssemblerImpl(factory, null, null, null,
                new AgentInvocationStartedListener(registry, io.opentelemetry.api.OpenTelemetry.noop().getTracer("t"), new com.platform.langchain4j.observability.OpenInferenceSpans(true), null),
                new AgentInvocationCompletedListener(registry, new com.platform.langchain4j.observability.OpenInferenceSpans(true)), new AgentInvocationErrorListener(registry),
                null, registry, null, recorder, com.platform.langchain4j.TestProviders.empty(),
                com.platform.langchain4j.TestProviders.of(builtinTool), com.platform.langchain4j.TestProviders.empty());
    }

    private static AssemblyRequest request(Agent agent, ExecutionContext context, TurnRouting routing,
                                           List<DelegatableChild> children) {
        return new AssemblyRequest(agent, null, "", List.of(), List.of(), Map.of(), null,
                MessageWindowChatMemory.withMaxMessages(20), children, r -> {
                    throw new UnsupportedOperationException();
                }, context, UUID.randomUUID(), Map.of(), Map.of(), routing, null);
    }

    record Streamed(List<String> chunks, ChatResponse response) {
        String text() {
            return String.join("", chunks);
        }
    }

    private static Streamed run(Assistant assistant, String message) throws Exception {
        List<String> chunks = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        assistant.chat(message).onPartialResponse(chunks::add).onCompleteResponse(done::complete)
                .onError(done::completeExceptionally).start();
        return new Streamed(chunks, done.get(10, TimeUnit.SECONDS));
    }

    @Test
    void aSecretInTheDraftNeverReachesTheStream() throws Exception {
        Scripted model = new Scripted(Step.text(10, 5, "Your key is ", FAKE_SECRET.substring(0, 12), FAKE_SECRET.substring(12), "."));
        Assistant assistant = assembler(model, new CopyOnWriteArrayList<>())
                .assemble(request(agent("plain", null), new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), null, List.of()));
        Streamed streamed = run(assistant, "What is the key?");

        assertFalse(streamed.text().contains(FAKE_SECRET), "streamed: " + streamed.chunks());
        streamed.chunks().forEach(c -> assertFalse(c.contains("FAKEFAKE"), "chunk leaked: " + c));
        assertEquals("Your key is [REDACTED].", streamed.text());
        assertEquals("Your key is [REDACTED].", streamed.response().aiMessage().text());
    }

    @Test
    void withoutReplyChecksTheStreamIsChunkedExactlyAsBefore() throws Exception {
        Scripted model = new Scripted(Step.text(10, 5, "Hel", "lo", " there."));
        List<Row> rows = new CopyOnWriteArrayList<>();
        Streamed streamed = run(assembler(model, rows)
                .assemble(request(agent("plain", null), new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), null, List.of())), "Hi");
        assertEquals(List.of("Hel", "lo", " there."), streamed.chunks());
        assertEquals(15, streamed.response().tokenUsage().totalTokenCount());
        assertEquals(1, model.requests.size(), "no extra model call");
        assertTrue(rows.isEmpty(), "no GUARDRAIL row");
    }

    @Test
    void replyChecksStreamOnlyTheApprovedTextAndAddTheCorrectiveTokens() throws Exception {
        JsonNode runtime = JSON.readTree("{\"guardrails\": {\"maxSentences\": 1, \"languageMatch\": true}}");
        Agent agent = agent("support", runtime);
        Scripted model = new Scripted(
                Step.text(100, 30, "Ihre Bestellung ist unterwegs. ", "Sie kommt morgen an. ", "Vielen Dank für Ihre Geduld."),
                Step.text(150, 10, "Ihre Bestellung ist unterwegs."));
        List<Row> rows = new CopyOnWriteArrayList<>();
        UUID rootTrace = UUID.randomUUID();
        // The customer's raw German message is in the context; the model is handed an English,
        // retrieval-augmented text, which must not decide the language.
        ExecutionContext context = new ExecutionContext(Map.of("message",
                TextNode.valueOf("Wo ist meine Bestellung? Ich warte schon seit einer Woche"))).withRootTraceId(rootTrace);
        Streamed streamed = run(assembler(model, rows).assemble(request(agent, context, null, List.of())),
                "Where is my order? Answer using the following information: shipping takes five days for every order");

        assertEquals(List.of("Ihre Bestellung ist unterwegs."), streamed.chunks(), "the draft never streams");
        assertEquals("Ihre Bestellung ist unterwegs.", streamed.response().aiMessage().text());
        assertEquals(100 + 150, streamed.response().tokenUsage().inputTokenCount());
        assertEquals(30 + 10, streamed.response().tokenUsage().outputTokenCount());

        assertEquals(2, model.requests.size());
        ChatRequest reprompt = model.requests.get(1);
        assertEquals(model.requests.get(0).messages(), reprompt.messages().subList(0, model.requests.get(0).messages().size()),
                "the re-prompt extends the original request (cache prefix intact)");
        assertTrue(((UserMessage) reprompt.messages().get(reprompt.messages().size() - 1)).singleText().contains("German"));

        assertEquals(1, rows.size());
        Row row = rows.get(0);
        assertEquals(TraceRecorderPort.SpanKind.GUARDRAIL, row.kind());
        assertEquals(rootTrace, row.parentTraceId());
        assertEquals(agent.id(), row.agentId());
        assertEquals("corrected", row.output().get("outcome").asText());
        assertEquals("de", row.output().get("language").get("expected").asText());
        assertEquals(150, row.output().get("tokens").get("input").asInt());
    }

    @Test
    void aTransferHopIsNotCheckedButItsPrefaceIsRedacted() throws Exception {
        JsonNode runtime = JSON.readTree("{\"guardrails\": {\"maxSentences\": 1}}");
        Agent self = agent("frontdesk", runtime);
        Agent billing = agent("billing", null);
        ToolExecutionRequest transfer = ToolExecutionRequest.builder().id("t1").name("transfer_to_billing")
                .arguments("{\"reason\":\"billing\"}").build();
        Scripted model = new Scripted(new Step(List.of("One moment. Key ", FAKE_SECRET, ". Two. Three."), transfer,
                new TokenUsage(10, 5)));
        List<TurnRouting.RoutingDecision> decisions = new CopyOnWriteArrayList<>();
        TurnRouting routing = new TurnRouting(decisions::add, null, null, List.of());
        List<Row> rows = new CopyOnWriteArrayList<>();
        Streamed streamed = run(assembler(model, rows).assemble(request(self,
                new ExecutionContext(Map.of("message", TextNode.valueOf("I was charged twice"))), routing,
                List.of(new DelegatableChild(billing, new SubagentEdge(self.id(), billing.id(), true, true, true, null, null,
                        SubagentEdgeMode.TRANSFER))))), "I was charged twice");

        assertInstanceOf(TurnRouting.Transfer.class, decisions.get(0));
        assertEquals(1, model.requests.size(), "no re-prompt on a routing hop");
        assertTrue(rows.isEmpty(), "reply checks apply to the hop that produces the reply, not the transfer");
        assertEquals("One moment. Key [REDACTED]. Two. Three.", streamed.text());
        assertFalse(streamed.response().aiMessage().text().contains(FAKE_SECRET));
    }

    @Test
    void aTransferTargetChecksAgainstTheCustomersRawMessage() throws Exception {
        // The target hop gets the same root context ({"message": raw customer text}) as the first hop.
        JsonNode runtime = JSON.readTree("{\"guardrails\": {\"languageMatch\": true, \"reprompt\": {\"maxAttempts\": 0}}}");
        Agent billing = agent("billing", runtime);
        Scripted model = new Scripted(Step.text(10, 5, "I have refunded the second charge to your card today."));
        List<Row> rows = new CopyOnWriteArrayList<>();
        TurnRouting routing = new TurnRouting(d -> { }, agent("frontdesk", null),
                JSON.createObjectNode().put("reason", "double charge"), List.of());
        Streamed streamed = run(assembler(model, rows).assemble(request(billing,
                new ExecutionContext(Map.of("message", TextNode.valueOf("Mir wurde der Betrag doppelt abgebucht, bitte helfen"))),
                routing, List.of())), "Mir wurde der Betrag doppelt abgebucht, bitte helfen");
        assertEquals("I have refunded the second charge to your card today.", streamed.text(), "observe only");
        assertEquals("observed", rows.get(0).output().get("outcome").asText());
        assertEquals("languageMatch", rows.get(0).output().get("violations").get(0).get("rule").asText());
    }

    @Test
    void finalCallRecorderRunsRetriedRepliesThroughTheChecks() throws Exception {
        JsonNode runtime = JSON.readTree("{\"guardrails\": {\"forbiddenPatterns\": [\"as an ai\"]}}");
        Scripted model = new Scripted(Step.text(10, 5, "Fine."), Step.text(20, 4, "I cannot do that."));
        FinalCallRecorder recorder = new FinalCallRecorder();
        List<Row> rows = new CopyOnWriteArrayList<>();
        run(assembler(model, rows).assemble(request(agent("support", runtime), new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), null, List.of()),
                recorder), "Hi");
        // What ModelFallbackRetryExecutor does with a re-sent final call's text:
        assertEquals("I cannot do that.", recorder.finishReply("As an AI I cannot " + FAKE_SECRET));
        assertEquals(24, recorder.drainReplyCheckUsage().totalTokenCount());
        assertEquals("plain [REDACTED]", new FinalCallRecorder().finishReply("plain " + FAKE_SECRET));
    }

    private static AgentAssemblerImpl withLookupTool(Scripted model, java.util.concurrent.atomic.AtomicInteger runs) {
        dev.langchain4j.agent.tool.ToolSpecification spec = dev.langchain4j.agent.tool.ToolSpecification.builder()
                .name("lookup_order").description("Look up an order").build();
        return assembler(model, new CopyOnWriteArrayList<>(), request -> Map.of(spec, (dev.langchain4j.service.tool.ToolExecutor) (r, m) -> {
            runs.incrementAndGet();
            return "{\"status\":\"shipped\"}";
        }));
    }

    @Test
    void textBeforeAnIntermediateToolCallIsStreamedRedactedAndSeparated() throws Exception {
        ToolExecutionRequest lookup = ToolExecutionRequest.builder().id("l1").name("lookup_order").arguments("{}").build();
        Scripted model = new Scripted(
                new Step(List.of("Let me check ", "with key " + FAKE_SECRET + "."), lookup, new TokenUsage(10, 5)),
                Step.text(20, 4, "It ", "shipped."));
        java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
        List<ChatResponse> intermediates = new CopyOnWriteArrayList<>();
        List<String> chunks = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        Assistant assistant = withLookupTool(model, runs)
                .assemble(request(agent("plain", null), new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), null, List.of()));
        assistant.chat("Where is my order?").onPartialResponse(chunks::add).onIntermediateResponse(intermediates::add)
                .onCompleteResponse(done::complete).onError(done::completeExceptionally).start();
        ChatResponse response = done.get(10, TimeUnit.SECONDS);

        assertEquals(1, runs.get());
        assertEquals("Let me check with key [REDACTED].\n\nIt shipped.", String.join("", chunks));
        chunks.forEach(c -> assertFalse(c.contains("FAKEFAKE"), "chunk leaked: " + c));
        assertEquals("It shipped.", response.aiMessage().text());
        assertEquals(1, intermediates.size(), "the caller's own intermediate handler still fires");
    }

    @Test
    void anIntermediatePrefaceEndingInWhitespaceGetsNoExtraSeparator() throws Exception {
        ToolExecutionRequest lookup = ToolExecutionRequest.builder().id("l1").name("lookup_order").arguments("{}").build();
        Scripted model = new Scripted(new Step(List.of("One moment.\n"), lookup, new TokenUsage(1, 1)),
                Step.text(1, 1, "Shipped."));
        Streamed streamed = run(withLookupTool(model, new java.util.concurrent.atomic.AtomicInteger())
                .assemble(request(agent("plain", null), new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), null, List.of())), "Status?");
        assertEquals("One moment.\nShipped.", streamed.text());
    }
}
