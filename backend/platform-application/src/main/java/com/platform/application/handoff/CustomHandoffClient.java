package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.config.HandoffProperties;
import com.platform.application.outbound.OutboundUrlPolicy;
import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Outbound half of the Voiceflow custom-handoff contract: {@code POST {baseUrl}/conversations},
 * {@code /conversations/{id}/messages}, {@code /conversations/{id}/end}, each with
 * {@code Authorization: Bearer <token>} and {@code X-Voiceflow-Idempotency-Key}.
 *
 * <p><b>SSRF</b>: the base URL is re-checked against {@link HandoffUrlPolicy} on every call, the
 * HTTP client's own {@link DnsResolver} is that policy (the socket connects only to a vetted
 * address), redirects are never followed (Voiceflow treats them as a non-retryable 400 too), no
 * proxy, no cookies.
 *
 * <p><b>Retries</b> (Voiceflow's own rule): 429, 5xx, timeouts and connection failures are retried up
 * to {@code platform.handoff.max-retries} (3) times with exponential backoff from
 * {@code retry-initial-delay} (0.5 s, doubling); other 4xx and a blocked target fail at once. Each
 * attempt has a {@code request-timeout} (10 s) connect/socket/response timeout. Retries carry the
 * same idempotency key, so the service can deduplicate.
 */
@Component
public class CustomHandoffClient implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(CustomHandoffClient.class);
    public static final String IDEMPOTENCY_HEADER = "X-Voiceflow-Idempotency-Key";

    /** One finished call: final HTTP status, parsed JSON body (or null) and the attempts used. */
    public record CallResult(int status, JsonNode body, int attempts) {
    }

    /** A call that failed after its retries (or immediately when not retryable). */
    public static class HandoffCallException extends RuntimeException {
        private final Integer status;
        private final int attempts;

        public HandoffCallException(String message, Integer status, int attempts, Throwable cause) {
            super(message, cause);
            this.status = status;
            this.attempts = attempts;
        }

        public Integer status() {
            return status;
        }

        public int attempts() {
            return attempts;
        }
    }

    /** Sleeps between attempts; swapped out in tests. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final OutboundUrlPolicy policy;
    private final ObjectMapper objectMapper;
    private final CloseableHttpClient httpClient;
    private final int maxRetries;
    private final Duration initialDelay;
    private final Sleeper sleeper;

    @Autowired
    public CustomHandoffClient(
            HandoffUrlPolicy policy, ObjectMapper objectMapper,
            HandoffProperties properties) {
        this(policy, objectMapper, properties, d -> Thread.sleep(d.toMillis()));
    }

    public CustomHandoffClient(OutboundUrlPolicy policy, ObjectMapper objectMapper, HandoffProperties properties,
                               Sleeper sleeper) {
        this.policy = policy;
        this.objectMapper = objectMapper;
        this.maxRetries = Math.max(0, properties.maxRetries());
        this.initialDelay = properties.retryInitialDelay();
        this.sleeper = sleeper;
        this.httpClient = buildClient(policy, Timeout.ofMilliseconds(properties.requestTimeout().toMillis()));
    }

    private static CloseableHttpClient buildClient(OutboundUrlPolicy policy, Timeout timeout) {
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
     * POSTs {@code body} to {@code baseUrl + path}. Returns on any 2xx.
     *
     * @throws HandoffCallException on a non-2xx final status, a blocked target, or exhausted retries
     */
    public CallResult post(String baseUrl, String path, String bearerToken, String idempotencyKey, Object body) {
        String json;
        try {
            json = objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new HandoffCallException("Could not serialize the handoff request", null, 0, e);
        }
        URI uri;
        try {
            uri = policy.parseForFetch(join(baseUrl, path));
        } catch (RuntimeException e) {
            throw new HandoffCallException("Handoff target refused: " + e.getMessage(), null, 0, e);
        }
        int attempt = 0;
        while (true) {
            attempt++;
            Integer status = null;
            String failure;
            Throwable cause = null;
            try {
                policy.resolveForFetch(OutboundUrlPolicy.hostOf(uri));
                HttpPost request = new HttpPost(uri);
                if (bearerToken != null && !bearerToken.isBlank()) {
                    request.setHeader("Authorization", "Bearer " + bearerToken);
                }
                request.setHeader(IDEMPOTENCY_HEADER, idempotencyKey);
                request.setHeader("Accept", "application/json");
                request.setEntity(new StringEntity(json, ContentType.APPLICATION_JSON.withCharset(StandardCharsets.UTF_8)));
                Object[] response = httpClient.execute(request, r -> new Object[]{
                        r.getCode(), r.getEntity() == null ? "" : EntityUtils.toString(r.getEntity(), StandardCharsets.UTF_8)});
                status = (Integer) response[0];
                String text = (String) response[1];
                if (status >= 200 && status < 300) {
                    return new CallResult(status, parse(text), attempt);
                }
                failure = "HTTP " + status + errorCode(text);
                if (!(status == 429 || status >= 500)) {
                    throw new HandoffCallException("Handoff service returned " + failure, status, attempt, null);
                }
            } catch (HandoffCallException e) {
                throw e;
            } catch (BlockedOutboundTargetException e) {
                throw new HandoffCallException("Handoff target refused: " + e.getMessage(), null, attempt, e);
            } catch (UnknownHostException e) {
                failure = "host could not be resolved";
                cause = e;
            } catch (IOException e) {
                failure = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
                cause = e;
            }
            if (attempt > maxRetries) {
                throw new HandoffCallException("Handoff service call failed after " + attempt + " attempt(s): " + failure,
                        status, attempt, cause);
            }
            Duration delay = initialDelay.multipliedBy(1L << Math.min(attempt - 1, 10));
            log.warn("Handoff call {} failed ({}), retry {}/{} in {} ms", path, failure, attempt, maxRetries, delay.toMillis());
            try {
                sleeper.sleep(delay);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new HandoffCallException("Interrupted while retrying the handoff call", status, attempt, ie);
            }
        }
    }

    private JsonNode parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(text);
        } catch (Exception e) {
            return null;
        }
    }

    private String errorCode(String text) {
        JsonNode node = parse(text);
        JsonNode code = node == null ? null : node.path("error").path("code");
        return code != null && code.isTextual() ? " (" + code.asText() + ")" : "";
    }

    static String join(String baseUrl, String path) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return base + path;
    }

    @Override
    public void destroy() throws IOException {
        httpClient.close();
    }
}
