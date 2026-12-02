package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.annotation.AnnotationUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds {@code @ConfigurationProperties} records for unit tests the way Spring Boot binds them, so
 * the defaults always come from the record itself ({@code @DefaultValue} / compact constructor).
 */
public final class TestProperties {

    private TestProperties() {
    }

    /** The record with every default. */
    public static <T> T defaults(Class<T> type) {
        return bind(type, Map.of());
    }

    /**
     * The record with {@code overrides} (keys relative to the record's prefix, e.g.
     * {@code "files.max-per-turn"}) on top of the defaults.
     */
    public static <T> T bind(Class<T> type, Map<String, ?> overrides) {
        ConfigurationProperties annotation = AnnotationUtils.findAnnotation(type, ConfigurationProperties.class);
        if (annotation == null) {
            throw new IllegalArgumentException(type + " is not @ConfigurationProperties");
        }
        String prefix = annotation.prefix();
        Map<String, Object> source = new LinkedHashMap<>();
        overrides.forEach((key, value) -> source.put(prefix + "." + key, value));
        return new Binder(new MapConfigurationPropertySource(source)).bindOrCreate(prefix, type);
    }
}
