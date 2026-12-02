package com.platform.api.controller;

import com.platform.application.audit.AuditLogEntry;
import com.platform.application.audit.AuditLogQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Thin pass-through to {@link AuditLogQueryService}. Read-only: audit log entries are written
 * internally by {@code AuditService}, never through this REST API.
 */
@RestController
public class AuditLogController {

    private static final int MAX_LIMIT = 1000;

    private final AuditLogQueryService auditLogQueryService;

    public AuditLogController(AuditLogQueryService auditLogQueryService) {
        this.auditLogQueryService = auditLogQueryService;
    }

    /**
     * Newest first. Optional filters, applied in the database before {@code limit}: {@code actorType}
     * ({@code USER|AGENT|SYSTEM|GITHUB}), {@code entityType} (case-insensitive, e.g. {@code tool} or
     * {@code WebhookSubscription}), {@code since} (ISO-8601 instant, inclusive).
     */
    @GetMapping("/api/v1/orgs/{orgId}/audit-log")
    public List<AuditLogEntry> list(
            @PathVariable UUID orgId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String actorType,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) Instant since) {
        int cappedLimit = limit == null ? AuditLogQueryService.DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        return auditLogQueryService.listByOrganization(orgId,
                new AuditLogQueryService.Filter(actorType, entityType, since), cappedLimit);
    }
}
