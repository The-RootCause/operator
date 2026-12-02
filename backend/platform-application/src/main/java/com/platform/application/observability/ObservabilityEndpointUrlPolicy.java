package com.platform.application.observability;

import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.langchain4j.observability.export.ObservabilityProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;

/**
 * SSRF guard for a per-project observability destination's {@code endpoint}: the shared
 * {@link OutboundUrlPolicy} address rules, with its own opt-in
 * {@code platform.observability.allow-private-targets} ({@code PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS},
 * default {@code false}) for a collector on localhost / a Docker service / a private network. Cloud
 * metadata is always blocked. Save-time rejections are a 400 on field {@code endpoint}; the
 * {@link ProjectObservabilityPortImpl} and the test call re-check at use time.
 */
@Component
public class ObservabilityEndpointUrlPolicy extends OutboundUrlPolicy {

    @Autowired
    public ObservabilityEndpointUrlPolicy(ObservabilityProperties properties) {
        this(properties.isAllowPrivateTargets(), InetAddress::getAllByName);
    }

    public ObservabilityEndpointUrlPolicy(boolean allowPrivateTargets, OutboundUrlPolicy.HostResolver resolver) {
        super(allowPrivateTargets, resolver, "endpoint", "observability destinations", "https://collector.example.com/v1/traces");
    }
}
