package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.FunctionRunEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FunctionRunRepository extends JpaRepository<FunctionRunEntity, UUID> {

    List<FunctionRunEntity> findByFunctionIdOrderByStartedAtDesc(UUID functionId, Pageable page);

    List<FunctionRunEntity> findByFunctionIdAndStartedAtBeforeOrderByStartedAtDesc(UUID functionId, Instant before, Pageable page);

    List<FunctionRunEntity> findByConversationIdOrderByStartedAtDesc(UUID conversationId, Pageable page);

    Optional<FunctionRunEntity> findFirstByFunctionIdOrderByStartedAtDesc(UUID functionId);

    @Query(value = "select distinct on (function_id) * from function_runs where function_id in (:ids) "
            + "order by function_id, started_at desc", nativeQuery = true)
    List<FunctionRunEntity> findLatestForFunctions(@Param("ids") Collection<UUID> ids);

    boolean existsByFunctionIdAndConversationIdAndTrigger(UUID functionId, UUID conversationId, String trigger);

    /**
     * Lifecycle idempotency: inserts the run row unless one already exists for
     * (function, conversation, trigger) — the partial unique index {@code uq_function_runs_lifecycle}.
     * Returns 1 when this caller claimed the run, 0 when it already existed.
     */
    @Modifying
    @Transactional
    @Query(value = "insert into function_runs (id, function_id, function_slug, environment_id, conversation_id, "
            + "source_commit_sha, trigger, trigger_reason, params, status, output, steps, error, started_at, finished_at, triggered_by) "
            + "values (:id, :functionId, :slug, :environmentId, :conversationId, :commitSha, :trigger, :reason, "
            + "cast(:params as jsonb), :status, null, '[]'::jsonb, :error, :startedAt, :finishedAt, :triggeredBy) "
            + "on conflict (function_id, conversation_id, trigger) where trigger not in ('manual', 'turn.started') do nothing", nativeQuery = true)
    int insertLifecycleRun(@Param("id") UUID id, @Param("functionId") UUID functionId, @Param("slug") String slug,
                           @Param("environmentId") UUID environmentId, @Param("conversationId") UUID conversationId,
                           @Param("commitSha") String commitSha, @Param("trigger") String trigger,
                           @Param("reason") String reason, @Param("params") String paramsJson,
                           @Param("status") String status, @Param("error") String error,
                           @Param("startedAt") Instant startedAt, @Param("finishedAt") Instant finishedAt,
                           @Param("triggeredBy") String triggeredBy);

    /** Finishes a RUNNING run (no-op, returns 0, when it already finished, e.g. timed out). */
    @Modifying
    @Transactional
    @Query(value = "update function_runs set status = :status, output = cast(:output as jsonb), "
            + "steps = cast(:steps as jsonb), params = cast(:params as jsonb), error = :error, finished_at = :finishedAt "
            + "where id = :id and status = 'RUNNING'", nativeQuery = true)
    int complete(@Param("id") UUID id, @Param("status") String status, @Param("output") String outputJson,
                 @Param("steps") String stepsJson, @Param("params") String paramsJson, @Param("error") String error,
                 @Param("finishedAt") Instant finishedAt);

    @Modifying
    @Transactional
    @Query("update FunctionRunEntity r set r.status = 'FAILED', r.error = :error, r.finishedAt = :now where r.status = 'RUNNING'")
    int failAllRunning(@Param("error") String error, @Param("now") Instant now);
}
