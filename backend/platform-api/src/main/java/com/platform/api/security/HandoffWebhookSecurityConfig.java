package com.platform.api.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * {@code /handoff/webhook/**}: server-to-server callbacks from a customer's human-handoff service.
 * No session, no CSRF (no cookie to forge), {@code permitAll} at the filter level — the controller
 * authenticates every request against the integration's inbound secret (Bearer or HMAC signature,
 * see {@code HandoffInboundWebhookService}). Ordered before the session chain, which matches
 * everything else.
 */
@Configuration
public class HandoffWebhookSecurityConfig {

    @Bean
    @Order(-10)
    public SecurityFilterChain handoffWebhookFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/handoff/webhook/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .securityContext(AbstractHttpConfigurer::disable);
        return http.build();
    }
}
