package com.platform.application.identity;

import com.platform.application.org.OrganizationService;
import com.platform.persistence.jpa.repository.OrganizationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Local-dev seed (idempotent): user {@code dev} / password {@code dev} ({@code dev@example.com},
 * email verified) as {@code OWNER} of org {@code acme-dev}. OFF unless
 * {@code platform.dev-seed.enabled=true} ({@code PLATFORM_DEV_SEED_ENABLED}; set by
 * {@code infra/docker-compose.yml}'s backend service and {@code application-local.yml}). Never
 * enable in a real deployment.
 */
@Component
@ConditionalOnProperty(name = "platform.dev-seed.enabled", havingValue = "true")
public class DevOrgSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DevOrgSeeder.class);

    static final String DEV_ORG_SLUG = "acme-dev";
    static final String DEV_ORG_NAME = "Acme Dev";
    static final String DEV_USERNAME = "dev";
    static final String DEV_PASSWORD = "dev";
    static final String DEV_EMAIL = "dev@example.com";

    private final OrganizationRepository organizationRepository;
    private final OrganizationService organizationService;
    private final UserAccountService userAccountService;
    private final MembershipService membershipService;

    public DevOrgSeeder(OrganizationRepository organizationRepository, OrganizationService organizationService,
                        UserAccountService userAccountService, MembershipService membershipService) {
        this.organizationRepository = organizationRepository;
        this.organizationService = organizationService;
        this.userAccountService = userAccountService;
        this.membershipService = membershipService;
    }

    @Override
    public void run(ApplicationArguments args) {
        UUID userId = userAccountService.findByUsername(DEV_USERNAME)
                .map(PlatformUser::id)
                .orElseGet(() -> {
                    log.info("Dev seed: creating user '{}'", DEV_USERNAME);
                    return userAccountService.createUser(DEV_USERNAME, DEV_EMAIL, "Dev User", DEV_PASSWORD, true).id();
                });
        UUID orgId = organizationRepository.findBySlug(DEV_ORG_SLUG)
                .map(o -> o.getId())
                .orElseGet(() -> {
                    log.info("Dev seed: creating organization '{}' ({})", DEV_ORG_NAME, DEV_ORG_SLUG);
                    return organizationService.create(DEV_ORG_NAME, DEV_ORG_SLUG, null, null).id();
                });
        membershipService.ensureMember(orgId, userId, OrgRole.OWNER);
    }
}
