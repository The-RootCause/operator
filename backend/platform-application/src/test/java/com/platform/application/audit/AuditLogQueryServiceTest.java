package com.platform.application.audit;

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
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Locks in the audit log's read-time label resolution (agent actor → agent name, tool/KB entity →
 * slug, with null when the row is gone) and that limit/sort are pushed into the repository query.
 */
class AuditLogQueryServiceTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID ENV_ID = UUID.randomUUID();

    private AuditLogRepository auditLogRepository;
    private AgentRepository agentRepository;
    private ToolRepository toolRepository;
    private KnowledgeBaseRepository knowledgeBaseRepository;
    private EnvironmentRepository environmentRepository;
    private WebhookSubscriptionRepository webhookSubscriptionRepository;
    private OrgSsoProviderRepository ssoProviderRepository;
    private AuditLogQueryService service;

    @BeforeEach
    void setUp() {
        auditLogRepository = mock(AuditLogRepository.class);
        agentRepository = mock(AgentRepository.class);
        toolRepository = mock(ToolRepository.class);
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        environmentRepository = mock(EnvironmentRepository.class);
        webhookSubscriptionRepository = mock(WebhookSubscriptionRepository.class);
        ssoProviderRepository = mock(OrgSsoProviderRepository.class);
        service = new AuditLogQueryService(auditLogRepository, agentRepository, toolRepository, knowledgeBaseRepository,
                environmentRepository, webhookSubscriptionRepository, ssoProviderRepository);
    }

    private static AuditLogEntity row(long id, ActorType actorType, String actorId, String entityType, UUID entityId) {
        return AuditLogEntity.builder()
                .id(id)
                .organizationId(ORG_ID)
                .environmentId(ENV_ID)
                .actorType(actorType)
                .actorId(actorId)
                .action("x")
                .entityType(entityType)
                .entityId(entityId)
                .occurredAt(Instant.now())
                .build();
    }

    @Test
    void resolvesAgentActorAndEntityLabels() {
        UUID agentId = UUID.randomUUID();
        UUID toolId = UUID.randomUUID();
        UUID kbId = UUID.randomUUID();
        UUID goneToolId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        when(agentRepository.findAllById(any())).thenReturn(List.of(
                AgentEntity.builder().id(agentId).slug("support").name("Support agent").build()));
        when(toolRepository.findAllById(any())).thenReturn(List.of(
                ToolEntity.builder().id(toolId).slug("lookup-order").build()));
        when(knowledgeBaseRepository.findAllById(any())).thenReturn(List.of(
                KnowledgeBaseEntity.builder().id(kbId).slug("faq").build()));

        List<AuditLogEntry> entries = service.toEntries(List.of(
                row(1, ActorType.AGENT, agentId.toString(), "conversation", conversationId),
                row(2, ActorType.USER, "u1", "tool", toolId),
                row(3, ActorType.USER, "u1", "knowledgeBase", kbId),
                row(4, ActorType.USER, "u1", "AgentKnowledgeBaseLinks", agentId),
                row(5, ActorType.USER, "u1", "tool", goneToolId)));

        assertThat(entries.get(0).actorLabel()).isEqualTo("Support agent");
        assertThat(entries.get(0).entityLabel()).isNull();
        assertThat(entries.get(0).environmentId()).isEqualTo(ENV_ID);
        assertThat(entries.get(1).actorLabel()).isNull();
        assertThat(entries.get(1).entityLabel()).isEqualTo("lookup-order");
        assertThat(entries.get(2).entityLabel()).isEqualTo("faq");
        assertThat(entries.get(3).entityLabel()).isEqualTo("Support agent");
        assertThat(entries.get(4).entityLabel()).isNull();
    }

    @Test
    void skipsLookupsWhenNothingIsResolvable() {
        service.toEntries(List.of(row(1, ActorType.SYSTEM, "system", "ApiKey", UUID.randomUUID())));
        verify(agentRepository, never()).findAllById(any());
        verify(toolRepository, never()).findAllById(any());
        verify(knowledgeBaseRepository, never()).findAllById(any());
        verify(environmentRepository, never()).findAllById(any());
        verify(webhookSubscriptionRepository, never()).findAllById(any());
        verify(ssoProviderRepository, never()).findAllById(any());
    }

    @Test
    void resolvesEnvironmentWebhookSsoAndSubagentEdgeLabels() {
        ObjectMapper json = new ObjectMapper();
        UUID envId = UUID.randomUUID();
        UUID webhookId = UUID.randomUUID();
        UUID goneWebhookId = UUID.randomUUID();
        UUID ssoId = UUID.randomUUID();
        UUID parentId = UUID.randomUUID();
        UUID childId = UUID.randomUUID();
        when(environmentRepository.findAllById(any())).thenReturn(List.of(
                EnvironmentEntity.builder().id(envId).name("staging").build()));
        when(webhookSubscriptionRepository.findAllById(any())).thenReturn(List.of(
                WebhookSubscriptionEntity.builder().id(webhookId).url("https://httpbin.org/post?x=1").build()));
        when(ssoProviderRepository.findAllById(any())).thenReturn(List.of(
                OrgSsoProviderEntity.builder().id(ssoId).kind("OIDC").issuer("http://localhost:23001/").build()));
        when(agentRepository.findAllById(any())).thenReturn(List.of(
                AgentEntity.builder().id(parentId).slug("oracle").name("Oracle").build(),
                AgentEntity.builder().id(childId).slug("member-agent").name("Member agent").build()));

        AuditLogEntity merge = row(1, ActorType.USER, "u1", "ENVIRONMENT", envId);
        AuditLogEntity webhook = row(2, ActorType.USER, "u1", "WebhookSubscription", webhookId);
        AuditLogEntity deletedWebhook = row(3, ActorType.USER, "u1", "WebhookSubscription", goneWebhookId);
        deletedWebhook.setBefore(json.valueToTree(Map.of("url", "https://hooks.example.com/orders/")));
        AuditLogEntity sso = row(4, ActorType.USER, "u1", "SsoConfig", ssoId);
        AuditLogEntity upsertEdge = row(5, ActorType.USER, "u1", "SubagentEdge", parentId);
        upsertEdge.setAfter(json.valueToTree(Map.of("childAgentId", childId.toString())));
        AuditLogEntity removedEdgeGoneChild = row(6, ActorType.USER, "u1", "SubagentEdge", parentId);
        removedEdgeGoneChild.setBefore(json.valueToTree(Map.of("childAgentId", UUID.randomUUID().toString())));

        List<AuditLogEntry> entries = service.toEntries(
                List.of(merge, webhook, deletedWebhook, sso, upsertEdge, removedEdgeGoneChild));

        assertThat(entries.get(0).entityLabel()).isEqualTo("staging");
        assertThat(entries.get(1).entityLabel()).isEqualTo("httpbin.org/post");
        assertThat(entries.get(2).entityLabel()).isEqualTo("hooks.example.com/orders");
        assertThat(entries.get(3).entityLabel()).isEqualTo("OIDC · localhost:23001");
        assertThat(entries.get(4).entityLabel()).isEqualTo("Oracle → Member agent");
        assertThat(entries.get(5).entityLabel()).isEqualTo("Oracle");
    }

    @Test
    void ssoLabelFallsBackToTheAuditSnapshotWhenTheProviderIsGone() {
        AuditLogEntity sso = row(1, ActorType.USER, "u1", "SsoConfig", UUID.randomUUID());
        sso.setAfter(new ObjectMapper().valueToTree(Map.of("kind", "OIDC", "issuer", "https://sso.example.com")));
        assertThat(service.toEntries(List.of(sso)).get(0).entityLabel()).isEqualTo("OIDC · sso.example.com");
    }

    @Test
    @SuppressWarnings("unchecked")
    void pushesLimitAndNewestFirstSortIntoTheQuery() {
        when(auditLogRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        service.listByOrganization(ORG_ID, new AuditLogQueryService.Filter("agent", "tool", Instant.now()), 50);

        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(auditLogRepository).findAll(any(Specification.class), page.capture());
        assertThat(page.getValue().getPageSize()).isEqualTo(50);
        assertThat(page.getValue().getSort().getOrderFor("occurredAt").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void rejectsUnknownActorType() {
        assertThatThrownBy(() -> service.listByOrganization(ORG_ID,
                new AuditLogQueryService.Filter("robot", null, null), 10))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
