package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AgentKnowledgeBaseLinkRepository extends JpaRepository<AgentKnowledgeBaseLinkEntity, AgentKnowledgeBaseLinkId> {

    List<AgentKnowledgeBaseLinkEntity> findById_AgentId(UUID agentId);

    List<AgentKnowledgeBaseLinkEntity> findById_KnowledgeBaseId(UUID knowledgeBaseId);

    void deleteById_AgentId(UUID agentId);
}
