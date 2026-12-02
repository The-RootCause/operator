package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ConversationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConversationRepository extends JpaRepository<ConversationEntity, UUID> {

    List<ConversationEntity> findByAgentId(UUID agentId);

    List<ConversationEntity> findByEnvironmentId(UUID environmentId);

    /**
     * Most-recently-created conversation for a given agent+principal pair. Backs the Voiceflow
     * compatibility endpoint's "one persistent conversation per user per project+environment+agent"
     * model (see {@code com.platform.application.compat.VoiceflowCompatService}) - Voiceflow's
     * {@code userID} path param maps onto {@code principalId} here, and the first {@code launch}/
     * {@code text} call for a given tuple auto-creates the conversation this then finds.
     */
    Optional<ConversationEntity> findFirstByAgentIdAndPrincipalIdOrderByCreatedAtDesc(UUID agentId, String principalId);

    /**
     * Backs both the agent-delete precheck ({@code AgentQueryService.countAgentConversations}, so
     * the frontend can warn "this will also delete N conversations" before the user commits) and
     * the delete's own audit {@code before} payload — deleting an agent cascades
     * ({@code conversations.agent_id ON DELETE CASCADE}) through to its conversation history, so
     * this count is the honest size of that side effect.
     */
    long countByAgentId(UUID agentId);
}
