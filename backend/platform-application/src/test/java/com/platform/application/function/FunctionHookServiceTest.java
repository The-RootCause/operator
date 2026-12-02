package com.platform.application.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.chat.ConversationStateService;
import com.platform.application.config.FunctionsProperties;
import com.platform.application.config.TestProperties;
import com.platform.application.function.engine.FunctionEngine;
import com.platform.application.function.engine.FunctionLimits;
import com.platform.application.function.engine.JsonataEvaluator;
import com.platform.application.function.engine.TemplateRenderer;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.entity.FunctionRunEntity;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.FunctionRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * conversation.started / turn.started hooks: slug order, once per conversation, opening messages,
 * {variables} merge, one run per function per turn, a false guard records nothing, and the shared
 * timeout fails open.
 */
class FunctionHookServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final FunctionRepository functions = mock(FunctionRepository.class);
    private final FunctionRunRepository runs = mock(FunctionRunRepository.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationMessageRepository messages = mock(ConversationMessageRepository.class);
    private final ConversationStateService state = mock(ConversationStateService.class);
    private final FunctionRunner runner = mock(FunctionRunner.class);

    private final UUID envId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    /** In-memory function_runs with the lifecycle unique index (trigger not in manual/turn.started). */
    private final Map<UUID, FunctionRunEntity> rows = new ConcurrentHashMap<>();
    private final Set<String> claimed = new HashSet<>();
    /** Scripted run outputs per slug; {@link #NEVER} = the run never finishes (timeout). */
    private final Map<String, Object> outputs = new HashMap<>();
    private static final Object NEVER = new Object();
    private final List<String> executed = new ArrayList<>();
    private final List<ConversationMessageEntity> savedMessages = new ArrayList<>();

    private FunctionHookService service(Duration turnTimeout) {
        return service(turnTimeout, null, mock(com.platform.persistence.jpa.repository.EnvironmentRepository.class));
    }

    private FunctionHookService service(Duration turnTimeout,
                                        com.platform.application.webhook.WebhookDeliveryService webhooks,
                                        com.platform.persistence.jpa.repository.EnvironmentRepository environments) {
        JsonataEvaluator jsonata = new JsonataEvaluator(Duration.ofSeconds(2), 200);
        FunctionEngine engine = new FunctionEngine(jsonata, new TemplateRenderer(jsonata), FunctionLimits.defaults(), mapper);
        return new FunctionHookService(functions, runs, conversations, messages, state, engine, runner, mapper,
                TestProperties.bind(FunctionsProperties.class, Map.of(
                        "turn-started-timeout", turnTimeout, "conversation-started-timeout", Duration.ofSeconds(5))),
                com.platform.application.TestProviders.of(webhooks), environments);
    }

    @BeforeEach
    void setUp() {
        ConversationEntity conversation = new ConversationEntity();
        conversation.setId(conversationId);
        conversation.setEnvironmentId(envId);
        when(conversations.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(runner.transcriptOf(any())).thenReturn(mapper.createObjectNode()
                .set("messages", mapper.createArrayNode().add(mapper.createObjectNode().put("role", "user"))));
        when(runner.stateOf(any())).thenReturn(mapper.createObjectNode());
        when(runner.systemFor(any(), any())).thenReturn(mapper.createObjectNode());

        when(runs.insertLifecycleRun(any(), any(), anyString(), any(), any(), any(), anyString(), any(), anyString(),
                anyString(), any(), any(), any(), anyString())).thenAnswer(inv -> {
                    UUID id = inv.getArgument(0);
                    UUID functionId = inv.getArgument(1);
                    String trigger = inv.getArgument(6);
                    if (!"turn.started".equals(trigger) && !claimed.add(functionId + "/" + trigger)) {
                        return 0;
                    }
                    rows.put(id, FunctionRunEntity.builder().id(id).functionId(functionId)
                            .functionSlug(inv.getArgument(2)).trigger(trigger).status(inv.getArgument(9))
                            .error(inv.getArgument(10)).startedAt(Instant.now()).build());
                    return 1;
                });
        when(runs.findById(any())).thenAnswer(inv -> Optional.ofNullable(rows.get((UUID) inv.getArgument(0))));
        when(runner.submit(any())).thenAnswer(inv -> {
            FunctionRunner.PersistedRun run = inv.getArgument(0);
            executed.add(run.slug() + ":" + run.trigger());
            Object out = outputs.get(run.slug());
            if (out == NEVER) {
                return new CompletableFuture<Void>();
            }
            FunctionRunEntity row = rows.get(run.runId());
            row.setStatus(out instanceof RuntimeException ? "FAILED" : "SUCCEEDED");
            row.setOutput(out instanceof RuntimeException ? null : mapper.valueToTree(out));
            return CompletableFuture.completedFuture(null);
        });
        doAnswer(inv -> {
            FunctionRunner.PersistedRun run = inv.getArgument(0);
            FunctionRunEntity row = rows.get(run.runId());
            if ("RUNNING".equals(row.getStatus())) {
                row.setStatus(inv.getArgument(1));
                row.setError(inv.getArgument(5));
            }
            return null;
        }).when(runner).finish(any(), anyString(), any(), any(), any(), any());
        when(messages.save(any())).thenAnswer(inv -> {
            ConversationMessageEntity m = inv.getArgument(0);
            m.setId(UUID.randomUUID());
            savedMessages.add(m);
            return m;
        });
        when(messages.findByConversationIdOrderByCreatedAtAsc(conversationId)).thenAnswer(inv -> List.copyOf(savedMessages));
    }

    private FunctionEntity function(String slug, String trigger, String when) throws Exception {
        String triggers = when == null ? "[{\"on\":\"" + trigger + "\"}]"
                : "[{\"on\":\"" + trigger + "\",\"when\":\"" + when + "\"}]";
        return FunctionEntity.builder().id(UUID.randomUUID()).environmentId(envId).slug(slug)
                .definition(mapper.readTree("{\"slug\":\"" + slug + "\",\"triggers\":" + triggers
                        + ",\"steps\":[{\"id\":\"done\",\"type\":\"end\"}]}"))
                .triggerTypes(mapper.createArrayNode().add(trigger)).build();
    }

    // ------------------------------------------------------------------ conversation.started

    @Test
    void conversationStarted_runsInSlugOrder_onceAndSavesOpeningMessages() throws Exception {
        FunctionEntity privacy = function("b-privacy", "conversation.started", null);
        FunctionEntity greeting = function("a-greeting", "conversation.started", null);
        FunctionEntity other = function("c-other", "transcript.ended", null);
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(privacy, other, greeting));
        outputs.put("a-greeting", "Hello! How can I help?");
        outputs.put("b-privacy", Map.of("message", "This chat is recorded for quality purposes."));

        FunctionHookService hooks = service(Duration.ofSeconds(5));
        List<FunctionHookService.OpeningMessage> created = hooks.onConversationStarted(conversationId);

        assertThat(executed).containsExactly("a-greeting:conversation.started", "b-privacy:conversation.started");
        assertThat(created).extracting(FunctionHookService.OpeningMessage::content)
                .containsExactly("Hello! How can I help?", "This chat is recorded for quality purposes.");
        assertThat(savedMessages).allSatisfy(m -> {
            assertThat(m.getRole()).isEqualTo("assistant");
            assertThat(m.getMetadata().path("source").asText()).isEqualTo("function");
            assertThat(m.getMetadata().path("trigger").asText()).isEqualTo("conversation.started");
        });
        assertThat(savedMessages.get(0).getMetadata().path("function").path("slug").asText()).isEqualTo("a-greeting");
        assertThat(hooks.openingMessages(conversationId)).extracting(FunctionHookService.OpeningMessage::functionSlug)
                .containsExactly("a-greeting", "b-privacy");

        // Once per conversation: a second call claims nothing and saves nothing.
        assertThat(hooks.onConversationStarted(conversationId)).isEmpty();
        assertThat(executed).hasSize(2);
        assertThat(savedMessages).hasSize(2);
    }

    @Test
    void conversationStarted_firesMessageSentForEachOpeningMessage() throws Exception {
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(function("a-greeting", "conversation.started", null)));
        outputs.put("a-greeting", "Hello!");
        com.platform.application.webhook.WebhookDeliveryService webhooks =
                mock(com.platform.application.webhook.WebhookDeliveryService.class);
        com.platform.persistence.jpa.repository.EnvironmentRepository environments =
                mock(com.platform.persistence.jpa.repository.EnvironmentRepository.class);
        FunctionHookService hooks = service(Duration.ofSeconds(5), webhooks, environments);

        hooks.onConversationStarted(conversationId);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Map<String, Object>> data = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(webhooks).deliver(eq(envId), any(), eq(com.platform.application.webhook.WebhookEventType.MESSAGE_SENT),
                data.capture(), eq(conversationId), any());
        assertThat(data.getValue()).containsEntry("role", "assistant").containsEntry("content", "Hello!")
                .containsEntry("source", "function").containsEntry("functionSlug", "a-greeting");
    }

    @Test
    void conversationStarted_failedOrNonTextOutputAddsNoMessage() throws Exception {
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(
                function("a", "conversation.started", null), function("b", "conversation.started", null)));
        outputs.put("a", new IllegalStateException("boom"));
        outputs.put("b", Map.of("unrelated", 1));

        assertThat(service(Duration.ofSeconds(5)).onConversationStarted(conversationId)).isEmpty();
        assertThat(savedMessages).isEmpty();
    }

    @Test
    void messageTextAcceptsStringOrMessageObject() {
        assertThat(FunctionHookService.messageText(mapper.valueToTree("hi"))).isEqualTo("hi");
        assertThat(FunctionHookService.messageText(mapper.valueToTree(Map.of("message", "hey")))).isEqualTo("hey");
        assertThat(FunctionHookService.messageText(mapper.valueToTree(" "))).isNull();
        assertThat(FunctionHookService.messageText(mapper.valueToTree(Map.of("text", "x")))).isNull();
        assertThat(FunctionHookService.messageText(null)).isNull();
    }

    // ------------------------------------------------------------------------- turn.started

    @Test
    void turnStarted_mergesVariablesBeforeTheModelCall_oneRunPerTurn() throws Exception {
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(function("brief", "turn.started", null)));
        outputs.put("brief", Map.of("variables", Map.of("language", "de")));
        Map<String, JsonNode> validated = Map.of("language", mapper.valueToTree("de"));
        when(state.validateForConversation(eq(conversationId), any(), eq("variables"))).thenReturn(validated);

        FunctionHookService hooks = service(Duration.ofSeconds(5));
        FunctionHookService.TurnStartResult first = hooks.onTurnStarted(conversationId);
        FunctionHookService.TurnStartResult second = hooks.onTurnStarted(conversationId);

        assertThat(first.mergedVariables()).containsEntry("language", mapper.valueToTree("de"));
        assertThat(first.runs()).isEqualTo(1);
        assertThat(second.runs()).isEqualTo(1); // a new row each turn (no idempotency index)
        assertThat(executed).containsExactly("brief:turn.started", "brief:turn.started");
        verify(state, times(2)).merge(eq(conversationId), eq(validated), eq(ActorType.SYSTEM), eq("function:brief"));
    }

    @Test
    void turnStarted_falseGuardRecordsNoRun() throws Exception {
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(
                function("brief", "turn.started", "$count(transcript.messages) > 5")));

        FunctionHookService.TurnStartResult result = service(Duration.ofSeconds(5)).onTurnStarted(conversationId);

        assertThat(result.runs()).isZero();
        assertThat(rows).isEmpty();
        verify(runner, never()).submit(any());
    }

    @Test
    void turnStarted_timeoutFailsOpen_andSharesOneBudget() throws Exception {
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(
                function("a-slow", "turn.started", null), function("b-next", "turn.started", null)));
        outputs.put("a-slow", NEVER);
        outputs.put("b-next", Map.of("variables", Map.of("x", 1)));

        long started = System.nanoTime();
        FunctionHookService.TurnStartResult result = service(Duration.ofMillis(200)).onTurnStarted(conversationId);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(result.timedOut()).isTrue();
        assertThat(elapsedMs).isLessThan(2_000);
        assertThat(rows.values()).anySatisfy(r -> {
            assertThat(r.getFunctionSlug()).isEqualTo("a-slow");
            assertThat(r.getStatus()).isEqualTo("FAILED");
            assertThat(r.getError()).isEqualTo("turn.started timeout");
        });
        // The budget was spent by the first function: the second one doesn't start.
        assertThat(executed).containsExactly("a-slow:turn.started");
        verify(state, never()).merge(any(), anyMap(), any(), anyString());
    }

    @Test
    void hooksNeverThrow() {
        when(conversations.findById(conversationId)).thenThrow(new IllegalStateException("db down"));
        FunctionHookService hooks = service(Duration.ofSeconds(1));
        assertThat(hooks.onTurnStarted(conversationId)).isNotNull();
        assertThat(hooks.onConversationStarted(conversationId)).isEmpty();
    }
}
