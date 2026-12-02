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
@Table(name = "agent_tool_grants")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentToolGrantEntity {

    @EmbeddedId
    private AgentToolGrantId id;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "constraints", columnDefinition = "jsonb")
    private JsonNode constraints;
}
