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

/**
 * An environment-scoped <b>declaration</b> of an expected {@code {{state.*}}} key — its type,
 * description, and an optional default value. This is deliberately a different table (and a
 * different concept) from {@link ConversationStateEntity}'s {@code conversation_state}, which is
 * the per-conversation, runtime, mutable key/value store a JAVASCRIPT tool's {@code state.set}
 * actually writes to. This entity backs the declarative registry that was previously missing for
 * {@code state} (unlike {@code vars}/{@code environment_variables} and a tool's own JSON Schema for
 * {@code input}) — see {@code ChatExecutionService.startConversation}, which seeds a new
 * conversation's {@code conversation_state} rows from {@link #defaultValue} where one is set.
 */
@Entity
@Table(name = "state_variable_declarations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StateVariableDeclarationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(nullable = false)
    private String key;

    /** One of {@code STRING}/{@code NUMBER}/{@code BOOLEAN}/{@code OBJECT} — mirrors JSON Schema
     * primitive types, for consistency with how a tool's {@code input} params are typed. */
    @Column(nullable = false)
    private String type;

    @Column
    private String description;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "default_value", columnDefinition = "jsonb")
    private JsonNode defaultValue;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
