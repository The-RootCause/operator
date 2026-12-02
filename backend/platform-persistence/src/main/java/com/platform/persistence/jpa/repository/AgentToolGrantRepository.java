package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AgentToolGrantRepository extends JpaRepository<AgentToolGrantEntity, AgentToolGrantId> {

    List<AgentToolGrantEntity> findById_AgentId(UUID agentId);

    List<AgentToolGrantEntity> findById_ToolId(UUID toolId);

    void deleteById_AgentId(UUID agentId);
}
