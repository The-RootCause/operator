package com.platform.application.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AuditLogEntity;
import com.platform.persistence.jpa.repository.AuditLogRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

/**
 * Thin write wrapper around {@code audit_log} — every other service that needs to leave an audit
 * trail calls {@link #record}. Deliberately dumb: no branching/aggregation logic here, just an
 * insert. Per {@code V1__init.sql}, {@code audit_log} carries no FK constraints on
 * organization/project/environment/entity ids, so rows survive deletion of the things they
 * describe.
 *
 * <p>Every call site runs synchronously on the same thread handling the original authenticated
 * HTTP request, so the acting user's email is resolved here, directly off
 * {@link SecurityContextHolder}, rather than threading a new parameter through every one of the
 * many {@code auditService.record(...)} call sites scattered across the application layer. Only
 * ever resolved for {@link ActorType#USER} rows — an {@code AGENT}/{@code SYSTEM}/{@code GITHUB}
 * actor has no human email, and stays {@code null} there by design.
 */
@Service
public class AuditService {

    private final AuditLogRepository auditLogRepository;

    public AuditService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    public AuditLogEntity record(
            ActorType actorType,
            String actorId,
            String action,
            String entityType,
            UUID entityId,
            JsonNode before,
            JsonNode after,
            String gitCommitSha,
            UUID correlationId,
            UUID orgId,
            UUID projectId,
            UUID envId) {

        String actorEmail = null;
        if (actorType == ActorType.USER) {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            actorEmail = AuthenticatedEmailResolver.resolveEmail(authentication);
        }

        AuditLogEntity entity = AuditLogEntity.builder()
                .organizationId(orgId)
                .projectId(projectId)
                .environmentId(envId)
                .actorType(actorType)
                .actorId(actorId)
                .actorEmail(actorEmail)
                .action(action)
                .entityType(entityType)
                .entityId(entityId)
                .before(before)
                .after(after)
                .gitCommitSha(gitCommitSha)
                .correlationId(correlationId)
                .occurredAt(Instant.now())
                .build();
        return auditLogRepository.save(entity);
    }
}
