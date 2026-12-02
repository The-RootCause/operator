package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.RuntimeApiKeyEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RuntimeApiKeyRepository extends JpaRepository<RuntimeApiKeyEntity, UUID> {

    List<RuntimeApiKeyEntity> findByProjectId(UUID projectId);

    Optional<RuntimeApiKeyEntity> findByKeyHash(String keyHash);

    /**
     * Sets {@code lastUsedAt = now} unless it was already written at or after {@code notBefore}
     * ({@code now - 1 minute}), so several backend instances still write at most once a minute.
     * Returns the number of rows updated (0 when throttled or the key doesn't exist).
     */
    @Modifying
    @Transactional
    @Query("update RuntimeApiKeyEntity k set k.lastUsedAt = :now "
            + "where k.id = :id and (k.lastUsedAt is null or k.lastUsedAt < :notBefore)")
    int touchLastUsedAt(@Param("id") UUID id, @Param("now") Instant now, @Param("notBefore") Instant notBefore);
}
