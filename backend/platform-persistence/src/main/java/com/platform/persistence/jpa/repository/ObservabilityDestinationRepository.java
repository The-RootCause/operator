package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ObservabilityDestinationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ObservabilityDestinationRepository extends JpaRepository<ObservabilityDestinationEntity, UUID> {

    List<ObservabilityDestinationEntity> findByProjectIdOrderByCreatedAtAsc(UUID projectId);

    List<ObservabilityDestinationEntity> findByProjectIdAndEnabledTrueOrderByCreatedAtAsc(UUID projectId);

    boolean existsByProjectIdAndName(UUID projectId, String name);

    boolean existsByEnabledTrue();
}
