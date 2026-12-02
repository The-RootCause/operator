package com.platform.application.agent;

import java.util.Optional;
import java.util.UUID;

/**
 * Resolves a model config reference written in an agent's {@code runtime} options (today:
 * {@code runtime.guardrails.grounding.modelConfigId}) to the id of a <b>chat-capable model config usable
 * in the agent's project</b> (a project config, or a platform-wide one). Empty = not such a model.
 *
 * <p>The reference is an id; an implementation may also accept other stable references (e.g. a model
 * config slug) — callers only ever see the resolved id, which is what gets stored.
 */
@FunctionalInterface
public interface ModelConfigRefResolver {

    Optional<UUID> resolveChatModel(String reference, UUID projectId);
}
