package com.platform.persistence.jpa.mapper;

import com.platform.domain.ModelConfig;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import org.mapstruct.Mapper;

/** Direct field-for-field mapping: {@link ModelConfigEntity} and {@link ModelConfig} share field names. */
@Mapper(componentModel = "spring")
public interface ModelConfigMapper {

    ModelConfig toDomain(ModelConfigEntity entity);

    ModelConfigEntity toEntity(ModelConfig domain);
}
