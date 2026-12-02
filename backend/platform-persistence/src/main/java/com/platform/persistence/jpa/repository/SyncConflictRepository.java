package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.SyncConflictEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SyncConflictRepository extends JpaRepository<SyncConflictEntity, UUID> {

    List<SyncConflictEntity> findByEnvironmentIdAndStatus(UUID environmentId, String status);

    List<SyncConflictEntity> findByEnvironmentId(UUID environmentId);

    List<SyncConflictEntity> findByEnvironmentIdAndTargetEnvironmentId(UUID environmentId, UUID targetEnvironmentId);

    List<SyncConflictEntity> findByEnvironmentIdAndStatusIn(UUID environmentId, Collection<String> statuses);

    List<SyncConflictEntity> findByTargetEnvironmentIdAndStatusIn(UUID targetEnvironmentId, Collection<String> statuses);
}
