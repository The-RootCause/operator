package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EnvironmentVariableRepository extends JpaRepository<EnvironmentVariableEntity, UUID> {

    List<EnvironmentVariableEntity> findByEnvironmentId(UUID environmentId);

    Optional<EnvironmentVariableEntity> findByEnvironmentIdAndKey(UUID environmentId, String key);
}
