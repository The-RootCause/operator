package com.platform.api.web;

import io.swagger.v3.oas.models.media.Schema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;

/**
 * Keeps internal enum values out of the public API description: {@code GitProvider.GITLESS} only
 * routes reads/writes to the gitless virtual repository (docs/gitless.md) and is never a project's
 * provider, so the documented {@code gitProvider} values stay GITHUB / GITLAB / GITEA.
 */
@Configuration
public class OpenApiConfig {

    static final String INTERNAL_GIT_PROVIDER = "GITLESS";

    @Bean
    public OpenApiCustomizer hideInternalEnumValues() {
        return openApi -> {
            if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
                return;
            }
            openApi.getComponents().getSchemas().values().forEach(OpenApiConfig::strip);
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void strip(Schema schema) {
        if (schema == null) {
            return;
        }
        List enumValues = schema.getEnum();
        if (enumValues != null && enumValues.contains(INTERNAL_GIT_PROVIDER)) {
            enumValues.remove(INTERNAL_GIT_PROVIDER);
        }
        Map<String, Schema> properties = schema.getProperties();
        if (properties != null) {
            properties.values().forEach(OpenApiConfig::strip);
        }
        strip(schema.getItems());
    }
}
