package com.platform.application.chat.routing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads and writes a conversation's active-agent stack ({@code conversations.active_agent_stack}, see
 * {@link AgentRouter}) and backs {@code GET /api/v1/conversations/{id}/active-agent} and
 * {@code POST .../active-agent/reset}.
 */
@Service
public class ActiveAgentService {

    private final ConversationRepository conversations;
    private final AgentRepository agents;
    private final AgentExecutionTraceRepository traces;
    private final EnvironmentRepository environments;
    private final ProjectRepository projects;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public ActiveAgentService(ConversationRepository conversations, AgentRepository agents,
                              AgentExecutionTraceRepository traces, EnvironmentRepository environments,
                              ProjectRepository projects, AuditService auditService, ObjectMapper objectMapper) {
        this.conversations = conversations;
        this.agents = agents;
        this.traces = traces;
        this.environments = environments;
        this.projects = projects;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /** {@code {id, slug, name}} of an agent; {@code slug}/{@code name} null when the agent is gone. */
    public record AgentRef(UUID id, String slug, String name) {
    }

    public record StackEntryView(AgentRef agent, String reason, AgentRef from, Instant at) {
    }

    /** The response of the active-agent endpoints. {@code stack} is bottom first; empty = root active. */
    public record ActiveAgentView(UUID conversationId, AgentRef rootAgent, AgentRef activeAgent, List<StackEntryView> stack) {
    }

    public ActiveAgentView view(UUID conversationId) {
        ConversationEntity conversation = require(conversationId);
        return toView(conversation, stack(conversation));
    }

    /**
     * Pops the stack to the root agent. Records an {@code AGENT_RETURN} trace ({@code reset: true}) and a
     * {@code conversation.active_agent.reset} audit row. No-op (no trace) when the root is already active.
     */
    public ActiveAgentView reset(UUID conversationId, String actorId) {
        ConversationEntity conversation = require(conversationId);
        List<AgentRouter.StackEntry> before = stack(conversation);
        if (!before.isEmpty()) {
            UUID from = AgentRouter.activeAgent(before, conversation.getAgentId());
            write(conversationId, List.of());
            ObjectNode output = objectMapper.createObjectNode();
            output.put("fromAgentId", from.toString());
            output.put("toAgentId", conversation.getAgentId().toString());
            output.put("reset", true);
            output.put("actor", actorId);
            traces.save(AgentExecutionTraceEntity.builder()
                    .conversationId(conversationId)
                    .agentId(from)
                    .spanType(SpanType.AGENT_RETURN)
                    .input(output)
                    .output(output)
                    .startedAt(Instant.now())
                    .build());
            environments.findById(conversation.getEnvironmentId()).ifPresent(environment ->
                    projects.findById(environment.getProjectId()).ifPresent(project ->
                            auditService.record(ActorType.USER, actorId, "conversation.active_agent.reset", "conversation",
                                    conversationId, objectMapper.valueToTree(Map.of("activeAgentId", from.toString())),
                                    objectMapper.valueToTree(Map.of("activeAgentId", conversation.getAgentId().toString())),
                                    null, null, project.getOrganizationId(), project.getId(), environment.getId())));
        }
        return toView(require(conversationId), List.of());
    }

    /**
     * The conversation's stack, with entries whose agent no longer exists in the conversation's
     * environment dropped (and everything above them — the chain is broken there).
     */
    public List<AgentRouter.StackEntry> stack(ConversationEntity conversation) {
        List<AgentRouter.StackEntry> parsed = parse(conversation.getActiveAgentStack());
        List<AgentRouter.StackEntry> valid = new ArrayList<>();
        for (AgentRouter.StackEntry entry : parsed) {
            Optional<AgentEntity> agent = agents.findById(entry.agentId());
            if (agent.isEmpty() || !agent.get().getEnvironmentId().equals(conversation.getEnvironmentId())) {
                break;
            }
            valid.add(entry);
        }
        return valid;
    }

    public void write(UUID conversationId, List<AgentRouter.StackEntry> stack) {
        conversations.findById(conversationId).ifPresent(c -> {
            c.setActiveAgentStack(stack == null || stack.isEmpty() ? null : toJson(stack));
            conversations.save(c);
        });
    }

    public AgentRef ref(UUID agentId) {
        if (agentId == null) {
            return null;
        }
        return agents.findById(agentId)
                .map(a -> new AgentRef(a.getId(), a.getSlug(), a.getName()))
                .orElse(new AgentRef(agentId, null, null));
    }

    List<AgentRouter.StackEntry> parse(JsonNode node) {
        List<AgentRouter.StackEntry> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode item : node) {
            UUID agentId = uuid(item.get("agentId"));
            if (agentId == null) {
                continue;
            }
            JsonNode at = item.get("at");
            Instant instant = null;
            try {
                instant = at != null && at.isTextual() ? Instant.parse(at.asText()) : null;
            } catch (RuntimeException ignored) {
                // tolerate a malformed timestamp
            }
            JsonNode reason = item.get("reason");
            out.add(new AgentRouter.StackEntry(agentId, reason != null && reason.isTextual() ? reason.asText() : null,
                    uuid(item.get("fromAgentId")), instant));
        }
        return out;
    }

    JsonNode toJson(List<AgentRouter.StackEntry> stack) {
        ArrayNode array = objectMapper.createArrayNode();
        for (AgentRouter.StackEntry entry : stack) {
            ObjectNode item = array.addObject();
            item.put("agentId", entry.agentId().toString());
            if (entry.reason() != null) {
                item.put("reason", entry.reason());
            }
            if (entry.fromAgentId() != null) {
                item.put("fromAgentId", entry.fromAgentId().toString());
            }
            if (entry.at() != null) {
                item.put("at", entry.at().toString());
            }
        }
        return array;
    }

    private ActiveAgentView toView(ConversationEntity conversation, List<AgentRouter.StackEntry> stack) {
        List<StackEntryView> entries = stack.stream()
                .map(e -> new StackEntryView(ref(e.agentId()), e.reason(), ref(e.fromAgentId()), e.at()))
                .toList();
        return new ActiveAgentView(conversation.getId(), ref(conversation.getAgentId()),
                ref(AgentRouter.activeAgent(stack, conversation.getAgentId())), entries);
    }

    private ConversationEntity require(UUID conversationId) {
        return conversations.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found: " + conversationId));
    }

    private static UUID uuid(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        try {
            return UUID.fromString(node.asText());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
