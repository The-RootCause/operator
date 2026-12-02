package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.SpanType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentExecutionTraceRepository extends JpaRepository<AgentExecutionTraceEntity, UUID> {

    List<AgentExecutionTraceEntity> findByConversationId(UUID conversationId);

    List<AgentExecutionTraceEntity> findByAgentId(UUID agentId);

    List<AgentExecutionTraceEntity> findByParentTraceId(UUID parentTraceId);

    /**
     * The most recently started trace row for a conversation, across every agent/span type —
     * used by {@code ToolVariablesPortImpl.saveConversationState} as a best-effort
     * {@code parentTraceId} for a mid-conversation {@code STATE_UPDATE} row (a {@code JAVASCRIPT}
     * tool's {@code state.set(...)} has no {@code ExecutionContext}/trace-id of its own threaded to
     * it — see that method's javadoc). A heuristic, not a guaranteed-correct parent: in practice
     * turn processing is effectively single-threaded per conversation, so this is "whatever trace
     * is currently open," which is almost always the actually-enclosing one.
     */
    Optional<AgentExecutionTraceEntity> findTopByConversationIdOrderByStartedAtDesc(UUID conversationId);

    /** The latest trace of one span type (e.g. the last {@code STATE_UPDATE}: the transcript state API's {@code updatedAt}). */
    Optional<AgentExecutionTraceEntity> findTopByConversationIdAndSpanTypeOrderByStartedAtDesc(
            UUID conversationId, SpanType spanType);

    /**
     * Backs {@code ToolCallHistoryQueryService} — traces have no {@code environment_id} of their
     * own, so the caller resolves the environment's conversation ids first (via {@code
     * ConversationRepository.findByEnvironmentId}) and passes them here, the same "load the parent
     * scope's ids, then query this table by them" shape {@code EnvironmentLookupImpl} already uses
     * elsewhere in this codebase for a similarly-scoped lookup — adequate at this platform's actual
     * conversation-count scale; a real per-row {@code environment_id} column (with its own index)
     * would be the fix if that ever stops being true.
     */
    List<AgentExecutionTraceEntity> findByConversationIdInAndSpanTypeOrderByStartedAtDesc(
            List<UUID> conversationIds, SpanType spanType);
}
