package com.platform.langchain4j.routing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Agent;
import com.platform.domain.SubagentEdge;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * The two routing tools of a top-level hop. Both record a {@link TurnRouting.RoutingDecision} through the
 * hop's sink and are registered as <em>immediate-return</em> tools, so the hop ends right after the call
 * (no extra LLM round trip): the text the agent streamed before the call is its preface, and the next
 * agent answers the same user message in the same turn.
 */
public final class RoutingTools {

    private static final ObjectMapper JSON = new ObjectMapper();

    private RoutingTools() {
    }

    public static String transferToolName(Agent child) {
        return TurnRouting.TRANSFER_TOOL_PREFIX + child.slug();
    }

    public static ToolSpecification transferSpecification(Agent child, SubagentEdge edge, String renderedEntryCondition) {
        StringBuilder description = new StringBuilder("Transfer the conversation to the '")
                .append(child.name()).append("' agent: it takes over, answers the user's current message and handles "
                        + "the following messages until it hands the conversation back.");
        if (child.description() != null && !child.description().isBlank()) {
            description.append(' ').append(child.description());
        }
        if (renderedEntryCondition != null && !renderedEntryCondition.isBlank()) {
            description.append(" Transfer when: ").append(renderedEntryCondition);
        }
        return ToolSpecification.builder()
                .name(transferToolName(child))
                .description(description.toString())
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("reason", "Why the conversation is transferred, for the receiving agent")
                        .build())
                .build();
    }

    public static ToolExecutor transferExecutor(Agent child, TurnRouting routing) {
        return (request, memoryId) -> {
            String reason = reason(request);
            routing.sink().accept(new TurnRouting.Transfer(child, reason));
            return "Transferred to " + child.name() + ".";
        };
    }

    public static ToolSpecification returnSpecification(Agent caller) {
        String callerName = caller == null ? "the previous agent" : "'" + caller.name() + "'";
        return ToolSpecification.builder()
                .name(TurnRouting.RETURN_TOOL_NAME)
                .description("Hand the conversation back to " + callerName + " when your part is done or the user "
                        + "asks for something outside your scope.")
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("reason", "A short summary of what you did / why you hand back")
                        .build())
                .build();
    }

    public static ToolExecutor returnExecutor(TurnRouting routing) {
        return (request, memoryId) -> {
            routing.sink().accept(new TurnRouting.Return(reason(request)));
            return "Returned the conversation to the caller.";
        };
    }

    static String reason(ToolExecutionRequest request) {
        try {
            JsonNode args = JSON.readTree(request.arguments() == null || request.arguments().isBlank() ? "{}" : request.arguments());
            JsonNode reason = args.get("reason");
            return reason != null && reason.isTextual() && !reason.asText().isBlank() ? reason.asText().trim() : null;
        } catch (Exception e) {
            return null;
        }
    }
}
