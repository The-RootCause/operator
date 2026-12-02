package com.platform.application.webhook;

import com.platform.application.config.WebhookProperties;
import com.platform.application.outbound.OutboundUrlPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * Server-side guard for outbound webhook targets ({@code "not a url"} and
 * {@code http://169.254.169.254/latest/meta-data} were both accepted, and the dispatcher would
 * have POSTed signed payloads to the cloud metadata service from inside the backend's network).
 *
 * <p>The address rules are the shared {@link OutboundUrlPolicy}'s (see its javadoc): metadata /
 * link-local / unspecified / multicast always blocked; loopback / RFC 1918 / CGNAT / ULA blocked
 * unless {@code platform.webhooks.allow-private-targets=true}. Save-time rejections are a 400 on
 * field {@code url}; {@link #resolveForDelivery} is the dispatcher's DNS resolver (DNS-rebinding
 * safe).
 */
@Component
public class WebhookUrlPolicy extends OutboundUrlPolicy {

    /** Kept as an alias of the shared resolver type so existing callers/tests keep compiling. */
    @FunctionalInterface
    public interface HostResolver extends OutboundUrlPolicy.HostResolver {
    }

    @Autowired
    public WebhookUrlPolicy(WebhookProperties properties) {
        this(properties.allowPrivateTargets(), InetAddress::getAllByName);
    }

    WebhookUrlPolicy(boolean allowPrivateTargets, OutboundUrlPolicy.HostResolver resolver) {
        super(allowPrivateTargets, resolver, "url", "webhooks", "https://example.com/webhooks");
    }

    /** Delivery-time re-check (DNS rebinding); see {@link OutboundUrlPolicy#resolveForFetch}. */
    public InetAddress[] resolveForDelivery(String host) throws UnknownHostException {
        return resolveForFetch(host);
    }

    /** Parses and syntax-checks a stored URL at delivery time; same rules as on save. */
    public URI parseForDelivery(String url) {
        return parseForFetch(url);
    }

    @Override
    protected BlockedOutboundTargetException blocked(String message) {
        return new BlockedWebhookTargetException("Webhook target refused: " + message);
    }

    /** A delivery refused because its target is (now) disallowed - logged and recorded, never sent. */
    public static class BlockedWebhookTargetException extends BlockedOutboundTargetException {
        public BlockedWebhookTargetException(String message) {
            super(message);
        }
    }
}
