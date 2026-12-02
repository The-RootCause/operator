package com.platform.persistence.jpa.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "agent_knowledge_base_links")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentKnowledgeBaseLinkEntity {

    @EmbeddedId
    private AgentKnowledgeBaseLinkId id;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "retrieval_config", columnDefinition = "jsonb")
    private JsonNode retrievalConfig;

    /**
     * Per-agent override of the KB's retrieval settings ({@code {topK?, rerankerId? | "none",
     * rerankKeepTop?}}), null = inherit (V3). Read at runtime by platform-application's
     * {@code RetrievalSettingsResolver} (agent override → KB → defaults).
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "retrieval_override", columnDefinition = "jsonb")
    private JsonNode retrievalOverride;
}
