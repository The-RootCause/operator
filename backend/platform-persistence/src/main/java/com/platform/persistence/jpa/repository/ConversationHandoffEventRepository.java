package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ConversationHandoffEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ConversationHandoffEventRepository extends JpaRepository<ConversationHandoffEventEntity, UUID> {

    List<ConversationHandoffEventEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);
}
