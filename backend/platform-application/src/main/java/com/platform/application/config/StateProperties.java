package com.platform.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code platform.state.*}: conversation-state schema detection ({@code StateShapeObservationService}).
 *
 * @param schemaDetection {@code schema-detection.*}
 */
@Validated
@ConfigurationProperties(prefix = "platform.state")
public record StateProperties(@DefaultValue SchemaDetection schemaDetection) {

    /**
     * @param enabled        {@code enabled} / {@code PLATFORM_STATE_SCHEMA_DETECTION_ENABLED}
     * @param async          {@code async}: observe off the request path (ITs set {@code false})
     * @param minOccurrences {@code min-occurrences} / {@code PLATFORM_STATE_SCHEMA_MIN_OCCURRENCES}: sightings
     *                       before an undeclared key is suggested (values below 1 are treated as 1)
     */
    public record SchemaDetection(@DefaultValue("true") boolean enabled, @DefaultValue("true") boolean async,
                                  @DefaultValue("3") int minOccurrences) {
    }
}
