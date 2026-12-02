package com.platform.persistence.jpa.mapper;

import com.platform.domain.Tool;
import com.platform.persistence.jpa.entity.ToolEntity;
import org.mapstruct.Mapper;

/** Direct field-for-field mapping: {@link ToolEntity} and {@link Tool} share field names. */
@Mapper(componentModel = "spring")
public interface ToolMapper {

    Tool toDomain(ToolEntity entity);

    ToolEntity toEntity(Tool domain);
}
