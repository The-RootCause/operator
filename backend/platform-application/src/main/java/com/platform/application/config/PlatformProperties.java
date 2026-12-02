package com.platform.application.config;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Top-level {@code platform.*} settings shared by several areas (every other {@code platform.<area>}
 * block has its own record in this package).
 *
 * @param publicBaseUrl {@code platform.public-base-url} / {@code PLATFORM_PUBLIC_BASE_URL}: the
 *                      browser-facing origin (frontend-next). Used to build SSO redirect/ACS values,
 *                      the handoff webhook URL and V4 runtime file URLs.
 */
@Validated
@ConfigurationProperties(prefix = "platform")
public record PlatformProperties(
        @NotNull @DefaultValue("http://localhost:23000") String publicBaseUrl) {

    /** {@link #publicBaseUrl} without a trailing slash. */
    public String publicBaseUrlWithoutTrailingSlash() {
        return publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl;
    }
}
