package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface ConversationMessageRepository extends JpaRepository<ConversationMessageEntity, UUID> {

    List<ConversationMessageEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    /**
     * User turns the AI has received: {@code role = 'user'} messages, excluding messages relayed to a
     * human agent during a handoff ({@code metadata.handoff.relayed}). Backs {@code system.turn}; one
     * row per user message, so agent hops/delegations within a turn never inflate it.
     */
    @Query(value = "SELECT count(*) FROM conversation_messages WHERE conversation_id = :conversationId AND role = 'user'"
            + " AND COALESCE(metadata -> 'handoff' ->> 'relayed', 'false') <> 'true'", nativeQuery = true)
    long countUserTurns(@Param("conversationId") UUID conversationId);
}
