package com.platform.application.identity;

import com.platform.persistence.jpa.entity.OrganizationEntity;
import com.platform.persistence.jpa.entity.OrganizationMemberEntity;
import com.platform.persistence.jpa.repository.OrganizationMemberRepository;
import com.platform.persistence.jpa.repository.OrganizationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Org membership + roles ({@code organization_members}) — the source of truth for org authorization. */
@Service
public class MembershipService {

    private final OrganizationMemberRepository memberRepository;
    private final OrganizationRepository organizationRepository;

    public MembershipService(OrganizationMemberRepository memberRepository, OrganizationRepository organizationRepository) {
        this.memberRepository = memberRepository;
        this.organizationRepository = organizationRepository;
    }

    public List<Membership> memberships(UUID userId) {
        if (userId == null) {
            return List.of();
        }
        return memberRepository.findByUserId(userId).stream()
                .flatMap(m -> organizationRepository.findById(m.getOrganizationId()).stream()
                        .map(org -> new Membership(org.getId(), org.getSlug(), org.getName(), OrgRole.valueOf(m.getRole()))))
                .sorted(Comparator.comparing(Membership::orgSlug))
                .toList();
    }

    public Optional<OrgRole> roleIn(UUID userId, UUID orgId) {
        if (userId == null || orgId == null) {
            return Optional.empty();
        }
        return memberRepository.findByOrganizationIdAndUserId(orgId, userId).map(m -> OrgRole.valueOf(m.getRole()));
    }

    /** {@code ROLE_ORG_<slug>_<ROLE>} for every membership. */
    public List<String> roleAuthorities(UUID userId) {
        return memberships(userId).stream().map(m -> m.role().authority(m.orgSlug())).toList();
    }

    /** Adds the user with {@code role} if not a member yet; never changes an existing membership's role. */
    @Transactional
    public OrgRole ensureMember(UUID orgId, UUID userId, OrgRole role) {
        Optional<OrganizationMemberEntity> existing = memberRepository.findByOrganizationIdAndUserId(orgId, userId);
        if (existing.isPresent()) {
            return OrgRole.valueOf(existing.get().getRole());
        }
        OrganizationEntity org = organizationRepository.findById(orgId)
                .orElseThrow(() -> new IllegalArgumentException("No organization " + orgId));
        memberRepository.save(OrganizationMemberEntity.builder()
                .organizationId(org.getId()).userId(userId).role(role.name()).createdAt(Instant.now()).build());
        return role;
    }
}
