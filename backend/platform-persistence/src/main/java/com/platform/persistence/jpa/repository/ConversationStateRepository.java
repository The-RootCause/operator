package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.ConversationStateId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ConversationStateRepository extends JpaRepository<ConversationStateEntity, ConversationStateId> {

    List<ConversationStateEntity> findById_ConversationId(UUID conversationId);
}
