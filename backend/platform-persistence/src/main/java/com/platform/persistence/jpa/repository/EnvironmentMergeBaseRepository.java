package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.EnvironmentMergeBaseEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface EnvironmentMergeBaseRepository extends JpaRepository<EnvironmentMergeBaseEntity, EnvironmentMergeBaseEntity.Key> {

    List<EnvironmentMergeBaseEntity> findByChildEnvironmentIdAndParentEnvironmentId(UUID childEnvironmentId, UUID parentEnvironmentId);

    List<EnvironmentMergeBaseEntity> findByChildEnvironmentId(UUID childEnvironmentId);

    List<EnvironmentMergeBaseEntity> findByParentEnvironmentId(UUID parentEnvironmentId);
}
