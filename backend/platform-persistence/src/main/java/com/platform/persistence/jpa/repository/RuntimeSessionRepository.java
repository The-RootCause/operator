package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.RuntimeSessionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RuntimeSessionRepository extends JpaRepository<RuntimeSessionEntity, UUID> {

    Optional<RuntimeSessionEntity> findBySessionKeyHash(String sessionKeyHash);

    List<RuntimeSessionEntity> findByConversationId(UUID conversationId);

    /**
     * Atomically ends the live session(s) of one (project, environment, user), returning the ids
     * this call actually ended — an instance that loses the race gets nothing back, so exactly one
     * caller emits the {@code runtime.session.end} webhook. {@code reason} is applied to rows that
     * have not expired yet; already-expired ones end as {@code timeout}.
     */
    @Transactional
    @Query(value = """
            UPDATE runtime_sessions SET ended_at = :now,
                   end_reason = CASE WHEN expires_at <= :now THEN 'timeout' ELSE :reason END
            WHERE project_id = :projectId AND environment_id = :environmentId AND user_id = :userId
              AND ended_at IS NULL
            RETURNING id
            """, nativeQuery = true)
    List<UUID> endLiveForUser(@Param("projectId") UUID projectId, @Param("environmentId") UUID environmentId,
                              @Param("userId") String userId, @Param("reason") String reason, @Param("now") Instant now);

    /** Atomically ends one live session; {@code 1} if this call ended it, {@code 0} if it was already ended. */
    @Transactional
    @Modifying
    @Query(value = """
            UPDATE runtime_sessions SET ended_at = :now, end_reason = :reason
            WHERE id = :id AND ended_at IS NULL
            """, nativeQuery = true)
    int endIfLive(@Param("id") UUID id, @Param("reason") String reason, @Param("now") Instant now);

    /**
     * Claims up to {@code limit} expired live sessions and ends them as {@code timeout}, returning
     * the claimed ids. {@code FOR UPDATE SKIP LOCKED} keeps concurrent sweepers on several backend
     * instances from claiming the same row (no external lock needed).
     */
    @Transactional
    @Query(value = """
            UPDATE runtime_sessions SET ended_at = :now, end_reason = 'timeout'
            WHERE id IN (SELECT id FROM runtime_sessions
                         WHERE ended_at IS NULL AND expires_at <= :now
                         ORDER BY expires_at LIMIT :limit FOR UPDATE SKIP LOCKED)
            RETURNING id
            """, nativeQuery = true)
    List<UUID> claimExpired(@Param("now") Instant now, @Param("limit") int limit);

    /** Sliding expiry touch; {@code 0} when the session already ended or expired. */
    @Transactional
    @Modifying
    @Query(value = """
            UPDATE runtime_sessions SET last_active_at = :now, expires_at = :expiresAt
            WHERE id = :id AND ended_at IS NULL AND expires_at > :now
            """, nativeQuery = true)
    int touch(@Param("id") UUID id, @Param("now") Instant now, @Param("expiresAt") Instant expiresAt);

    /** Marks the session launched; {@code 1} only for the first launch (409 otherwise). */
    @Transactional
    @Modifying
    @Query(value = "UPDATE runtime_sessions SET launched = true WHERE id = :id AND launched = false", nativeQuery = true)
    int markLaunched(@Param("id") UUID id);
}
