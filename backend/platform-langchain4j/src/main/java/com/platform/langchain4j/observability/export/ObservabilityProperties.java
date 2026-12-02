package com.platform.langchain4j.observability.export;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code platform.observability.*}: global OTLP exporters plus the content-capture switch.
 *
 * <p>Env-var form (Spring relaxed binding removes dashes, it does not turn them into underscores):
 * <pre>
 * OBSERVABILITY_CAPTURE_CONTENT=false                       # mapped explicitly in application.yml
 * PLATFORM_OBSERVABILITY_EXPORTERS_0_PRESET=braintrust
 * PLATFORM_OBSERVABILITY_EXPORTERS_0_HEADERS=Authorization=Bearer sk-...,x-bt-parent=project_name:demo
 * PLATFORM_OBSERVABILITY_EXPORTERS_1_ENDPOINT=http://phoenix:6006/v1/traces
 * PLATFORM_OBSERVABILITY_EXPORTERS_1_CAPTURECONTENT=false
 * </pre>
 * No enabled exporter and no per-project destination means nothing is sampled or exported.
 */
@ConfigurationProperties("platform.observability")
public class ObservabilityProperties {

    /** Global switch: {@code false} records no message/input/output/document bodies at all. */
    private boolean captureContent = true;

    /** Per-project destinations only: allow loopback/RFC 1918/Docker-service endpoints. */
    private boolean allowPrivateTargets = false;

    /** {@code service.name} resource attribute. */
    private String serviceName = "platform-backend";

    /** {@code openinference.project.name} resource attribute for global exporters (Phoenix / Arize). */
    private String projectName = "platform";

    /** How long a project's destination list / an environment's secret set is cached. */
    private Duration cacheTtl = Duration.ofSeconds(30);

    private List<Exporter> exporters = new ArrayList<>();

    public static class Exporter {
        private String name;
        private String preset;
        private String endpoint;
        private String protocol;
        /** {@code OTEL_EXPORTER_OTLP_HEADERS} format: {@code k=v,k2=v2} (split on the first '='). */
        private String headers;
        private Boolean enabled;
        private Boolean captureContent;
        private Duration timeout;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getPreset() {
            return preset;
        }

        public void setPreset(String preset) {
            this.preset = preset;
        }

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public String getProtocol() {
            return protocol;
        }

        public void setProtocol(String protocol) {
            this.protocol = protocol;
        }

        public String getHeaders() {
            return headers;
        }

        public void setHeaders(String headers) {
            this.headers = headers;
        }

        public Boolean getEnabled() {
            return enabled;
        }

        public void setEnabled(Boolean enabled) {
            this.enabled = enabled;
        }

        public Boolean getCaptureContent() {
            return captureContent;
        }

        public void setCaptureContent(Boolean captureContent) {
            this.captureContent = captureContent;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }
    }

    public boolean isCaptureContent() {
        return captureContent;
    }

    public void setCaptureContent(boolean captureContent) {
        this.captureContent = captureContent;
    }

    public boolean isAllowPrivateTargets() {
        return allowPrivateTargets;
    }

    public void setAllowPrivateTargets(boolean allowPrivateTargets) {
        this.allowPrivateTargets = allowPrivateTargets;
    }

    public String getServiceName() {
        return serviceName;
    }

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    public String getProjectName() {
        return projectName;
    }

    public void setProjectName(String projectName) {
        this.projectName = projectName;
    }

    public Duration getCacheTtl() {
        return cacheTtl;
    }

    public void setCacheTtl(Duration cacheTtl) {
        this.cacheTtl = cacheTtl;
    }

    public List<Exporter> getExporters() {
        return exporters;
    }

    public void setExporters(List<Exporter> exporters) {
        this.exporters = exporters == null ? new ArrayList<>() : exporters;
    }
}
