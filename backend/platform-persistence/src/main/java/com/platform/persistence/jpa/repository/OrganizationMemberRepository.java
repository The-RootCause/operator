package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.OrganizationMemberEntity;
import com.platform.persistence.jpa.entity.OrganizationMemberId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrganizationMemberRepository extends JpaRepository<OrganizationMemberEntity, OrganizationMemberId> {

    List<OrganizationMemberEntity> findByUserId(UUID userId);

    Optional<OrganizationMemberEntity> findByOrganizationIdAndUserId(UUID organizationId, UUID userId);
}
