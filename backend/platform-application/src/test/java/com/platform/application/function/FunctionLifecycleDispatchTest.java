package com.platform.application.function;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.function.engine.FunctionEngine;
import com.platform.application.function.engine.FunctionLimits;
import com.platform.application.function.engine.FunctionValidator;
import com.platform.application.function.engine.JsonataEvaluator;
import com.platform.application.function.engine.TemplateRenderer;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.lifecycle.TranscriptLifecycleBridge;
import com.platform.application.lifecycle.TranscriptLifecycleEvent;
import com.platform.application.runtime.RuntimeSessionEndedEvent;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.FunctionRunRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Lifecycle trigger dispatch: matching triggers, guard → SKIPPED, idempotency, never throwing. */
class FunctionLifecycleDispatchTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final FunctionRepository functions = mock(FunctionRepository.class);
    private final FunctionRunRepository runs = mock(FunctionRunRepository.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final FunctionRunner runner = mock(FunctionRunner.class);
    private FunctionService service;

    private final UUID envId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        JsonataEvaluator jsonata = new JsonataEvaluator(Duration.ofSeconds(2), 200);
        TemplateRenderer templates = new TemplateRenderer(jsonata);
        FunctionEngine engine = new FunctionEngine(jsonata, templates, FunctionLimits.defaults(), mapper);
        service = new FunctionService(functions, runs, mock(EnvironmentRepository.class), mock(ProjectRepository.class),
                conversations, mock(GitChangeProposalService.class), new FunctionValidator(jsonata, templates), engine,
                runner, mock(FunctionPortAdapters.class), new TestRunRegistry(), mock(AuditService.class), mapper,
                new FunctionsConfig.FunctionSettings(FunctionLimits.defaults(), Duration.ofSeconds(1), 1, 1));
        ConversationEntity conversation = new ConversationEntity();
        conversation.setId(conversationId);
        conversation.setEnvironmentId(envId);
        when(conversations.findById(conversationId)).thenReturn(Optional.of(conversation));
        when(runner.transcriptOf(any())).thenReturn(mapper.createObjectNode()
                .set("messages", mapper.createArrayNode().add(mapper.createObjectNode().put("role", "user"))));
        when(runner.stateOf(any())).thenReturn(mapper.createObjectNode());
    }

    private FunctionEntity function(String slug, String trigger, String when) throws Exception {
        String triggers = when == null ? "[{\"on\":\"" + trigger + "\"}]"
                : "[{\"on\":\"" + trigger + "\",\"when\":\"" + when + "\"}]";
        FunctionEntity f = FunctionEntity.builder().id(UUID.randomUUID()).environmentId(envId).slug(slug)
                .definition(mapper.readTree("{\"slug\":\"" + slug + "\",\"triggers\":" + triggers
                        + ",\"steps\":[{\"id\":\"done\",\"type\":\"end\"}]}"))
                .triggerTypes(mapper.createArrayNode().add(trigger)).build();
        return f;
    }

    private TranscriptLifecycleEvent ended() {
        return new TranscriptLifecycleEvent(conversationId, envId, TranscriptLifecycleEvent.TRANSCRIPT_ENDED, "end");
    }

    @Test
    void matchingFunctionIsClaimedAndSubmitted_othersIgnored() throws Exception {
        FunctionEntity matching = function("a", "transcript.ended", null);
        FunctionEntity other = function("b", "handoff.ended", null);
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(matching, other));
        when(runs.insertLifecycleRun(any(), eq(matching.getId()), anyString(), any(), any(), any(), anyString(), any(),
                anyString(), eq("RUNNING"), isNull(), any(), isNull(), anyString())).thenReturn(1);

        service.dispatchLifecycle(ended());

        ArgumentCaptor<FunctionRunner.PersistedRun> run = ArgumentCaptor.forClass(FunctionRunner.PersistedRun.class);
        verify(runner).submit(run.capture());
        assertThat(run.getValue().slug()).isEqualTo("a");
        assertThat(run.getValue().trigger()).isEqualTo("transcript.ended");
        assertThat(run.getValue().triggeredBy()).isEqualTo("system:transcript.ended");
        verify(runs, never()).insertLifecycleRun(any(), eq(other.getId()), anyString(), any(), any(), any(), anyString(),
                any(), anyString(), anyString(), any(), any(), any(), anyString());
    }

    @Test
    void alreadyClaimed_isNotRunAgain() throws Exception {
        FunctionEntity f = function("a", "transcript.ended", null);
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(f));
        when(runs.insertLifecycleRun(any(), any(), anyString(), any(), any(), any(), anyString(), any(), anyString(),
                anyString(), any(), any(), any(), anyString())).thenReturn(0);

        service.dispatchLifecycle(ended());
        service.dispatchLifecycle(ended());

        verify(runner, never()).submit(any());
        verify(runner, never()).publishCompleted(any());
    }

    @Test
    void falseGuard_recordsSkipped_withoutRunning() throws Exception {
        FunctionEntity f = function("a", "transcript.ended", "$count(transcript.messages) > 10");
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(f));
        when(runs.insertLifecycleRun(any(), any(), anyString(), any(), any(), any(), anyString(), any(), anyString(),
                eq("SKIPPED"), isNull(), any(), any(), anyString())).thenReturn(1);

        service.dispatchLifecycle(ended());

        verify(runs).insertLifecycleRun(any(), eq(f.getId()), eq("a"), eq(envId), eq(conversationId), any(),
                eq("transcript.ended"), eq("end"), anyString(), eq("SKIPPED"), isNull(), any(), any(), anyString());
        verify(runner, never()).submit(any());
    }

    @Test
    void brokenGuard_recordsFailed() throws Exception {
        FunctionEntity f = function("a", "transcript.ended", "$nope(");
        when(functions.findByEnvironmentId(envId)).thenReturn(List.of(f));
        when(runs.insertLifecycleRun(any(), any(), anyString(), any(), any(), any(), anyString(), any(), anyString(),
                eq("FAILED"), anyString(), any(), any(), anyString())).thenReturn(1);

        service.dispatchLifecycle(ended());

        verify(runs).insertLifecycleRun(any(), eq(f.getId()), anyString(), any(), any(), any(), anyString(), any(),
                anyString(), eq("FAILED"), org.mockito.ArgumentMatchers.startsWith("trigger guard failed"), any(), any(),
                anyString());
        verify(runner, never()).submit(any());
    }

    @Test
    void dispatchNeverThrows() {
        when(conversations.findById(conversationId)).thenThrow(new IllegalStateException("db down"));
        assertThatCode(() -> service.dispatchLifecycle(ended())).doesNotThrowAnyException();
    }

    @Test
    void bridgeMapsSessionEndReasons() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        TranscriptLifecycleBridge bridge = new TranscriptLifecycleBridge(conversations, publisher);
        bridge.onSessionEnded(new RuntimeSessionEndedEvent(UUID.randomUUID(), conversationId, "timeout"));
        bridge.onSessionEnded(new RuntimeSessionEndedEvent(UUID.randomUUID(), conversationId, "replaced"));
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(publisher, org.mockito.Mockito.times(2)).publishEvent(events.capture());
        assertThat(events.getAllValues()).extracting(e -> ((TranscriptLifecycleEvent) e).type())
                .containsExactly("transcript.timeout", "transcript.ended");
        when(conversations.findById(any())).thenThrow(new IllegalStateException("db down"));
        assertThatCode(() -> bridge.onSessionEnded(new RuntimeSessionEndedEvent(UUID.randomUUID(), UUID.randomUUID(), "end")))
                .doesNotThrowAnyException();
    }
}
