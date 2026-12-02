package com.platform.api.security;

import com.platform.application.apikey.RuntimeApiKeyPrincipal;
import com.platform.application.apikey.RuntimeApiKeyService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Authenticates requests on the {@code /state/user/**} + {@code /state/transcript/**} chain (see {@code SecurityConfig}'s
 * {@code @Order(0)} bean) against {@code runtime_api_keys}. Deliberately NOT a {@code Bearer}
 * scheme: Voiceflow's own general-runtime API sends {@code Authorization: <raw key>} with no
 * scheme prefix (confirmed against their real {@code api-examples} repo -
 * {@code headers: { Authorization: API_KEY }}), and this endpoint's entire reason for existing is
 * byte-for-byte compatibility with an existing Voiceflow client's request shape - so the whole
 * header value, trimmed, is treated as the token.
 *
 * <p>On success, sets a {@link UsernamePasswordAuthenticationToken} whose principal is the
 * resolved {@link RuntimeApiKeyPrincipal} (carrying the key's {@code projectId}) and continues the
 * filter chain. On failure (missing header, unknown key, or revoked key - all indistinguishable to
 * the caller, deliberately, so a revoked key can't be probed apart from a nonexistent one), writes
 * a 401 JSON body directly and returns without continuing the chain, so the request never reaches
 * a controller.
 */
public class RuntimeApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private final RuntimeApiKeyService runtimeApiKeyService;

    public RuntimeApiKeyAuthenticationFilter(RuntimeApiKeyService runtimeApiKeyService) {
        this.runtimeApiKeyService = runtimeApiKeyService;
    }

    /**
     * V4 routes authenticated differently: {@code /v4/interact/**} and {@code /v4/sessions/upload}
     * by a sessionKey ({@link RuntimeSessionAuthenticationFilter}); {@code /v4/files/**} is public
     * (unguessable token URLs).
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return RuntimeSessionAuthenticationFilter.isSessionScoped(request) || path.startsWith("/v4/files/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        Optional<RuntimeApiKeyPrincipal> principal =
                runtimeApiKeyService.authenticate(header == null ? null : header.trim());

        if (principal.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(
                    "{\"errorCode\":\"UNAUTHORIZED\",\"message\":\"Invalid, missing, or revoked runtime API key\"}");
            return;
        }

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal.get(), null, List.of()));
        filterChain.doFilter(request, response);
    }
}
