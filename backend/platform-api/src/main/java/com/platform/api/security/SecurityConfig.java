package com.platform.api.security;

import com.platform.application.apikey.RuntimeApiKeyService;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.runtime.RuntimeSessionService;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AuthenticationEventPublisher;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Plain Spring Security — the platform owns users, sessions, org membership and SSO; no external
 * identity service is needed to run it. Two filter chains:
 *
 * <ul>
 *   <li><b>{@code @Order(0)} runtime API keys</b> ({@code /state/user/**}, the Voiceflow-compatible
 *       interact endpoint, {@code /state/transcript/**}, the transcript state API, and {@code /v4/**},
 *       the Voiceflow V4 session runtime — {@code /v4/sessions/**} by project key,
 *       {@code /v4/interact/**} + {@code /v4/sessions/upload} by sessionKey via
 *       {@link RuntimeSessionAuthenticationFilter}, {@code /v4/files/**} public): stateless
 *       (no session created or read, CSRF off — there is no cookie to forge), {@link RuntimeApiKeyAuthenticationFilter} against
 *       {@code runtime_api_keys} ({@code Authorization: <raw key>}, no Bearer scheme).</li>
 *   <li><b>{@code @Order(1)} browser session chain</b> (everything else): an httpOnly
 *       {@code SESSION} cookie backed by Spring Session JDBC (survives restarts). Sign-in is either
 *       {@code POST /auth/login} (AuthController → the {@link AuthenticationManager} bean below:
 *       {@code DaoAuthenticationProvider} + {@link PlatformUserDetailsService} + DelegatingPasswordEncoder)
 *       or per-org OIDC SSO via {@code oauth2Login} with the DB-backed
 *       {@code DbClientRegistrationRepository} and {@link PlatformOidcUserService} (JIT provisioning).
 *       Unauthenticated requests get 401 — never a redirect; the frontend owns {@code /login}.</li>
 * </ul>
 *
 * <p>There is no Bearer-JWT resource-server chain any more: the backend is its own identity layer and
 * issues no such tokens (M2M access to the runtime goes through runtime API keys).
 *
 * <p>{@code @EnableMethodSecurity}: org role checks are {@code @PreAuthorize("@orgAccess.atLeast('ADMIN')")}
 * on controller methods; org membership is enforced centrally by {@link OrgAccessInterceptor}.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    @Order(0)
    public SecurityFilterChain runtimeApiKeyFilterChain(HttpSecurity http, RuntimeApiKeyService runtimeApiKeyService,
                                                        RuntimeSessionService runtimeSessionService)
            throws Exception {
        http.securityMatcher("/state/user/**", "/state/transcript/**", "/v4/**")
                // RuntimeApiKeyAuthenticationFilter itself fully gates access (401s and returns
                // without continuing the chain on a missing/invalid/revoked key).
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .addFilterBefore(new RuntimeApiKeyAuthenticationFilter(runtimeApiKeyService),
                        UsernamePasswordAuthenticationFilter.class)
                // V4 session-scoped routes (/v4/interact/**, /v4/sessions/upload): sessionKey auth.
                .addFilterBefore(new RuntimeSessionAuthenticationFilter(runtimeSessionService, runtimeApiKeyService),
                        UsernamePasswordAuthenticationFilter.class)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                // Browser clients (chat widgets) call the V4 runtime cross-origin, like Voiceflow's
                // own API: any origin, no cookies (auth is the Authorization header). Preflights are
                // answered by the CorsFilter before the key filters run.
                .cors(cors -> cors.configurationSource(runtimeCorsSource()));
        return http.build();
    }

    private static CorsConfigurationSource runtimeCorsSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.addAllowedOriginPattern("*");
        config.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "versionID", "Accept"));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source =
                new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/v4/**", config);
        return source;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain sessionFilterChain(
            HttpSecurity http, PlatformOidcUserService oidcUserService,
            OAuth2AuthorizationRequestResolver pkceAuthorizationRequestResolver) throws Exception {
        http.authorizeHttpRequests(auth -> auth
                        // GitHub webhook deliveries authenticate via HMAC signature (WebhookSignatureVerifier).
                        .requestMatchers("/webhooks/**").permitAll()
                        // oauth2Login's own endpoints (SSO start + callback).
                        .requestMatchers("/oauth2/**", "/login/**").permitAll()
                        // Auth API for the platform's own login UI (AuthController). CSRF still applies to POSTs.
                        .requestMatchers("/auth/**").permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        // Boot's error page. A filter's sendError (the CSRF filter's 403, a 400 from a
                        // permitAll endpoint) is rendered by an ERROR dispatch to /error; when /error
                        // required authentication, every such status reached an anonymous caller as an
                        // empty 401 instead (a login POST without its CSRF token looked like bad
                        // credentials). Error attributes carry no message or trace by default.
                        .requestMatchers("/error").permitAll()
                        // Read-only API-shape metadata (springdoc + Scalar), no data access.
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/docs", "/docs/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2Login(oauth2 -> oauth2
                        // Custom login page path: disables Spring's generated page (the frontend owns /login).
                        .loginPage("/login")
                        .userInfoEndpoint(userInfo -> userInfo.oidcUserService(oidcUserService))
                        // Authorization Code + PKCE even for confidential clients.
                        .authorizationEndpoint(authorization -> authorization
                                .authorizationRequestResolver(pkceAuthorizationRequestResolver))
                        .failureHandler(ssoFailureHandler())
                        // Always land on `/` and let the SPA route (a saved-request replay would be the
                        // SPA's own /bff/session probe, not a page).
                        .defaultSuccessUrl("/", true))
                // Legacy /logout (GET or POST): end the session, 302 to the frontend's /login.
                .logout(logout -> logout
                        .logoutRequestMatcher(new OrRequestMatcher(
                                new AntPathRequestMatcher("/logout", "GET"),
                                new AntPathRequestMatcher("/logout", "POST")))
                        .logoutSuccessUrl("/login"))
                // Plain (non-XOR-masked) token handler: the SPA reads the XSRF-TOKEN cookie with
                // document.cookie and echoes it verbatim as X-XSRF-TOKEN.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                // Eagerly materialize the deferred CSRF token so the cookie exists before the first POST.
                .addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class)
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(
                        (request, response, authException) -> response.sendError(HttpServletResponse.SC_UNAUTHORIZED)));
        return http.build();
    }

    /**
     * The password-login {@link AuthenticationManager} (POST /auth/login). Publishes Spring's
     * authentication events (Boot's {@link AuthenticationEventPublisher}) so
     * {@code LoginAttemptService} can count failures for lockout.
     */
    @Bean
    public AuthenticationManager authenticationManager(
            PlatformUserDetailsService userDetailsService, PasswordEncoder passwordEncoder,
            AuthenticationEventPublisher authenticationEventPublisher) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(passwordEncoder);
        provider.setUserDetailsService(userDetailsService);
        ProviderManager manager = new ProviderManager(provider);
        manager.setAuthenticationEventPublisher(authenticationEventPublisher);
        return manager;
    }

    /** state + nonce + PKCE on every SSO authorization request. */
    @Bean
    public OAuth2AuthorizationRequestResolver pkceAuthorizationRequestResolver(
            ClientRegistrationRepository clientRegistrationRepository) {
        var resolver = new DefaultOAuth2AuthorizationRequestResolver(
                clientRegistrationRepository, OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI);
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return resolver;
    }

    /** SSO failures → {@code /login?error=access_denied} (user/IdP cancelled) or {@code /login?error=sso_failed}. */
    private static AuthenticationFailureHandler ssoFailureHandler() {
        Logger log = LoggerFactory.getLogger("com.platform.api.security.SsoLogin");
        return (request, response, exception) -> {
            String code = exception instanceof OAuth2AuthenticationException o ? o.getError().getErrorCode() : null;
            log.warn("SSO login failed: {} ({})", code, exception.getMessage());
            String error = "access_denied".equals(code) ? "access_denied" : "sso_failed";
            response.sendRedirect("/login?error=" + error);
        };
    }
}
