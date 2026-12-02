package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.RuntimeFileEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RuntimeFileRepository extends JpaRepository<RuntimeFileEntity, UUID> {

    Optional<RuntimeFileEntity> findByToken(String token);

    List<RuntimeFileEntity> findTop200ByExpiresAtLessThanEqual(Instant now);

    /** Files expire with their session. */
    @Transactional
    @Modifying
    @Query(value = "UPDATE runtime_files SET expires_at = LEAST(expires_at, :now) WHERE session_id = :sessionId",
            nativeQuery = true)
    int expireForSession(@Param("sessionId") UUID sessionId, @Param("now") Instant now);
}
