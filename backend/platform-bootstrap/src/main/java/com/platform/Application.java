package com.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * {@link ConfigurationPropertiesScan} registers every {@code @ConfigurationProperties} record under
 * {@code com.platform} (platform-application's {@code config} package, platform-api's
 * {@code RuntimeSocketProperties}, ...); see backend/CLAUDE.md "Configuration".
 */
@SpringBootApplication(scanBasePackages = "com.platform")
@ConfigurationPropertiesScan("com.platform")
public class Application {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
