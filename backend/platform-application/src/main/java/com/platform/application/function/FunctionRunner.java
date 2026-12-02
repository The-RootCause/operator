package com.platform.application.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.clock.SystemVariablesService;
import com.platform.application.function.engine.FunctionEngine;
import com.platform.application.function.engine.FunctionRunInput;
import com.platform.application.function.engine.FunctionRunOutcome;
import com.platform.application.function.engine.StepTrace;
import com.platform.application.runtime.RuntimeApiException;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.FunctionRunEntity;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Executes function runs on a bounded worker pool ({@code platform.functions.workers} threads,
 * {@code queue-capacity} queued; a full queue rejects with {@link RejectedExecutionException}).
 *
 * <p>A persisted run's row is inserted {@code RUNNING} by the caller; this class loads the transcript
 * and state at run start, executes the engine inside a {@code function.<slug>} CHAIN span, then
 * finishes the row with a conditional update ({@code WHERE status = 'RUNNING'}) and publishes
 * {@code function.run.completed}. A watchdog fails (and interrupts) a run still going after the run
 * timeout + 5 s grace — the engine itself also checks the deadline before each step. At startup,
 * rows still RUNNING (a previous process died mid-run) are marked FAILED "interrupted".
 */
@Service
public class FunctionRunner implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(FunctionRunner.class);
    private static final Duration WATCHDOG_GRACE = Duration.ofSeconds(5);

    /** What one persisted run executes. */
    public record PersistedRun(UUID runId, UUID functionId, String slug, JsonNode definition, String sourceCommitSha,
                               UUID environmentId, UUID conversationId, JsonNode rawParams, String trigger,
                               String triggerReason, String triggeredBy) {
    }

    private final FunctionEngine engine;
    private final FunctionPortAdapters adapters;
    private final FunctionTracing tracing;
    private final FunctionRunRepository runRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository messageRepository;
    private final ConversationStateService conversationStateService;
    private final EnvironmentRepository environmentRepository;
    private final WebhookDeliveryService webhookDeliveryService;
    private final ObjectMapper objectMapper;
    private final FunctionsConfig.FunctionSettings settings;
    /** Optional: the {@code system.*} context of a run (absent = {@code {}}). */
    private final ObjectProvider<SystemVariablesService> systemVariablesService;
    private final ThreadPoolExecutor executor;
    private final ScheduledExecutorService watchdog;

    public FunctionRunner(FunctionEngine engine, FunctionPortAdapters adapters, FunctionTracing tracing,
                          FunctionRunRepository runRepository, ConversationRepository conversationRepository,
                          ConversationMessageRepository messageRepository,
                          ConversationStateService conversationStateService, EnvironmentRepository environmentRepository,
                          WebhookDeliveryService webhookDeliveryService, ObjectMapper objectMapper,
                          FunctionsConfig.FunctionSettings settings,
                          ObjectProvider<SystemVariablesService> systemVariablesService) {
        this.systemVariablesService = systemVariablesService;
        this.engine = engine;
        this.adapters = adapters;
        this.tracing = tracing;
        this.runRepository = runRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.conversationStateService = conversationStateService;
        this.environmentRepository = environmentRepository;
        this.webhookDeliveryService = webhookDeliveryService;
        this.objectMapper = objectMapper;
        this.settings = settings;
        AtomicInteger n = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(settings.workers(), settings.workers(), 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(settings.queueCapacity()), r -> {
                    Thread t = new Thread(r, "function-run-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "function-watchdog");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
        watchdog.shutdownNow();
    }

    /** Runs still RUNNING at startup belong to a process that died mid-run. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedRuns() {
        try {
            int failed = runRepository.failAllRunning("interrupted", Instant.now());
            if (failed > 0) {
                log.info("Marked {} function run(s) left RUNNING by a previous process as FAILED (interrupted)", failed);
            }
        } catch (RuntimeException e) {
            log.warn("Could not fail interrupted function runs", e);
        }
    }

    // ------------------------------------------------------------------------------- submission

    /** Submits any background task to the bounded pool. @throws RejectedExecutionException when full */
    public Future<?> submitTask(Runnable task) {
        return executor.submit(task);
    }

    /**
     * Submits a persisted (already RUNNING) run. @throws RejectedExecutionException when the pool is
     * full — the caller decides how to report it (the row is then failed here first).
     */
    public Future<?> submit(PersistedRun run) {
        Future<?> future;
        try {
            future = executor.submit(() -> execute(run));
        } catch (RejectedExecutionException e) {
            finish(run, "FAILED", null, objectMapper.createArrayNode(), run.rawParams(), "the function worker pool is full");
            throw e;
        }
        long timeoutMs = settings.limits().runTimeout().plus(WATCHDOG_GRACE).toMillis();
        watchdog.schedule(() -> {
            if (!future.isDone()) {
                future.cancel(true);
                finish(run, "FAILED", null, objectMapper.createArrayNode(), run.rawParams(), "run timed out");
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);
        return future;
    }

    /** Runs {@code task} on the pool and waits up to the run timeout (test runs). */
    public <T> T runAndWait(Callable<T> task) {
        Future<T> future;
        try {
            future = executor.submit(task);
        } catch (RejectedExecutionException e) {
            throw new RuntimeApiException(429, "functions_busy",
                    "Too many function runs are queued; try again shortly.");
        }
        try {
            return future.get(settings.limits().runTimeout().plus(WATCHDOG_GRACE).toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IllegalStateException("The function test timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new IllegalStateException("Interrupted while waiting for the function test");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("The function test failed", e.getCause());
        }
    }

    // -------------------------------------------------------------------------------- execution

    /**
     * The {@code system.*} context of a function run, computed now from the conversation clock (the
     * pinned replay clock when the transcript has one). {@code {}} when the service is absent.
     */
    public JsonNode systemFor(UUID conversationId, UUID environmentId) {
        SystemVariablesService system = systemVariablesService.getIfAvailable();
        if (system == null) {
            return objectMapper.createObjectNode();
        }
        return system.compute(conversationId, environmentId);
    }

    void execute(PersistedRun run) {
        try {
            ConversationEntity conversation = run.conversationId() == null ? null
                    : conversationRepository.findById(run.conversationId()).orElse(null);
            FunctionRunInput input = new FunctionRunInput(run.definition(), run.environmentId(), run.conversationId(),
                    conversation == null ? null : transcriptOf(conversation),
                    conversation == null ? objectMapper.createObjectNode() : stateOf(conversation.getId()),
                    run.rawParams(), run.trigger(), run.triggerReason(), false, false, "function:" + run.slug());
            FunctionRunOutcome outcome = traced(run.slug(), run.runId(), run.trigger(), input);
            finish(run, outcome.succeeded() ? "SUCCEEDED" : "FAILED", outcome.output(),
                    objectMapper.valueToTree(outcome.steps()),
                    outcome.params() == null ? run.rawParams() : outcome.params(), outcome.error());
        } catch (RuntimeException e) {
            log.warn("Function run {} ({}) failed unexpectedly", run.runId(), run.slug(), e);
            finish(run, "FAILED", null, objectMapper.createArrayNode(), run.rawParams(),
                    "internal error (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Test mode: nothing persisted; side-effect steps are DRY unless {@code sideEffects}. */
    public FunctionRunOutcome executeTest(String slug, JsonNode definition, UUID environmentId, ConversationEntity conversation,
                                          JsonNode rawParams, String trigger, boolean sideEffects, String actor) {
        return runAndWait(() -> {
            FunctionRunInput input = new FunctionRunInput(definition, environmentId,
                    conversation == null ? null : conversation.getId(),
                    conversation == null ? null : transcriptOf(conversation),
                    conversation == null ? objectMapper.createObjectNode() : stateOf(conversation.getId()),
                    rawParams, trigger, null, true, sideEffects, actor);
            return traced(slug, null, trigger, input);
        });
    }

    private FunctionRunOutcome traced(String slug, UUID runId, String trigger, FunctionRunInput input) {
        UUID projectId = environmentRepository.findById(input.environmentId()).map(EnvironmentEntity::getProjectId).orElse(null);
        try (FunctionTracing.Run span = tracing.startRun(slug, runId, trigger, input.conversationId(),
                input.environmentId(), projectId)) {
            ObjectNode spanInput = objectMapper.createObjectNode();
            spanInput.set("params", input.params());
            spanInput.put("trigger", trigger);
            span.input(spanInput.toString());
            // Fresh per run: computed right before the engine starts, never taken from state.
            FunctionRunInput withSystem = input.system() != null ? input
                    : input.withSystem(systemFor(input.conversationId(), input.environmentId()));
            long startedNanos = System.nanoTime();
            FunctionRunOutcome outcome = engine.run(withSystem, adapters.ports());
            long prompt = 0;
            long completion = 0;
            if (outcome.steps() != null) {
                for (StepTrace step : outcome.steps()) {
                    if (step.usage() != null) {
                        prompt += step.usage().inputTokens();
                        completion += step.usage().outputTokens();
                    }
                }
            }
            span.usage((System.nanoTime() - startedNanos) / 1_000_000L,
                    outcome.steps() == null ? 0 : outcome.steps().size(), prompt, completion);
            span.finish(outcome.succeeded(), outcome.succeeded() ? "SUCCEEDED" : "FAILED",
                    outcome.output() == null ? null : outcome.output().toString(), outcome.error());
            return outcome;
        }
    }

    /** Conditional finish + {@code function.run.completed}; never throws. */
    void finish(PersistedRun run, String status, JsonNode output, JsonNode steps, JsonNode params, String error) {
        try {
            Instant now = Instant.now();
            int updated = runRepository.complete(run.runId(), status, output == null ? null : output.toString(),
                    steps == null ? "[]" : steps.toString(), params == null ? "{}" : params.toString(),
                    error, now);
            if (updated == 1) {
                runRepository.findById(run.runId()).ifPresent(this::publishCompleted);
            }
        } catch (RuntimeException e) {
            log.warn("Could not record the outcome of function run {}", run.runId(), e);
        }
    }

    /** Delivers {@code function.run.completed} for a finished run row. Never throws. */
    public void publishCompleted(FunctionRunEntity row) {
        try {
            String alias = environmentRepository.findById(row.getEnvironmentId()).map(EnvironmentEntity::getBranchName).orElse(null);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("runId", row.getId().toString());
            data.put("functionId", row.getFunctionId() == null ? null : row.getFunctionId().toString());
            data.put("functionSlug", row.getFunctionSlug());
            data.put("trigger", row.getTrigger());
            data.put("status", row.getStatus());
            data.put("error", row.getError());
            data.put("output", row.getOutput());
            data.put("startedAt", row.getStartedAt() == null ? null : row.getStartedAt().toString());
            data.put("finishedAt", row.getFinishedAt() == null ? null : row.getFinishedAt().toString());
            webhookDeliveryService.deliver(row.getEnvironmentId(), alias, WebhookEventType.FUNCTION_RUN_COMPLETED,
                    data, row.getConversationId(), null);
        } catch (RuntimeException e) {
            log.warn("Could not deliver function.run.completed for run {}", row.getId(), e);
        }
    }

    // ---------------------------------------------------------------------------------- context

    /** {@code {id, environmentId, status, startedAt, messages:[{role, content, createdAt}], text}}. */
    public JsonNode transcriptOf(ConversationEntity conversation) {
        ObjectNode transcript = objectMapper.createObjectNode();
        transcript.put("id", conversation.getId().toString());
        transcript.put("environmentId", conversation.getEnvironmentId().toString());
        transcript.put("status", conversation.getStatus());
        transcript.put("startedAt", conversation.getCreatedAt() == null ? null : conversation.getCreatedAt().toString());
        ArrayNode messages = transcript.putArray("messages");
        StringBuilder text = new StringBuilder();
        for (ConversationMessageEntity message : messageRepository.findByConversationIdOrderByCreatedAtAsc(conversation.getId())) {
            String role = message.getRole() == null ? "system" : message.getRole().toLowerCase(Locale.ROOT);
            String content = message.getContent() == null ? "" : message.getContent();
            if (content.isBlank() && !"user".equals(role) && !"assistant".equals(role)) {
                continue;
            }
            ObjectNode m = messages.addObject();
            m.put("role", role);
            m.put("content", content);
            m.put("createdAt", message.getCreatedAt() == null ? null : message.getCreatedAt().toString());
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(label(role)).append(": ").append(content);
        }
        transcript.put("text", text.toString());
        return transcript;
    }

    private static String label(String role) {
        return switch (role) {
            case "user" -> "User";
            case "assistant" -> "Assistant";
            case "human_agent" -> "Human agent";
            case "tool" -> "Tool";
            default -> "System";
        };
    }

    public JsonNode stateOf(UUID conversationId) {
        return conversationStateService.toJson(conversationStateService.getState(conversationId));
    }
}
