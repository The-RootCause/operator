package com.platform.application.gitless.legacy;

import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ToolEntity;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * <b>Data migration only</b> (see {@link LegacySnapshotContent}): the slug-keyed relation half of the
 * former gitless snapshot content (agent grants / KB links / subagent edges, KB sources).
 */
public interface LegacySnapshotRelations {

    /** tool slug → grant constraints (JSON or null). */
    Map<String, Object> toolGrants(AgentEntity agent);

    /** knowledge-base slug → {retrievalConfig, retrievalOverride}. */
    Map<String, Object> knowledgeBaseLinks(AgentEntity agent);

    /** child agent slug → {canDelegate, canReadOutput, isVisible, entryCondition, exitCondition}. */
    Map<String, Object> subagents(AgentEntity agent);

    /** {@link #sourceKey} → {sourceType, ref, checksum}. */
    Map<String, Object> sources(KnowledgeBaseEntity kb);

    String UPLOADED_OBJECT = "UPLOADED_OBJECT";

    /** The environment-independent identity of a KB source: {@code <sourceType>:<uri or upload file name>}. */
    static String sourceKey(String sourceType, String uri) {
        return sourceType + ":" + sourceRef(sourceType, uri);
    }

    static String sourceRef(String sourceType, String uri) {
        if (UPLOADED_OBJECT.equals(sourceType) && uri != null && !uri.isBlank()) {
            Path fileName = Path.of(uri).getFileName();
            return fileName == null ? uri : fileName.toString();
        }
        return uri;
    }

    LegacySnapshotRelations NONE = new LegacySnapshotRelations() {
        @Override
        public Map<String, Object> toolGrants(AgentEntity agent) {
            return Map.of();
        }

        @Override
        public Map<String, Object> knowledgeBaseLinks(AgentEntity agent) {
            return Map.of();
        }

        @Override
        public Map<String, Object> subagents(AgentEntity agent) {
            return Map.of();
        }

        @Override
        public Map<String, Object> sources(KnowledgeBaseEntity kb) {
            return Map.of();
        }
    };

    /** Repository-backed implementation. */
    @Component
    class Repositories implements LegacySnapshotRelations {

        private final AgentRepository agentRepository;
        private final ToolRepository toolRepository;
        private final KnowledgeBaseRepository knowledgeBaseRepository;
        private final KbSourceRepository kbSourceRepository;
        private final AgentToolGrantRepository agentToolGrantRepository;
        private final AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository;
        private final AgentSubagentEdgeRepository agentSubagentEdgeRepository;

        public Repositories(AgentRepository agentRepository, ToolRepository toolRepository,
                            KnowledgeBaseRepository knowledgeBaseRepository, KbSourceRepository kbSourceRepository,
                            AgentToolGrantRepository agentToolGrantRepository,
                            AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository,
                            AgentSubagentEdgeRepository agentSubagentEdgeRepository) {
            this.agentRepository = agentRepository;
            this.toolRepository = toolRepository;
            this.knowledgeBaseRepository = knowledgeBaseRepository;
            this.kbSourceRepository = kbSourceRepository;
            this.agentToolGrantRepository = agentToolGrantRepository;
            this.agentKnowledgeBaseLinkRepository = agentKnowledgeBaseLinkRepository;
            this.agentSubagentEdgeRepository = agentSubagentEdgeRepository;
        }

        @Override
        public Map<String, Object> toolGrants(AgentEntity agent) {
            Map<String, Object> out = new TreeMap<>();
            for (AgentToolGrantEntity grant : agentToolGrantRepository.findById_AgentId(agent.getId())) {
                toolRepository.findById(grant.getId().getToolId())
                        .map(ToolEntity::getSlug)
                        .ifPresent(slug -> out.put(slug, grant.getConstraints()));
            }
            return out;
        }

        @Override
        public Map<String, Object> knowledgeBaseLinks(AgentEntity agent) {
            Map<String, Object> out = new TreeMap<>();
            for (AgentKnowledgeBaseLinkEntity link : agentKnowledgeBaseLinkRepository.findById_AgentId(agent.getId())) {
                knowledgeBaseRepository.findById(link.getId().getKnowledgeBaseId())
                        .map(KnowledgeBaseEntity::getSlug)
                        .ifPresent(slug -> {
                            Map<String, Object> value = new LinkedHashMap<>();
                            value.put("retrievalConfig", link.getRetrievalConfig());
                            value.put("retrievalOverride", link.getRetrievalOverride());
                            out.put(slug, value);
                        });
            }
            return out;
        }

        @Override
        public Map<String, Object> subagents(AgentEntity agent) {
            Map<String, Object> out = new TreeMap<>();
            for (AgentSubagentEdgeEntity edge : agentSubagentEdgeRepository.findById_ParentAgentId(agent.getId())) {
                agentRepository.findById(edge.getId().getChildAgentId())
                        .map(AgentEntity::getSlug)
                        .ifPresent(slug -> {
                            Map<String, Object> value = new LinkedHashMap<>();
                            value.put("canDelegate", edge.isCanDelegate());
                            value.put("canReadOutput", edge.isCanReadOutput());
                            value.put("isVisible", edge.isVisible());
                            value.put("entryCondition", edge.getEntryCondition());
                            value.put("exitCondition", edge.getExitCondition());
                            // Only for TRANSFER, so a DELEGATE edge hashes exactly as before modes existed.
                            if ("TRANSFER".equals(edge.getMode())) {
                                value.put("mode", edge.getMode());
                            }
                            out.put(slug, value);
                        });
            }
            return out;
        }

        @Override
        public Map<String, Object> sources(KnowledgeBaseEntity kb) {
            Map<String, Object> out = new TreeMap<>();
            if (kb.getId() == null) {
                return out;
            }
            for (KbSourceEntity source : kbSourceRepository.findByKnowledgeBaseId(kb.getId())) {
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("sourceType", source.getSourceType());
                value.put("ref", sourceRef(source.getSourceType(), source.getUri()));
                value.put("checksum", source.getChecksum());
                out.put(sourceKey(source.getSourceType(), source.getUri()), value);
            }
            return out;
        }
    }
}
