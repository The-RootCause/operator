package com.platform.persistence.jpa.repository;

import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.FunctionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FunctionRepository extends JpaRepository<FunctionEntity, UUID> {

    List<FunctionEntity> findByEnvironmentId(UUID environmentId);

    Optional<FunctionEntity> findByEnvironmentIdAndSlug(UUID environmentId, String slug);

    Optional<FunctionEntity> findByEnvironmentIdAndFilePath(UUID environmentId, String filePath);

    long countByEnvironmentIdAndSyncStatus(UUID environmentId, SyncStatus syncStatus);
}
