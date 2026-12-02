package com.platform.application.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.config.FunctionsProperties;
import com.platform.application.function.engine.FunctionEngine;
import com.platform.application.function.engine.FunctionRunInput;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.application.webhook.WebhookEventType;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.entity.FunctionRunEntity;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.FunctionRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The synchronous conversation hooks (docs/functions.md "Conversation hooks"):
 * <ul>
 *   <li>{@code conversation.started} — when a conversation is created, every function of its
 *       environment with that trigger runs, in slug order, once per conversation (the lifecycle
 *       idempotency index). Each run's output (a string, or {@code {message}}) is saved as an
 *       assistant message with {@code metadata.source = "function"}; the launch paths return those
 *       messages ({@link #openingMessages}).</li>
 *   <li>{@code turn.started} — before each user turn's first model call, every function with that
 *       trigger runs in slug order, sharing one total timeout
 *       ({@code platform.functions.turn-started-timeout}, default 5 s). A {@code {variables}} output
 *       is merged into the conversation state before the model call. One run row per function per
 *       turn; a false {@code when} guard records no run at all.</li>
 * </ul>
 * Both fail open: a failing, timed-out or rejected function is recorded (FAILED) and the
 * conversation/turn goes on. Neither method ever throws.
 */
@Service
public class FunctionHookService {

    private static final Logger log = LoggerFactory.getLogger(FunctionHookService.class);

    public static final String CONVERSATION_STARTED = "conversation.started";
    public static final String TURN_STARTED = "turn.started";
    /** {@code conversation_messages.metadata.source} of a function-produced message. */
    public static final String MESSAGE_SOURCE_FUNCTION = "function";

    /** One assistant message a {@code conversation.started} function produced. */
    public record OpeningMessage(UUID id, String content, String functionSlug, Instant createdAt) {
    }

    /** What the {@code turn.started} hooks did: the state keys merged and the runs (for tests/diagnostics). */
    public record TurnStartResult(Map<String, JsonNode> mergedVariables, int runs, boolean timedOut) {
        public static final TurnStartResult NONE = new TurnStartResult(Map.of(), 0, false);
    }

    private final FunctionRepository functionRepository;
    private final FunctionRunRepository runRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository messageRepository;
    private final ConversationStateService stateService;
    private final FunctionEngine engine;
    private final FunctionRunner runner;
    private final ObjectMapper objectMapper;
    private final Duration turnStartedTimeout;
    private final Duration conversationStartedTimeout;
    /** {@code message.sent} for opening messages (optional: absent = no delivery). */
    private final ObjectProvider<WebhookDeliveryService> webhookDeliveryService;
    private final EnvironmentRepository environmentRepository;

    public FunctionHookService(FunctionRepository functionRepository, FunctionRunRepository runRepository,
                               ConversationRepository conversationRepository, ConversationMessageRepository messageRepository,
                               ConversationStateService stateService, FunctionEngine engine, FunctionRunner runner,
                               ObjectMapper objectMapper,
                               FunctionsProperties properties,
                               ObjectProvider<WebhookDeliveryService> webhookDeliveryService,
                               EnvironmentRepository environmentRepository) {
        this.webhookDeliveryService = webhookDeliveryService;
        this.environmentRepository = environmentRepository;
        this.functionRepository = functionRepository;
        this.runRepository = runRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.stateService = stateService;
        this.engine = engine;
        this.runner = runner;
        this.objectMapper = objectMapper;
        this.turnStartedTimeout = properties.turnStartedTimeout();
        this.conversationStartedTimeout = properties.conversationStartedTimeout();
    }

    // =================================================================== conversation.started

    /**
     * Runs the {@code conversation.started} functions of a just-created conversation and saves their
     * outputs as assistant messages. Returns the messages created now (empty when none ran).
     */
    public List<OpeningMessage> onConversationStarted(UUID conversationId) {
        List<OpeningMessage> created = new ArrayList<>();
        try {
            ConversationEntity conversation = conversationRepository.findById(conversationId).orElse(null);
            if (conversation == null) {
                return created;
            }
            List<FunctionEntity> functions = functionsWithTrigger(conversation.getEnvironmentId(), CONVERSATION_STARTED);
            if (functions.isEmpty()) {
                return created;
            }
            Instant deadline = Instant.now().plus(conversationStartedTimeout);
            for (FunctionEntity function : functions) {
                FunctionRunEntity row = runOne(function, conversation, CONVERSATION_STARTED, deadline, true);
                if (row == null || !"SUCCEEDED".equals(row.getStatus())) {
                    continue;
                }
                String text = messageText(row.getOutput());
                if (text == null) {
                    continue;
                }
                ObjectNode metadata = objectMapper.createObjectNode();
                metadata.put("source", MESSAGE_SOURCE_FUNCTION);
                metadata.put("trigger", CONVERSATION_STARTED);
                ObjectNode fn = metadata.putObject("function");
                fn.put("slug", function.getSlug());
                fn.put("runId", row.getId().toString());
                ConversationMessageEntity saved = messageRepository.save(ConversationMessageEntity.builder()
                        .conversationId(conversationId)
                        .role("assistant")
                        .content(text)
                        .metadata(metadata)
                        .createdAt(Instant.now())
                        .build());
                created.add(new OpeningMessage(saved == null ? null : saved.getId(), text, function.getSlug(),
                        saved == null ? Instant.now() : saved.getCreatedAt()));
                deliverMessageSent(conversation, text, function.getSlug());
            }
        } catch (RuntimeException e) {
            log.warn("conversation.started functions for conversation {} failed", conversationId, e);
        }
        return created;
    }

    /**
     * {@code message.sent} for an opening message, like every other assistant reply
     * ({@code role: assistant}, plus {@code source: function} and the function's slug). Never throws.
     */
    private void deliverMessageSent(ConversationEntity conversation, String text, String functionSlug) {
        WebhookDeliveryService webhooks = webhookDeliveryService.getIfAvailable();
        if (webhooks == null) {
            return;
        }
        try {
            String alias = environmentRepository.findById(conversation.getEnvironmentId())
                    .map(EnvironmentEntity::getBranchName).orElse(null);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("role", "assistant");
            data.put("content", text);
            data.put("source", MESSAGE_SOURCE_FUNCTION);
            data.put("functionSlug", functionSlug);
            webhooks.deliver(conversation.getEnvironmentId(), alias,
                    WebhookEventType.MESSAGE_SENT, data, conversation.getId(),
                    conversation.getAgentId());
        } catch (RuntimeException e) {
            log.warn("Could not deliver message.sent for an opening message of conversation {}", conversation.getId(), e);
        }
    }

    /** The conversation's {@code conversation.started} messages, oldest first (what a launch returns). */
    public List<OpeningMessage> openingMessages(UUID conversationId) {
        try {
            return messageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId).stream()
                    .filter(FunctionHookService::isOpeningMessage)
                    .map(m -> new OpeningMessage(m.getId(), m.getContent(),
                            m.getMetadata().path("function").path("slug").asText(null), m.getCreatedAt()))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("Could not read opening messages of conversation {}", conversationId, e);
            return List.of();
        }
    }

    public static boolean isOpeningMessage(ConversationMessageEntity message) {
        JsonNode metadata = message.getMetadata();
        return "assistant".equals(message.getRole()) && metadata != null
                && MESSAGE_SOURCE_FUNCTION.equals(metadata.path("source").asText(null))
                && CONVERSATION_STARTED.equals(metadata.path("trigger").asText(null));
    }

    /** A string output, or {@code {message: "..."}}; null when blank or another shape. */
    static String messageText(JsonNode output) {
        if (output == null || output.isNull()) {
            return null;
        }
        JsonNode node = output.isObject() ? output.get("message") : output;
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            return null;
        }
        return node.asText();
    }

    // ========================================================================== turn.started

    /**
     * Runs the {@code turn.started} functions before a user turn's first model call (the user
     * message is already persisted, so it is {@code transcript.messages[-1]}). Each successful
     * {@code {variables: {...}}} output is validated and merged into state right away, so a later
     * function (slug order) and the model call both see it.
     */
    public TurnStartResult onTurnStarted(UUID conversationId) {
        Map<String, JsonNode> merged = new LinkedHashMap<>();
        int runs = 0;
        boolean timedOut = false;
        try {
            ConversationEntity conversation = conversationRepository.findById(conversationId).orElse(null);
            if (conversation == null) {
                return TurnStartResult.NONE;
            }
            List<FunctionEntity> functions = functionsWithTrigger(conversation.getEnvironmentId(), TURN_STARTED);
            if (functions.isEmpty()) {
                return TurnStartResult.NONE;
            }
            Instant deadline = Instant.now().plus(turnStartedTimeout);
            for (FunctionEntity function : functions) {
                if (!Instant.now().isBefore(deadline)) {
                    timedOut = true;
                    log.warn("turn.started: timeout reached before function {} on conversation {}; skipped",
                            function.getSlug(), conversationId);
                    break;
                }
                FunctionRunEntity row = runOne(function, conversation, TURN_STARTED, deadline, false);
                if (row == null) {
                    continue;
                }
                runs++;
                if ("FAILED".equals(row.getStatus()) && "turn.started timeout".equals(row.getError())) {
                    timedOut = true;
                }
                if (!"SUCCEEDED".equals(row.getStatus())) {
                    continue;
                }
                JsonNode variables = row.getOutput() == null ? null : row.getOutput().get("variables");
                if (variables == null || !variables.isObject() || variables.isEmpty()) {
                    continue;
                }
                try {
                    Map<String, JsonNode> validated =
                            stateService.validateForConversation(conversationId, variables, "variables");
                    stateService.merge(conversationId, validated, ActorType.SYSTEM, "function:" + function.getSlug());
                    merged.putAll(validated);
                } catch (RuntimeException e) {
                    log.warn("turn.started: function {} returned variables that could not be merged: {}",
                            function.getSlug(), e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("turn.started functions for conversation {} failed", conversationId, e);
        }
        return new TurnStartResult(merged, runs, timedOut);
    }

    // ================================================================================ shared

    private List<FunctionEntity> functionsWithTrigger(UUID environmentId, String trigger) {
        return functionRepository.findByEnvironmentId(environmentId).stream()
                .filter(f -> f.getTriggerTypes() != null && containsText(f.getTriggerTypes(), trigger))
                .sorted(Comparator.comparing(FunctionEntity::getSlug))
                .toList();
    }

    /**
     * Claims and runs one hook function synchronously until {@code deadline}. Returns the finished row,
     * or null when nothing ran (already ran for this conversation, or a false guard on turn.started).
     *
     * @param idempotent conversation.started: one row per (function, conversation, trigger), a false guard
     *                   is a SKIPPED row; turn.started: a fresh row per turn, a false guard records nothing
     */
    private FunctionRunEntity runOne(FunctionEntity function, ConversationEntity conversation, String trigger,
                                     Instant deadline, boolean idempotent) {
        String triggeredBy = "system:" + trigger;
        JsonNode params;
        String failure = null;
        boolean skip = false;
        try {
            params = engine.applyParams(function.getDefinition(), null);
        } catch (IllegalArgumentException e) {
            params = objectMapper.createObjectNode();
            failure = e.getMessage();
        }
        if (failure == null) {
            String when = guardOf(function.getDefinition(), trigger);
            if (when != null && !when.isBlank()) {
                try {
                    JsonNode context = engine.buildContext(new FunctionRunInput(function.getDefinition(),
                            function.getEnvironmentId(), conversation.getId(), runner.transcriptOf(conversation),
                            runner.stateOf(conversation.getId()), null, trigger, null, false, false, triggeredBy,
                            runner.systemFor(conversation.getId(), function.getEnvironmentId())), params);
                    skip = !engine.evaluateTriggerGuard(when, context);
                } catch (RuntimeException e) {
                    failure = "trigger guard failed: " + e.getMessage();
                }
            }
        }
        if (skip && !idempotent) {
            return null; // turn.started: a false guard records no run
        }
        UUID runId = UUID.randomUUID();
        Instant now = Instant.now();
        String status = failure != null ? "FAILED" : skip ? "SKIPPED" : "RUNNING";
        int claimed = runRepository.insertLifecycleRun(runId, function.getId(), function.getSlug(),
                function.getEnvironmentId(), conversation.getId(), function.getSourceCommitSha(), trigger, null,
                params.toString(), status, failure, now, "RUNNING".equals(status) ? null : now, triggeredBy);
        if (claimed == 0) {
            return null; // conversation.started already ran for this conversation
        }
        if (!"RUNNING".equals(status)) {
            FunctionRunEntity row = runRepository.findById(runId).orElse(null);
            if (row != null) {
                runner.publishCompleted(row);
            }
            return row;
        }
        FunctionRunner.PersistedRun run = new FunctionRunner.PersistedRun(runId, function.getId(), function.getSlug(),
                function.getDefinition(), function.getSourceCommitSha(), function.getEnvironmentId(),
                conversation.getId(), null, trigger, null, triggeredBy);
        Future<?> future;
        try {
            future = runner.submit(run);
        } catch (RejectedExecutionException e) {
            log.warn("Function {} {} run {} rejected: worker pool full", function.getSlug(), trigger, runId);
            return runRepository.findById(runId).orElse(null);
        }
        long waitMs = Math.max(0, Duration.between(Instant.now(), deadline).toMillis());
        try {
            future.get(waitMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            runner.finish(run, "FAILED", null, objectMapper.createArrayNode(), params, trigger + " timeout");
            log.warn("Function {} ({}) timed out on conversation {}", function.getSlug(), trigger, conversation.getId());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            runner.finish(run, "FAILED", null, objectMapper.createArrayNode(), params, "interrupted");
        } catch (ExecutionException | CancellationException e) {
            log.debug("Function run {} ended abnormally", runId, e);
        }
        return runRepository.findById(runId).orElse(null);
    }

    private static String guardOf(JsonNode definition, String type) {
        JsonNode triggers = definition == null ? null : definition.get("triggers");
        if (triggers == null || !triggers.isArray()) {
            return null;
        }
        for (JsonNode t : triggers) {
            if (type.equals(t.path("on").asText(null))) {
                JsonNode when = t.get("when");
                return when == null || when.isNull() ? null : when.asText();
            }
        }
        return null;
    }

    private static boolean containsText(JsonNode array, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.asText())) {
                return true;
            }
        }
        return false;
    }
}
