package com.platform.application.identity;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.util.Collection;
import java.util.UUID;

/** The principal of an OIDC SSO login: the upstream IdP's tokens plus the JIT-provisioned platform user. */
public class PlatformOidcUser extends DefaultOidcUser implements PlatformPrincipal {

    private static final long serialVersionUID = 1L;

    private final UUID userId;
    private final String email;
    private final String displayName;

    public PlatformOidcUser(Collection<? extends GrantedAuthority> authorities, OidcIdToken idToken,
                            OidcUserInfo userInfo, UUID userId, String email, String displayName) {
        super(authorities, idToken, userInfo);
        this.userId = userId;
        this.email = email;
        this.displayName = displayName;
    }

    @Override public UUID userId() { return userId; }
    @Override public String email() { return email; }
    @Override public String displayName() { return displayName; }
    /** Platform user id, not the upstream {@code sub}. */
    @Override public String getName() { return userId.toString(); }
}
