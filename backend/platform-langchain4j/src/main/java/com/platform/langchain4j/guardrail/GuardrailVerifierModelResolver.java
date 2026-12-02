package com.platform.langchain4j.guardrail;

import dev.langchain4j.model.chat.ChatModel;

import java.util.Optional;
import java.util.UUID;

/**
 * Picks the chat model the {@code grounding} reply check runs on (docs/reply-guardrails.md), always
 * within the agent's own project: {@code modelConfigId} when it is a usable chat model of that project,
 * else the project's utility model (explicit setting, else the cheapest non-reasoning chat model).
 * Implemented in {@code platform-application} (it needs model configs and credentials); empty =
 * no usable model, and the grounding check fails open.
 */
public interface GuardrailVerifierModelResolver {

    Optional<ChatModel> resolve(UUID environmentId, UUID modelConfigId);
}
