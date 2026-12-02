package com.platform.application.runtime;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers {@link UnconfiguredHandoffPort} unless a real {@link HandoffPort} bean exists. Register
 * the real implementation as a component-scanned {@code @Component}/{@code @Service}: scanned beans
 * are registered before {@code @Bean} conditions are evaluated, so this default backs off.
 */
@Configuration
public class HandoffPortDefaults {

    @Bean
    @ConditionalOnMissingBean(HandoffPort.class)
    public HandoffPort unconfiguredHandoffPort() {
        return new UnconfiguredHandoffPort();
    }
}
