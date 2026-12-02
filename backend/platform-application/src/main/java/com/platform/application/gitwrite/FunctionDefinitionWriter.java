package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.function.FunctionDefinitions;
import com.platform.application.gitwrite.DefinitionWriteService.Target;
import com.platform.application.gitwrite.GitChangeProposalService.NewEntityResult;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.sync.ParsedFunction;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Functions ({@code functions/<slug>/function.yaml}, docs/functions.md) through the shared write path
 * ({@link DefinitionWriteService}). The definition arrives validated ({@code FunctionService} runs the
 * validator and the test-first gate). {@link FunctionRepository} is optional (absent in plain unit
 * tests: writes fail, rendering skips functions).
 */
@Service
public class FunctionDefinitionWriter {

    private final ObjectProvider<FunctionRepository> functionRepository;
    private final YamlEntitySerializer yamlEntitySerializer;
    private final ObjectMapper objectMapper;
    private final DefinitionWriteService writes;
    private final DefinitionModelRefs modelRefs;

    FunctionDefinitionWriter(ObjectProvider<FunctionRepository> functionRepository, YamlEntitySerializer yamlEntitySerializer,
                             ObjectMapper objectMapper, DefinitionWriteService writes, DefinitionModelRefs modelRefs) {
        this.functionRepository = functionRepository;
        this.yamlEntitySerializer = yamlEntitySerializer;
        this.objectMapper = objectMapper;
        this.writes = writes;
        this.modelRefs = modelRefs;
    }

    /**
     * Creates a function: the placeholder-row-then-write flow of {@link AgentDefinitionWriter#proposeNewAgent};
     * its {@code slug} is the folder name. A create proposed as a pull request keeps the placeholder
     * marked pending with its PR url, like every other type.
     */
    public NewEntityResult proposeNewFunction(UUID environmentId, JsonNode definition, String actorPrincipalId) {
        Target target = writes.target(environmentId);
        String slug = FunctionDefinitions.text(definition, "slug");
        if (slug == null || slug.isBlank()) {
            throw new IllegalArgumentException("slug is required");
        }
        FunctionRepository functions = functions();
        if (functions.findByEnvironmentIdAndSlug(environmentId, slug).isPresent()) {
            throw new IllegalArgumentException("A function with slug '" + slug + "' already exists in this environment");
        }
        String filePath = DefinitionKinds.FUNCTION.filePath(slug);
        FunctionEntity entity = FunctionEntity.builder()
                .environmentId(environmentId)
                .slug(slug)
                .filePath(filePath)
                .updatedAt(Instant.now())
                .build();
        FunctionDefinitions.apply(objectMapper, entity, definition);

        entity.setSyncStatus(SyncStatus.DIRTY);
        FunctionEntity saved = functions.save(entity);
        String yamlContent = functionYaml(saved.getId(), definition);
        DefinitionRow row = DefinitionRow.of(saved, functions);
        ChangeProposalResult result = writes.create(target, row, filePath, yamlContent,
                "Create function " + slug + " via platform UI", actorPrincipalId, "function", saved.getId());
        return new NewEntityResult(saved.getId(), result);
    }

    /** Full replacement of a function's definition, like a tool change. The slug is immutable. */
    public ChangeProposalResult proposeFunctionChange(
            UUID environmentId, UUID functionId, JsonNode definition, String baseBlobSha, String actorPrincipalId) {
        FunctionRepository functions = functions();
        FunctionEntity function = functions.findById(functionId)
                .filter(f -> f.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Function not found in environment: " + functionId));
        Target target = writes.target(environmentId);
        String slug = FunctionDefinitions.text(definition, "slug");
        if (slug != null && !slug.equals(function.getSlug())) {
            throw new InvalidFieldException("slug", "A function's slug can't be changed (create a new function instead)");
        }
        JsonNode before = objectMapper.createObjectNode().set("definition", function.getDefinition());

        String yamlContent = functionYaml(function.getId(), definition);
        ChangeProposalResult result = writes.write(target, function.getFilePath(), yamlContent, baseBlobSha,
                "Update function " + function.getSlug() + " via platform UI", actorPrincipalId, "function", function.getId(), before);
        // A pending PR keeps the served definition (what runs); either outcome bumps updatedAt.
        DefinitionRow row = DefinitionRow.of(function, functions).withSave(() -> {
            function.setUpdatedAt(Instant.now());
            functions.save(function);
        });
        writes.settleChange(row, result, () -> FunctionDefinitions.apply(objectMapper, function, definition));
        return result;
    }

    /** Same shape as a tool delete. Run history survives ({@code function_runs.function_id} is SET NULL). */
    public ChangeProposalResult deleteFunction(UUID environmentId, UUID functionId, String actorPrincipalId) {
        FunctionRepository functions = functions();
        FunctionEntity function = functions.findById(functionId)
                .filter(f -> f.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Function not found in environment: " + functionId));
        Target target = writes.target(environmentId);
        JsonNode before = objectMapper.valueToTree(Map.of("slug", function.getSlug()));

        // Audit #5: on a pull request the function keeps running until the deletion merges.
        return writes.delete(target, DefinitionRow.of(function, functions), function.getFilePath(), function.getSourceBlobSha(),
                "Delete function " + function.getSlug() + " via platform UI", actorPrincipalId, "function", functionId, before);
    }

    /** function.yaml of every function of the environment, exactly as a UI save writes it (path → content). */
    Map<String, String> renderFiles(UUID environmentId) {
        Map<String, String> files = new LinkedHashMap<>();
        FunctionRepository functions = functionRepository.getIfAvailable();
        if (functions != null) {
            for (FunctionEntity function : functions.findByEnvironmentId(environmentId)) {
                files.put(function.getFilePath(), functionYaml(function.getId(), function.getDefinition()));
            }
        }
        return files;
    }

    private String functionYaml(UUID id, JsonNode definition) {
        @SuppressWarnings("unchecked")
        Map<String, Object> def = objectMapper.convertValue(
                FunctionDefinitions.mapModelConfigRefs(definition, modelRefs::yamlRef), Map.class);
        String slug = String.valueOf(def.get("slug"));
        return yamlEntitySerializer.toYaml(new ParsedFunction(id.toString(), DefinitionKinds.FUNCTION.filePath(slug), null, slug, def));
    }

    private FunctionRepository functions() {
        FunctionRepository functions = functionRepository.getIfAvailable();
        if (functions == null) {
            throw new IllegalStateException("Function repository is not available");
        }
        return functions;
    }
}
