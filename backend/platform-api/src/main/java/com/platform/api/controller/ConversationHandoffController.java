package com.platform.api.controller;

import com.platform.api.web.AuthenticatedPrincipals;
import com.platform.application.handoff.HandoffEventPublisher;
import com.platform.application.handoff.HumanHandoffAgentSettingsService;
import com.platform.application.handoff.HumanHandoffAgentSettingsService.AgentHandoffSettings;
import com.platform.application.handoff.HumanHandoffService;
import com.platform.application.handoff.HumanHandoffService.HandoffView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Native ({@code /api/v1}) side of human handoff: a conversation's handoff state, manual start /
 * return-to-AI for the platform's chat UI, the live event stream (SSE over
 * {@link HandoffEventPublisher}), and the per-agent "Allow human handoff" toggle.
 */
@RestController
@Tag(name = "Human handoff")
public class ConversationHandoffController {

    private final HumanHandoffService handoffService;
    private final HandoffEventPublisher publisher;
    private final HumanHandoffAgentSettingsService agentSettings;
    private final ObjectMapper objectMapper;

    public ConversationHandoffController(HumanHandoffService handoffService, HandoffEventPublisher publisher,
                                         HumanHandoffAgentSettingsService agentSettings, ObjectMapper objectMapper) {
        this.handoffService = handoffService;
        this.publisher = publisher;
        this.agentSettings = agentSettings;
        this.objectMapper = objectMapper;
    }

    public record HandoffState(UUID conversationId, boolean handedOver, HandoffView current, List<HandoffView> history) {
    }

    public record StartHandoffRequest(String reason, String summary) {
    }

    public record HandoffActionResponse(HandoffState state, List<Map<String, Object>> traces) {
    }

    @GetMapping("/api/v1/conversations/{id}/handoff")
    public HandoffState state(@PathVariable UUID id) {
        return stateOf(id);
    }

    @Operation(summary = "Hand the conversation over to a human", description = "400 handoff_not_configured without an "
            + "enabled integration. The handoff service's connect message comes back as a text trace.")
    @PostMapping("/api/v1/conversations/{id}/handoff")
    public HandoffActionResponse start(@PathVariable UUID id, @RequestBody(required = false) StartHandoffRequest request) {
        List<Map<String, Object>> traces = handoffService.startHandoff(id,
                request == null ? null : request.reason(), request == null ? null : request.summary(), null);
        return new HandoffActionResponse(stateOf(id), traces);
    }

    @Operation(summary = "Return the conversation to the AI", description = "Calls POST /conversations/{id}/end on the "
            + "handoff service and resumes the AI.")
    @PostMapping("/api/v1/conversations/{id}/handoff/end")
    public HandoffActionResponse end(@PathVariable UUID id) {
        List<Map<String, Object>> traces = handoffService.returnToAi(id);
        return new HandoffActionResponse(stateOf(id), traces);
    }

    @Operation(summary = "Live handoff events (SSE)", description = "event: handoff, data: {kind, traces, data, at}. "
            + "Comment heartbeats every 15 s.")
    @GetMapping(path = "/api/v1/conversations/{id}/handoff/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(@PathVariable UUID id) {
        Flux<ServerSentEvent<String>> events = Flux.create(sink -> {
            HandoffEventPublisher.Subscription subscription = publisher.subscribe(id, event -> {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("kind", event.kind());
                body.put("traces", event.traces());
                body.put("data", event.data());
                body.put("at", event.at().toString());
                sink.next(ServerSentEvent.<String>builder().event("handoff").data(json(body)).build());
            });
            sink.onDispose(subscription::close);
        });
        Flux<ServerSentEvent<String>> heartbeat = Flux.interval(Duration.ofSeconds(15))
                .map(tick -> ServerSentEvent.<String>builder().comment("keepalive").build());
        return Flux.merge(events, heartbeat);
    }

    @GetMapping("/api/v1/environments/{envId}/agents/{agentId}/handoff-settings")
    public AgentHandoffSettings agentSettings(@PathVariable UUID envId, @PathVariable UUID agentId) {
        return agentSettings.get(envId, agentId);
    }

    public record AgentHandoffSettingsRequest(boolean allowHumanHandoff) {
    }

    @Operation(summary = "Toggle the agent's request_human_handoff tool",
            description = "agent.yaml `allow_human_handoff`: a commit (200), a pull request (202) or, gitless, a direct write.")
    @PutMapping("/api/v1/environments/{envId}/agents/{agentId}/handoff-settings")
    public ResponseEntity<AgentHandoffSettings> updateAgentSettings(
            @PathVariable UUID envId, @PathVariable UUID agentId,
            @RequestBody AgentHandoffSettingsRequest request, Authentication authentication) {
        return ChangeProposalResponses.forRelationWrite(
                agentSettings.set(envId, agentId, request.allowHumanHandoff(), AuthenticatedPrincipals.principalId(authentication)));
    }

    private HandoffState stateOf(UUID id) {
        return new HandoffState(id, handoffService.isHandedOver(id), handoffService.current(id).orElse(null),
                handoffService.history(id));
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
