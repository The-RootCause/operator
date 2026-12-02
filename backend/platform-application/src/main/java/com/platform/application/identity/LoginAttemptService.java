package com.platform.application.identity;

import com.platform.application.config.AuthProperties;
import com.platform.persistence.jpa.entity.LoginAttemptEntity;
import com.platform.persistence.jpa.repository.LoginAttemptRepository;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

/**
 * Brute-force protection for password login. Listens to Spring Security's own authentication
 * events (published by the {@code ProviderManager} platform-api builds): after
 * {@code platform.auth.lockout.max-failures} consecutive bad-credential failures for one login key
 * the key is locked for {@code platform.auth.lockout.duration}. {@code POST /auth/login} checks
 * {@link #isLocked} first and answers a locked key with the SAME generic 401 as a bad password (no
 * oracle). The key is the submitted login string, so unknown usernames are throttled too.
 */
@Service
public class LoginAttemptService {

    private final LoginAttemptRepository repository;
    private final int maxFailures;
    private final Duration lockDuration;

    public LoginAttemptService(
            LoginAttemptRepository repository,
            AuthProperties properties) {
        this.repository = repository;
        this.maxFailures = properties.lockout().maxFailures();
        this.lockDuration = properties.lockout().duration();
    }

    public boolean isLocked(String login) {
        String key = UserAccountService.normalize(login);
        return key != null && repository.findById(key)
                .map(a -> a.getLockedUntil() != null && a.getLockedUntil().isAfter(Instant.now()))
                .orElse(false);
    }

    @EventListener
    @Transactional
    public void onFailure(AuthenticationFailureBadCredentialsEvent event) {
        if (!(event.getAuthentication() instanceof UsernamePasswordAuthenticationToken token)) {
            return;
        }
        String key = UserAccountService.normalize(token.getName());
        if (key == null || key.isBlank()) {
            return;
        }
        Instant now = Instant.now();
        LoginAttemptEntity attempt = repository.findById(key)
                .orElseGet(() -> LoginAttemptEntity.builder().loginKey(key).failureCount(0).build());
        if (attempt.getLockedUntil() != null && !attempt.getLockedUntil().isAfter(now)) {
            attempt.setFailureCount(0); // previous lock expired: start a fresh window
            attempt.setLockedUntil(null);
        }
        attempt.setFailureCount(attempt.getFailureCount() + 1);
        attempt.setLastFailureAt(now);
        if (attempt.getFailureCount() >= maxFailures) {
            attempt.setLockedUntil(now.plus(lockDuration));
        }
        repository.save(attempt);
    }

    @EventListener
    @Transactional
    public void onSuccess(AuthenticationSuccessEvent event) {
        if (event.getAuthentication() instanceof UsernamePasswordAuthenticationToken
                && event.getAuthentication().getPrincipal() instanceof PlatformUserDetails user) {
            repository.deleteById(UserAccountService.normalize(user.loginName()));
            repository.findById(UserAccountService.normalize(user.email())).ifPresent(repository::delete);
        }
    }
}
