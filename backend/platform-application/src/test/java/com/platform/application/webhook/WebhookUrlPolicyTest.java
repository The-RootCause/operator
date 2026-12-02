package com.platform.application.webhook;

import com.platform.application.validation.InvalidFieldException;
import com.platform.application.webhook.WebhookUrlPolicy.BlockedWebhookTargetException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Webhook URLs are validated server-side and SSRF targets are refused, at save and send time. */
class WebhookUrlPolicyTest {

    private static InetAddress ip(String literal) {
        try {
            return InetAddress.getByName(literal); // literal: no DNS lookup
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Fake DNS: fixed host -> address table; IP literals resolve to themselves; anything else is unknown. */
    private static WebhookUrlPolicy.HostResolver fakeDns(Map<String, String> table) {
        return host -> {
            String address = table.get(host);
            if (address != null) {
                return new InetAddress[] {ip(address)};
            }
            if (host.matches("[0-9.]+") || host.contains(":")) {
                return new InetAddress[] {ip(host)};
            }
            throw new UnknownHostException(host);
        };
    }

    private final WebhookUrlPolicy strict = new WebhookUrlPolicy(false, fakeDns(Map.of(
            "hooks.example.com", "93.184.216.34",
            "internal.example.com", "10.1.2.3",
            "metadata.google.internal", "169.254.169.254")));

    private final WebhookUrlPolicy allowPrivate = new WebhookUrlPolicy(true, fakeDns(Map.of(
            "internal.example.com", "10.1.2.3",
            "metadata.google.internal", "169.254.169.254")));

    @Test
    void acceptsAPublicHttpsUrlAndTrimsIt() {
        assertEquals("https://hooks.example.com/platform?x=1",
                strict.validateForSave("  https://hooks.example.com/platform?x=1 "));
        assertEquals("http://hooks.example.com:8080/", strict.validateForSave("http://hooks.example.com:8080/"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not a url", "", "   ", "hooks.example.com/path", "ftp://hooks.example.com/", "file:///etc/passwd",
            "javascript:alert(1)", "https://", "https://user:pass@hooks.example.com/", "https://unknown-host.invalid/"
    })
    void rejectsInvalidUrlsWithAUrlFieldError(String url) {
        InvalidFieldException e = assertThrows(InvalidFieldException.class, () -> strict.validateForSave(url));
        assertEquals("url", e.field());
    }

    @Test
    void rejectsNull() {
        assertEquals("url", assertThrows(InvalidFieldException.class, () -> strict.validateForSave(null)).field());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://169.254.169.254/latest/meta-data",
            "http://metadata.google.internal/computeMetadata/v1/",
            "http://[::ffff:169.254.169.254]/",
            "http://[fd00:ec2::254]/",
            "http://100.100.100.200/",
            "http://0.0.0.0/",
            "http://[::]/",
            "http://[fe80::1]/",
            "http://224.0.0.1/"
    })
    void metadataAndLinkLocalTargetsAreBlockedEvenWhenPrivateTargetsAreAllowed(String url) {
        assertEquals("url", assertThrows(InvalidFieldException.class, () -> strict.validateForSave(url)).field());
        assertEquals("url", assertThrows(InvalidFieldException.class, () -> allowPrivate.validateForSave(url)).field());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://127.0.0.1:8080/hook", "http://[::1]/", "http://10.0.0.5/", "http://172.16.4.4/",
            "http://192.168.1.10/", "http://100.64.0.1/", "http://[fd12:3456::1]/", "http://internal.example.com/"
    })
    void privateTargetsAreBlockedByDefaultAndAllowedByTheFlag(String url) {
        InvalidFieldException e = assertThrows(InvalidFieldException.class, () -> strict.validateForSave(url));
        assertTrue(e.getMessage().contains("unless private targets are enabled"), e.getMessage());
        assertEquals(url, allowPrivate.validateForSave(url));
    }

    @Test
    void embeddedIpv4FormsAreUnwrapped() {
        assertArrayEquals(new byte[] {(byte) 169, (byte) 254, (byte) 169, (byte) 254},
                WebhookUrlPolicy.embeddedIpv4(ip("64:ff9b::a9fe:a9fe")));
        assertArrayEquals(new byte[] {10, 0, 0, 1}, WebhookUrlPolicy.embeddedIpv4(ip("2002:0a00:0001::")));
        assertNull(WebhookUrlPolicy.embeddedIpv4(ip("2606:4700::1111")));
        assertNotNull(WebhookUrlPolicy.alwaysBlockedReason(ip("64:ff9b::a9fe:a9fe")));
        assertNull(strict.blockReason(ip("2606:4700::1111")));
    }

    @Test
    void deliveryTimeResolutionCatchesDnsRebinding() throws Exception {
        AtomicReference<String> current = new AtomicReference<>("93.184.216.34");
        WebhookUrlPolicy policy = new WebhookUrlPolicy(false, host -> new InetAddress[] {ip(current.get())});

        assertEquals("https://rebind.example.com/", policy.validateForSave("https://rebind.example.com/"));
        assertEquals(ip("93.184.216.34"), policy.resolveForDelivery("rebind.example.com")[0]);

        current.set("127.0.0.1");
        assertThrows(BlockedWebhookTargetException.class, () -> policy.resolveForDelivery("rebind.example.com"));
        current.set("169.254.169.254");
        assertThrows(BlockedWebhookTargetException.class, () -> policy.resolveForDelivery("rebind.example.com"));
    }

    @Test
    void anyBlockedAddressAmongSeveralRejectsTheHost() {
        WebhookUrlPolicy policy = new WebhookUrlPolicy(false,
                host -> new InetAddress[] {ip("93.184.216.34"), ip("10.0.0.1")});
        assertThrows(InvalidFieldException.class, () -> policy.validateForSave("https://multi.example.com/"));
        assertThrows(BlockedWebhookTargetException.class, () -> policy.resolveForDelivery("multi.example.com"));
    }

    @Test
    void parseForDeliveryRefusesLegacyGarbageRows() {
        assertThrows(BlockedWebhookTargetException.class, () -> strict.parseForDelivery("not a url"));
        assertThrows(BlockedWebhookTargetException.class, () -> strict.parseForDelivery("gopher://x/"));
        assertEquals("hooks.example.com", strict.parseForDelivery("https://hooks.example.com/a").getHost());
    }
}
