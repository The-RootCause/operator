package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** One execution of a function (V10_1 {@code function_runs}). Status: RUNNING|SUCCEEDED|FAILED|SKIPPED. */
@Entity
@Table(name = "function_runs")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FunctionRunEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "function_id")
    private UUID functionId;

    @Column(name = "function_slug", nullable = false)
    private String functionSlug;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(name = "conversation_id")
    private UUID conversationId;

    @Column(name = "source_commit_sha")
    private String sourceCommitSha;

    @Column(nullable = false, length = 40)
    private String trigger;

    @Column(name = "trigger_reason")
    private String triggerReason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private JsonNode params;

    @Column(nullable = false, length = 20)
    private String status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode output;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private JsonNode steps;

    private String error;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "triggered_by")
    private String triggeredBy;
}
