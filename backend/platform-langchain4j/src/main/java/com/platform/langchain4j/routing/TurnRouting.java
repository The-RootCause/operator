package com.platform.langchain4j.routing;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.Agent;
import com.platform.langchain4j.prompt.PromptSection;

import java.util.List;
import java.util.function.Consumer;

/**
 * Per-hop routing context for a top-level conversation turn (docs/agent-routing.md). Only the
 * conversation's active agent gets one; delegated children never do (they cannot transfer).
 *
 * @param sink                 receives the hop's routing decision from {@code transfer_to_<slug>} /
 *                             {@code return_to_caller}; the first decision of a hop wins
 * @param caller               the agent {@code return_to_caller} goes back to, {@code null} when the
 *                             active agent is the conversation's root (no return tool is offered)
 * @param promptInput          {@code {{input.*}}} for this agent's prompt and direct-tool templates
 *                             (e.g. {@code {"reason": "..."}} after a transfer); may be {@code null}
 * @param conversationSections per-conversation system prompt sections (the transfer/return note)
 */
public record TurnRouting(
        Consumer<RoutingDecision> sink,
        Agent caller,
        JsonNode promptInput,
        List<PromptSection> conversationSections
) {

    public static final String TRANSFER_TOOL_PREFIX = "transfer_to_";
    public static final String RETURN_TOOL_NAME = "return_to_caller";

    public static boolean isRoutingTool(String toolName) {
        return toolName != null && (toolName.startsWith(TRANSFER_TOOL_PREFIX) || RETURN_TOOL_NAME.equals(toolName));
    }

    /** A routing decision taken by the hop's agent. */
    public sealed interface RoutingDecision {
    }

    /** {@code transfer_to_<slug>}: make {@code target} the active agent. */
    public record Transfer(Agent target, String reason) implements RoutingDecision {
    }

    /** {@code return_to_caller}: pop the active agent; the caller resumes. */
    public record Return(String reason) implements RoutingDecision {
    }
}
