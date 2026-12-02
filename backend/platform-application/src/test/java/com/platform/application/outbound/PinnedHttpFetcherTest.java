package com.platform.application.outbound;

import com.platform.application.knowledge.KnowledgeSourceUrlPolicy;
import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real HTTP against a JDK {@link HttpServer} on loopback. In the strict cases loopback stands in
 * for "the public internet": the test policy treats 127.0.0.1 as allowed and everything else under
 * the normal rules, so a redirect from the "public" server to a private/metadata address must be
 * refused before any connection to it is attempted.
 */
class PinnedHttpFetcherTest {

    private HttpServer server;
    private int port;
    private final AtomicInteger internalHits = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/doc", exchange -> {
            byte[] body = "<html><body>Returns accepted within 30 days.</body></html>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/hop", exchange -> redirect(exchange, "/doc"));
        server.createContext("/to-metadata", exchange -> redirect(exchange, "http://169.254.169.254/latest/meta-data/"));
        server.createContext("/to-private", exchange -> redirect(exchange, "http://internal.corp:8080/secret"));
        server.createContext("/to-file", exchange -> redirect(exchange, "file:///etc/passwd"));
        server.createContext("/loop", exchange -> redirect(exchange, "/loop"));
        server.createContext("/big", exchange -> {
            byte[] body = new byte[4096];
            exchange.sendResponseHeaders(200, 0);
            for (int i = 0; i < 10; i++) {
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.createContext("/internal", exchange -> {
            internalHits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static void redirect(com.sun.net.httpserver.HttpExchange exchange, String location) throws java.io.IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    /** Strict rules, except loopback (the test server) counts as public. */
    private static OutboundUrlPolicy strictExceptLoopback() {
        OutboundUrlPolicy.HostResolver dns = host -> switch (host) {
            case "public.test" -> new InetAddress[] {InetAddress.getLoopbackAddress()};
            case "internal.corp" -> new InetAddress[] {InetAddress.getByName("10.0.0.5")};
            default -> {
                if (host.matches("[0-9.]+")) {
                    yield new InetAddress[] {InetAddress.getByName(host)};
                }
                throw new UnknownHostException(host);
            }
        };
        return new KnowledgeSourceUrlPolicy(false, dns) {
            @Override
            public String blockReason(InetAddress address) {
                return address.isLoopbackAddress() ? null : super.blockReason(address);
            }
        };
    }

    private PinnedHttpFetcher fetcher(OutboundUrlPolicy policy) {
        return new PinnedHttpFetcher(policy, Timeout.ofSeconds(5), 16 * 1024);
    }

    private String base() {
        return "http://public.test:" + port;
    }

    @Test
    void allowedUrlIsFetched() throws Exception {
        try (PinnedHttpFetcher f = fetcher(strictExceptLoopback())) {
            PinnedHttpFetcher.Fetched fetched = f.get(base() + "/doc");
            assertEquals(200, fetched.status());
            assertTrue(fetched.body().contains("30 days"));
            assertTrue(fetched.contentType().startsWith("text/html"));
        }
    }

    @Test
    void sameHostRedirectIsFollowedAndRevalidated() throws Exception {
        try (PinnedHttpFetcher f = fetcher(strictExceptLoopback())) {
            PinnedHttpFetcher.Fetched fetched = f.get(base() + "/hop");
            assertTrue(fetched.body().contains("30 days"));
            assertEquals("/doc", fetched.finalUri().getPath());
        }
    }

    @Test
    void redirectToPrivateAddressIsRefused() throws Exception {
        try (PinnedHttpFetcher f = fetcher(strictExceptLoopback())) {
            BlockedOutboundTargetException e = assertThrows(BlockedOutboundTargetException.class, () -> f.get(base() + "/to-private"));
            assertTrue(e.getMessage().contains("10.0.0.5"), e.getMessage());
        }
    }

    @Test
    void redirectToMetadataIsRefusedEvenWithPrivateTargetsAllowed() throws Exception {
        OutboundUrlPolicy permissive = new KnowledgeSourceUrlPolicy(true, host -> InetAddress.getAllByName(host));
        try (PinnedHttpFetcher f = fetcher(permissive)) {
            // the flag lets the loopback server itself through...
            assertTrue(f.get("http://127.0.0.1:" + port + "/doc").body().contains("30 days"));
            // ...but never the metadata hop
            assertThrows(BlockedOutboundTargetException.class, () -> f.get("http://127.0.0.1:" + port + "/to-metadata"));
        }
    }

    @Test
    void redirectToNonHttpSchemeIsRefused() throws Exception {
        try (PinnedHttpFetcher f = fetcher(strictExceptLoopback())) {
            assertThrows(BlockedOutboundTargetException.class, () -> f.get(base() + "/to-file"));
        }
    }

    @Test
    void privateTargetIsRefusedBeforeConnecting() throws Exception {
        // Real policy, flag off: the loopback server is private, so it must never be contacted.
        try (PinnedHttpFetcher f = fetcher(new KnowledgeSourceUrlPolicy(false, host -> InetAddress.getAllByName(host)))) {
            assertThrows(BlockedOutboundTargetException.class, () -> f.get("http://127.0.0.1:" + port + "/internal"));
            assertThrows(BlockedOutboundTargetException.class, () -> f.get("http://localhost:" + port + "/internal"));
            assertThrows(BlockedOutboundTargetException.class, () -> f.get("file:///etc/passwd"));
        }
        assertEquals(0, internalHits.get());
    }

    @Test
    void redirectLoopAndOversizedBodiesFail() throws Exception {
        try (PinnedHttpFetcher f = fetcher(strictExceptLoopback())) {
            assertThrows(IllegalStateException.class, () -> f.get(base() + "/loop"));
            IllegalStateException big = assertThrows(IllegalStateException.class, () -> f.get(base() + "/big"));
            assertTrue(big.getMessage().contains("limit"), big.getMessage());
        }
    }
}
