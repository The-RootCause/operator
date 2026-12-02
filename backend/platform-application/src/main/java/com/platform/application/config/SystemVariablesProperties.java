package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code platform.system-variables.*}: read-only {@code system.*} variables ({@code SystemVariablesService}).
 *
 * @param defaultTimezone {@code default-timezone} / {@code PLATFORM_SYSTEM_VARIABLES_DEFAULT_TIMEZONE}:
 *                        zone used when the conversation state has no valid {@code timezone} key
 *                        (an unparseable value falls back to UTC)
 */
@Validated
@ConfigurationProperties(prefix = "platform.system-variables")
public record SystemVariablesProperties(@DefaultValue("UTC") String defaultTimezone) {
}
