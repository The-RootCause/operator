package com.platform.persistence.jpa.repository;

import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentRepository extends JpaRepository<AgentEntity, UUID> {

    List<AgentEntity> findByEnvironmentId(UUID environmentId);

    Optional<AgentEntity> findByEnvironmentIdAndSlug(UUID environmentId, String slug);

    Optional<AgentEntity> findByEnvironmentIdAndFilePath(UUID environmentId, String filePath);


    long countByEnvironmentIdAndSyncStatus(UUID environmentId, SyncStatus syncStatus);
}
