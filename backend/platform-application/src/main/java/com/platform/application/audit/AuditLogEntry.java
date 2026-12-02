package com.platform.application.audit;

import com.platform.application.org.OrganizationSummary;
import java.time.Instant;
import java.util.UUID;

/**
 * Lightweight read DTO for {@code audit_log} — see {@link OrganizationSummary}'s javadoc for why
 * we map off the JPA entity rather than return it directly. {@code before}/{@code after} are
 * typed {@code Object} (holding the entity's Jackson {@code JsonNode} as-is) so they serialize as
 * nested JSON on the wire instead of a stringified blob.
 *
 * <p>{@code projectId}/{@code environmentId} are the row's scope columns (null for org-level
 * events). {@code actorLabel}/{@code entityLabel} are human-readable names resolved at read time
 * (agent name for an {@code AGENT} actor; agent name / tool slug / knowledge-base slug for the
 * entity) — null when the referenced row no longer exists or the type isn't resolvable, in which
 * case clients fall back to the snapshot's own {@code name}/{@code slug}.
 */
public record AuditLogEntry(
        Long id,
        String actorType,
        String actorId,
        String actorEmail,
        String action,
        String entityType,
        UUID entityId,
        Object before,
        Object after,
        String gitCommitSha,
        UUID correlationId,
        Instant occurredAt,
        UUID projectId,
        UUID environmentId,
        String actorLabel,
        String entityLabel) {
}
