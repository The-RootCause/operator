package com.platform.application.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import com.platform.persistence.jpa.entity.StateVariableDeclarationEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.EnvironmentVariableRepository;
import com.platform.persistence.jpa.repository.StateVariableDeclarationRepository;
import com.platform.sync.ParsedStateVariables;
import com.platform.sync.ParsedVariableSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The persistence half of variables.yaml, state/variables.yaml and project.yaml. */
class EnvironmentDeclarationTypesTest {

    private static final UUID ENV = UUID.randomUUID();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void variableSchemaReconcilesKeysAndFlagsButNeverValues() {
        EnvironmentVariableRepository repo = mock(EnvironmentVariableRepository.class);
        AesGcmCipher cipher = mock(AesGcmCipher.class);
        when(cipher.encryptToBase64("plain-value")).thenReturn("cipher-text");
        EnvironmentVariableEntity kept = row("BASE_URL", "https://api.example.test", false);
        EnvironmentVariableEntity flipped = row("TOKEN", "plain-value", false);
        EnvironmentVariableEntity removed = row("OLD", "x", false);
        when(repo.findByEnvironmentId(ENV)).thenReturn(List.of(kept, flipped, removed));
        List<EnvironmentVariableEntity> saved = new ArrayList<>();
        when(repo.save(any())).thenAnswer(inv -> { saved.add(inv.getArgument(0)); return inv.getArgument(0); });

        Map<String, ParsedVariableSchema.Declaration> declared = new LinkedHashMap<>();
        declared.put("BASE_URL", new ParsedVariableSchema.Declaration("string", false, null));
        declared.put("TOKEN", new ParsedVariableSchema.Declaration("string", true, "API token"));
        declared.put("NEW_KEY", new ParsedVariableSchema.Declaration("number", false, null));
        new VariableSchemaDefinitionType(repo, cipher, objectMapper)
                .upsert(ENV, new ParsedVariableSchema("id", "variables.yaml", "sha", declared), "commit");

        assertThat(saved).extracting(EnvironmentVariableEntity::getKey).containsExactlyInAnyOrder("TOKEN", "NEW_KEY");
        assertThat(flipped.isSecret()).isTrue();
        assertThat(flipped.getValue()).isEqualTo("cipher-text"); // re-encrypted, kept
        assertThat(flipped.getDescription()).isEqualTo("API token");
        EnvironmentVariableEntity created = saved.stream().filter(v -> v.getKey().equals("NEW_KEY")).findFirst().orElseThrow();
        assertThat(created.getValue()).isNull(); // declared, needs a value
        assertThat(created.getType()).isEqualTo("number");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<EnvironmentVariableEntity>> deleted = ArgumentCaptor.forClass(Collection.class);
        verify(repo).deleteAll(deleted.capture());
        assertThat(deleted.getValue()).containsExactly(removed);
    }

    @Test
    void absentFileIsNotDeclared() {
        EnvironmentVariableRepository repo = mock(EnvironmentVariableRepository.class);
        VariableSchemaDefinitionType type = new VariableSchemaDefinitionType(repo, mock(AesGcmCipher.class), objectMapper);
        // A sync never sees a stored path to delete, and deleting the file is a no-op.
        assertThat(type.filePaths(ENV)).isEmpty();
        assertThat(type.deleteByFilePath(ENV, "variables.yaml")).isFalse();
        verify(repo, never()).deleteAll(any());
        when(repo.findByEnvironmentId(ENV)).thenReturn(List.of());
        assertThat(type.idsByPath(ENV)).isEmpty();
        assertThat(type.versionLines(ENV)).isEmpty();
    }

    @Test
    void stateVariablesMatchTheFileAndRenderBack() {
        StateVariableDeclarationRepository repo = mock(StateVariableDeclarationRepository.class);
        StateVariableDeclarationEntity existing = StateVariableDeclarationEntity.builder().id(UUID.randomUUID()).environmentId(ENV)
                .key("tier").type("STRING").defaultValue(TextNode.valueOf("silver")).build();
        StateVariableDeclarationEntity stale = StateVariableDeclarationEntity.builder().id(UUID.randomUUID()).environmentId(ENV)
                .key("gone").type("STRING").build();
        when(repo.findByEnvironmentId(ENV)).thenReturn(List.of(existing, stale));
        StateVariablesDefinitionType type = new StateVariablesDefinitionType(repo, objectMapper);

        Map<String, Object> content = type.canonical(ENV);
        assertThat(type.idsByPath(ENV)).containsEntry("state/variables.yaml", ENV);
        assertThat(content.get("variables")).asString().contains("tier").contains("silver");

        Map<String, ParsedStateVariables.Declaration> declared = new LinkedHashMap<>();
        declared.put("tier", new ParsedStateVariables.Declaration("STRING", null, true, "gold"));
        type.upsert(ENV, new ParsedStateVariables("id", "state/variables.yaml", "sha", declared), "c");
        assertThat(existing.getDefaultValue()).isEqualTo(TextNode.valueOf("gold"));
        verify(repo).save(existing);
        verify(repo).deleteAll(org.mockito.ArgumentMatchers.argThat((Iterable<StateVariableDeclarationEntity> it) -> it.iterator().next() == stale));
    }

    @Test
    void projectSettingsSetsTheMainAgentBySlugAndIgnoresUnknownSlugs() {
        EnvironmentRepository environments = mock(EnvironmentRepository.class);
        AgentRepository agents = mock(AgentRepository.class);
        EnvironmentEntity environment = EnvironmentEntity.builder().id(ENV).build();
        when(environments.findById(ENV)).thenReturn(Optional.of(environment));
        UUID agentId = UUID.randomUUID();
        when(agents.findByEnvironmentIdAndSlug(ENV, "concierge"))
                .thenReturn(Optional.of(AgentEntity.builder().id(agentId).slug("concierge").build()));
        ProjectSettingsDefinitionType type = new ProjectSettingsDefinitionType(environments, agents, objectMapper);

        type.upsert(ENV, type.toParsed("missing"), "c");
        assertThat(environment.getMainAgentId()).isNull();
        type.upsert(ENV, type.toParsed("concierge"), "c");
        assertThat(environment.getMainAgentId()).isEqualTo(agentId);
    }

    private static EnvironmentVariableEntity row(String key, String value, boolean secret) {
        return EnvironmentVariableEntity.builder().id(UUID.randomUUID()).environmentId(ENV).key(key).value(value).secret(secret).build();
    }
}
