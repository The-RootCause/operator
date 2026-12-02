package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.HandoffIntegrationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface HandoffIntegrationRepository extends JpaRepository<HandoffIntegrationEntity, UUID> {

    List<HandoffIntegrationEntity> findByProjectIdOrderByCreatedAtAsc(UUID projectId);

    Optional<HandoffIntegrationEntity> findFirstByProjectIdAndEnabledTrue(UUID projectId);

    boolean existsByProjectIdAndName(UUID projectId, String name);
}
