package com.platform.persistence.jpa.entity;

import com.platform.domain.GitProvider;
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
import lombok.Builder.Default;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "projects")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProjectEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String slug;

    /**
     * Which git hosting API this project's repo lives on. The column itself defaults to
     * {@code 'GITHUB'} (see {@code V1__init.sql}), but Hibernate always sends this field's Java
     * value explicitly on INSERT — a {@code null} here would violate the column's
     * {@code NOT NULL} constraint rather than falling through to the DB default. {@code @Builder
     * .Default} mirrors the column default so {@code ProjectEntity.builder()...build()} without
     * an explicit {@code .gitProvider(...)} call still gets {@link GitProvider#GITHUB}, matching
     * every pre-existing project row.
     */
    @Default
    @Enumerated(EnumType.STRING)
    @Column(name = "git_provider", nullable = false)
    private GitProvider gitProvider = GitProvider.GITHUB;

    /**
     * Repo owner/namespace. Despite the {@code github}-prefixed name (kept for REST wire
     * compatibility — see {@code V1__init.sql}'s comment on this column), this is the generic
     * owner for whichever {@link #gitProvider} this project uses.
     */
    @Column(name = "github_repo_owner")
    private String githubRepoOwner;

    @Column(name = "github_repo_name")
    private String githubRepoName;

    @Column(name = "github_installation_id")
    private Long githubInstallationId;

    /**
     * Inbound Gitea/GitLab push-webhook secret, AES-GCM encrypted + base64 ({@code V12_7}). Null
     * for GitHub/gitless projects and until the hook is registered.
     */
    @Column(name = "git_webhook_secret")
    private String gitWebhookSecret;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /**
     * The project's explicit utility chat model (translation, query rewrite) — null = automatic, the
     * cheapest non-reasoning chat model ({@code V11_4}; {@code UtilityChatModelService}).
     */
    @Column(name = "utility_model_config_id")
    private UUID utilityModelConfigId;
}
