package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.StateVariableDeclarationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StateVariableDeclarationRepository extends JpaRepository<StateVariableDeclarationEntity, UUID> {

    List<StateVariableDeclarationEntity> findByEnvironmentId(UUID environmentId);

    Optional<StateVariableDeclarationEntity> findByEnvironmentIdAndKey(UUID environmentId, String key);
}
