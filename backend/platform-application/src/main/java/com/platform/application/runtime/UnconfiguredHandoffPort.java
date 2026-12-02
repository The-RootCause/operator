package com.platform.application.runtime;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Default {@link HandoffPort} while no handoff integration bean exists (registered by
 * {@link HandoffPortDefaults} with {@code @ConditionalOnMissingBean}): nothing is ever configured or
 * handed over, and every action throws {@link HandoffPort.HandoffNotConfiguredException} (400
 * {@code handoff_not_configured}).
 */
public class UnconfiguredHandoffPort implements HandoffPort {

    private static final String MESSAGE = "This project has no human handoff integration configured.";

    @Override
    public boolean isConfigured(UUID projectId) {
        return false;
    }

    @Override
    public boolean isHandedOver(UUID conversationId) {
        return false;
    }

    @Override
    public List<Map<String, Object>> relayUserInput(UUID conversationId, String turnId, String text,
                                                    List<RuntimeFileRef> files, SessionContext ctx) {
        throw new HandoffNotConfiguredException(MESSAGE);
    }

    @Override
    public List<Map<String, Object>> handleAction(UUID conversationId, String turnId, JsonNode payload, SessionContext ctx) {
        throw new HandoffNotConfiguredException(MESSAGE);
    }

    @Override
    public List<Map<String, Object>> startHandoff(UUID conversationId, String reason, String summary, SessionContext ctx) {
        throw new HandoffNotConfiguredException(MESSAGE);
    }
}
