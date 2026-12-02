package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.OrganizationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OrganizationRepository extends JpaRepository<OrganizationEntity, UUID> {

    Optional<OrganizationEntity> findBySlug(String slug);

    Optional<OrganizationEntity> findByDomainIgnoreCase(String domain);
}
