package com.platform.application.chat;

import com.platform.application.apikey.ApiKeyService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.domain.ModelConfig;
import com.platform.langchain4j.assembly.AgentAssembler;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.assembly.Assistant;
import com.platform.langchain4j.assembly.ChatCallbacks;
import com.platform.langchain4j.assembly.ChatModelFactory;
import com.platform.langchain4j.assembly.FinalCallRecorder;
import com.platform.langchain4j.routing.TurnRouting;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.TokenUsage;
import com.platform.langchain4j.assembly.ModelFallbackChainResolver;
import com.platform.langchain4j.assembly.RetryBackoffCalculator;
import com.platform.persistence.jpa.mapper.ModelConfigMapper;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import dev.langchain4j.service.tool.ToolExecution;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Real engine behind the fallback-model-chains feature: retries the primary LLM call for a turn up
 * to {@link ModelConfig#maxRetries()} times with real exponential backoff between attempts, and —
 * once that model's retries are exhausted — resolves {@link ModelConfig#fallbackModelConfigId()}
 * and recurses down the chain (which may have its own fallback, forming "the fallback of the
 * fallback model") until one attempt succeeds, the chain ends (no more fallback configured), or a
 * cycle is detected.
 *
 * <p><b>Why this lives here, not in {@code platform-langchain4j}</b> (despite the root task's
 * design decision #3 suggesting {@code assembly/}): building a fresh {@link Assistant} for each
 * model in the chain needs a decrypted API key ({@link ApiKeyService}) and a way to look up a
 * fallback {@code ModelConfig} by id ({@link ModelConfigRepository}) — both persistence-layer
 * concerns {@code platform-langchain4j} is deliberately forbidden from depending on (see that
 * module's {@code CLAUDE.md}: "Depends only on {@code platform-domain}"). The genuinely reusable,
 * framework-free pieces — chain-walking with cycle detection, and backoff-delay math — are pulled
 * out into {@code platform-langchain4j.assembly.ModelFallbackChainResolver}/
 * {@code RetryBackoffCalculator} instead, unit-tested there with zero Spring/DB wiring; this class
 * is the thin (well — not that thin) orchestration layer around them that actually touches
 * Postgres, decrypts keys, and drives real {@code TokenStream} attempts.
 *
 * <p><b>Deliberate scope boundary — mid-stream failures are never retried.</b> Once a single token
 * (or a tool-execution result) has already been streamed to the client for this turn, that content
 * cannot be un-sent. Retrying/falling back at that point would mean silently splicing together
 * partial output from two different models mid-response, which is worse than just failing the turn
 * — so this engine only retries/falls back for a failure that happens <em>before</em> the first
 * token (the connection/first-token phase). A failure after any {@code onPartialResponse} or
 * {@code onToolExecuted} callback has already fired ends the turn as an error immediately, exactly
 * as it did before this feature existed — see {@code attemptModel}'s {@code onError} handler below,
 * gated on {@code firstTokenReceived}. This is a real, deliberate v1 scope boundary, not an
 * oversight: a more sophisticated design (e.g. discarding partial output and restarting the whole
 * turn against the fallback) was considered and rejected as surprising client-visible behavior (the
 * user would see already-rendered text silently vanish/rewind) for a first pass of this feature.
 *
 * <p><b>Empty completions</b> count as failures: a completion with no text and no tool call, before
 * any token or tool execution reached the client, goes through the same retry / fall-back path as a
 * pre-stream error ({@link EmptyCompletionException}), so an empty reply never reaches the end user
 * while another attempt or model is left to try. After tool calls the turn can't be replayed (the
 * tools' side effects would happen twice), so only the final model request is re-sent: see
 * {@link #retryFinalCall}.
 *
 * <p><b>Runtime cycle guard</b>: {@link ModelFallbackChainResolver#resolveChain} is re-walked (with
 * a fresh visited-set) on every single turn, even though {@code ModelConfigQueryService} already
 * rejects a cyclic chain at save time — defense in depth per the root task's design decision #2,
 * in case a chain was ever written before that check existed or some other write path bypassed it.
 * A detected cycle fails the turn immediately via {@link ChatCallbacks#onFinalError} rather than
 * attempting anything.
 */
@Component
public class ModelFallbackRetryExecutor {

    private static final Logger log = LoggerFactory.getLogger(ModelFallbackRetryExecutor.class);

    private final AgentAssembler agentAssembler;
    private final ModelConfigRepository modelConfigRepository;
    private final ModelConfigMapper modelConfigMapper;
    private final ApiKeyService apiKeyService;
    private final ModelCredentialResolver modelCredentialResolver;
    /** Builds fallback models for a re-sent final call (optional; absent = same-model retries only). */
    private final ObjectProvider<ChatModelFactory> chatModelFactory;

    public ModelFallbackRetryExecutor(
            AgentAssembler agentAssembler, ModelConfigRepository modelConfigRepository,
            ModelConfigMapper modelConfigMapper, ApiKeyService apiKeyService,
            ModelCredentialResolver modelCredentialResolver,
            ObjectProvider<ChatModelFactory> chatModelFactory) {
        this.chatModelFactory = chatModelFactory;
        this.agentAssembler = agentAssembler;
        this.modelConfigRepository = modelConfigRepository;
        this.modelConfigMapper = modelConfigMapper;
        this.apiKeyService = apiKeyService;
        this.modelCredentialResolver = modelCredentialResolver;
    }

    /**
     * Draft-test hook for language-model connections (contract v2 §1, check {@code FALLBACK}):
     * behaves exactly like {@link #chat}, except the primary model is treated as if it had already
     * exhausted its retries with {@code simulatedFailure} (a simulated timeout). The real chain
     * resolution, fallback lookup, per-environment key resolution and assembly then run for the
     * fallback model and everything after it. Nothing is sent to the primary provider.
     */
    public void chatSimulatingPrimaryFailure(AssemblyRequest baseRequest, String userMessage, Throwable simulatedFailure,
                                             ChatCallbacks callbacks) {
        List<ModelConfig> chain;
        try {
            chain = ModelFallbackChainResolver.resolveChain(baseRequest.modelConfig(), this::lookupModelConfig);
        } catch (IllegalStateException cycleDetected) {
            callbacks.onFinalError(cycleDetected);
            return;
        }
        log.info("MODEL_FALLBACK simulated primary failure for model {}: {}; chain {}",
                baseRequest.modelConfig().id(), simulatedFailure.toString(), chain.stream().map(ModelConfig::id).toList());
        attemptChain(chain, 1, baseRequest, new TurnInput(userMessage, List.of()).withSnapshotOf(baseRequest), callbacks,
                simulatedFailure);
    }

    /**
     * Key for one attempt. Saved configs resolve per environment (the agent's own) through
     * {@link ModelCredentialResolver}; a draft config that was never saved (the connection draft test
     * passes one in as the primary) has no row, so it keeps the key already resolved on the request.
     */
    private String keyFor(ModelConfig modelConfig, AssemblyRequest baseRequest) {
        if (modelConfig.id() == null || modelConfigRepository.findById(modelConfig.id()).isEmpty()) {
            return modelConfig == baseRequest.modelConfig() ? baseRequest.decryptedApiKey()
                    : (modelConfig.apiKeyId() != null ? apiKeyService.decrypt(modelConfig.apiKeyId()) : "");
        }
        UUID environmentId = baseRequest.agent() != null ? baseRequest.agent().environmentId() : null;
        return modelCredentialResolver.resolveApiKey(modelConfig, environmentId);
    }

    /**
     * Runs {@code userMessage} through {@code baseRequest.modelConfig()}'s fallback chain,
     * forwarding events to {@code callbacks} exactly once an attempt's outcome is real (either it's
     * the attempt actually driving the visible turn, or the whole chain has been exhausted).
     * {@code baseRequest} may carry any {@code modelConfig}/{@code decryptedApiKey} — both are
     * overwritten per attempt via {@link AssemblyRequest#withModel}.
     */
    public void chat(AssemblyRequest baseRequest, String userMessage, ChatCallbacks callbacks) {
        ModelConfig primary = baseRequest.modelConfig();
        List<ModelConfig> chain;
        try {
            chain = ModelFallbackChainResolver.resolveChain(primary, this::lookupModelConfig);
        } catch (IllegalStateException cycleDetected) {
            log.error("MODEL_FALLBACK cycle detected resolving chain for model config {} at {}: {}",
                    primary.id(), Instant.now(), cycleDetected.getMessage());
            callbacks.onFinalError(cycleDetected);
            return;
        }
        log.info("MODEL_FALLBACK resolved chain of {} model(s) starting at {} ({}): {}",
                chain.size(), primary.id(), primary.provider(), chain.stream().map(ModelConfig::id).toList());
        attemptChain(chain, 0, baseRequest, new TurnInput(userMessage, List.of()).withSnapshotOf(baseRequest), callbacks, null);
    }

    /**
     * {@link #chat(AssemblyRequest, String, ChatCallbacks)} with extra user-message contents (e.g.
     * {@code ImageContent} for a V4 {@code file} action on a vision model) appended to this turn's
     * user message. Empty {@code contents} is exactly the plain-text path.
     */
    public void chat(AssemblyRequest baseRequest, String userMessage, List<Content> contents,
                     ChatCallbacks callbacks) {
        if (contents == null || contents.isEmpty()) {
            chat(baseRequest, userMessage, callbacks);
            return;
        }
        ModelConfig primary = baseRequest.modelConfig();
        List<ModelConfig> chain;
        try {
            chain = ModelFallbackChainResolver.resolveChain(primary, this::lookupModelConfig);
        } catch (IllegalStateException cycleDetected) {
            callbacks.onFinalError(cycleDetected);
            return;
        }
        attemptChain(chain, 0, baseRequest, new TurnInput(userMessage, List.copyOf(contents)).withSnapshotOf(baseRequest),
                callbacks, null);
    }

    /**
     * One turn's user input: text plus optional extra contents (images), and the chat memory as it was
     * before the first attempt. A failed attempt can leave messages in the shared memory (e.g. an
     * assistant tool-call message whose turn then failed before the tool ran); every later attempt
     * starts from this snapshot, so a retry or fallback never replays the failed attempt's partial turn
     * (Ollama rejected such a dangling tool-call message with "invalid message content type: nil").
     */
    record TurnInput(String text, List<Content> contents,
                     List<ChatMessage> memorySnapshot) {
        TurnInput(String text, List<Content> contents) {
            this(text, contents, null);
        }

        TurnInput withSnapshotOf(AssemblyRequest request) {
            ChatMemory memory = request == null ? null : request.chatMemory();
            return memory == null ? this : new TurnInput(text, contents, List.copyOf(memory.messages()));
        }
    }

    /** Puts the turn's chat memory back to its pre-first-attempt state (see {@link TurnInput}). */
    private static void restoreMemory(AssemblyRequest baseRequest, TurnInput userMessage) {
        ChatMemory memory = baseRequest.chatMemory();
        if (memory == null || userMessage.memorySnapshot() == null
                || memory.messages().equals(userMessage.memorySnapshot())) {
            return;
        }
        memory.clear();
        userMessage.memorySnapshot().forEach(memory::add);
    }

    /** Moves to model {@code chainIndex} in {@code chain} and starts its first attempt, or reports final failure if the chain is exhausted. */
    private void attemptChain(List<ModelConfig> chain, int chainIndex, AssemblyRequest baseRequest, TurnInput userMessage,
                               ChatCallbacks callbacks, Throwable lastError) {
        if (chainIndex >= chain.size()) {
            Throwable finalError = lastError != null
                    ? lastError
                    : new IllegalStateException("Fallback model chain exhausted with no models to try");
            log.error("MODEL_FALLBACK entire chain of {} model(s) exhausted at {}, failing turn: {}",
                    chain.size(), Instant.now(), finalError.toString());
            callbacks.onFinalError(finalError);
            return;
        }
        attemptModel(chain, chainIndex, 1, baseRequest, userMessage, callbacks);
    }

    /** Makes attempt {@code attemptNumber} (1-based) against {@code chain.get(chainIndex)}. */
    private void attemptModel(List<ModelConfig> chain, int chainIndex, int attemptNumber, AssemblyRequest baseRequest,
                               TurnInput userMessage, ChatCallbacks callbacks) {
        ModelConfig modelConfig = chain.get(chainIndex);
        int maxRetries = Math.max(1, modelConfig.maxRetries());
        log.info("MODEL_FALLBACK attempt {}/{} against model={} provider={} modelName={} at {}",
                attemptNumber, maxRetries, modelConfig.id(), modelConfig.provider(), modelConfig.modelName(), Instant.now());

        Assistant assistant;
        FinalCallRecorder recorder = new FinalCallRecorder();
        try {
            restoreMemory(baseRequest, userMessage);
            String decryptedApiKey = keyFor(modelConfig, baseRequest);
            AssemblyRequest attemptRequest = baseRequest.withModel(modelConfig, decryptedApiKey);
            assistant = agentAssembler.assemble(attemptRequest, recorder);
        } catch (Exception assemblyFailure) {
            // Assembling the AiServices instance itself failed (e.g. can't decrypt this model's own
            // key) — treat exactly like a pre-stream TokenStream failure: still retryable/failoverable.
            onAttemptFailure(chain, chainIndex, attemptNumber, baseRequest, userMessage, callbacks, assemblyFailure);
            return;
        }

        AtomicBoolean firstTokenReceived = new AtomicBoolean(false);
        // Exactly one failure path per attempt: the TokenStream's onError, or a synchronous throw from
        // chat()/start() (e.g. a RAG query transformer calling the model before streaming starts).
        AtomicBoolean failureHandled = new AtomicBoolean(false);
        try {
            startAttempt(assistant, userMessage, callbacks, firstTokenReceived, emptyAfterTools -> {
                if (recorder.lastRequest() == null) {
                    // Nothing recorded (an assembler that can't record): keep the reply as it is.
                    callbacks.onCompleteResponse(emptyAfterTools);
                    return;
                }
                log.warn("MODEL_FALLBACK empty completion after tool calls on model={}; re-sending only the final "
                        + "model request", modelConfig.id());
                retryFinalCall(chain, chainIndex, 1, baseRequest, recorder, chainIndex, emptyAfterTools, callbacks, null);
            }, error -> {
                if (!failureHandled.compareAndSet(false, true)) {
                    return;
                }
                if (firstTokenReceived.get()) {
                    log.warn("MODEL_FALLBACK mid-stream failure on model={} attempt={} at {} — NOT retried "
                                    + "(partial output already streamed to the client, see class javadoc's scope "
                                    + "boundary): {}",
                            modelConfig.id(), attemptNumber, Instant.now(), error.toString());
                    callbacks.onFinalError(error);
                    return;
                }
                onAttemptFailure(chain, chainIndex, attemptNumber, baseRequest, userMessage, callbacks, error);
            });
        } catch (Exception syncFailure) {
            // Before this guard, a synchronous throw on a scheduled retry escaped into Reactor's
            // subscribe() (no error consumer -> onErrorDropped), so the callbacks never fired and the
            // FALLBACK draft check waited out its whole deadline instead of reporting the real error.
            if (failureHandled.compareAndSet(false, true)) {
                onAttemptFailure(chain, chainIndex, attemptNumber, baseRequest, userMessage, callbacks, syncFailure);
            }
        }
    }

    private static void startAttempt(Assistant assistant, TurnInput userMessage, ChatCallbacks callbacks,
                                     AtomicBoolean firstTokenReceived,
                                     Consumer<ChatResponse> onEmptyAfterTools,
                                     Consumer<Throwable> onError) {
        AtomicBoolean toolExecuted = new AtomicBoolean(false);
        // A transfer_to_* / return_to_caller call ends the hop right after the call (immediate return):
        // the reply may carry no text by design, and the next agent's hop answers. Never "empty".
        AtomicBoolean routed = new AtomicBoolean(false);
        (userMessage.contents().isEmpty()
                ? assistant.chat(userMessage.text())
                : Assistant.Multimodal.chat(assistant, userMessage.text(), userMessage.contents()))
                .onPartialResponse(token -> {
                    firstTokenReceived.set(true);
                    callbacks.onPartialResponse(token);
                })
                .onRetrieved(callbacks::onRetrieved)
                .beforeToolExecution(callbacks::beforeToolExecution)
                .onToolExecuted(toolExecution -> {
                    // A tool call happening means the model connection succeeded and the turn is
                    // genuinely underway — commit this attempt the same as a first streamed token.
                    firstTokenReceived.set(true);
                    toolExecuted.set(true);
                    if (isRoutingToolExecution(toolExecution)) {
                        routed.set(true);
                    }
                    callbacks.onToolExecuted(toolExecution);
                })
                .onCompleteResponse(response -> {
                    // An empty completion (no text, no tool call) before anything reached the client
                    // is a failed attempt: retry this model or fall back, never send "" to the user.
                    if (!firstTokenReceived.get() && isEmptyCompletion(response)) {
                        onError.accept(new EmptyCompletionException());
                        return;
                    }
                    // Empty after tool calls: the tools already ran, so only the final model call is
                    // re-sent (see retryFinalCall); the turn is never replayed.
                    if (toolExecuted.get() && !routed.get() && isEmptyCompletion(response)) {
                        onEmptyAfterTools.accept(response);
                        return;
                    }
                    callbacks.onCompleteResponse(response);
                })
                .onError(onError)
                .start();
    }

    private static boolean isRoutingToolExecution(ToolExecution toolExecution) {
        return toolExecution != null && toolExecution.request() != null
                && TurnRouting.isRoutingTool(toolExecution.request().name());
    }

    /** True when the model finished without any text and without a tool call. */
    static boolean isEmptyCompletion(ChatResponse response) {
        if (response == null || response.aiMessage() == null) {
            return true;
        }
        AiMessage message = response.aiMessage();
        boolean hasText = message.text() != null && !message.text().isBlank();
        return !hasText && !message.hasToolExecutionRequests();
    }

    /**
     * An empty completion after the turn's tools ran. The tools' results are already in the recorded
     * final request (system prompt, history, user message, tool calls, tool results), so only that
     * request is sent again, never the turn: no tool runs twice.
     *
     * <p>Order: the same model, up to its {@code maxRetries} attempts in total (the empty one counts
     * as attempt 1, backoff between attempts), then each fallback model in the chain with the
     * portable part of the request (messages + tools), up to its own {@code maxRetries}, then the
     * turn fails with the last error. A re-sent call only counts when it returns text: another empty
     * reply or a new tool call (which would need the agent's tools to run) is a failed attempt. The
     * accepted text goes through the same secret redaction as the assistant's guardrail and is sent
     * to the client as one chunk; the response's token usage adds the retry's to the turn's.
     */
    private void retryFinalCall(List<ModelConfig> chain, int chainIndex, int attemptsUsed, AssemblyRequest baseRequest,
                                FinalCallRecorder recorder, int originIndex, ChatResponse original, ChatCallbacks callbacks,
                                Throwable lastError) {
        if (chainIndex >= chain.size()) {
            Throwable finalError = lastError != null ? lastError : new EmptyCompletionException();
            log.error("MODEL_FALLBACK final-call retries exhausted across the chain: {}", finalError.toString());
            callbacks.onFinalError(finalError);
            return;
        }
        ModelConfig modelConfig = chain.get(chainIndex);
        int maxRetries = Math.max(1, modelConfig.maxRetries());
        if (attemptsUsed >= maxRetries) {
            retryFinalCall(chain, chainIndex + 1, 0, baseRequest, recorder, originIndex, original, callbacks, lastError);
            return;
        }
        boolean sameModel = attemptsUsed > 0 || chainIndex == originIndex;
        StreamingChatModel model;
        ChatRequest request;
        ChatModelFactory modelFactory = chatModelFactory.getIfAvailable();
        try {
            if (chainIndex == originIndex) {
                model = recorder.model();
                request = recorder.lastRequest();
            } else if (modelFactory == null) {
                retryFinalCall(chain, chainIndex + 1, 0, baseRequest, recorder, originIndex, original, callbacks, lastError);
                return;
            } else {
                model = modelFactory.createStreamingChatModel(modelConfig, keyFor(modelConfig, baseRequest),
                        baseRequest.conversationId());
                request = recorder.portableLastRequest();
            }
        } catch (Exception buildFailure) {
            retryFinalCall(chain, chainIndex, attemptsUsed + 1, baseRequest, recorder, originIndex, original, callbacks, buildFailure);
            return;
        }
        int attemptNumber = attemptsUsed + 1;
        Runnable send = () -> sendFinalCall(model, request, chain, chainIndex, attemptNumber, baseRequest, recorder,
                originIndex, original, callbacks);
        if (sameModel && attemptsUsed > 0) {
            Duration delay = RetryBackoffCalculator.delayForAttempt(
                    attemptNumber, modelConfig.retryInitialDelayMs(), modelConfig.retryBackoffMultiplier());
            Mono.delay(delay).publishOn(Schedulers.boundedElastic())
                    .subscribe(tick -> send.run(), callbacks::onFinalError);
        } else {
            send.run();
        }
    }

    private void sendFinalCall(StreamingChatModel model, ChatRequest request, List<ModelConfig> chain, int chainIndex,
                               int attemptNumber, AssemblyRequest baseRequest, FinalCallRecorder recorder,
                               int originIndex, ChatResponse original, ChatCallbacks callbacks) {
        log.info("MODEL_FALLBACK final-call attempt {} against model={}", attemptNumber, chain.get(chainIndex).id());
        AtomicBoolean done = new AtomicBoolean(false);
        try {
            model.chat(request, new StreamingChatResponseHandler() {
                @Override
                public void onPartialResponse(String partialResponse) {
                    // Buffered: only an accepted, redacted final text reaches the client.
                }

                @Override
                public void onCompleteResponse(ChatResponse response) {
                    if (!done.compareAndSet(false, true)) {
                        return;
                    }
                    AiMessage message = response == null ? null : response.aiMessage();
                    boolean usable = message != null && message.text() != null && !message.text().isBlank()
                            && !message.hasToolExecutionRequests();
                    if (!usable) {
                        retryFinalCall(chain, chainIndex, attemptNumber, baseRequest, recorder, originIndex, original, callbacks,
                                new EmptyCompletionException());
                        return;
                    }
                    // Redacted, and through the agent's reply checks when it has any (docs/reply-guardrails.md).
                    String text = recorder.finishReply(message.text());
                    TokenUsage usage = TokenUsage.sum(original.tokenUsage(), response.tokenUsage());
                    TokenUsage checks = recorder.drainReplyCheckUsage();
                    if (checks != null) {
                        usage = usage == null ? checks : TokenUsage.sum(usage, checks);
                    }
                    callbacks.onPartialResponse(text);
                    callbacks.onCompleteResponse(ChatResponse.builder()
                            .aiMessage(AiMessage.from(text))
                            .tokenUsage(usage)
                            .finishReason(response.finishReason())
                            .modelName(response.modelName())
                            .id(response.id())
                            .build());
                }

                @Override
                public void onError(Throwable error) {
                    if (done.compareAndSet(false, true)) {
                        retryFinalCall(chain, chainIndex, attemptNumber, baseRequest, recorder, originIndex, original, callbacks, error);
                    }
                }
            });
        } catch (Exception syncFailure) {
            if (done.compareAndSet(false, true)) {
                retryFinalCall(chain, chainIndex, attemptNumber, baseRequest, recorder, originIndex, original, callbacks, syncFailure);
            }
        }
    }

    /** The provider returned a completion with no text and no tool call; treated like a pre-stream failure. */
    static final class EmptyCompletionException extends RuntimeException {
        EmptyCompletionException() {
            super("The model returned an empty completion (no text and no tool call)");
        }
    }

    /** A pre-stream (no token/tool-execution yet) failure — decide retry-same-model vs. fall back vs. give up. */
    private void onAttemptFailure(List<ModelConfig> chain, int chainIndex, int attemptNumber, AssemblyRequest baseRequest,
                                   TurnInput userMessage, ChatCallbacks callbacks, Throwable error) {
        ModelConfig modelConfig = chain.get(chainIndex);
        int maxRetries = Math.max(1, modelConfig.maxRetries());
        log.warn("MODEL_FALLBACK pre-stream failure on model={} attempt={}/{} at {}: {}",
                modelConfig.id(), attemptNumber, maxRetries, Instant.now(), error.toString());
        log.debug("MODEL_FALLBACK pre-stream failure detail", error);

        if (attemptNumber < maxRetries) {
            int nextAttemptNumber = attemptNumber + 1;
            Duration delay = RetryBackoffCalculator.delayForAttempt(
                    nextAttemptNumber, modelConfig.retryInitialDelayMs(), modelConfig.retryBackoffMultiplier());
            log.info("MODEL_FALLBACK scheduling retry {}/{} against model={} after {}ms backoff (scheduled at {})",
                    nextAttemptNumber, maxRetries, modelConfig.id(), delay.toMillis(), Instant.now());
            Mono.delay(delay)
                    .publishOn(Schedulers.boundedElastic())
                    .subscribe(tick -> attemptModel(chain, chainIndex, nextAttemptNumber, baseRequest, userMessage, callbacks),
                            // Safety net: never let a retry's failure be dropped by Reactor.
                            dropped -> {
                                log.error("MODEL_FALLBACK retry {}/{} on model={} failed outside the attempt: {}",
                                        nextAttemptNumber, maxRetries, modelConfig.id(), dropped.toString());
                                callbacks.onFinalError(dropped);
                            });
            return;
        }

        log.warn("MODEL_FALLBACK exhausted {} attempt(s) for model={} at {}, moving to next model in chain (index {} of {})",
                maxRetries, modelConfig.id(), Instant.now(), chainIndex + 1, chain.size());
        attemptChain(chain, chainIndex + 1, baseRequest, userMessage, callbacks, error);
    }

    /**
     * One attempt, no model chain: for {@code runtime.directTool} agents, whose scripted model
     * ({@code DirectToolChatModel}) has no {@link ModelConfig} to retry or fall back from. Assembly and
     * start failures go straight to {@link ChatCallbacks#onFinalError}.
     */
    public void chatSingle(AssemblyRequest request, String userMessage, List<Content> contents,
                           ChatCallbacks callbacks) {
        AtomicBoolean failed = new AtomicBoolean(false);
        try {
            Assistant assistant = agentAssembler.assemble(request);
            // No recorder and no model to re-send to: an empty-after-tools reply is delivered as it is.
            startAttempt(assistant, new TurnInput(userMessage, contents == null ? List.of() : List.copyOf(contents)),
                    callbacks, new AtomicBoolean(false), callbacks::onCompleteResponse, error -> {
                        if (failed.compareAndSet(false, true)) {
                            callbacks.onFinalError(error);
                        }
                    });
        } catch (Exception e) {
            if (failed.compareAndSet(false, true)) {
                callbacks.onFinalError(e);
            }
        }
    }

    private Optional<ModelConfig> lookupModelConfig(UUID id) {
        return modelConfigRepository.findById(id).map(modelConfigMapper::toDomain);
    }
}
