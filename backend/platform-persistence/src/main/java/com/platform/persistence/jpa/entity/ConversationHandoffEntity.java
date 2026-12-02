package com.platform.persistence.jpa.entity;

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

import java.time.Instant;
import java.util.UUID;

/**
 * One human handoff of a conversation ({@code V8_2__handoff.sql}). {@code status} is
 * {@code REQUESTED | ACTIVE | ENDED | FAILED}; at most one REQUESTED/ACTIVE row per conversation.
 */
@Entity
@Table(name = "conversation_handoffs")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationHandoffEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Column(name = "integration_id")
    private UUID integrationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "external_conversation_id")
    private String externalConversationId;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "trigger_source", nullable = false, length = 20)
    private String triggerSource;

    @Column(name = "queue_id")
    private String queueId;

    private String reason;

    private String summary;

    @Column(name = "agent_external_id")
    private String agentExternalId;

    @Column(name = "agent_name")
    private String agentName;

    @Column(name = "agent_avatar_url")
    private String agentAvatarUrl;

    @Column(name = "end_reason")
    private String endReason;

    @Column(name = "last_error")
    private String lastError;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;
}
