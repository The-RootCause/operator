package com.platform.api.auth;

import com.platform.application.identity.LoginAttemptService;
import com.platform.application.identity.OrgSsoConfigService;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.SsoLoginTarget;
import com.platform.application.identity.UserAccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Authentication API for the platform's own login UI (frontend-next {@code /login}). Plain Spring
 * Security, no external identity service: password logins go through the
 * {@link AuthenticationManager} ({@code DaoAuthenticationProvider} over {@code users}); per-org SSO
 * goes through {@code oauth2Login}. Contract: infra/CLAUDE.md "Auth API". All endpoints are on the
 * session filter chain and {@code permitAll}; mutating ones are CSRF-protected (send
 * {@code X-XSRF-TOKEN} = the {@code XSRF-TOKEN} cookie, which {@code GET /auth/csrf} primes).
 */
@RestController
@RequestMapping("/auth")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final LoginAttemptService loginAttemptService;
    private final UserAccountService userAccountService;
    private final OrgSsoConfigService orgSsoConfigService;

    private final SecurityContextRepository securityContextRepository = new HttpSessionSecurityContextRepository();
    private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();

    public AuthController(AuthenticationManager authenticationManager, LoginAttemptService loginAttemptService,
                          UserAccountService userAccountService, OrgSsoConfigService orgSsoConfigService) {
        this.authenticationManager = authenticationManager;
        this.loginAttemptService = loginAttemptService;
        this.userAccountService = userAccountService;
        this.orgSsoConfigService = orgSsoConfigService;
    }

    /** {@code username} may be a username or an email; {@code email} is accepted as an alias. */
    public record LoginRequest(String username, String email, String password) {
        String login() {
            return username != null && !username.isBlank() ? username : email;
        }
    }

    /** Primes the {@code XSRF-TOKEN} cookie (CsrfCookieFilter writes it on every session-chain request). */
    @GetMapping("/csrf")
    public ResponseEntity<Void> csrf() {
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(
            @RequestBody(required = false) LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        String login = body == null ? null : body.login();
        if (body == null || isBlank(login) || isBlank(body.password())
                || login.length() > 256 || body.password().length() > 1024) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "username and password are required.");
        }
        login = login.trim();
        // Locked out: same 401 as a bad password, and the password isn't even checked.
        if (loginAttemptService.isLocked(login)) {
            throw new LoginFailedException(LoginFailedException.Kind.INVALID_CREDENTIALS);
        }
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(login, body.password()));
        } catch (AuthenticationException e) {
            // Bad credentials are counted by LoginAttemptService's AuthenticationFailureBadCredentialsEvent listener.
            throw new LoginFailedException(LoginFailedException.Kind.INVALID_CREDENTIALS);
        }

        // Session fixation protection: never reuse a pre-login session id.
        HttpSession existing = request.getSession(false);
        if (existing != null) {
            request.changeSessionId();
        } else {
            request.getSession(true);
        }
        SecurityContext context = contextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        contextHolder.setContext(context);
        securityContextRepository.saveContext(context, request, response);
        if (authentication.getPrincipal() instanceof PlatformUserDetails user) {
            userAccountService.recordLogin(user.userId());
        }

        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("ok", true);
        ok.put("redirect", "/");
        return ResponseEntity.ok(ok);
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(
            Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        new SecurityContextLogoutHandler().logout(request, response, authentication);
        return ResponseEntity.ok(Map.of("redirect", "/login"));
    }

    /** Home-realm discovery: does this email's domain belong to an org with SSO configured? */
    @GetMapping("/sso-discovery")
    public Map<String, Object> ssoDiscovery(@RequestParam(name = "email", required = false) String email) {
        Optional<SsoLoginTarget> target = orgSsoConfigService.findLoginTargetByEmail(email);
        if (target.isEmpty()) {
            return Map.of("sso", false);
        }
        return Map.of("sso", true, "loginUrl", "/auth/sso/" + target.get().orgSlug());
    }

    /**
     * Starts an org's SSO login: 302 → Spring Security's own {@code /oauth2/authorization/<registrationId>}
     * (state + nonce + PKCE), which 302s to the org's IdP. The callback
     * ({@code /login/oauth2/code/<registrationId>}) JIT-provisions the user and lands on {@code /};
     * failures land on {@code /login?error=sso_failed|access_denied}.
     */
    @GetMapping("/sso/{orgSlug}")
    public ResponseEntity<Void> ssoStart(@PathVariable String orgSlug) {
        Optional<SsoLoginTarget> target = orgSsoConfigService.findLoginTargetBySlug(orgSlug);
        String location = target.map(SsoLoginTarget::loginPath).orElse("/login?error=sso_not_configured");
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, location).build();
    }

    @ExceptionHandler(LoginFailedException.class)
    public ResponseEntity<Map<String, Object>> loginFailed(LoginFailedException e) {
        return error(e.kind().status, e.kind().code, e.kind().message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> malformed(HttpMessageNotReadableException e) {
        return error(HttpStatus.BAD_REQUEST, "invalid_request", "Malformed JSON body.");
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("message", message);
        return ResponseEntity.status(status).body(body);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
