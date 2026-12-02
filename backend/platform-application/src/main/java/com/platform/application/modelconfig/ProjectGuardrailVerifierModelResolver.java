package com.platform.application.modelconfig;

import com.platform.langchain4j.guardrail.GuardrailVerifierModelResolver;
import dev.langchain4j.model.chat.ChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * The grounding reply check's verifier model (docs/reply-guardrails.md), always inside the agent's
 * project: the configured {@code runtime.guardrails.grounding.modelConfigId} when it is a usable chat
 * model of that project ({@link UtilityChatModelService#chatModel} enforces the project), else the
 * project's utility model (explicit setting, else the cheapest non-reasoning chat model).
 */
@Component
public class ProjectGuardrailVerifierModelResolver implements GuardrailVerifierModelResolver {

    private static final Logger log = LoggerFactory.getLogger(ProjectGuardrailVerifierModelResolver.class);

    private final UtilityChatModelService utilityChatModelService;

    public ProjectGuardrailVerifierModelResolver(UtilityChatModelService utilityChatModelService) {
        this.utilityChatModelService = utilityChatModelService;
    }

    @Override
    public Optional<ChatModel> resolve(UUID environmentId, UUID modelConfigId) {
        if (environmentId == null) {
            return Optional.empty();
        }
        if (modelConfigId != null) {
            Optional<UtilityChatModelService.ResolvedChatModel> named =
                    utilityChatModelService.chatModel(modelConfigId, environmentId);
            if (named.isPresent()) {
                return named.map(UtilityChatModelService.ResolvedChatModel::model);
            }
            log.info("Grounding verifier model {} is not a usable chat model of the agent's project; using the "
                    + "project utility model", modelConfigId);
        }
        return utilityChatModelService.utilityChatModel(environmentId).map(UtilityChatModelService.ResolvedChatModel::model);
    }
}
