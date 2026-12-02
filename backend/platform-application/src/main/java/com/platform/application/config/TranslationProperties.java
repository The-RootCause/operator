package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * {@code platform.translation.*}: transcript translation ({@code ConversationTranslationService}).
 *
 * @param timeout {@code timeout} / {@code PLATFORM_TRANSLATION_TIMEOUT}: upper bound for one
 *                utility-model call (zero/negative fall back to 30 s in the service)
 */
@Validated
@ConfigurationProperties(prefix = "platform.translation")
public record TranslationProperties(@DefaultValue("PT30S") Duration timeout) {
}
