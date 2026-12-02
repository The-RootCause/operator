package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code platform.chat.*}: turn execution ({@code HopLoopRunner}).
 *
 * @param maxAgentHops          {@code max-agent-hops}: agent hops per turn, the first one included
 *                              (values below 1 are treated as 1 by {@code AgentRouter})
 * @param hopCapFallbackMessage {@code hop-cap-fallback-message}: reply when the hop cap is hit; blank
 *                              keeps the built-in default
 */
@Validated
@ConfigurationProperties(prefix = "platform.chat")
public record ChatProperties(@DefaultValue("4") int maxAgentHops, String hopCapFallbackMessage) {

    public ChatProperties {
        hopCapFallbackMessage = hopCapFallbackMessage == null ? "" : hopCapFallbackMessage;
    }
}
