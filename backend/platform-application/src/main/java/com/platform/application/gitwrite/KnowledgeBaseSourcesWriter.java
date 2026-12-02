package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.gitwrite.DefinitionWriteService.Target;
import com.platform.application.knowledge.KbSourceReconciler;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.sync.ParsedKbSource;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A source edit from the API ({@code KbSourceService}) through the knowledge base's change path —
 * the same semantics as every other definition write: kb.yaml is written first with {@code desired}
 * as its {@code sources:} (base = the KB's anchored blob sha; git host or gitless virtual repository).
 * A direct commit then runs {@code applyRows} and anchors the new sha; a pull request leaves every
 * {@code kb_sources} row as is and only marks the KB pending — the merge resync adds/removes the rows
 * ({@code KbSourceReconciler}, an upload's bytes from its blob); a stale base changes nothing.
 * Failures propagate.
 */
@Service
public class KnowledgeBaseSourcesWriter {

    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final ObjectMapper objectMapper;
    private final DefinitionWriteService writes;
    private final KnowledgeBaseDefinitionWriter knowledgeBases;

    KnowledgeBaseSourcesWriter(KnowledgeBaseRepository knowledgeBaseRepository, ObjectMapper objectMapper,
                               DefinitionWriteService writes, KnowledgeBaseDefinitionWriter knowledgeBases) {
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.objectMapper = objectMapper;
        this.writes = writes;
        this.knowledgeBases = knowledgeBases;
    }

    public ChangeProposalResult proposeKnowledgeBaseSourcesChange(UUID kbId, List<ParsedKbSource> desired,
                                                                  String actorPrincipalId, Runnable applyRows) {
        KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(kbId)
                .orElseThrow(() -> new IllegalArgumentException("Knowledge base not found: " + kbId));
        Target target = writes.target(kb.getEnvironmentId());
        String yamlContent = knowledgeBases.kbYaml(kb, desired);
        JsonNode before = objectMapper.valueToTree(Map.of("sources", KbSourceReconciler.sorted(knowledgeBases.currentSources(kb))));
        ChangeProposalResult result = writes.write(target, kb.getFilePath(), yamlContent, kb.getSourceBlobSha(),
                "Update knowledge base " + kb.getSlug() + " sources via platform UI", actorPrincipalId, "knowledgeBase",
                kb.getId(), before);
        writes.settleChange(DefinitionRow.of(kb, knowledgeBaseRepository), result, applyRows);
        return result;
    }
}
