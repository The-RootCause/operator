package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.runtime.HandoffPort.HandoffNotConfiguredException;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.assembly.BuiltinToolProvider;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.service.tool.ToolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The built-in {@code request_human_handoff(reason, summary)} tool, offered to an agent's top-level
 * turns when (1) the agent's "Allow human handoff" toggle ({@code agents.allow_human_handoff}) is on,
 * (2) the turn has a real conversation, (3) the project has an enabled handoff integration and
 * (4) the conversation is not already handed over. Injected like {@code delegate_to_*} tools (added
 * to the assembly's tool map, not a {@code Tool} row or grant). Calling it runs
 * {@link HumanHandoffService#startFromTool}; the model gets a short instruction back.
 */
@Component
public class HandoffToolProvider implements BuiltinToolProvider {

    private static final Logger log = LoggerFactory.getLogger(HandoffToolProvider.class);
    public static final String TOOL_NAME = "request_human_handoff";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AgentRepository agentRepository;
    private final ConversationRepository conversationRepository;
    private final EnvironmentRepository environmentRepository;
    private final HumanHandoffService handoffService;

    public HandoffToolProvider(AgentRepository agentRepository, ConversationRepository conversationRepository,
                               EnvironmentRepository environmentRepository, HumanHandoffService handoffService) {
        this.agentRepository = agentRepository;
        this.conversationRepository = conversationRepository;
        this.environmentRepository = environmentRepository;
        this.handoffService = handoffService;
    }

    @Override
    public Map<ToolSpecification, ToolExecutor> toolsFor(AssemblyRequest request) {
        UUID conversationId = request.conversationId();
        if (conversationId == null || request.agent() == null || request.agent().id() == null) {
            return Map.of();
        }
        if (request.executionContext() != null && request.executionContext().delegationDepth() > 0) {
            return Map.of();
        }
        boolean allowed = agentRepository.findById(request.agent().id()).map(a -> a.isAllowHumanHandoff()).orElse(false);
        if (!allowed) {
            return Map.of();
        }
        UUID projectId = conversationRepository.findById(conversationId)
                .flatMap(c -> environmentRepository.findById(c.getEnvironmentId()))
                .map(e -> e.getProjectId())
                .orElse(null);
        if (!handoffService.isConfigured(projectId) || handoffService.isHandedOver(conversationId)) {
            return Map.of();
        }
        return Map.of(specification(), (ToolExecutor) (call, memoryId) -> execute(conversationId, call));
    }

    public static ToolSpecification specification() {
        return ToolSpecification.builder()
                .name(TOOL_NAME)
                .description("Hand the conversation over to a human support agent. Use it when the user asks for a "
                        + "human, or when you cannot help (out of scope, repeated failure, sensitive or urgent issue). "
                        + "After calling it, tell the user briefly that a human agent will take over, and stop "
                        + "trying to solve the request yourself.")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("reason", "Why a human is needed, in one short sentence.")
                        .addStringProperty("summary", "A concise summary of the conversation and the user's request, "
                                + "for the human agent.")
                        .required("reason")
                        .build())
                .build();
    }

    String execute(UUID conversationId, ToolExecutionRequest call) {
        String reason = null;
        String summary = null;
        try {
            JsonNode args = JSON.readTree(call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments());
            reason = HandoffSupport.textOrNull(args.get("reason"));
            summary = HandoffSupport.textOrNull(args.get("summary"));
        } catch (Exception ignored) {
            // malformed arguments: start without them
        }
        try {
            List<Map<String, Object>> traces = handoffService.startFromTool(conversationId, reason, summary);
            boolean failed = traces.stream().anyMatch(t -> "debug".equals(t.get("type")));
            if (failed && !handoffService.isHandedOver(conversationId)) {
                return "The human handoff could not be started. Apologize briefly and keep helping the user yourself.";
            }
            return "Human handoff requested. Tell the user, in one short sentence, that a human agent will join shortly. "
                    + "Do not continue solving the request.";
        } catch (HandoffNotConfiguredException e) {
            return "Human handoff is not available for this project. Keep helping the user yourself.";
        } catch (RuntimeException e) {
            log.error("request_human_handoff failed for conversation {}", conversationId, e);
            return "The human handoff could not be started. Apologize briefly and keep helping the user yourself.";
        }
    }
}
