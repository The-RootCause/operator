package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.ApiKeyEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ApiKeyRepository extends JpaRepository<ApiKeyEntity, UUID> {

    List<ApiKeyEntity> findByOrganizationId(UUID organizationId);
}
