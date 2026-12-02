package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ModelConfigEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ModelConfigRepository extends JpaRepository<ModelConfigEntity, UUID> {

    List<ModelConfigEntity> findByProjectId(UUID projectId);

    /** Platform-wide default model configs (not scoped to any single project). */
    List<ModelConfigEntity> findByProjectIdIsNull();

    List<ModelConfigEntity> findByModelConnectionId(UUID modelConnectionId);

    List<ModelConfigEntity> findByProjectIdAndRole(UUID projectId, String role);

    Optional<ModelConfigEntity> findByProjectIdAndSlug(UUID projectId, String slug);

    Optional<ModelConfigEntity> findByProjectIdIsNullAndSlug(String slug);
}
