package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.RerankerConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RerankerConnectionRepository extends JpaRepository<RerankerConnectionEntity, UUID> {

    List<RerankerConnectionEntity> findByProjectIdOrderByCreatedAtAsc(UUID projectId);

    Optional<RerankerConnectionEntity> findByProjectIdAndSlug(UUID projectId, String slug);
}
