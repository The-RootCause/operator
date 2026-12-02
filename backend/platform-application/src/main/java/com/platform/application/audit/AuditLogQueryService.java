package com.platform.application.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AuditLogEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.OrgSsoProviderEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.entity.WebhookSubscriptionEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AuditLogRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.OrgSsoProviderRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.persistence.jpa.repository.WebhookSubscriptionRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Read side of {@code audit_log}: newest-first, limited and optionally filtered in the database
 * (actor type, entity type, time window — see {@link Filter}), mapped to {@link AuditLogEntry} with
 * human-readable actor/entity labels resolved in one batch lookup per referenced table: agents,
 * tools, knowledge bases, environments, webhooks (url host + path), SSO providers
 * ({@code OIDC · issuer-host}), and subagent edges ({@code parent → child}, the child taken from the
 * snapshot's {@code childAgentId}). Webhooks, SSO and subagent edges fall back to the audit
 * snapshot when the live row is gone, so no nameable entity degrades to a bare id.
 */
@Service
public class AuditLogQueryService {

    public static final int DEFAULT_LIMIT = 200;

    /** Which table an entity type's {@code entityId} points into. */
    private enum Kind { AGENT, TOOL, KB, ENVIRONMENT, WEBHOOK, SSO, SUBAGENT_EDGE }

    /**
     * Lower-cased stored entity types → kind. For {@code SubagentEdge} the {@code entityId} is the
     * PARENT agent; the child id is in the snapshot's {@code childAgentId}.
     */
    private static final Map<String, Kind> KIND_BY_ENTITY_TYPE = Map.ofEntries(
            Map.entry("agent", Kind.AGENT),
            Map.entry("agenttoolgrants", Kind.AGENT),
            Map.entry("agentknowledgebaselinks", Kind.AGENT),
            Map.entry("tool", Kind.TOOL),
            Map.entry("knowledgebase", Kind.KB),
            Map.entry("knowledge_base", Kind.KB),
            Map.entry("environment", Kind.ENVIRONMENT),
            Map.entry("webhooksubscription", Kind.WEBHOOK),
            Map.entry("ssoconfig", Kind.SSO),
            Map.entry("subagentedge", Kind.SUBAGENT_EDGE));

    /**
     * Optional DB-side filters; every field may be null (= no filter). {@code entityType} matches
     * case-insensitively, since stored values mix the {@code tool} and {@code WebhookSubscription}
     * conventions. {@code actorType} is the enum name ({@code USER}/{@code AGENT}/{@code SYSTEM}/
     * {@code GITHUB}, case-insensitive) — a String so {@code platform-api} never sees the
     * persistence enum; an unknown value is a 400 ({@link IllegalArgumentException}).
     */
    public record Filter(String actorType, String entityType, Instant since) {
        public static final Filter NONE = new Filter(null, null, null);

        ActorType resolvedActorType() {
            if (actorType == null || actorType.isBlank()) {
                return null;
            }
            try {
                return ActorType.valueOf(actorType.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("actorType must be one of USER, AGENT, SYSTEM, GITHUB");
            }
        }
    }

    private final AuditLogRepository auditLogRepository;
    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final EnvironmentRepository environmentRepository;
    private final WebhookSubscriptionRepository webhookSubscriptionRepository;
    private final OrgSsoProviderRepository ssoProviderRepository;

    public AuditLogQueryService(AuditLogRepository auditLogRepository, AgentRepository agentRepository,
                                ToolRepository toolRepository, KnowledgeBaseRepository knowledgeBaseRepository,
                                EnvironmentRepository environmentRepository,
                                WebhookSubscriptionRepository webhookSubscriptionRepository,
                                OrgSsoProviderRepository ssoProviderRepository) {
        this.auditLogRepository = auditLogRepository;
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.environmentRepository = environmentRepository;
        this.webhookSubscriptionRepository = webhookSubscriptionRepository;
        this.ssoProviderRepository = ssoProviderRepository;
    }

    public List<AuditLogEntry> listByOrganization(UUID organizationId, Integer limit) {
        return listByOrganization(organizationId, Filter.NONE, limit);
    }

    public List<AuditLogEntry> listByOrganization(UUID organizationId, Filter filter, Integer limit) {
        return query("organizationId", organizationId, filter, limit);
    }

    public List<AuditLogEntry> listByEnvironment(UUID environmentId, Integer limit) {
        return query("environmentId", environmentId, Filter.NONE, limit);
    }

    private List<AuditLogEntry> query(String scopeColumn, UUID scopeId, Filter filter, Integer limit) {
        Filter f = filter == null ? Filter.NONE : filter;
        ActorType actorType = f.resolvedActorType();
        Specification<AuditLogEntity> spec = (root, q, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get(scopeColumn), scopeId));
            if (actorType != null) {
                predicates.add(cb.equal(root.get("actorType"), actorType));
            }
            if (f.entityType() != null && !f.entityType().isBlank()) {
                predicates.add(cb.equal(cb.lower(root.get("entityType")),
                        f.entityType().trim().toLowerCase(Locale.ROOT)));
            }
            if (f.since() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), f.since()));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        List<AuditLogEntity> rows = auditLogRepository.findAll(spec,
                PageRequest.of(0, resolveLimit(limit), Sort.by(Sort.Direction.DESC, "occurredAt", "id")))
                .getContent();
        return toEntries(rows);
    }

    private static int resolveLimit(Integer limit) {
        return limit == null || limit <= 0 ? DEFAULT_LIMIT : limit;
    }

    List<AuditLogEntry> toEntries(List<AuditLogEntity> rows) {
        Map<Kind, Set<UUID>> ids = new EnumMap<>(Kind.class);
        for (Kind k : Kind.values()) {
            ids.put(k, new HashSet<>());
        }
        for (AuditLogEntity row : rows) {
            if (row.getActorType() == ActorType.AGENT) {
                UUID actorAgent = parseUuid(row.getActorId());
                if (actorAgent != null) {
                    ids.get(Kind.AGENT).add(actorAgent);
                }
            }
            Kind kind = kindOf(row.getEntityType());
            if (kind == null || row.getEntityId() == null) {
                continue;
            }
            if (kind == Kind.SUBAGENT_EDGE) {
                // Both ends of an edge are agents: the parent is the entity id, the child is in the snapshot.
                ids.get(Kind.AGENT).add(row.getEntityId());
                UUID child = childAgentIdOf(row);
                if (child != null) {
                    ids.get(Kind.AGENT).add(child);
                }
            } else {
                ids.get(kind).add(row.getEntityId());
            }
        }
        Map<UUID, String> agentNames = lookup(ids.get(Kind.AGENT), agentRepository::findAllById, AgentEntity::getId,
                a -> a.getName() != null && !a.getName().isBlank() ? a.getName() : a.getSlug());
        Map<Kind, Map<UUID, String>> labels = new EnumMap<>(Kind.class);
        labels.put(Kind.AGENT, agentNames);
        labels.put(Kind.TOOL, lookup(ids.get(Kind.TOOL), toolRepository::findAllById, ToolEntity::getId,
                ToolEntity::getSlug));
        labels.put(Kind.KB, lookup(ids.get(Kind.KB), knowledgeBaseRepository::findAllById,
                KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getSlug));
        labels.put(Kind.ENVIRONMENT, lookup(ids.get(Kind.ENVIRONMENT), environmentRepository::findAllById,
                EnvironmentEntity::getId, EnvironmentEntity::getName));
        labels.put(Kind.WEBHOOK, lookup(ids.get(Kind.WEBHOOK), webhookSubscriptionRepository::findAllById,
                WebhookSubscriptionEntity::getId, w -> webhookLabel(w.getUrl())));
        labels.put(Kind.SSO, lookup(ids.get(Kind.SSO), ssoProviderRepository::findAllById,
                OrgSsoProviderEntity::getId, p -> ssoLabel(p.getKind(), p.getIssuer())));

        List<AuditLogEntry> out = new ArrayList<>(rows.size());
        for (AuditLogEntity row : rows) {
            String actorLabel = row.getActorType() == ActorType.AGENT
                    ? agentNames.get(parseUuid(row.getActorId())) : null;
            out.add(new AuditLogEntry(
                    row.getId(),
                    row.getActorType() == null ? null : row.getActorType().name(),
                    row.getActorId(),
                    row.getActorEmail(),
                    row.getAction(),
                    row.getEntityType(),
                    row.getEntityId(),
                    row.getBefore(),
                    row.getAfter(),
                    row.getGitCommitSha(),
                    row.getCorrelationId(),
                    row.getOccurredAt(),
                    row.getProjectId(),
                    row.getEnvironmentId(),
                    actorLabel,
                    entityLabel(row, labels)));
        }
        return out;
    }

    /** The live row's label, or (webhook / SSO / subagent edge) the audit snapshot's readable value. */
    private static String entityLabel(AuditLogEntity row, Map<Kind, Map<UUID, String>> labels) {
        Kind kind = kindOf(row.getEntityType());
        if (kind == null || row.getEntityId() == null) {
            return null;
        }
        return switch (kind) {
            case SUBAGENT_EDGE -> {
                Map<UUID, String> agents = labels.get(Kind.AGENT);
                String parent = agents.get(row.getEntityId());
                UUID childId = childAgentIdOf(row);
                String child = childId != null ? agents.get(childId) : null;
                if (child == null) {
                    child = snapshotText(row, "childName", "childSlug");
                }
                if (parent != null && child != null) {
                    yield parent + " → " + child;
                }
                yield parent != null ? parent : child;
            }
            case WEBHOOK -> {
                String live = labels.get(kind).get(row.getEntityId());
                yield live != null ? live : webhookLabel(snapshotText(row, "url"));
            }
            case SSO -> {
                String live = labels.get(kind).get(row.getEntityId());
                yield live != null ? live : ssoLabel(snapshotText(row, "kind"), snapshotText(row, "issuer"));
            }
            default -> labels.get(kind).get(row.getEntityId());
        };
    }

    private static Kind kindOf(String entityType) {
        return entityType == null ? null : KIND_BY_ENTITY_TYPE.get(entityType.toLowerCase(Locale.ROOT));
    }

    private static UUID childAgentIdOf(AuditLogEntity row) {
        return parseUuid(snapshotText(row, "childAgentId"));
    }

    /** First non-blank scalar among {@code fields}, looked up in {@code after} then {@code before}. */
    private static String snapshotText(AuditLogEntity row, String... fields) {
        for (JsonNode snap : new JsonNode[] {row.getAfter(), row.getBefore()}) {
            if (snap == null || !snap.isObject()) {
                continue;
            }
            for (String field : fields) {
                JsonNode v = snap.get(field);
                if (v != null && v.isValueNode() && !v.isNull() && !v.asText().isBlank()) {
                    return v.asText();
                }
            }
        }
        return null;
    }

    /** {@code https://hooks.example.com/orders?x=1} → {@code hooks.example.com/orders}. */
    static String webhookLabel(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.trim();
        try {
            URI uri = URI.create(trimmed);
            if (uri.getHost() == null) {
                return trimmed;
            }
            String host = uri.getPort() > 0 ? uri.getHost() + ":" + uri.getPort() : uri.getHost();
            String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
            return host + path;
        } catch (IllegalArgumentException e) {
            return trimmed;
        }
    }

    /** {@code OIDC} + {@code https://gitea.example.com/} → {@code OIDC · gitea.example.com}. */
    static String ssoLabel(String kind, String issuer) {
        String host = webhookLabel(issuer);
        if (kind == null || kind.isBlank()) {
            return host;
        }
        return host == null ? kind : kind + " · " + host;
    }

    private static <E> Map<UUID, String> lookup(Set<UUID> ids, Function<Set<UUID>, ? extends Iterable<E>> finder,
                                                Function<E, UUID> idOf, Function<E, String> labelOf) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        for (E e : finder.apply(ids)) {
            String label = labelOf.apply(e);
            if (label != null && !label.isBlank()) {
                out.put(idOf.apply(e), label);
            }
        }
        return out;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
