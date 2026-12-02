package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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

@Entity
@Table(name = "conversations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "agent_id", nullable = false)
    private UUID agentId;

    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    @Column(name = "principal_id", nullable = false)
    private String principalId;

    @Column(nullable = false, length = 20)
    private String status;

    /** See {@link ConversationTurnState}'s own javadoc for the full state machine. */
    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "current_state", nullable = false, length = 20)
    private ConversationTurnState currentState = ConversationTurnState.IDLE;

    /** Generic scaffold for a future non-participating writer (e.g. an intent classifier) — see {@code V1__init.sql}. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private JsonNode metadata;

    /**
     * Transferred-to agents, bottom first ({@code [{agentId, reason, fromAgentId, at}]}); null or empty
     * means the root agent ({@link #agentId}) is active. See {@code ActiveAgentService}.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "active_agent_stack", columnDefinition = "jsonb")
    private JsonNode activeAgentStack;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** Replay clock pin: what the conversation clock reads at {@code createdAt}; null = wall clock. See {@code V11_2__conversation_clock.sql}. */
    @Column(name = "clock_override")
    private Instant clockOverride;

    /** Replay clock pin: true = the conversation clock does not advance. */
    @Builder.Default
    @Column(name = "clock_frozen", nullable = false)
    private boolean clockFrozen = false;
}
