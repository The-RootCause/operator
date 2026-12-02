package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConversationHandoffRepository extends JpaRepository<ConversationHandoffEntity, UUID> {

    Optional<ConversationHandoffEntity> findFirstByConversationIdAndStatusInOrderByRequestedAtDesc(
            UUID conversationId, Collection<String> statuses);

    boolean existsByConversationIdAndStatusIn(UUID conversationId, Collection<String> statuses);

    Optional<ConversationHandoffEntity> findFirstByIntegrationIdAndExternalConversationIdOrderByRequestedAtDesc(
            UUID integrationId, String externalConversationId);

    List<ConversationHandoffEntity> findByConversationIdOrderByRequestedAtAsc(UUID conversationId);
}
