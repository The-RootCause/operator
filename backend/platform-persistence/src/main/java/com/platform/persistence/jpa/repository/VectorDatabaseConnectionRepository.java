package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.VectorDatabaseConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VectorDatabaseConnectionRepository extends JpaRepository<VectorDatabaseConnectionEntity, UUID> {

    List<VectorDatabaseConnectionEntity> findByProjectIdOrderByCreatedAtAsc(UUID projectId);

    Optional<VectorDatabaseConnectionEntity> findByProjectIdAndSlug(UUID projectId, String slug);
}
