package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ModelConnectionEnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEnvironmentId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ModelConnectionEnvironmentRepository
        extends JpaRepository<ModelConnectionEnvironmentEntity, ModelConnectionEnvironmentId> {

    List<ModelConnectionEnvironmentEntity> findById_ModelConnectionId(UUID modelConnectionId);

    void deleteById_ModelConnectionId(UUID modelConnectionId);
}
