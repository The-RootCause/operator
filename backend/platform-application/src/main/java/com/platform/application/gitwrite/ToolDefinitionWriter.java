package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.gitwrite.DefinitionWriteService.Target;
import com.platform.application.gitwrite.GitChangeProposalService.NewEntityResult;
import com.platform.application.gitwrite.GitChangeProposalService.NewToolInput;
import com.platform.application.gitwrite.GitChangeProposalService.ToolChangeInput;
import com.platform.domain.SyncStatus;
import com.platform.domain.ToolKind;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.ToolRepository;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Tools ({@code tools/<slug>/tool.yaml}) through the shared write path ({@link DefinitionWriteService}). */
@Service
public class ToolDefinitionWriter {

    private final ToolRepository toolRepository;
    private final YamlEntitySerializer yamlEntitySerializer;
    private final ObjectMapper objectMapper;
    private final DefinitionWriteService writes;

    ToolDefinitionWriter(ToolRepository toolRepository, YamlEntitySerializer yamlEntitySerializer, ObjectMapper objectMapper,
                         DefinitionWriteService writes) {
        this.toolRepository = toolRepository;
        this.yamlEntitySerializer = yamlEntitySerializer;
        this.objectMapper = objectMapper;
        this.writes = writes;
    }

    /** Same create flow as {@link AgentDefinitionWriter#proposeNewAgent}; {@code ToolEntity} has no display name. */
    public NewEntityResult proposeNewTool(UUID environmentId, NewToolInput input, String actorPrincipalId) {
        Target target = writes.target(environmentId);

        String slug = DefinitionWriteService.slugify(input.name());
        if (toolRepository.findByEnvironmentIdAndSlug(environmentId, slug).isPresent()) {
            throw new IllegalArgumentException("A tool named '" + input.name() + "' already exists in this environment");
        }
        String filePath = DefinitionKinds.TOOL.filePath(slug);
        ToolKind kind = input.kind() == null ? ToolKind.HTTP : input.kind();

        // The caller fully supplied the content: set it on the row directly so it's immediately
        // consistent with what's about to be written, rather than null/stale until a webhook-driven
        // resync happens to fire (none is guaranteed, e.g. a manually-provisioned Gitea project).
        ToolEntity saved = toolRepository.save(ToolEntity.builder()
                .environmentId(environmentId)
                .slug(slug)
                .filePath(filePath)
                .kind(kind)
                .description(input.description())
                .jsonSchema(toTree(input.jsonSchema()))
                .implementationBinding(toTree(input.implementationBinding()))
                .paramBindings(toTree(input.paramBindings()))
                .triggerGuidance(input.triggerGuidance())
                .syncStatus(SyncStatus.DIRTY)
                .updatedAt(Instant.now())
                .build());

        String yamlContent = toolYaml(saved.getId(), input.description(), kind.name(), orEmpty(input.jsonSchema()),
                orEmpty(input.implementationBinding()), orEmpty(input.paramBindings()), input.triggerGuidance());

        ChangeProposalResult result = writes.create(target, DefinitionRow.of(saved, toolRepository), filePath, yamlContent,
                "Create tool " + slug + " via platform UI", actorPrincipalId, "tool", saved.getId());
        return new NewEntityResult(saved.getId(), result);
    }

    public ChangeProposalResult proposeToolChange(
            UUID environmentId, UUID toolId, ToolChangeInput input, String baseBlobSha, String actorPrincipalId) {
        ToolEntity tool = toolRepository.findById(toolId)
                .filter(t -> t.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new IllegalArgumentException("Tool not found in environment: " + toolId));
        Target target = writes.target(environmentId);

        String yamlContent = toolYaml(tool.getId(), input.description(),
                input.kind() == null ? tool.getKind().name() : input.kind().name(), orEmpty(input.jsonSchema()),
                orEmpty(input.implementationBinding()), orEmpty(input.paramBindings()), input.triggerGuidance());

        JsonNode before = objectMapper.valueToTree(Map.of(
                "description", String.valueOf(tool.getDescription()),
                "kind", tool.getKind().name()));

        ChangeProposalResult result = writes.write(target, tool.getFilePath(), yamlContent, baseBlobSha,
                "Update tool " + tool.getSlug() + " via platform UI", actorPrincipalId, "tool", tool.getId(), before);

        // Audit #5: a pull request keeps the served tool; only the pending marker.
        writes.settleChange(DefinitionRow.of(tool, toolRepository), result, () -> {
            tool.setDescription(input.description());
            if (input.kind() != null) {
                tool.setKind(input.kind());
            }
            tool.setJsonSchema(toTree(input.jsonSchema()));
            tool.setImplementationBinding(toTree(input.implementationBinding()));
            tool.setParamBindings(toTree(input.paramBindings()));
            tool.setTriggerGuidance(input.triggerGuidance());
        });
        return result;
    }

    /**
     * Deletes a tool: removes {@code tools/<slug>/tool.yaml} (direct commit or pull request), then
     * the row once the delete landed as a commit; a pull request keeps the tool serving, marked
     * pending, until the deletion merges; a {@code StaleBase} result leaves both untouched and
     * notifies the conflict port (mapped onto the same 409 the update endpoints return).
     */
    public ChangeProposalResult deleteTool(UUID environmentId, UUID toolId, String actorPrincipalId) {
        ToolEntity tool = toolRepository.findById(toolId)
                .filter(t -> t.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new IllegalArgumentException("Tool not found in environment: " + toolId));
        Target target = writes.target(environmentId);

        JsonNode before = objectMapper.valueToTree(Map.of(
                "slug", tool.getSlug(),
                "description", String.valueOf(tool.getDescription()),
                "kind", tool.getKind().name()));

        return writes.delete(target, DefinitionRow.of(tool, toolRepository), tool.getFilePath(), tool.getSourceBlobSha(),
                "Delete tool " + tool.getSlug() + " via platform UI", actorPrincipalId, "tool", toolId, before);
    }

    /** tool.yaml of every tool of the environment, exactly as a UI save writes it (path → content). */
    @SuppressWarnings("unchecked")
    Map<String, String> renderFiles(UUID environmentId) {
        Map<String, String> files = new LinkedHashMap<>();
        for (ToolEntity tool : toolRepository.findByEnvironmentId(environmentId)) {
            files.put(tool.getFilePath(), toolYaml(tool.getId(), tool.getDescription(),
                    tool.getKind() == null ? ToolKind.HTTP.name() : tool.getKind().name(),
                    tool.getJsonSchema() == null ? Map.of() : objectMapper.convertValue(tool.getJsonSchema(), Map.class),
                    tool.getImplementationBinding() == null ? Map.of()
                            : objectMapper.convertValue(tool.getImplementationBinding(), Map.class),
                    tool.getParamBindings() == null ? Map.of() : objectMapper.convertValue(tool.getParamBindings(), Map.class),
                    tool.getTriggerGuidance()));
        }
        return files;
    }

    private String toolYaml(UUID id, String description, String kind, Map<String, Object> jsonSchema,
                            Map<String, Object> implementation, Map<String, Object> paramBindings, String triggerGuidance) {
        Map<String, Object> yamlMap = new LinkedHashMap<>();
        yamlMap.put("id", id.toString());
        yamlMap.put("description", description);
        yamlMap.put("kind", kind);
        yamlMap.put("json_schema", jsonSchema);
        yamlMap.put("implementation", implementation);
        yamlMap.put("param_bindings", paramBindings);
        yamlMap.put("trigger_guidance", triggerGuidance);
        return yamlEntitySerializer.toYaml(yamlMap);
    }

    private JsonNode toTree(Map<String, Object> value) {
        return value == null ? null : objectMapper.valueToTree(value);
    }

    private static Map<String, Object> orEmpty(Map<String, Object> value) {
        return value == null ? Map.of() : value;
    }
}
