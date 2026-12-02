package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.EnvironmentDocumentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EnvironmentDocumentRepository extends JpaRepository<EnvironmentDocumentEntity, EnvironmentDocumentEntity.Key> {

    List<EnvironmentDocumentEntity> findByEnvironmentIdOrderByPath(UUID environmentId);

    Optional<EnvironmentDocumentEntity> findByEnvironmentIdAndPath(UUID environmentId, String path);

    Optional<EnvironmentDocumentEntity> findFirstByBlobShaAndEnvironmentIdIn(String blobSha, Collection<UUID> environmentIds);

    boolean existsByEnvironmentId(UUID environmentId);

    /** Compare-and-swap update: 1 when the stored blob was {@code expectedBlobSha}, else 0. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE EnvironmentDocumentEntity d SET d.content = :content, d.blobSha = :blobSha, d.updatedAt = :now "
            + "WHERE d.environmentId = :environmentId AND d.path = :path AND d.blobSha = :expectedBlobSha")
    int compareAndSet(@Param("environmentId") UUID environmentId, @Param("path") String path,
                      @Param("expectedBlobSha") String expectedBlobSha, @Param("content") String content,
                      @Param("blobSha") String blobSha, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM EnvironmentDocumentEntity d WHERE d.environmentId = :environmentId AND d.path = :path")
    int deleteByEnvironmentIdAndPath(@Param("environmentId") UUID environmentId, @Param("path") String path);
}
