package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ConversationLoadedSkillEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ConversationLoadedSkillRepository
        extends JpaRepository<ConversationLoadedSkillEntity, ConversationLoadedSkillEntity.Key> {

    List<ConversationLoadedSkillEntity> findById_ConversationIdOrderByLoadedAtAsc(UUID conversationId);
}
