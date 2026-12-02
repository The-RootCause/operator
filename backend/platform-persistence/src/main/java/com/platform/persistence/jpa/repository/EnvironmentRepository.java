package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.EnvironmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EnvironmentRepository extends JpaRepository<EnvironmentEntity, UUID> {

    List<EnvironmentEntity> findByProjectId(UUID projectId);

    Optional<EnvironmentEntity> findByProjectIdAndBranchName(UUID projectId, String branchName);

    /** Environments forked directly from {@code environmentId} (the "has forks" guard on environment delete). */
    List<EnvironmentEntity> findByForkedFromEnvironmentId(UUID environmentId);
}
