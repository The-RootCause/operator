package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.SyncStatus;
import com.platform.domain.ToolKind;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.sync.write.GitWriteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.platform.application.gitwrite.GitWriteFixture.ENV_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The facade over the per-type writers: it delegates (the writers have their own tests) and renders
 * an environment's definition files in a fixed order (tools, knowledge bases, functions, agents).
 */
class GitChangeProposalServiceTest {

    private GitWriteFixture f;
    private GitChangeProposalService service;

    @BeforeEach
    void setUp() {
        f = new GitWriteFixture();
        service = f.facade;
    }

    @Test
    void proposeNewTool_goesThroughTheToolWriter() {
        when(f.toolRepository.findByEnvironmentIdAndSlug(any(), any())).thenReturn(Optional.empty());
        when(f.toolRepository.save(any(ToolEntity.class))).thenAnswer(invocation -> {
            ToolEntity tool = invocation.getArgument(0);
            tool.setId(UUID.randomUUID());
            return tool;
        });
        when(f.gitWriteService.proposeChange(any())).thenReturn(new GitWriteService.DirectCommitResult("c1", "b1"));

        GitChangeProposalService.NewEntityResult result = service.proposeNewTool(ENV_ID, new GitChangeProposalService.NewToolInput(
                "Lookup", "Looks things up", ToolKind.HTTP, Map.of(), Map.of(), Map.of(), null), "user-1");

        assertNotNull(result.id());
        assertEquals(new ChangeProposalResult.DirectCommit("c1", "b1"), result.changeResult());
    }

    @Test
    void renderDefinitionFiles_rendersEveryTypeInRegistryOrder() {
        when(f.toolRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(ToolEntity.builder().id(UUID.randomUUID())
                .environmentId(ENV_ID).slug("lookup").filePath("tools/lookup/tool.yaml").syncStatus(SyncStatus.CLEAN).build()));
        when(f.knowledgeBaseRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(KnowledgeBaseEntity.builder()
                .id(UUID.randomUUID()).environmentId(ENV_ID).slug("faq").filePath("knowledge/faq/kb.yaml")
                .syncStatus(SyncStatus.CLEAN).build()));
        when(f.agentRepository.findByEnvironmentId(ENV_ID)).thenReturn(List.of(AgentEntity.builder().id(UUID.randomUUID())
                .environmentId(ENV_ID).slug("desk").filePath("agents/desk/agent.yaml").name("Desk")
                .syncStatus(SyncStatus.CLEAN).build()));

        // Without a function repository (plain unit test) functions are skipped.
        assertEquals(List.of("tools/lookup/tool.yaml", "knowledge/faq/kb.yaml", "agents/desk/agent.yaml"),
                List.copyOf(service.renderDefinitionFiles(ENV_ID).keySet()));

        FunctionRepository functions = mock(FunctionRepository.class);
        when(functions.findByEnvironmentId(ENV_ID)).thenReturn(List.of(FunctionEntity.builder().id(UUID.randomUUID())
                .environmentId(ENV_ID).slug("tag").filePath("functions/tag/function.yaml")
                .definition(new ObjectMapper().createObjectNode().put("slug", "tag")).build()));
        f.functionRepository.set(functions);

        assertEquals(List.of("tools/lookup/tool.yaml", "knowledge/faq/kb.yaml", "functions/tag/function.yaml",
                        "agents/desk/agent.yaml"),
                List.copyOf(service.renderDefinitionFiles(ENV_ID).keySet()));
    }
}
