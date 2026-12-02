package com.platform.application.identity;

import com.platform.persistence.jpa.entity.UserEntity;
import com.platform.persistence.jpa.repository.UserIdentityRepository;
import com.platform.persistence.jpa.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/** Creates and reads platform users ({@code users}). Emails/usernames are normalized to lower case. */
@Service
public class UserAccountService {

    private final UserRepository userRepository;
    private final UserIdentityRepository userIdentityRepository;
    private final PasswordEncoder passwordEncoder;

    public UserAccountService(UserRepository userRepository, UserIdentityRepository userIdentityRepository,
                              PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.userIdentityRepository = userIdentityRepository;
        this.passwordEncoder = passwordEncoder;
    }

    /** Creates a password-login user. {@code rawPassword} may be null for an SSO-only user. */
    @Transactional
    public PlatformUser createUser(String username, String email, String displayName, String rawPassword,
                                   boolean emailVerified) {
        UserEntity saved = userRepository.save(UserEntity.builder()
                .username(normalize(username))
                .email(normalize(email))
                .displayName(displayName)
                .passwordHash(rawPassword == null ? null : passwordEncoder.encode(rawPassword))
                .enabled(true)
                .emailVerified(emailVerified)
                .createdAt(Instant.now())
                .build());
        return toView(saved);
    }

    public Optional<PlatformUser> findById(UUID id) {
        return userRepository.findById(id).map(UserAccountService::toView);
    }

    public Optional<PlatformUser> findByUsername(String username) {
        return userRepository.findByUsernameIgnoreCase(normalize(username)).map(UserAccountService::toView);
    }

    /** Verified email, or an SSO-linked account (its IdP vouched for the email). Gates auto-join. */
    public boolean hasTrustedEmail(UUID userId) {
        return userRepository.findById(userId)
                .map(u -> u.isEmailVerified() || userIdentityRepository.existsByUserId(u.getId()))
                .orElse(false);
    }

    @Transactional
    public void recordLogin(UUID userId) {
        userRepository.findById(userId).ifPresent(u -> u.setLastLoginAt(Instant.now()));
    }

    static String normalize(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    static PlatformUser toView(UserEntity e) {
        return new PlatformUser(e.getId(), e.getUsername(), e.getEmail(), e.getDisplayName(), e.isEnabled(),
                e.isEmailVerified());
    }
}
