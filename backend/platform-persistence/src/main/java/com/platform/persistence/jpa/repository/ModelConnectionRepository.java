package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ModelConnectionRepository extends JpaRepository<ModelConnectionEntity, UUID> {

    List<ModelConnectionEntity> findByProjectIdOrderByCreatedAtAsc(UUID projectId);

    /**
     * Everything that references any of {@code modelConfigIds}, as {@code [kind, id, name, modelConfigId]}
     * rows: agents ({@code model_config_id}), knowledge bases ({@code embedding_model_config_id}) and
     * other model configs / connections using them as a fallback. Native so the in-use check
     * doesn't need new derived methods on the shared agent/KB repositories.
     */
    @Query(value = """
            SELECT 'AGENT' AS kind, CAST(a.id AS text) AS id, a.name AS name, CAST(a.model_config_id AS text) AS ref
              FROM agents a WHERE a.model_config_id IN (:ids)
            UNION ALL
            SELECT 'KNOWLEDGE_BASE', CAST(k.id AS text), k.slug, CAST(k.embedding_model_config_id AS text)
              FROM knowledge_bases k WHERE k.embedding_model_config_id IN (:ids)
            UNION ALL
            SELECT 'MODEL_CONNECTION', CAST(c.id AS text), c.name, CAST(c.fallback_model_config_id AS text)
              FROM model_connections c WHERE c.fallback_model_config_id IN (:ids)
            """, nativeQuery = true)
    List<Object[]> findUsagesOfModelConfigs(@Param("ids") Collection<UUID> modelConfigIds);
}
