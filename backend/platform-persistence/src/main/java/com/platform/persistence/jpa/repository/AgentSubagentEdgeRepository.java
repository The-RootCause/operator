package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AgentSubagentEdgeRepository extends JpaRepository<AgentSubagentEdgeEntity, AgentSubagentEdgeId> {

    List<AgentSubagentEdgeEntity> findById_ParentAgentId(UUID parentAgentId);

    List<AgentSubagentEdgeEntity> findById_ChildAgentId(UUID childAgentId);

    List<AgentSubagentEdgeEntity> findById_ChildAgentIdIn(List<UUID> childAgentIds);
}
