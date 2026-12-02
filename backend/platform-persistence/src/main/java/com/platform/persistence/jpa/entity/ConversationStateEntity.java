package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * One key/value entry of a conversation's mutable state store — the {@code {{state.*}}} template
 * namespace (read-only for HTTP tools) and the sandboxed JAVASCRIPT tool's
 * {@code state.get(key)}/{@code state.set(key, value)} globals both resolve against this table.
 * Writes made by a JavaScript tool during execution are staged in-memory
 * ({@code com.platform.langchain4j.assembly.JsSandboxToolExecutor}) and only persisted here after
 * the tool call completes successfully, via
 * {@code com.platform.application.variables.ToolVariablesPortImpl}.
 */
@Entity
@Table(name = "conversation_state")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationStateEntity {

    @EmbeddedId
    private ConversationStateId id;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode value;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
