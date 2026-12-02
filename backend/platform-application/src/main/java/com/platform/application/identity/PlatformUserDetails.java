package com.platform.application.identity;

import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** {@link UserDetails} for password logins, loaded by {@link PlatformUserDetailsService}. */
public final class PlatformUserDetails implements UserDetails, CredentialsContainer, PlatformPrincipal {

    private static final long serialVersionUID = 1L;

    private final UUID userId;
    private final String username;
    private final String email;
    private final String displayName;
    private String passwordHash;
    private final boolean enabled;
    private final List<GrantedAuthority> authorities;

    public PlatformUserDetails(UUID userId, String username, String email, String displayName,
                               String passwordHash, boolean enabled, List<GrantedAuthority> authorities) {
        this.userId = userId;
        this.username = username;
        this.email = email;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.enabled = enabled;
        this.authorities = List.copyOf(authorities);
    }

    @Override public UUID userId() { return userId; }
    @Override public String email() { return email; }
    @Override public String displayName() { return displayName != null ? displayName : username; }
    @Override public Collection<? extends GrantedAuthority> getAuthorities() { return authorities; }
    @Override public String getPassword() { return passwordHash; }
    /** The platform user id — what {@code Authentication#getName()} and Spring Session's principal index see. */
    @Override public String getUsername() { return userId.toString(); }
    public String loginName() { return username; }
    @Override public boolean isEnabled() { return enabled; }
    @Override public void eraseCredentials() { passwordHash = null; }
}
