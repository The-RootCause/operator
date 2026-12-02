package com.platform.api.security;

import com.platform.application.identity.MembershipService;
import com.platform.application.identity.PlatformOidcUser;
import com.platform.application.identity.SsoProvisioningService;
import com.platform.application.identity.SsoProvisioningService.ProvisionedUser;
import com.platform.application.identity.SsoProvisioningService.SsoProvisioningException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * oauth2Login's user loader for per-org OIDC SSO: Spring's standard {@link OidcUserService} (ID
 * token already validated; userinfo fetched), then JIT provisioning
 * ({@link SsoProvisioningService}) into a platform user who is at least {@code MEMBER} of the
 * provider's org. Returns a {@link PlatformOidcUser} carrying the platform user id.
 */
@Service
public class PlatformOidcUserService extends OidcUserService {

    private final SsoProvisioningService provisioningService;
    private final MembershipService membershipService;

    public PlatformOidcUserService(SsoProvisioningService provisioningService, MembershipService membershipService) {
        this.provisioningService = provisioningService;
        this.membershipService = membershipService;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        OidcUser upstream = super.loadUser(userRequest);
        String name = upstream.getFullName() != null ? upstream.getFullName()
                : upstream.getPreferredUsername() != null ? upstream.getPreferredUsername() : upstream.getEmail();
        ProvisionedUser provisioned;
        try {
            provisioned = provisioningService.provision(
                    userRequest.getClientRegistration().getRegistrationId(),
                    upstream.getSubject(), upstream.getEmail(), Boolean.TRUE.equals(upstream.getEmailVerified()),
                    name, upstream.getPreferredUsername());
        } catch (SsoProvisioningException e) {
            throw new OAuth2AuthenticationException(new OAuth2Error(e.code(), e.getMessage(), null), e.getMessage());
        }
        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
        membershipService.roleAuthorities(provisioned.user().id())
                .forEach(a -> authorities.add(new SimpleGrantedAuthority(a)));
        String displayName = provisioned.user().displayName() != null ? provisioned.user().displayName() : name;
        return new PlatformOidcUser(authorities, upstream.getIdToken(), upstream.getUserInfo(),
                provisioned.user().id(), provisioned.user().email(), displayName);
    }
}
