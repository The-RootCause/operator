package com.platform.application.handoff;

import com.platform.application.config.HandoffProperties;
import com.platform.application.outbound.OutboundUrlPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;

/**
 * SSRF guard for a human-handoff integration's {@code baseUrl}: the same address rules as webhooks
 * ({@link OutboundUrlPolicy}), its own opt-in {@code platform.handoff.allow-private-targets}
 * ({@code PLATFORM_HANDOFF_ALLOW_PRIVATE_TARGETS}, default {@code false}) for a handoff service on
 * localhost / {@code host.docker.internal} / a private network. Cloud metadata is always blocked.
 * Save-time rejections are a 400 on field {@code baseUrl}; every call re-resolves through
 * {@link CustomHandoffClient}'s pinned resolver (DNS-rebinding safe), redirects never followed.
 */
@Component
public class HandoffUrlPolicy extends OutboundUrlPolicy {

    @Autowired
    public HandoffUrlPolicy(HandoffProperties properties) {
        this(properties.allowPrivateTargets(), InetAddress::getAllByName);
    }

    public HandoffUrlPolicy(boolean allowPrivateTargets, OutboundUrlPolicy.HostResolver resolver) {
        super(allowPrivateTargets, resolver, "baseUrl", "handoff integrations", "https://handoff.example.com/api");
    }
}
