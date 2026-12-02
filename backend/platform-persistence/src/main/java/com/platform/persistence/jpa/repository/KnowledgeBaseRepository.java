package com.platform.persistence.jpa.repository;

import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface KnowledgeBaseRepository extends JpaRepository<KnowledgeBaseEntity, UUID> {

    List<KnowledgeBaseEntity> findByEnvironmentId(UUID environmentId);

    Optional<KnowledgeBaseEntity> findByEnvironmentIdAndSlug(UUID environmentId, String slug);

    Optional<KnowledgeBaseEntity> findByEnvironmentIdAndFilePath(UUID environmentId, String filePath);

    List<KnowledgeBaseEntity> findByVectorDatabaseId(UUID vectorDatabaseId);

    List<KnowledgeBaseEntity> findByEnvironmentIdIn(Collection<UUID> environmentIds);

    long countByEnvironmentIdAndSyncStatus(UUID environmentId, SyncStatus syncStatus);
}
