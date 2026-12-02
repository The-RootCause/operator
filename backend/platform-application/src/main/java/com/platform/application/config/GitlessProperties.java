package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code platform.gitless.*}: gitless project versioning.
 *
 * @param backfillOnStartup {@code backfill-on-startup}: run {@code GitlessRepositoryBackfill} on startup
 */
@Validated
@ConfigurationProperties(prefix = "platform.gitless")
public record GitlessProperties(@DefaultValue("true") boolean backfillOnStartup) {
}
