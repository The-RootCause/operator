package com.platform.application.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.webhook.WebhookUrlPolicy.BlockedWebhookTargetException;
import com.platform.persistence.jpa.entity.WebhookSubscriptionDeliveryEntity;
import com.platform.persistence.jpa.repository.WebhookSubscriptionDeliveryRepository;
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
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Performs the actual per-subscription HTTP POST for an outbound webhook delivery, off the
 * request/streaming-callback thread. Split out into its own bean (rather than an {@code @Async}
 * method on {@link WebhookDeliveryService} itself) specifically so Spring's AOP proxy actually
 * intercepts the call - an {@code @Async} method invoked via {@code this.foo()} from within the
 * same class (self-invocation) silently runs synchronously, since it bypasses the proxy. Calling
 * across two beans avoids that trap entirely.
 *
 * <p><b>SSRF / DNS-rebinding guard.</b> The stored URL is re-validated at send time by
 * {@link WebhookUrlPolicy}: the host is resolved, every address checked against the blocked
 * ranges, and the HTTP client's own {@link DnsResolver} is that same policy - so the socket only
 * ever connects to an address that was just vetted (a host that flips to {@code 127.0.0.1} or
 * {@code 169.254.169.254} between save and delivery is refused, not sent). Redirects are never
 * followed (a 3xx to an internal address would bypass the check) and no system proxy is used.
 * Apache HttpClient 5 rather than {@code java.net.http.HttpClient} for exactly this reason: the
 * JDK client has no resolver hook.
 *
 * <p>5-second connect, response and socket timeouts. On any non-2xx response, timeout, blocked
 * target or connection error: logs server-side (never retries, never propagates back into the
 * conversation-turn code path) and records one delivery-history attempt either way.
 */
@Service
public class WebhookAsyncDispatcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(WebhookAsyncDispatcher.class);
    private static final Timeout REQUEST_TIMEOUT = Timeout.ofSeconds(5);

    private final WebhookSubscriptionDeliveryRepository deliveryRepository;
    private final ObjectMapper objectMapper;
    private final WebhookUrlPolicy urlPolicy;
    private final CloseableHttpClient httpClient;

    @Autowired
    public WebhookAsyncDispatcher(
            WebhookSubscriptionDeliveryRepository deliveryRepository, ObjectMapper objectMapper,
            WebhookUrlPolicy urlPolicy) {
        this(deliveryRepository, objectMapper, urlPolicy, buildHttpClient(urlPolicy));
    }

    WebhookAsyncDispatcher(
            WebhookSubscriptionDeliveryRepository deliveryRepository, ObjectMapper objectMapper,
            WebhookUrlPolicy urlPolicy, CloseableHttpClient httpClient) {
        this.deliveryRepository = deliveryRepository;
        this.objectMapper = objectMapper;
        this.urlPolicy = urlPolicy;
        this.httpClient = httpClient;
    }

    static CloseableHttpClient buildHttpClient(WebhookUrlPolicy urlPolicy) {
        DnsResolver vettedResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return urlPolicy.resolveForDelivery(host);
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
                                .setConnectTimeout(REQUEST_TIMEOUT)
                                .setSocketTimeout(REQUEST_TIMEOUT)
                                .build())
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(REQUEST_TIMEOUT)
                        .setConnectionRequestTimeout(REQUEST_TIMEOUT)
                        .setRedirectsEnabled(false)
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .build();
    }

    /**
     * POSTs {@code body} (the already-serialized JSON payload envelope) to {@code url}, signed
     * with an HMAC-SHA256 of the raw request-body bytes keyed by {@code decryptedSecret}
     * (GitHub/Stripe-style: {@code X-Webhook-Signature: sha256=<hex>}).
     */
    @Async(WebhookAsyncConfig.EXECUTOR_BEAN_NAME)
    public void dispatch(UUID subscriptionId, String url, String decryptedSecret, WebhookEventType eventType, String body) {
        Integer responseStatus = null;
        String error = null;
        try {
            URI uri = urlPolicy.parseForDelivery(url);
            // Explicit check before connecting, so a blocked target never reaches the client at
            // all (also covers IP-literal hosts); the client's DnsResolver re-applies it on connect.
            urlPolicy.resolveForDelivery(hostOf(uri));

            String signature = "sha256=" + hmacSha256Hex(decryptedSecret, body);
            HttpPost request = new HttpPost(uri);
            request.setHeader("X-Webhook-Event", eventType.wireValue());
            request.setHeader("X-Webhook-Signature", signature);
            request.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON.withCharset(StandardCharsets.UTF_8)));
            responseStatus = httpClient.execute(request, response -> {
                EntityUtils.consume(response.getEntity());
                return response.getCode();
            });
            if (responseStatus < 200 || responseStatus >= 300) {
                log.warn("Webhook delivery non-2xx response: subscription={} url={} event={} status={}",
                        subscriptionId, url, eventType.wireValue(), responseStatus);
            }
        } catch (BlockedWebhookTargetException e) {
            error = "Blocked: " + e.getMessage();
            log.warn("Webhook delivery refused (blocked target): subscription={} event={}: {}",
                    subscriptionId, eventType.wireValue(), e.getMessage());
        } catch (Exception e) {
            error = e.toString();
            log.error("Webhook delivery failed: subscription={} url={} event={}",
                    subscriptionId, url, eventType.wireValue(), e);
        }
        recordDeliveryHistory(subscriptionId, eventType, body, responseStatus, error);
    }

    private static String hostOf(URI uri) {
        String host = uri.getHost();
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    private void recordDeliveryHistory(
            UUID subscriptionId, WebhookEventType eventType, String body, Integer responseStatus, String error) {
        try {
            JsonNode requestBody = objectMapper.readTree(body);
            WebhookSubscriptionDeliveryEntity entity = WebhookSubscriptionDeliveryEntity.builder()
                    .webhookSubscriptionId(subscriptionId)
                    .eventType(eventType.wireValue())
                    .requestBody(requestBody)
                    .responseStatus(responseStatus)
                    .error(error)
                    .deliveredAt(Instant.now())
                    .build();
            deliveryRepository.save(entity);
        } catch (Exception e) {
            // Never let a history-write failure surface anywhere - this table is purely for
            // debugging, not part of the delivery contract.
            log.error("Failed to record webhook delivery history for subscription {}", subscriptionId, e);
        }
    }

    @Override
    public void destroy() throws IOException {
        httpClient.close();
    }

    private static String hmacSha256Hex(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] hmacBytes = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hmacBytes);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 for webhook signature", e);
        }
    }
}
