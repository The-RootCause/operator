package com.platform.application.outbound;

import com.platform.application.validation.InvalidFieldException;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Shared SSRF guard for every server-side fetch of a <b>user-supplied</b> URL: outbound webhooks
 * ({@code WebhookUrlPolicy}, flag {@code platform.webhooks.allow-private-targets}) and knowledge
 * base {@code URL} sources ({@code KnowledgeSourceUrlPolicy}, flag
 * {@code platform.knowledge.allow-private-sources}). Each use is a subclass with its own flag,
 * wording and request field; the address rules live here once.
 *
 * <p>Two checkpoints use the same address rules:
 * <ol>
 *   <li>{@link #validateForSave} on create/update - syntax (absolute {@code http}/{@code https}
 *       URL with a host, no embedded credentials) plus a DNS resolution of the host, every
 *       resolved address checked. Rejections are a 400 {@link InvalidFieldException} on the
 *       subclass's field.</li>
 *   <li>{@link #resolveForFetch} at send/fetch time - re-resolves and re-checks, and the HTTP
 *       client connects only to the addresses returned here (wire it in as the client's DNS
 *       resolver, see {@code PinnedHttpClients}). That closes DNS rebinding: a host that resolved to
 *       a public IP when saved and later points at {@code 127.0.0.1} or the metadata service is
 *       refused at fetch time. Callers never follow redirects automatically; each hop goes through
 *       {@link #parseForFetch} + {@link #resolveForFetch} again.</li>
 * </ol>
 *
 * <p>Address classes:
 * <ul>
 *   <li><b>Always blocked</b>: unspecified ({@code 0.0.0.0/8}, {@code ::}), link-local
 *       ({@code 169.254.0.0/16} - includes the AWS/GCP/Azure metadata IP - and {@code fe80::/10}),
 *       multicast, broadcast/reserved {@code 240.0.0.0/4}, Alibaba's {@code 100.100.100.200} and
 *       AWS's IPv6 IMDS {@code fd00:ec2::254}. Never allowed, whatever the flag says.</li>
 *   <li><b>Private - blocked unless the subclass's flag is on</b>: loopback ({@code 127.0.0.0/8},
 *       {@code ::1}), RFC 1918 ({@code 10/8}, {@code 172.16/12}, {@code 192.168/16}), CGNAT
 *       {@code 100.64/10}, benchmarking {@code 198.18/15} and IPv6 ULA {@code fc00::/7}. This is
 *       where Docker service names ({@code postgres}, {@code backend}, {@code minio}, ...) resolve.</li>
 * </ul>
 * IPv4-mapped/compatible, NAT64 ({@code 64:ff9b::/96}) and 6to4 ({@code 2002::/16}) IPv6 forms are
 * unwrapped to their embedded IPv4 address first, so {@code [::ffff:169.254.169.254]} is caught too.
 *
 * <p>Admin-configured endpoints (model-connection base URLs, vector database / reranker URLs) must
 * reach private hosts by design (Ollama on the host, Qdrant in Docker), so they don't use this
 * policy - only {@link #rejectCloudMetadataTarget}, which blocks the metadata service there too.
 */
public class OutboundUrlPolicy {

    /** Resolves a host name to every address it maps to - {@link InetAddress#getAllByName} in prod. */
    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    public static final int MAX_URL_LENGTH = 2048;

    private final boolean allowPrivateTargets;
    private final HostResolver resolver;
    private final String field;
    private final String targetNoun;
    private final String exampleUrl;

    /**
     * @param field         request field a save-time rejection is reported on (e.g. {@code url}, {@code uri})
     * @param targetNoun    plural noun for messages ("webhooks", "knowledge base sources")
     * @param exampleUrl    example shown in the "enter a valid URL" message
     */
    protected OutboundUrlPolicy(boolean allowPrivateTargets, HostResolver resolver, String field,
                                String targetNoun, String exampleUrl) {
        this.allowPrivateTargets = allowPrivateTargets;
        this.resolver = resolver;
        this.field = field;
        this.targetNoun = targetNoun;
        this.exampleUrl = exampleUrl;
    }

    public boolean allowsPrivateTargets() {
        return allowPrivateTargets;
    }

    /**
     * @return the trimmed URL to store
     * @throws InvalidFieldException when the URL is malformed, not http(s), or its host resolves to
     *         a blocked address
     */
    public String validateForSave(String url) {
        if (url == null || url.isBlank()) {
            throw invalid("Enter the URL.");
        }
        String trimmed = url.trim();
        if (trimmed.length() > MAX_URL_LENGTH) {
            throw invalid("The URL is too long (max " + MAX_URL_LENGTH + " characters).");
        }
        URI uri = parse(trimmed);
        String host = hostOf(uri);
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw invalid("The host \"" + host + "\" could not be resolved.");
        }
        for (InetAddress address : addresses) {
            String reason = blockReason(address);
            if (reason != null) {
                throw invalid("This URL points to " + reason + ", which " + targetNoun + " can't target"
                        + (isPrivateOnly(address) ? " unless private targets are enabled on this server." : "."));
            }
        }
        return trimmed;
    }

    /**
     * Fetch-time re-check (DNS rebinding). Returns the vetted addresses the HTTP client must
     * connect to - never re-resolve the host independently after calling this.
     *
     * @throws BlockedOutboundTargetException when any resolved address is blocked
     * @throws UnknownHostException when the host no longer resolves
     */
    public InetAddress[] resolveForFetch(String host) throws UnknownHostException {
        InetAddress[] addresses = resolver.resolve(host);
        if (addresses == null || addresses.length == 0) {
            throw new UnknownHostException(host);
        }
        for (InetAddress address : addresses) {
            String reason = blockReason(address);
            if (reason != null) {
                throw blocked("Host " + host + " resolved to " + address.getHostAddress() + " (" + reason + ")");
            }
        }
        return addresses;
    }

    /** Parses and syntax-checks a stored URL (or a redirect hop) at fetch time; same rules as on save. */
    public URI parseForFetch(String url) {
        try {
            URI uri = parse(url == null ? "" : url.trim());
            hostOf(uri);
            return uri;
        } catch (InvalidFieldException e) {
            throw blocked("Stored URL is not fetchable: " + e.getMessage());
        }
    }

    /** The bare host of a parsed URL, IPv6 brackets stripped (what {@link #resolveForFetch} takes). */
    public static String hostOf(URI uri) {
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new InvalidFieldException("url", "Enter a valid URL.");
        }
        // URI keeps IPv6 literals bracketed; InetAddress wants them bare.
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return host;
    }

    /** Overridable so a subclass can keep throwing its own historical exception type. */
    protected BlockedOutboundTargetException blocked(String message) {
        return new BlockedOutboundTargetException(message);
    }

    private URI parse(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw invalid("Enter a valid URL, e.g. " + exampleUrl + ".");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!uri.isAbsolute() || !(scheme.equals("http") || scheme.equals("https"))) {
            throw invalid("The URL must start with http:// or https://.");
        }
        if (uri.getRawUserInfo() != null) {
            throw invalid("Don't put credentials in the URL.");
        }
        if (uri.getPort() > 65535) {
            throw invalid("Enter a valid URL, e.g. " + exampleUrl + ".");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw invalid("Enter a valid URL, e.g. " + exampleUrl + ".");
        }
        return uri;
    }

    /** @return a human description of why {@code address} is blocked under this policy, or null. */
    public String blockReason(InetAddress address) {
        String always = alwaysBlockedReason(address);
        if (always != null) {
            return always;
        }
        if (!allowPrivateTargets) {
            return privateReason(address);
        }
        return null;
    }

    private static boolean isPrivateOnly(InetAddress address) {
        return alwaysBlockedReason(address) == null && privateReason(address) != null;
    }

    public static String alwaysBlockedReason(InetAddress address) {
        byte[] v4 = embeddedIpv4(address);
        if (v4 != null) {
            int a = v4[0] & 0xff;
            if (a == 0) {
                return "an unspecified address";
            }
            String metadata = metadataReason(address);
            if (metadata != null) {
                return metadata;
            }
            if (a >= 224) {
                return "a multicast, broadcast or reserved address";
            }
            return null;
        }
        if (address.isAnyLocalAddress()) {
            return "an unspecified address";
        }
        String metadata = metadataReason(address);
        if (metadata != null) {
            return metadata;
        }
        if (address.isLinkLocalAddress()) {
            return "a link-local address";
        }
        if (address.isMulticastAddress()) {
            return "a multicast address";
        }
        return null;
    }

    /**
     * Cloud instance-metadata services: IPv4 link-local {@code 169.254.0.0/16} (AWS/GCP/Azure/
     * DigitalOcean/OpenStack all serve on {@code 169.254.169.254}; ECS task metadata on
     * {@code 169.254.170.2}), Alibaba's {@code 100.100.100.200} and AWS's IPv6 {@code fd00:ec2::254}.
     */
    public static String metadataReason(InetAddress address) {
        byte[] v4 = embeddedIpv4(address);
        if (v4 != null) {
            int a = v4[0] & 0xff;
            int b = v4[1] & 0xff;
            int c = v4[2] & 0xff;
            int d = v4[3] & 0xff;
            if (a == 169 && b == 254) {
                return "a link-local or cloud metadata address";
            }
            if (a == 100 && b == 100 && c == 100 && d == 200) {
                return "a cloud metadata address";
            }
            return null;
        }
        byte[] v6 = address.getAddress();
        // fd00:ec2::254 - AWS IMDS over IPv6.
        if (v6.length == 16 && (v6[0] & 0xff) == 0xfd && v6[1] == 0 && (v6[2] & 0xff) == 0x0e && (v6[3] & 0xff) == 0xc2
                && allZero(v6, 4, 14) && v6[14] == 0x02 && (v6[15] & 0xff) == 0x54) {
            return "a cloud metadata address";
        }
        return null;
    }

    public static String privateReason(InetAddress address) {
        byte[] v4 = embeddedIpv4(address);
        if (v4 != null) {
            int a = v4[0] & 0xff;
            int b = v4[1] & 0xff;
            if (a == 127) {
                return "a loopback address";
            }
            if (a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)) {
                return "a private network address";
            }
            if (a == 100 && b >= 64 && b <= 127) {
                return "a carrier-grade NAT address";
            }
            if (a == 198 && (b == 18 || b == 19)) {
                return "a reserved benchmarking address";
            }
            return null;
        }
        byte[] v6 = address.getAddress();
        if (address.isLoopbackAddress()) {
            return "a loopback address";
        }
        if ((v6[0] & 0xfe) == 0xfc) {
            return "a private network address";
        }
        return null;
    }

    /**
     * For ADMIN-configured endpoints that legitimately point at private hosts (model-connection
     * base URLs, vector database / reranker URLs): those may target loopback/RFC 1918/Docker names,
     * but never the cloud metadata service. Rejects a URL whose host is, or currently resolves to, a
     * metadata address. A host that doesn't resolve (yet) is let through - the connection test
     * reports it - so this never blocks a valid config just because DNS is offline.
     *
     * @throws IllegalArgumentException (a 400) naming {@code label}
     */
    public static void rejectCloudMetadataTarget(String url, String label) {
        rejectCloudMetadataTarget(url, label, InetAddress::getAllByName);
    }

    public static void rejectCloudMetadataTarget(String url, String label, HostResolver resolver) {
        if (url == null || url.isBlank()) {
            return;
        }
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            return; // syntax is the caller's own validation's job
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return;
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException | RuntimeException e) {
            return;
        }
        if (addresses == null) {
            return;
        }
        for (InetAddress address : addresses) {
            if (metadataReason(address) != null) {
                throw new IllegalArgumentException(label + " points to a cloud metadata address ("
                        + address.getHostAddress() + "), which the platform never connects to");
            }
        }
    }

    /**
     * The IPv4 address {@code address} really targets: itself for IPv4, or the embedded address of
     * an IPv4-mapped ({@code ::ffff:a.b.c.d}), IPv4-compatible ({@code ::a.b.c.d}), NAT64
     * ({@code 64:ff9b::a.b.c.d}) or 6to4 ({@code 2002:aabb:ccdd::}) IPv6 address. Null otherwise.
     */
    public static byte[] embeddedIpv4(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            return bytes;
        }
        if (!(address instanceof Inet6Address) || bytes.length != 16) {
            return null;
        }
        // ::ffff:a.b.c.d
        if (allZero(bytes, 0, 10) && (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff) {
            return new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]};
        }
        // ::a.b.c.d (deprecated compatible form) - but not :: or ::1 themselves.
        if (allZero(bytes, 0, 12) && !(allZero(bytes, 12, 15) && (bytes[15] == 0 || bytes[15] == 1))) {
            return new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]};
        }
        // 64:ff9b::a.b.c.d (NAT64 well-known prefix)
        if (bytes[0] == 0 && bytes[1] == 0x64 && (bytes[2] & 0xff) == 0xff && (bytes[3] & 0xff) == 0x9b
                && allZero(bytes, 4, 12)) {
            return new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]};
        }
        // 2002:aabb:ccdd::/48 (6to4)
        if (bytes[0] == 0x20 && bytes[1] == 0x02) {
            return new byte[] {bytes[2], bytes[3], bytes[4], bytes[5]};
        }
        return null;
    }

    private static boolean allZero(byte[] bytes, int fromInclusive, int toExclusive) {
        for (int i = fromInclusive; i < toExclusive; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private InvalidFieldException invalid(String message) {
        return new InvalidFieldException(field, message);
    }

    /** A fetch/delivery refused because its target is (now) disallowed - logged, never sent. */
    public static class BlockedOutboundTargetException extends RuntimeException {
        public BlockedOutboundTargetException(String message) {
            super(message);
        }
    }
}
