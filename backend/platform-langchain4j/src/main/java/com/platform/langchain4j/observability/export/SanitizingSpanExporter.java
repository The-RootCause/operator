package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.OpenInferenceAttributes;
import com.platform.langchain4j.variables.SecretRedactor;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.AttributeType;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The last step before bytes leave the process, applied per destination:
 * <ol>
 *   <li><b>Secret redaction</b> of every string (and string-array) value in span attributes, event
 *       attributes and the status description, using the span's environment's secret variables
 *       ({@code platform.environment_id} → {@link SecretRedactorLookup}). If the secrets cannot be
 *       loaded, content attributes are dropped instead (fail closed).</li>
 *   <li><b>Content stripping</b> when this destination has content capture off:
 *       {@link OpenInferenceAttributes#isContentKey} attributes are removed.</li>
 *   <li><b>Resource overlay</b>: destination-specific resource attributes (e.g. the Phoenix
 *       project name).</li>
 * </ol>
 */
public final class SanitizingSpanExporter implements SpanExporter {

    private final SpanExporter delegate;
    private final boolean captureContent;
    private final SecretRedactorLookup redactors;
    private final Map<String, String> resourceOverlay;

    public SanitizingSpanExporter(SpanExporter delegate, boolean captureContent, SecretRedactorLookup redactors,
                                  Map<String, String> resourceOverlay) {
        this.delegate = delegate;
        this.captureContent = captureContent;
        this.redactors = redactors == null ? SecretRedactorLookup.none() : redactors;
        this.resourceOverlay = resourceOverlay == null ? Map.of() : Map.copyOf(resourceOverlay);
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        List<SpanData> sanitized = new ArrayList<>(spans.size());
        for (SpanData span : spans) {
            sanitized.add(sanitize(span));
        }
        return delegate.export(sanitized);
    }

    SpanData sanitize(SpanData span) {
        SecretRedactor redactor;
        boolean keepContent = captureContent;
        try {
            redactor = redactors.forEnvironment(parseUuid(
                    span.getAttributes().get(OpenInferenceAttributes.PLATFORM_ENVIRONMENT_ID_KEY)));
        } catch (RuntimeException e) {
            redactor = SecretRedactor.none();
            keepContent = false;
        }
        Attributes attributes = clean(span.getAttributes(), redactor, keepContent);
        List<EventData> events = new ArrayList<>(span.getEvents().size());
        for (EventData event : span.getEvents()) {
            events.add(EventData.create(event.getEpochNanos(), event.getName(),
                    clean(event.getAttributes(), redactor, keepContent), event.getTotalAttributeCount()));
        }
        StatusData status = span.getStatus();
        if (status.getDescription() != null && !status.getDescription().isEmpty()) {
            status = StatusData.create(status.getStatusCode(), redactor.redact(status.getDescription()));
        }
        Resource resource = span.getResource();
        if (!resourceOverlay.isEmpty()) {
            AttributesBuilder overlay = Attributes.builder();
            resourceOverlay.forEach(overlay::put);
            resource = resource.merge(Resource.create(overlay.build()));
        }
        return new Sanitized(span, attributes, events, status, resource);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Attributes clean(Attributes source, SecretRedactor redactor, boolean keepContent) {
        AttributesBuilder builder = Attributes.builder();
        source.forEach((key, value) -> {
            if (!keepContent && OpenInferenceAttributes.isContentKey(key.getKey())) {
                return;
            }
            if (key.getType() == AttributeType.STRING) {
                builder.put((AttributeKey<String>) key, redactor.redact((String) value));
            } else if (key.getType() == AttributeType.STRING_ARRAY) {
                List<String> redacted = ((List<String>) value).stream().map(redactor::redact).toList();
                builder.put((AttributeKey<List<String>>) key, redacted);
            } else {
                builder.put((AttributeKey) key, value);
            }
        });
        return builder.build();
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    @Override
    public void close() {
        delegate.close();
    }

    private static final class Sanitized extends DelegatingSpanData {
        private final Attributes attributes;
        private final List<EventData> events;
        private final StatusData status;
        private final Resource resource;

        Sanitized(SpanData delegate, Attributes attributes, List<EventData> events, StatusData status, Resource resource) {
            super(delegate);
            this.attributes = attributes;
            this.events = List.copyOf(events);
            this.status = status;
            this.resource = resource;
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        @Override
        public int getTotalAttributeCount() {
            return attributes.size();
        }

        @Override
        public List<EventData> getEvents() {
            return events;
        }

        @Override
        public StatusData getStatus() {
            return status;
        }

        @Override
        public Resource getResource() {
            return resource;
        }
    }
}
