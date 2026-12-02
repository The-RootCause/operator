package com.platform.persistence.jpa.entity;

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

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "environments")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EnvironmentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false)
    private String name;

    @Column(name = "branch_name", nullable = false)
    private String branchName;

    @Column(name = "is_default", nullable = false)
    private boolean isDefault;

    @Column(name = "protected", nullable = false)
    private boolean isProtected;

    @Enumerated(EnumType.STRING)
    @Column(name = "write_mode", nullable = false, length = 20)
    private WriteMode writeMode;

    @Column(name = "protection_level", nullable = false, length = 50)
    private String protectionLevel;

    @Column(name = "head_commit_sha")
    private String headCommitSha;

    @Column(name = "last_synced_at")
    private Instant lastSyncedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** The designated entry agent for this environment — see {@code V1__init.sql}'s "Environment main/entry agent" section. */
    @Column(name = "main_agent_id")
    private UUID mainAgentId;

    /** The environment this one was forked from — {@code V6_1__environment_fork_lineage.sql}. Null when not forked. */
    @Column(name = "forked_from_environment_id")
    private UUID forkedFromEnvironmentId;
}
