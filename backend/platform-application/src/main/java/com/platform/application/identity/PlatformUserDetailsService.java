package com.platform.application.identity;

import com.platform.persistence.jpa.entity.UserEntity;
import com.platform.persistence.jpa.repository.UserRepository;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * {@link UserDetailsService} over {@code users}: the login string matches either the username or
 * the email. SSO-only users (no password hash) are reported as not found, so they get the same
 * generic 401 as a wrong password. Authorities: {@code ROLE_USER} + {@code ROLE_ORG_<slug>_<ROLE>}
 * per membership (informational — authorization always re-reads memberships live).
 */
@Service
public class PlatformUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;
    private final MembershipService membershipService;

    public PlatformUserDetailsService(UserRepository userRepository, MembershipService membershipService) {
        this.userRepository = userRepository;
        this.membershipService = membershipService;
    }

    @Override
    public PlatformUserDetails loadUserByUsername(String login) throws UsernameNotFoundException {
        String key = UserAccountService.normalize(login);
        UserEntity user = (key != null && key.contains("@")
                ? userRepository.findByEmailIgnoreCase(key)
                : userRepository.findByUsernameIgnoreCase(key))
                .filter(u -> u.getPasswordHash() != null)
                .orElseThrow(() -> new UsernameNotFoundException("No password user"));
        return new PlatformUserDetails(user.getId(), user.getUsername(), user.getEmail(), user.getDisplayName(),
                user.getPasswordHash(), user.isEnabled(), authorities(membershipService, user.getId()));
    }

    static List<GrantedAuthority> authorities(MembershipService membershipService, UUID userId) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
        membershipService.roleAuthorities(userId).forEach(a -> authorities.add(new SimpleGrantedAuthority(a)));
        return authorities;
    }
}
