package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code platform.knowledge.*}: knowledge base URL-source SSRF guard ({@code KnowledgeSourceUrlPolicy}).
 * The upload store is {@link KbUploadsProperties} ({@code kb.uploads.*}).
 *
 * @param allowPrivateSources {@code allow-private-sources} / {@code PLATFORM_KNOWLEDGE_ALLOW_PRIVATE_SOURCES}
 */
@Validated
@ConfigurationProperties(prefix = "platform.knowledge")
public record KnowledgeProperties(@DefaultValue("false") boolean allowPrivateSources) {
}
