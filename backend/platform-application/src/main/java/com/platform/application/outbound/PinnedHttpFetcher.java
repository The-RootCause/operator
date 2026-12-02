package com.platform.application.outbound;

import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * SSRF-safe HTTP GET for a user-supplied URL, enforcing an {@link OutboundUrlPolicy} at every
 * step:
 * <ul>
 *   <li>the URL is parsed and checked (http/https only, no credentials) and its host resolved and
 *       vetted before any connection is opened (covers IP-literal hosts too);</li>
 *   <li>the client's own {@link DnsResolver} is the policy, so the socket connects only to an
 *       address that was just vetted - no second, rebindable lookup;</li>
 *   <li>automatic redirects are off; up to {@link #MAX_REDIRECTS} hops are followed by hand and
 *       each {@code Location} goes through the same checks, so a public URL that 302s to
 *       {@code http://169.254.169.254/} or {@code http://postgres:5432} is refused;</li>
 *   <li>no system proxy, no cookies, no retries, and the body is capped at {@code maxBytes}.</li>
 * </ul>
 */
public class PinnedHttpFetcher implements Closeable {

    public static final int MAX_REDIRECTS = 5;

    /** A fetched body. {@code finalUri} is the URL after redirects. */
    public record Fetched(URI finalUri, int status, String body, String contentType) {
    }

    /** A fetched binary body (see {@link #getBytes}). */
    public record FetchedBytes(URI finalUri, int status, byte[] body, String contentType) {
    }

    /**
     * Same SSRF-safe, IP-pinned, redirect-re-checking GET as {@link #get}, returning the raw bytes
     * (capped at {@code maxBytes}) — for binary content such as V4 runtime file attachments.
     */
    public FetchedBytes getBytes(String url) {
        AtomicReference<byte[]> bytes = new AtomicReference<>();
        Fetched fetched = fetch(url, (entity, contentType) -> {
            bytes.set(readBytesCapped(entity));
            return "";
        });
        return new FetchedBytes(fetched.finalUri(), fetched.status(), bytes.get(), fetched.contentType());
    }

    @FunctionalInterface
    private interface BodyReader {
        String read(HttpEntity entity, String contentType) throws IOException;
    }

    private final OutboundUrlPolicy policy;
    private final CloseableHttpClient httpClient;
    private final long maxBytes;

    public PinnedHttpFetcher(OutboundUrlPolicy policy, Timeout timeout, long maxBytes) {
        this.policy = policy;
        this.maxBytes = maxBytes;
        this.httpClient = buildClient(policy, timeout);
    }

    static CloseableHttpClient buildClient(OutboundUrlPolicy policy, Timeout timeout) {
        DnsResolver vettedResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return policy.resolveForFetch(host);
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(vettedResolver)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(timeout)
                                .setSocketTimeout(timeout)
                                .build())
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(timeout)
                        .setConnectionRequestTimeout(timeout)
                        .setRedirectsEnabled(false)
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .build();
    }

    /**
     * @throws BlockedOutboundTargetException when the URL, or any redirect hop, is disallowed
     * @throws IllegalStateException on a non-2xx final status, too many redirects, an oversized
     *         body or an I/O failure
     */
    public Fetched get(String url) {
        return fetch(url, this::readCapped);
    }

    private Fetched fetch(String url, BodyReader reader) {
        URI current = policy.parseForFetch(url);
        for (int hop = 0; ; hop++) {
            try {
                // Explicit check before connecting (IP literals, clear error); the client's
                // DnsResolver re-applies it on connect.
                policy.resolveForFetch(OutboundUrlPolicy.hostOf(current));
            } catch (UnknownHostException e) {
                throw new IllegalStateException("Host could not be resolved: " + e.getMessage(), e);
            }
            HttpGet request = new HttpGet(current);
            final URI requested = current;
            Fetched fetched;
            try {
                fetched = httpClient.execute(request, response -> {
                    int status = response.getCode();
                    if (status >= 300 && status < 400) {
                        Header location = response.getFirstHeader("Location");
                        return new Fetched(requested, status, location == null ? null : location.getValue(), null);
                    }
                    HttpEntity entity = response.getEntity();
                    String contentType = entity == null ? null : entity.getContentType();
                    String body = entity == null ? "" : reader.read(entity, contentType);
                    return new Fetched(requested, status, body, contentType);
                });
            } catch (IOException e) {
                throw new IllegalStateException("Failed to fetch URL: " + e.getMessage(), e);
            }
            int status = fetched.status();
            if (status >= 300 && status < 400) {
                if (fetched.body() == null || fetched.body().isBlank()) {
                    throw new IllegalStateException("URL fetch returned HTTP " + status + " without a Location");
                }
                if (hop >= MAX_REDIRECTS) {
                    throw new IllegalStateException("Too many redirects (max " + MAX_REDIRECTS + ")");
                }
                URI next;
                try {
                    next = current.resolve(fetched.body().trim());
                } catch (IllegalArgumentException e) {
                    throw new BlockedOutboundTargetException("Redirect to an invalid URL: " + fetched.body());
                }
                current = policy.parseForFetch(next.toString());
                continue;
            }
            if (status < 200 || status >= 300) {
                throw new IllegalStateException("URL fetch returned HTTP " + status);
            }
            return fetched;
        }
    }

    private byte[] readBytesCapped(HttpEntity entity) throws IOException {
        if (entity.getContentLength() > maxBytes) {
            throw new IllegalStateException("URL content exceeds the " + maxBytes + " byte limit");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = entity.getContent()) {
            if (in == null) {
                return new byte[0];
            }
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IllegalStateException("URL content exceeds the " + maxBytes + " byte limit");
                }
                out.write(buffer, 0, read);
            }
        }
        return out.toByteArray();
    }

    private String readCapped(HttpEntity entity, String contentType) throws IOException {
        if (entity.getContentLength() > maxBytes) {
            throw new IllegalStateException("URL content exceeds the " + maxBytes + " byte ingestion limit");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = entity.getContent()) {
            if (in == null) {
                return "";
            }
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IllegalStateException("URL content exceeds the " + maxBytes + " byte ingestion limit");
                }
                out.write(buffer, 0, read);
            }
        }
        Charset charset = StandardCharsets.UTF_8;
        if (contentType != null) {
            try {
                Charset declared = ContentType.parse(contentType).getCharset();
                if (declared != null) {
                    charset = declared;
                }
            } catch (RuntimeException ignored) {
                // malformed Content-Type: fall back to UTF-8
            }
        }
        return out.toString(charset);
    }

    /**
     * One SSRF-safe, IP-pinned request with an arbitrary method and an optional body (function
     * {@code webhook} steps). Redirects are <b>not</b> followed (a 3xx is returned as-is, so a body
     * is never replayed to a second host); any status is returned, the response body is capped at
     * {@code maxBytes}.
     *
     * @throws BlockedOutboundTargetException when the URL is disallowed
     * @throws IllegalStateException on an I/O failure or an oversized response
     */
    public Fetched send(String method, String url, Map<String, String> headers, String body, String contentType) {
        URI uri = policy.parseForFetch(url);
        try {
            policy.resolveForFetch(OutboundUrlPolicy.hostOf(uri));
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Host could not be resolved: " + e.getMessage(), e);
        }
        ClassicHttpRequest request =
                new HttpUriRequestBase(method.toUpperCase(Locale.ROOT), uri);
        if (headers != null) {
            headers.forEach((k, v) -> {
                if (k != null && v != null) {
                    request.setHeader(k, v);
                }
            });
        }
        if (body != null) {
            request.setEntity(new StringEntity(body,
                    ContentType.parse(contentType == null ? "application/json; charset=UTF-8" : contentType)));
        }
        try {
            return httpClient.execute(request, response -> {
                HttpEntity entity = response.getEntity();
                String responseType = entity == null ? null : entity.getContentType();
                String responseBody = entity == null ? "" : readCapped(entity, responseType);
                return new Fetched(uri, response.getCode(), responseBody, responseType);
            });
        } catch (IOException e) {
            throw new IllegalStateException("Request failed: " + e.getClass().getSimpleName(), e);
        }
    }

    @Override
    public void close() throws IOException {
        httpClient.close();
    }
}
