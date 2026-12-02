package com.platform.persistence.jpa.mapper;

import com.platform.domain.KnowledgeBase;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import org.mapstruct.Mapper;

/**
 * Direct field-for-field mapping: {@link KnowledgeBaseEntity} and {@link KnowledgeBase} share
 * field names.
 */
@Mapper(componentModel = "spring")
public interface KnowledgeBaseMapper {

    KnowledgeBase toDomain(KnowledgeBaseEntity entity);

    KnowledgeBaseEntity toEntity(KnowledgeBase domain);
}
