package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.OrgGitHubAppConfigEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OrgGitHubAppConfigRepository extends JpaRepository<OrgGitHubAppConfigEntity, UUID> {

    Optional<OrgGitHubAppConfigEntity> findByOrganizationId(UUID organizationId);
}
