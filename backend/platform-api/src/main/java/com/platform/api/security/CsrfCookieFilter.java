package com.platform.api.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Forces the deferred {@link CsrfToken} to resolve on every request, so the {@code XSRF-TOKEN}
 * cookie {@code SecurityConfig}'s {@code CookieCsrfTokenRepository} issues is always present by
 * the time the browser needs to echo it back on a mutating request.
 *
 * <p><b>Why this exists</b>: Spring
 * Security 6's CSRF support resolves the token lazily — {@code CsrfFilter} only actually loads/
 * saves a token (writing the {@code Set-Cookie}) when something in the request-handling path calls
 * {@code request.getAttribute(CsrfToken.class.getName())}. A pure JSON REST API has no
 * server-rendered form to do that, so on a brand-new session the {@code XSRF-TOKEN} cookie
 * genuinely does not exist yet after login or after any number of plain {@code GET}s — it's only
 * generated as a side effect of the CSRF filter validating the *first* mutating request, by which
 * point that same request has already failed. Confirmed via Playwright + the Network tab: opening
 * the chat page fresh, sending the first message, and inspecting the actual outgoing
 * {@code POST .../conversations} request showed no {@code X-XSRF-TOKEN} header at all (because
 * {@code document.cookie} had no {@code XSRF-TOKEN} yet), and the backend correctly 403'd it —
 * this is exactly the failure mode behind "you send a message to an agent and nothing comes back":
 * every brand-new conversation's first turn 403'd before ever reaching
 * {@code ChatExecutionService}. A manual retry immediately after (once the cookie existed) worked
 * end to end, confirming the rest of the pipeline (model config, LangChain4j assembly, SSE
 * streaming) was never the problem.
 *
 * <p>This is Spring Security's own documented fix for exactly this SPA/cookie-CSRF shape (see
 * the "Csrf.html" reference guide's example {@code CsrfCookieFilter}): eagerly call
 * {@code csrfToken.getToken()} on every request so the deferred supplier resolves and the
 * repository writes the cookie unconditionally, well before the user's first click. Registered in
 * {@code SecurityConfig}'s session filter chain, after {@code CsrfFilter} so a token has already
 * been loaded into the request attribute by the time this filter reads it.
 */
public class CsrfCookieFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        CsrfToken csrfToken = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        if (csrfToken != null) {
            // Resolving .getToken() on a deferred CsrfToken is what actually triggers
            // CookieCsrfTokenRepository#saveToken(...) — merely reading the request attribute
            // above does not, since Spring Security 6 wraps it in a supplier precisely so
            // unrelated requests don't pay the cost of generating a token they never need.
            csrfToken.getToken();
        }
        filterChain.doFilter(request, response);
    }
}
