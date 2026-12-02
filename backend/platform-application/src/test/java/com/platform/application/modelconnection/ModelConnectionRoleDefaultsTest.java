package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.modelconnection.ModelConnectionDtos.DeleteImpact;
import com.platform.application.modelconnection.ModelConnectionDtos.RoleSuccessor;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_CHAT;
import static com.platform.application.modelconnection.ModelConnectionService.ROLE_DEFAULT_EMBEDDING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A new connection must not silently take the project default, and deleting the default's
 * connection must hand the role to another healthy, kind-matching model, or leave it unset.
 */
class ModelConnectionRoleDefaultsTest {

    private final UUID projectId = UUID.randomUUID();
    private ModelConfigRepository configs;
    private ModelConnectionRepository connections;
    private ModelConnectionRoles roles;
    private ModelConnectionService service;
    private final List<ModelConfigEntity> rows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        configs = mock(ModelConfigRepository.class);
        connections = mock(ModelConnectionRepository.class);
        when(configs.findByProjectId(projectId)).thenAnswer(inv -> List.copyOf(rows));
        when(configs.findByProjectIdAndRole(any(), any())).thenAnswer(inv -> rows.stream()
                .filter(mc -> inv.getArgument(1).equals(mc.getRole())).toList());
        ModelConnectionFixture fixture = new ModelConnectionFixture(connections, configs, mock(ProjectRepository.class));
        roles = fixture.roles;
        service = fixture.service;
    }

    @Test
    void aNewConnectionDoesNotTakeAnExistingDefault() {
        ModelConfigEntity existing = row(UUID.randomUUID(), "llama3.3", "CHAT", ROLE_DEFAULT_CHAT);
        ModelConfigEntity fresh = row(UUID.randomUUID(), "qwen2.5:3b", "CHAT", null);

        roles.fillRoleIfVacant(projectId, List.of(fresh), Set.of(), ROLE_DEFAULT_CHAT);

        assertThat(fresh.getRole()).isNull();
        assertThat(existing.getRole()).isEqualTo(ROLE_DEFAULT_CHAT);
        verify(configs, never()).save(fresh);
    }

    @Test
    void theFirstConnectionBecomesTheDefaultWhenNoneExists() {
        ModelConfigEntity embedding = row(UUID.randomUUID(), "nomic-embed-text", "EMBEDDING", null);
        ModelConfigEntity chat = row(UUID.randomUUID(), "llama3.3", "CHAT_TOOLS", null);

        roles.fillRoleIfVacant(projectId, List.of(embedding, chat), Set.of(), ROLE_DEFAULT_CHAT);
        roles.fillRoleIfVacant(projectId, List.of(embedding, chat), Set.of(), ROLE_DEFAULT_EMBEDDING);

        assertThat(chat.getRole()).isEqualTo(ROLE_DEFAULT_CHAT);
        assertThat(embedding.getRole()).isEqualTo(ROLE_DEFAULT_EMBEDDING);
    }

    @Test
    void aHolderThatIsBeingRemovedDoesNotCount() {
        ModelConfigEntity removed = row(UUID.randomUUID(), "old", "CHAT", ROLE_DEFAULT_CHAT);
        ModelConfigEntity kept = row(UUID.randomUUID(), "new", "CHAT", null);

        roles.fillRoleIfVacant(projectId, List.of(kept), Set.of(removed.getId()), ROLE_DEFAULT_CHAT);

        assertThat(kept.getRole()).isEqualTo(ROLE_DEFAULT_CHAT);
    }

    @Test
    void deletingTheDefaultHandsItToTheOldestHealthyConnection() {
        ModelConnectionEntity deleted = deletedConnection("OLLAMA");
        UUID older = connection(Instant.parse("2026-01-01T00:00:00Z"), "OPENAI", "PASSED");
        UUID newer = connection(Instant.parse("2026-06-01T00:00:00Z"), "OPENAI", "PASSED");
        ModelConfigEntity gone = row(deleted.getId(), "llama3.3", "CHAT", ROLE_DEFAULT_CHAT);
        ModelConfigEntity goneEmbedding = row(deleted.getId(), "nomic-embed-text", "EMBEDDING", ROLE_DEFAULT_EMBEDDING);
        rows.remove(gone);
        rows.remove(goneEmbedding);
        ModelConfigEntity newerChat = row(newer, "gpt-4.1", "CHAT", null);
        ModelConfigEntity olderEmbedding = row(older, "text-embedding-3-small", "EMBEDDING", null);
        ModelConfigEntity olderChat = row(older, "qwen2.5:3b", "CHAT", null);

        Map<String, Optional<ModelConfigEntity>> reassigned =
                roles.reassignVacatedRoles(projectId, deleted, List.of(gone, goneEmbedding));

        assertThat(reassigned).containsEntry(ROLE_DEFAULT_CHAT, Optional.of(olderChat))
                .containsEntry(ROLE_DEFAULT_EMBEDDING, Optional.of(olderEmbedding));
        assertThat(olderChat.getRole()).isEqualTo(ROLE_DEFAULT_CHAT);
        assertThat(newerChat.getRole()).isNull();
        assertThat(olderEmbedding.getRole()).isEqualTo(ROLE_DEFAULT_EMBEDDING);
    }

    /** The round-2 repro — the only other models' connections fail (401 / no key). */
    @Test
    void aDefaultNeverMovesOntoAFailingOrUntestedConnection() {
        ModelConnectionEntity deleted = deletedConnection("OLLAMA");
        UUID failing = connection(Instant.parse("2026-01-01T00:00:00Z"), "OPENAI", "FAILED");
        UUID untested = connection(Instant.parse("2026-02-01T00:00:00Z"), "OPENAI_COMPATIBLE", null);
        ModelConfigEntity gone = row(deleted.getId(), "qwen2.5:3b", "CHAT", ROLE_DEFAULT_CHAT);
        ModelConfigEntity goneEmbedding = row(deleted.getId(), "nomic-embed-text", "EMBEDDING", ROLE_DEFAULT_EMBEDDING);
        rows.remove(gone);
        rows.remove(goneEmbedding);
        ModelConfigEntity broken = row(failing, "gpt-4o-mini", "CHAT_TOOLS", null);
        ModelConfigEntity mock = row(untested, "text-embedding-3-small", "EMBEDDING", null);
        // A model with no connection at all (platform-wide/unwrapped) has no test either.
        ModelConfigEntity loose = row(null, "llama3.3", "CHAT", null);

        Map<String, Optional<ModelConfigEntity>> reassigned =
                roles.reassignVacatedRoles(projectId, deleted, List.of(gone, goneEmbedding));

        assertThat(reassigned).containsEntry(ROLE_DEFAULT_CHAT, Optional.empty())
                .containsEntry(ROLE_DEFAULT_EMBEDDING, Optional.empty());
        assertThat(broken.getRole()).isNull();
        assertThat(mock.getRole()).isNull();
        assertThat(loose.getRole()).isNull();
        verify(configs, never()).save(any());
    }

    @Test
    void theSameProviderIsPreferredThenTheSameKind() {
        ModelConnectionEntity deleted = deletedConnection("OLLAMA");
        UUID otherProvider = connection(Instant.parse("2025-01-01T00:00:00Z"), "OPENAI", "PASSED");
        UUID sameProvider = connection(Instant.parse("2026-06-01T00:00:00Z"), "OLLAMA", "PASSED");
        ModelConfigEntity gone = row(deleted.getId(), "llama3.3", "CHAT_TOOLS", ROLE_DEFAULT_CHAT);
        rows.remove(gone);
        row(otherProvider, "gpt-4.1", "CHAT_TOOLS", null);
        ModelConfigEntity sameProviderPlain = row(sameProvider, "a-plain", "CHAT", null);
        ModelConfigEntity sameProviderTools = row(sameProvider, "z-tools", "CHAT_TOOLS", null);

        assertThat(roles.reassignVacatedRoles(projectId, deleted, List.of(gone)))
                .containsEntry(ROLE_DEFAULT_CHAT, Optional.of(sameProviderTools));
        assertThat(sameProviderPlain.getRole()).isNull();
    }

    @Test
    void deleteImpactNamesTheSuccessorWithoutChangingAnything() {
        ModelConnectionEntity deleted = deletedConnection("OLLAMA");
        when(connections.findById(deleted.getId())).thenReturn(Optional.of(deleted));
        UUID healthy = connection(Instant.parse("2026-01-01T00:00:00Z"), "OPENAI", "PASSED");
        ModelConfigEntity holder = row(deleted.getId(), "qwen2.5:3b", "CHAT", ROLE_DEFAULT_CHAT);
        row(deleted.getId(), "nomic-embed-text", "EMBEDDING", ROLE_DEFAULT_EMBEDDING);
        ModelConfigEntity next = row(healthy, "gpt-4.1", "CHAT", null);
        when(configs.findByModelConnectionId(deleted.getId())).thenAnswer(inv -> rows.stream()
                .filter(mc -> deleted.getId().equals(mc.getModelConnectionId())).toList());

        DeleteImpact impact = service.deleteImpact(deleted.getId());

        assertThat(impact.roles()).containsExactly(
                new RoleSuccessor(ROLE_DEFAULT_CHAT, next.getId(), "gpt-4.1", healthy, "conn-" + healthy, "OPENAI"),
                new RoleSuccessor(ROLE_DEFAULT_EMBEDDING, null, null, null, null, null));
        assertThat(next.getRole()).isNull();
        assertThat(holder.getRole()).isEqualTo(ROLE_DEFAULT_CHAT);
    }

    @Test
    void deletingTheOnlyConnectionLeavesNoDefault() {
        ModelConnectionEntity deleted = deletedConnection("OLLAMA");
        ModelConfigEntity gone = row(deleted.getId(), "llama3.3", "CHAT", ROLE_DEFAULT_CHAT);
        rows.remove(gone);
        // An embedding model can never become the default chat model.
        row(connection(Instant.now(), "OLLAMA", "PASSED"), "nomic-embed-text", "EMBEDDING", ROLE_DEFAULT_EMBEDDING);

        assertThat(roles.reassignVacatedRoles(projectId, deleted, List.of(gone)))
                .containsEntry(ROLE_DEFAULT_CHAT, Optional.empty());
        assertThat(new ModelRoleDefaults(configs).defaultChatModelConfigId(projectId)).isEmpty();
    }

    @Test
    void deletingANonDefaultConnectionChangesNothing() {
        ModelConnectionEntity deleted = deletedConnection("OLLAMA");
        ModelConfigEntity gone = row(deleted.getId(), "qwen2.5:3b", "CHAT", null);
        rows.remove(gone);
        ModelConfigEntity other = row(connection(Instant.now(), "OLLAMA", "PASSED"), "llama3.3", "CHAT", null);

        assertThat(roles.reassignVacatedRoles(projectId, deleted, List.of(gone))).isEmpty();
        assertThat(other.getRole()).isNull();
    }

    @Test
    void embeddingRolesOnlyGoToEmbeddingModels() {
        ModelConfigEntity chat = ModelConfigEntity.builder().kind("CHAT").provider(Provider.OPENAI).build();
        ModelConfigEntity embedding = ModelConfigEntity.builder().kind("EMBEDDING").provider(Provider.OPENAI).build();
        ModelConfigEntity legacy = ModelConfigEntity.builder().provider(Provider.OPENAI).build();
        assertThat(ModelConnectionRoles.eligibleFor(chat, ROLE_DEFAULT_CHAT)).isTrue();
        assertThat(ModelConnectionRoles.eligibleFor(legacy, ROLE_DEFAULT_CHAT)).isTrue();
        assertThat(ModelConnectionRoles.eligibleFor(embedding, ROLE_DEFAULT_CHAT)).isFalse();
        assertThat(ModelConnectionRoles.eligibleFor(embedding, ROLE_DEFAULT_EMBEDDING)).isTrue();
        assertThat(ModelConnectionRoles.eligibleFor(chat, ROLE_DEFAULT_EMBEDDING)).isFalse();
    }

    // ---------------------------------------------------------------------------------------------

    private ModelConfigEntity row(UUID connectionId, String model, String kind, String role) {
        ModelConfigEntity mc = ModelConfigEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .provider(Provider.OPENAI_COMPATIBLE)
                .modelName(model)
                .kind(kind)
                .role(role)
                .modelConnectionId(connectionId)
                .build();
        rows.add(mc);
        return mc;
    }

    private UUID connection(Instant createdAt, String provider, String lastTestStatus) {
        UUID id = UUID.randomUUID();
        ObjectNode lastTest = null;
        if (lastTestStatus != null) {
            lastTest = new ObjectMapper().createObjectNode().put("status", lastTestStatus);
        }
        ModelConnectionEntity c = ModelConnectionEntity.builder().id(id).projectId(projectId).createdAt(createdAt)
                .provider(provider).name("conn-" + id).lastTest(lastTest).build();
        when(connections.findById(id)).thenReturn(Optional.of(c));
        return id;
    }

    private ModelConnectionEntity deletedConnection(String provider) {
        return ModelConnectionEntity.builder().id(UUID.randomUUID()).projectId(projectId).provider(provider)
                .name("deleted").createdAt(Instant.parse("2026-03-01T00:00:00Z")).build();
    }
}
