package com.platform.api.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * {@code /webhooks/**}: git host push deliveries (GitHub {@code /webhooks/github}, Gitea
 * {@code /webhooks/gitea}, GitLab {@code /webhooks/gitlab}). Server-to-server, so no session and no
 * CSRF (there is no cookie to forge, and the session chain's CSRF check would reject every
 * delivery); {@code permitAll} at the filter level because each controller authenticates the
 * delivery itself (HMAC signature or shared token, constant-time). Ordered before the session
 * chain, which matches everything else.
 */
@Configuration
public class GitWebhookSecurityConfig {

    @Bean
    @Order(-9)
    public SecurityFilterChain gitWebhookFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/webhooks/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .securityContext(AbstractHttpConfigurer::disable);
        return http.build();
    }
}
