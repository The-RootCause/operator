package com.platform.langchain4j.prompt;

import com.platform.domain.Agent;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;

import java.util.UUID;

/**
 * One agent's contribution to the inherited prompt layers of the agents below it in a delegate/transfer
 * chain: its raw (untemplated) shared instructions and guardrails, plus its inheritance switches.
 * {@link SystemPromptComposer} walks a chain of these, root first.
 */
public record PromptLayer(
        UUID agentId,
        String agentSlug,
        String sharedInstructions,
        String guardrails,
        boolean inheritSharedInstructions,
        boolean inheritGuardrails
) {

    public static PromptLayer of(Agent agent) {
        AgentRuntimeOptions options = AgentRuntimeOptions.lenient(agent.runtime());
        return new PromptLayer(agent.id(), agent.slug(), agent.sharedInstructionsText(), agent.guardrailsText(),
                options.inheritsSharedInstructions(), options.inheritsGuardrails());
    }
}
