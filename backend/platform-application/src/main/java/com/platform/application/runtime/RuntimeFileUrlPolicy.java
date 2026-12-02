package com.platform.application.runtime;

import com.platform.application.config.RuntimeProperties;
import com.platform.application.outbound.OutboundUrlPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;

/**
 * SSRF policy for external URLs in a V4 {@code file} action (anything that is not one of our own
 * {@code /v4/files/...} uploads). Same rules as webhooks/KB sources ({@link OutboundUrlPolicy}):
 * http(s) only, no credentials, every resolved address checked, metadata/link-local always
 * blocked; loopback/RFC 1918/CGNAT/ULA only with {@code platform.runtime.files.allow-private-urls}
 * ({@code PLATFORM_RUNTIME_ALLOW_PRIVATE_FILE_URLS}). Fetched only via {@code PinnedHttpFetcher}.
 */
@Component
public class RuntimeFileUrlPolicy extends OutboundUrlPolicy {

    @Autowired
    public RuntimeFileUrlPolicy(RuntimeProperties properties) {
        this(properties.files().allowPrivateUrls(), InetAddress::getAllByName);
    }

    public RuntimeFileUrlPolicy(boolean allowPrivate, OutboundUrlPolicy.HostResolver resolver) {
        super(allowPrivate, resolver, "action.payload.files", "runtime file attachments", "https://example.com/invoice.pdf");
    }
}
