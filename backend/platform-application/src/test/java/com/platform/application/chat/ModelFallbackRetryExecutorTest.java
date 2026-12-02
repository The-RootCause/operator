package com.platform.application.chat;

import com.platform.application.apikey.ApiKeyService;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.langchain4j.assembly.AgentAssembler;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.assembly.Assistant;
import com.platform.langchain4j.assembly.ChatCallbacks;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.mapper.ModelConfigMapper;
import com.platform.persistence.jpa.mapper.ModelConfigMapperImpl;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Exercises {@link ModelFallbackRetryExecutor}'s retry-with-backoff + fallback-chain-walking
 * engine directly — the real wall-clock exponential-backoff verification (real, observably
 * increasing delays between attempts against a real broken model, then a real successful fallback
 * response) is done live against the dev stack (see the session's verification report); this class
 * covers the orchestration logic in isolation with tiny (millisecond) delays so the test suite
 * stays fast, using a scripted fake {@link TokenStream}/{@link Assistant} rather than a real LLM
 * call. {@link AgentAssembler} is mocked; real {@link ModelConfigMapperImpl} is used for the
 * fallback-chain lookup so a forgotten mapped field isn't masked by a further mock (same rationale
 * as {@code ModelConfigQueryServiceTest}).
 */
class ModelFallbackRetryExecutorTest {

    private AgentAssembler agentAssembler;
    private ModelConfigRepository modelConfigRepository;
    private ApiKeyService apiKeyService;
    private ModelFallbackRetryExecutor executor;
    private final com.platform.application.TestProviders.Settable<com.platform.langchain4j.assembly.ChatModelFactory> chatModelFactory =
            com.platform.application.TestProviders.settable();

    @BeforeEach
    void setUp() {
        agentAssembler = mock(AgentAssembler.class);
        modelConfigRepository = mock(ModelConfigRepository.class);
        apiKeyService = mock(ApiKeyService.class);
        ModelConfigMapper mapper = new ModelConfigMapperImpl();
        // Real resolver over the same mocks: configs without a model connection keep the legacy
        // api_keys path, so every expectation on apiKeyService below still holds.
        com.platform.application.modelconnection.ModelCredentialResolver resolver =
                new com.platform.application.modelconnection.ModelCredentialResolver(modelConfigRepository,
                        mock(com.platform.persistence.jpa.repository.ModelConnectionRepository.class),
                        mock(com.platform.persistence.jpa.repository.ModelConnectionEnvironmentRepository.class),
                        mock(com.platform.persistence.jpa.repository.EnvironmentRepository.class),
                        mock(com.platform.application.connections.CredentialRefResolver.class), apiKeyService);
        executor = new ModelFallbackRetryExecutor(agentAssembler, modelConfigRepository, mapper, apiKeyService, resolver,
                chatModelFactory);
    }

    private enum Behavior { FAIL_BEFORE_STREAM, SUCCEED, FAIL_MID_STREAM, THROW_401_ON_CHAT, EMPTY_COMPLETION, TEXT_ONLY_IN_FINAL, TOOL_THEN_EMPTY, TRANSFER_WITHOUT_TEXT }

    /** Minimal fake TokenStream — see class javadoc for why a real langchain4j client isn't used here. */
    private static final class FakeTokenStream implements TokenStream {
        private final Behavior behavior;
        private Consumer<String> partial;
        private Consumer<Throwable> error;
        private Consumer<ChatResponse> complete;
        private Consumer<ToolExecution> toolExecuted;
        private Runnable tool = () -> { };

        FakeTokenStream(Behavior behavior) {
            this.behavior = behavior;
        }

        @Override
        public TokenStream onPartialResponse(Consumer<String> consumer) {
            this.partial = consumer;
            return this;
        }

        @Override
        public TokenStream onRetrieved(Consumer<List<Content>> consumer) {
            return this;
        }

        @Override
        public TokenStream beforeToolExecution(Consumer<BeforeToolExecution> consumer) {
            return this;
        }

        @Override
        public TokenStream onToolExecuted(Consumer<ToolExecution> consumer) {
            this.toolExecuted = consumer;
            return this;
        }

        @Override
        public TokenStream onCompleteResponse(Consumer<ChatResponse> consumer) {
            this.complete = consumer;
            return this;
        }

        @Override
        public TokenStream onError(Consumer<Throwable> consumer) {
            this.error = consumer;
            return this;
        }

        @Override
        public TokenStream ignoreErrors() {
            return this;
        }

        @Override
        public void start() {
            switch (behavior) {
                case FAIL_BEFORE_STREAM -> error.accept(new RuntimeException("simulated pre-stream failure"));
                case SUCCEED -> {
                    partial.accept("Hello");
                    complete.accept(mock(ChatResponse.class));
                }
                case FAIL_MID_STREAM -> {
                    partial.accept("Hello");
                    error.accept(new RuntimeException("simulated mid-stream failure"));
                }
                // No streamed token and a final message with neither text nor a tool call.
                case EMPTY_COMPLETION -> complete.accept(ChatResponse.builder()
                        .aiMessage(dev.langchain4j.data.message.AiMessage.from("")).build());
                // Text only in the final message (no partials): a real answer, not empty.
                case TEXT_ONLY_IN_FINAL -> complete.accept(ChatResponse.builder()
                        .aiMessage(dev.langchain4j.data.message.AiMessage.from("Done.")).build());
                // The model calls a tool (which really runs once), then its final answer is empty.
                case TOOL_THEN_EMPTY -> {
                    tool.run();
                    toolExecuted.accept(mock(ToolExecution.class));
                    complete.accept(ChatResponse.builder()
                            .aiMessage(dev.langchain4j.data.message.AiMessage.from(""))
                            .tokenUsage(new dev.langchain4j.model.output.TokenUsage(100, 0)).build());
                }
                // The model calls transfer_to_<slug> (an immediate-return routing tool) and writes no
                // text: the hop ends there by design and the next agent's hop answers.
                case TRANSFER_WITHOUT_TEXT -> {
                    ToolExecution transfer = mock(ToolExecution.class);
                    org.mockito.Mockito.when(transfer.request()).thenReturn(
                            dev.langchain4j.agent.tool.ToolExecutionRequest.builder().id("t-1")
                                    .name("transfer_to_billing").arguments("{\"reason\":\"refund\"}").build());
                    toolExecuted.accept(transfer);
                    complete.accept(ChatResponse.builder()
                            .aiMessage(dev.langchain4j.data.message.AiMessage.from(""))
                            .tokenUsage(new dev.langchain4j.model.output.TokenUsage(90, 5)).build());
                }
            }
        }
    }

    private static final dev.langchain4j.agent.tool.ToolExecutionRequest LOOKUP_CALL =
            dev.langchain4j.agent.tool.ToolExecutionRequest.builder().id("call-1").name("lookup_order").arguments("{}").build();
    private static final dev.langchain4j.agent.tool.ToolSpecification LOOKUP_SPEC =
            dev.langchain4j.agent.tool.ToolSpecification.builder().name("lookup_order").description("Look up an order").build();
    private static final dev.langchain4j.model.chat.request.ChatRequest FINAL_REQUEST =
            dev.langchain4j.model.chat.request.ChatRequest.builder()
                    .messages(dev.langchain4j.data.message.SystemMessage.from("Be helpful."),
                            dev.langchain4j.data.message.UserMessage.from("Has my order shipped?"),
                            dev.langchain4j.data.message.AiMessage.from(LOOKUP_CALL),
                            dev.langchain4j.data.message.ToolExecutionResultMessage.from(LOOKUP_CALL, "{\"status\":\"shipped\"}"))
                    .toolSpecifications(LOOKUP_SPEC)
                    .build();

    /** Counts how many times the (fake) tool really ran. */
    private final AtomicInteger toolRuns = new AtomicInteger();
    private ScriptedModel finalCallModel;

    /** A streaming model answering re-sent final calls from a script; records what it was sent. */
    private static final class ScriptedModel implements dev.langchain4j.model.chat.StreamingChatModel {
        private final Queue<dev.langchain4j.data.message.AiMessage> replies;
        final List<dev.langchain4j.model.chat.request.ChatRequest> received = new java.util.concurrent.CopyOnWriteArrayList<>();

        ScriptedModel(dev.langchain4j.data.message.AiMessage... replies) {
            this.replies = new ArrayDeque<>(List.of(replies));
        }

        @Override
        public void chat(dev.langchain4j.model.chat.request.ChatRequest request,
                         dev.langchain4j.model.chat.response.StreamingChatResponseHandler handler) {
            received.add(request);
            dev.langchain4j.data.message.AiMessage reply = replies.poll();
            if (reply == null) {
                handler.onError(new RuntimeException("no scripted reply left"));
                return;
            }
            handler.onCompleteResponse(ChatResponse.builder().aiMessage(reply)
                    .tokenUsage(new dev.langchain4j.model.output.TokenUsage(120, 8)).build());
        }
    }

    private static ModelConfig modelConfig(UUID id, UUID fallbackId, int maxRetries, long initialDelayMs) {
        return new ModelConfig(id, null, Provider.OPENAI, "gpt-4o", null, null, fallbackId, maxRetries,
                initialDelayMs, 2.0);
    }

    private static ModelConfigEntity entityFor(ModelConfig config) {
        return ModelConfigEntity.builder()
                .id(config.id())
                .projectId(config.projectId())
                .provider(config.provider())
                .modelName(config.modelName())
                .fallbackModelConfigId(config.fallbackModelConfigId())
                .maxRetries(config.maxRetries())
                .retryInitialDelayMs(config.retryInitialDelayMs())
                .retryBackoffMultiplier(config.retryBackoffMultiplier())
                .build();
    }

    /** What the assembler would attach to the attempt's recorder (e.g. the agent's reply checks). */
    private java.util.function.Consumer<com.platform.langchain4j.assembly.FinalCallRecorder> onRecorder;

    /** Scripts agentAssembler.assemble(...) to hand back a fresh Assistant per call, behaviors consumed in call order. */
    private void scriptAssembler(Behavior... behaviors) {
        Queue<Behavior> script = new ArrayDeque<>(List.of(behaviors));
        when(agentAssembler.assemble(any(), any())).thenAnswer(invocation -> {
            Behavior next = script.poll();
            Assistant assistant = mock(Assistant.class);
            if (next == Behavior.THROW_401_ON_CHAT) {
                // Like a RAG query transformer calling the model synchronously inside chat(): the
                // provider error is thrown, never delivered through the TokenStream's onError.
                when(assistant.chat(any())).thenThrow(new RuntimeException(
                        "dev.langchain4j.exception.AuthenticationException: 401 Incorrect API key provided"));
            } else {
                FakeTokenStream stream = new FakeTokenStream(next);
                stream.tool = toolRuns::incrementAndGet;
                if (next == Behavior.TOOL_THEN_EMPTY || next == Behavior.TRANSFER_WITHOUT_TEXT) {
                    // What AgentAssemblerImpl's recording model captures: the final request, with the
                    // assistant's tool call and the tool result already in it.
                    com.platform.langchain4j.assembly.FinalCallRecorder recorder = invocation.getArgument(1);
                    if (recorder != null) {
                        recorder.record(finalCallModel, FINAL_REQUEST);
                        if (onRecorder != null) {
                            onRecorder.accept(recorder);
                        }
                    }
                }
                when(assistant.chat(any())).thenReturn(stream);
            }
            return assistant;
        });
    }

    private AssemblyRequest baseRequestFor(ModelConfig primary) {
        return new AssemblyRequest(null, primary, "", null, null, null, null, null, null, null, null, null, null, java.util.Map.of(), null, null);
    }

    /** Captures the terminal outcome of one chat() call for test assertions. */
    private static final class CapturingCallbacks implements ChatCallbacks {
        final AtomicInteger tokensReceived = new AtomicInteger();
        volatile ChatResponse completed;
        volatile Throwable finalError;
        final CountDownLatch done = new CountDownLatch(1);

        @Override
        public void onPartialResponse(String token) {
            tokensReceived.incrementAndGet();
        }

        @Override
        public void onRetrieved(List<Content> contents) {
        }

        @Override
        public void beforeToolExecution(BeforeToolExecution before) {
        }

        @Override
        public void onToolExecuted(ToolExecution toolExecution) {
        }

        @Override
        public void onCompleteResponse(ChatResponse response) {
            completed = response;
            done.countDown();
        }

        @Override
        public void onFinalError(Throwable error) {
            finalError = error;
            done.countDown();
        }
    }

    @Test
    void retriesSameModelWithBackoffThenSucceeds() throws InterruptedException {
        UUID primaryId = UUID.randomUUID();
        ModelConfig primary = modelConfig(primaryId, null, 3, 5);
        scriptAssembler(Behavior.FAIL_BEFORE_STREAM, Behavior.FAIL_BEFORE_STREAM, Behavior.SUCCEED);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertEquals(1, callbacks.tokensReceived.get());
        assertTrue(callbacks.completed != null);
        assertFalse(callbacks.finalError != null);
    }

    @Test
    void exhaustsPrimaryRetriesThenFallsBackToNextModelInChain() throws InterruptedException {
        UUID fallbackId = UUID.randomUUID();
        UUID primaryId = UUID.randomUUID();
        ModelConfig fallback = modelConfig(fallbackId, null, 1, 5);
        ModelConfig primary = modelConfig(primaryId, fallbackId, 2, 5);
        when(modelConfigRepository.findById(fallbackId)).thenReturn(Optional.of(entityFor(fallback)));

        // primary gets exactly 2 attempts (maxRetries=2), both fail; fallback gets 1 attempt, succeeds.
        scriptAssembler(Behavior.FAIL_BEFORE_STREAM, Behavior.FAIL_BEFORE_STREAM, Behavior.SUCCEED);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.completed != null);
        assertFalse(callbacks.finalError != null);
    }

    @Test
    void wholeChainExhaustedReportsFinalError() throws InterruptedException {
        UUID primaryId = UUID.randomUUID();
        ModelConfig primary = modelConfig(primaryId, null, 2, 5);
        scriptAssembler(Behavior.FAIL_BEFORE_STREAM, Behavior.FAIL_BEFORE_STREAM);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.finalError != null);
        assertTrue(callbacks.completed == null);
    }

    @Test
    void midStreamFailureIsNotRetried() throws InterruptedException {
        UUID primaryId = UUID.randomUUID();
        ModelConfig primary = modelConfig(primaryId, null, 3, 5);
        // Only ONE behavior scripted — if the engine wrongly retried a mid-stream failure, the
        // second assemble() call would get a null Behavior and NullPointerException out of the
        // fake, failing the test loudly.
        scriptAssembler(Behavior.FAIL_MID_STREAM);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.finalError != null);
        assertEquals(1, callbacks.tokensReceived.get());
    }

    @Test
    void cycleInFallbackChainFailsImmediatelyWithoutAssembling() throws InterruptedException {
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        ModelConfig a = modelConfig(aId, bId, 3, 5);
        ModelConfig b = modelConfig(bId, aId, 3, 5); // closes the cycle back to A
        when(modelConfigRepository.findById(bId)).thenReturn(Optional.of(entityFor(b)));
        when(modelConfigRepository.findById(aId)).thenReturn(Optional.of(entityFor(a)));

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(a), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.finalError instanceof IllegalStateException);
    }

    // ---- language-model connection draft test: FALLBACK check (simulated primary timeout) ------------

    @Test
    void simulatedPrimaryTimeoutGoesStraightToFallbackWithoutCallingPrimary() throws InterruptedException {
        UUID fallbackId = UUID.randomUUID();
        ModelConfig fallback = modelConfig(fallbackId, null, 1, 5);
        // An unsaved draft primary (id null), as the connection draft test builds it.
        ModelConfig primary = modelConfig(null, fallbackId, 3, 5);
        when(modelConfigRepository.findById(fallbackId)).thenReturn(Optional.of(entityFor(fallback)));
        scriptAssembler(Behavior.SUCCEED);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chatSimulatingPrimaryFailure(baseRequestFor(primary), "ok?",
                new java.util.concurrent.TimeoutException("simulated"), callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.completed != null);
        // Exactly one assembly, and it was for the fallback model, never the primary.
        org.mockito.ArgumentCaptor<AssemblyRequest> assembled = org.mockito.ArgumentCaptor.forClass(AssemblyRequest.class);
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(1)).assemble(assembled.capture(), any());
        assertEquals(fallbackId, assembled.getValue().modelConfig().id());
    }

    @Test
    void simulatedPrimaryTimeoutWithoutAFallbackFailsWithTheSimulatedError() throws InterruptedException {
        ModelConfig primary = modelConfig(null, null, 3, 5);
        CapturingCallbacks callbacks = new CapturingCallbacks();
        java.util.concurrent.TimeoutException simulated = new java.util.concurrent.TimeoutException("simulated");

        executor.chatSimulatingPrimaryFailure(baseRequestFor(primary), "ok?", simulated, callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.finalError == simulated);
        org.mockito.Mockito.verifyNoInteractions(agentAssembler);
    }

    @Test
    void aFallbackThatFailsImmediatelyWith401IsReportedRightAwayEvenOnScheduledRetries() throws InterruptedException {
        UUID fallbackId = UUID.randomUUID();
        // Three attempts: the 2nd and 3rd run on Reactor's scheduled retry, where a synchronous throw
        // used to be dropped (onErrorDropped) and the draft check waited out its 20 s deadline.
        ModelConfig fallback = modelConfig(fallbackId, null, 3, 5);
        ModelConfig primary = modelConfig(null, fallbackId, 3, 5);
        when(modelConfigRepository.findById(fallbackId)).thenReturn(Optional.of(entityFor(fallback)));
        scriptAssembler(Behavior.THROW_401_ON_CHAT, Behavior.THROW_401_ON_CHAT, Behavior.THROW_401_ON_CHAT);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        long started = System.nanoTime();
        executor.chatSimulatingPrimaryFailure(baseRequestFor(primary), "ok?",
                new java.util.concurrent.TimeoutException("simulated"), callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS), "final error must not be dropped");
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000);
        assertTrue(callbacks.finalError != null && callbacks.finalError.getMessage().contains("401"));
        assertTrue(callbacks.completed == null);
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(3)).assemble(any(), any());
    }

    // ---- empty completions (no text, no tool call) ----------------------------------------------

    @Test
    void emptyCompletionIsRetriedOnTheSameModel() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 2, 5);
        scriptAssembler(Behavior.EMPTY_COMPLETION, Behavior.SUCCEED);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.completed != null, "the retry's real answer must be delivered");
        assertTrue(callbacks.finalError == null);
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(2)).assemble(any(), any());
    }

    @Test
    void emptyCompletionFallsBackToTheNextModel() throws InterruptedException {
        UUID fallbackId = UUID.randomUUID();
        ModelConfig fallback = modelConfig(fallbackId, null, 1, 5);
        ModelConfig primary = modelConfig(UUID.randomUUID(), fallbackId, 1, 5);
        when(modelConfigRepository.findById(fallbackId)).thenReturn(Optional.of(entityFor(fallback)));
        scriptAssembler(Behavior.EMPTY_COMPLETION, Behavior.TEXT_ONLY_IN_FINAL);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.completed != null);
        assertEquals("Done.", callbacks.completed.aiMessage().text());
        org.mockito.ArgumentCaptor<AssemblyRequest> assembled = org.mockito.ArgumentCaptor.forClass(AssemblyRequest.class);
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(2)).assemble(assembled.capture(), any());
        assertEquals(fallbackId, assembled.getAllValues().get(1).modelConfig().id());
    }

    @Test
    void emptyCompletionsAcrossTheWholeChainEndAsAnErrorNotAnEmptyReply() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 2, 5);
        scriptAssembler(Behavior.EMPTY_COMPLETION, Behavior.EMPTY_COMPLETION);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.completed == null, "an empty completion must never reach the client");
        assertTrue(callbacks.finalError instanceof ModelFallbackRetryExecutor.EmptyCompletionException);
    }

    @Test
    void finalTextWithoutStreamedTokensIsNotTreatedAsEmpty() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 3, 5);
        scriptAssembler(Behavior.TEXT_ONLY_IN_FINAL);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "hi", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertEquals("Done.", callbacks.completed.aiMessage().text());
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(1)).assemble(any(), any());
    }

    @Test
    void toolCallOnlyCompletionIsNotEmpty() {
        var toolCall = dev.langchain4j.agent.tool.ToolExecutionRequest.builder().id("1").name("lookup").arguments("{}").build();
        assertFalse(ModelFallbackRetryExecutor.isEmptyCompletion(ChatResponse.builder()
                .aiMessage(dev.langchain4j.data.message.AiMessage.from(toolCall)).build()));
        assertTrue(ModelFallbackRetryExecutor.isEmptyCompletion(ChatResponse.builder()
                .aiMessage(dev.langchain4j.data.message.AiMessage.from("   ")).build()));
    }

    // ---- empty completion AFTER tool calls: re-send only the final model call -------------------

    @Test
    void aRetryStartsFromThePreAttemptChatMemory() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 2, 5);
        dev.langchain4j.memory.ChatMemory memory = dev.langchain4j.memory.chat.MessageWindowChatMemory.withMaxMessages(20);
        memory.add(dev.langchain4j.data.message.UserMessage.from("earlier question"));
        memory.add(dev.langchain4j.data.message.AiMessage.from("earlier answer"));
        List<dev.langchain4j.data.message.ChatMessage> before = List.copyOf(memory.messages());
        List<List<dev.langchain4j.data.message.ChatMessage>> seenAtAssembly = new java.util.concurrent.CopyOnWriteArrayList<>();
        Queue<Behavior> script = new ArrayDeque<>(List.of(Behavior.FAIL_BEFORE_STREAM, Behavior.SUCCEED));
        when(agentAssembler.assemble(any(), any())).thenAnswer(invocation -> {
            AssemblyRequest request = invocation.getArgument(0);
            seenAtAssembly.add(List.copyOf(request.chatMemory().messages()));
            Behavior next = script.poll();
            if (next == Behavior.FAIL_BEFORE_STREAM) {
                // What a failed attempt can leave behind: the user message and a dangling tool call.
                request.chatMemory().add(dev.langchain4j.data.message.UserMessage.from("refund please"));
                request.chatMemory().add(dev.langchain4j.data.message.AiMessage.from(LOOKUP_CALL));
            }
            Assistant assistant = mock(Assistant.class);
            when(assistant.chat(any())).thenReturn(new FakeTokenStream(next));
            return assistant;
        });

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(new AssemblyRequest(null, primary, "", null, null, null, null, memory, null, null, null, null, null, java.util.Map.of(), null, null),
                "refund please", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.completed != null);
        assertEquals(2, seenAtAssembly.size());
        assertEquals(before, seenAtAssembly.get(1), "the retry must not see the failed attempt's messages");
    }

    @Test
    void transferEndedResponseIsNotEmpty() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 3, 5);
        finalCallModel = new ScriptedModel(dev.langchain4j.data.message.AiMessage.from("must not be sent"));
        scriptAssembler(Behavior.TRANSFER_WITHOUT_TEXT);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "I want a refund", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.finalError == null, "a routing-tool hop end is not an empty completion");
        assertTrue(callbacks.completed != null);
        assertEquals("", callbacks.completed.aiMessage().text());
        assertTrue(finalCallModel.received.isEmpty(), "the final call must not be re-sent after a transfer");
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(1)).assemble(any(), any());
    }

    @Test
    void emptyAfterToolsResendsOnlyTheFinalCallAndNeverRerunsTheTool() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 3, 5);
        finalCallModel = new ScriptedModel(dev.langchain4j.data.message.AiMessage.from(""),
                dev.langchain4j.data.message.AiMessage.from("Yes, it shipped."));
        scriptAssembler(Behavior.TOOL_THEN_EMPTY);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "Has my order shipped?", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertEquals("Yes, it shipped.", callbacks.completed.aiMessage().text());
        assertEquals(1, toolRuns.get(), "the tool must run exactly once");
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(1)).assemble(any(), any());
        // Two re-sent final calls (empty, then the answer), each exactly the recorded request.
        assertEquals(2, finalCallModel.received.size());
        assertTrue(finalCallModel.received.stream().allMatch(r -> r == FINAL_REQUEST));
        assertEquals(1, callbacks.tokensReceived.get(), "the accepted answer is sent as one chunk");
        // Token usage of the turn includes the re-sent call.
        assertEquals(220, callbacks.completed.tokenUsage().inputTokenCount());
    }

    @Test
    void emptyAfterToolsFallsBackToTheNextModelForTheFinalCallOnly() throws InterruptedException {
        UUID fallbackId = UUID.randomUUID();
        ModelConfig fallback = modelConfig(fallbackId, null, 1, 5);
        ModelConfig primary = modelConfig(UUID.randomUUID(), fallbackId, 1, 5);
        when(modelConfigRepository.findById(fallbackId)).thenReturn(Optional.of(entityFor(fallback)));
        finalCallModel = new ScriptedModel();
        ScriptedModel fallbackModel = new ScriptedModel(dev.langchain4j.data.message.AiMessage.from("Shipped yesterday."));
        com.platform.langchain4j.assembly.ChatModelFactory factory =
                mock(com.platform.langchain4j.assembly.ChatModelFactory.class);
        when(factory.createStreamingChatModel(any(), any(), any())).thenReturn(fallbackModel);
        chatModelFactory.set(factory);
        scriptAssembler(Behavior.TOOL_THEN_EMPTY);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "Has my order shipped?", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertEquals("Shipped yesterday.", callbacks.completed.aiMessage().text());
        assertEquals(1, toolRuns.get());
        org.mockito.Mockito.verify(agentAssembler, org.mockito.Mockito.times(1)).assemble(any(), any());
        assertEquals(0, finalCallModel.received.size(), "primary had no retries left (maxRetries=1)");
        // The fallback got the same conversation and tools, not the primary's model parameters.
        assertEquals(FINAL_REQUEST.messages(), fallbackModel.received.get(0).messages());
        assertEquals(FINAL_REQUEST.toolSpecifications(), fallbackModel.received.get(0).toolSpecifications());
        org.mockito.Mockito.verify(factory).createStreamingChatModel(
                org.mockito.ArgumentMatchers.argThat(c -> fallbackId.equals(c.id())), any(), any());
    }

    @Test
    void emptyAfterToolsEverywhereEndsAsAnError() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 2, 5);
        finalCallModel = new ScriptedModel(dev.langchain4j.data.message.AiMessage.from(" "));
        scriptAssembler(Behavior.TOOL_THEN_EMPTY);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "Has my order shipped?", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertTrue(callbacks.completed == null, "an empty reply must not reach the client");
        assertTrue(callbacks.finalError instanceof ModelFallbackRetryExecutor.EmptyCompletionException);
        assertEquals(1, toolRuns.get());
        assertEquals(1, finalCallModel.received.size(), "maxRetries=2: the empty original + one re-send");
    }

    @Test
    void aReSentFinalCallThatAsksForAToolIsNotExecuted() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 3, 5);
        finalCallModel = new ScriptedModel(dev.langchain4j.data.message.AiMessage.from(LOOKUP_CALL),
                dev.langchain4j.data.message.AiMessage.from("It shipped."));
        scriptAssembler(Behavior.TOOL_THEN_EMPTY);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "Has my order shipped?", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertEquals("It shipped.", callbacks.completed.aiMessage().text());
        assertEquals(1, toolRuns.get(), "a tool call in a re-sent final call is a failed attempt, never run");
    }

    @Test
    void aReSentAnswerIsRedactedLikeTheGuardrailDoes() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 2, 5);
        finalCallModel = new ScriptedModel(dev.langchain4j.data.message.AiMessage.from(
                "Use Bearer abcdefghijklmnopqrstuvwxyz0123456789 to call it."));
        scriptAssembler(Behavior.TOOL_THEN_EMPTY);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "Has my order shipped?", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertFalse(callbacks.completed.aiMessage().text().contains("abcdefghijklmnopqrstuvwxyz0123456789"));
    }

    @Test
    void aReSentAnswerGoesThroughTheAgentsReplyChecksAndCountsTheirTokens() throws InterruptedException {
        ModelConfig primary = modelConfig(UUID.randomUUID(), null, 2, 5);
        // 1: the re-sent final call's answer breaks a rule; 2: the corrective re-prompt's answer.
        finalCallModel = new ScriptedModel(dev.langchain4j.data.message.AiMessage.from("As an AI model: it shipped."),
                dev.langchain4j.data.message.AiMessage.from("It shipped."));
        com.platform.langchain4j.runtime.ReplyGuardrailOptions options = new com.platform.langchain4j.runtime.ReplyGuardrailOptions(
                null, null, false, List.of("as an ai"), null, null, null, null);
        List<com.platform.langchain4j.guardrail.ReplyCheckOutputGuardrail.Outcome> outcomes =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        onRecorder = recorder -> recorder.replyChecks(new com.platform.langchain4j.guardrail.ReplyCheckOutputGuardrail(
                new com.platform.langchain4j.guardrail.ReplyCheckOutputGuardrail.Settings(options, null, () -> null,
                        List.of(), Optional::empty, recorder, null, outcomes::add)));
        scriptAssembler(Behavior.TOOL_THEN_EMPTY);

        CapturingCallbacks callbacks = new CapturingCallbacks();
        executor.chat(baseRequestFor(primary), "Has my order shipped?", callbacks);

        assertTrue(callbacks.done.await(5, TimeUnit.SECONDS));
        assertEquals("It shipped.", callbacks.completed.aiMessage().text());
        assertEquals("corrected", outcomes.get(0).outcome());
        assertEquals(1, toolRuns.get(), "the tool still runs once");
        assertEquals(2, finalCallModel.received.size(), "re-sent final call + one corrective re-prompt");
        // original 100 + re-sent 120 + corrective 120
        assertEquals(340, callbacks.completed.tokenUsage().inputTokenCount());
    }
}
