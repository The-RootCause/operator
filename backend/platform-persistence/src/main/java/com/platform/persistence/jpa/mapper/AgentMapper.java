package com.platform.persistence.jpa.mapper;

import com.platform.domain.Agent;
import com.platform.persistence.jpa.entity.AgentEntity;
import org.mapstruct.Mapper;

/**
 * {@link AgentEntity} ⇄ {@link Agent}. Hand-written (default methods, so MapStruct generates nothing)
 * since the domain record gained a second, pre-routing constructor and names the entity's
 * {@code runtimeOptions} column {@code runtime}; every field is mapped explicitly so a new one can't be
 * dropped silently.
 */
@Mapper(componentModel = "spring")
public interface AgentMapper {

    default Agent toDomain(AgentEntity entity) {
        if (entity == null) {
            return null;
        }
        return new Agent(
                entity.getId(), entity.getEnvironmentId(), entity.getSlug(), entity.getFilePath(), entity.getName(),
                entity.getDescription(), entity.getInstructionsText(), entity.getSharedInstructionsText(),
                entity.getGuardrailsText(), entity.getModelConfigId(), null, entity.getSpec(),
                entity.getRuntimeOptions(), entity.getSourceCommitSha(), entity.getSourceBlobSha(),
                entity.getSyncStatus(), entity.getCreatedAt(), entity.getUpdatedAt(), entity.getPendingPrUrl());
    }

    default AgentEntity toEntity(Agent domain) {
        if (domain == null) {
            return null;
        }
        return AgentEntity.builder()
                .id(domain.id())
                .environmentId(domain.environmentId())
                .slug(domain.slug())
                .filePath(domain.filePath())
                .name(domain.name())
                .description(domain.description())
                .instructionsText(domain.instructionsText())
                .sharedInstructionsText(domain.sharedInstructionsText())
                .guardrailsText(domain.guardrailsText())
                .runtimeOptions(domain.runtime())
                .modelConfigId(domain.modelConfigId())
                .spec(domain.spec())
                .sourceCommitSha(domain.sourceCommitSha())
                .sourceBlobSha(domain.sourceBlobSha())
                .syncStatus(domain.syncStatus())
                .createdAt(domain.createdAt())
                .updatedAt(domain.updatedAt())
                .pendingPrUrl(domain.pendingPrUrl())
                .build();
    }
}
