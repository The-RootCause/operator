package com.platform.api.security;

import com.platform.application.apikey.RuntimeApiKeyService;
import com.platform.application.runtime.RuntimeSessionService;
import com.platform.application.runtime.RuntimeSessionService.AuthResult;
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

/**
 * Authenticates the V4 session-scoped routes ({@code /v4/interact/**}, {@code /v4/sessions/upload})
 * with {@code Authorization: <sessionKey>} (raw, no Bearer, like Voiceflow). Sets a
 * {@link com.platform.application.runtime.RuntimeSessionPrincipal}. Missing/malformed key → 401;
 * a project runtime API key here → 401 with a message saying a sessionKey is required; a
 * well-formed key whose session is unknown, ended or expired → 404.
 */
public class RuntimeSessionAuthenticationFilter extends OncePerRequestFilter {

    private final RuntimeSessionService sessions;
    private final RuntimeApiKeyService runtimeApiKeys;

    public RuntimeSessionAuthenticationFilter(RuntimeSessionService sessions, RuntimeApiKeyService runtimeApiKeys) {
        this.sessions = sessions;
        this.runtimeApiKeys = runtimeApiKeys;
    }

    static boolean isSessionScoped(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.equals("/v4/interact") || path.startsWith("/v4/interact/") || path.equals("/v4/sessions/upload");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isSessionScoped(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        String key = header == null ? null : header.trim();
        if (key != null && key.regionMatches(true, 0, "Bearer ", 0, 7)) {
            key = key.substring(7).trim();
        }
        AuthResult result = sessions.authenticate(key);
        if (result instanceof AuthResult.Ok ok) {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(ok.principal(), null, List.of()));
            filterChain.doFilter(request, response);
            return;
        }
        if (result instanceof AuthResult.NotFound) {
            write(response, HttpServletResponse.SC_NOT_FOUND, "session_not_found", "Session not found, expired or ended.");
            return;
        }
        boolean projectKey = key != null && !key.isBlank() && runtimeApiKeys.authenticate(key).isPresent();
        write(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", projectKey
                ? "This endpoint needs a sessionKey, not a project API key: create one with POST /v4/sessions/{projectID}[/environments/{environmentID}]."
                : "Missing or invalid sessionKey (Authorization: vf_sess_...).");
    }

    private static void write(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"errorCode\":\"" + code + "\",\"message\":\"" + message.replace("\"", "'") + "\"}");
    }
}
