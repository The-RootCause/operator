package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.OrgSsoProviderEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrgSsoProviderRepository extends JpaRepository<OrgSsoProviderEntity, UUID> {

    Optional<OrgSsoProviderEntity> findByRegistrationId(String registrationId);

    Optional<OrgSsoProviderEntity> findByOrganizationId(UUID organizationId);

    /** Enabled providers whose {@code domains} array contains {@code domain} (lower-case). */
    @Query(value = "SELECT * FROM org_sso_providers WHERE enabled AND :domain = ANY(domains)", nativeQuery = true)
    List<OrgSsoProviderEntity> findEnabledByDomain(String domain);
}
