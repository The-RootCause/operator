package com.platform.persistence.jpa.repository;

import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.ToolEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ToolRepository extends JpaRepository<ToolEntity, UUID> {

    List<ToolEntity> findByEnvironmentId(UUID environmentId);

    Optional<ToolEntity> findByEnvironmentIdAndSlug(UUID environmentId, String slug);

    Optional<ToolEntity> findByEnvironmentIdAndFilePath(UUID environmentId, String filePath);

    long countByEnvironmentIdAndSyncStatus(UUID environmentId, SyncStatus syncStatus);
}
