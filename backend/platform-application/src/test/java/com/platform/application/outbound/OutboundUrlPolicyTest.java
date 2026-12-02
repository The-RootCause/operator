package com.platform.application.outbound;

import com.platform.application.knowledge.KnowledgeSourceUrlPolicy;
import com.platform.application.outbound.OutboundUrlPolicy.BlockedOutboundTargetException;
import com.platform.application.validation.InvalidFieldException;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shared outbound-URL rules as knowledge base URL sources see them (webhooks: WebhookUrlPolicyTest). */
class OutboundUrlPolicyTest {

    static OutboundUrlPolicy.HostResolver dns(Map<String, String> table) {
        return host -> {
            String ip = table.get(host);
            if (ip != null) {
                return new InetAddress[] {InetAddress.getByName(ip)};
            }
            if (host.matches("[0-9.]+") || host.contains(":")) {
                return new InetAddress[] {InetAddress.getByName(host)};
            }
            throw new UnknownHostException(host);
        };
    }

    static final Map<String, String> TABLE = Map.of(
            "docs.example.com", "93.184.216.34",
            "postgres", "172.18.0.2",
            "minio", "172.18.0.7",
            "localhost", "127.0.0.1",
            "metadata.google.internal", "169.254.169.254");

    private final KnowledgeSourceUrlPolicy strict = new KnowledgeSourceUrlPolicy(false, dns(TABLE));
    private final KnowledgeSourceUrlPolicy permissive = new KnowledgeSourceUrlPolicy(true, dns(TABLE));

    @Test
    void publicUrlIsAccepted() {
        assertEquals("https://docs.example.com/a?b=1", strict.validateForSave("  https://docs.example.com/a?b=1 "));
    }

    @Test
    void privateDockerAndLoopbackHostsAreRejectedOnFieldUri() {
        for (String url : new String[] {"http://127.0.0.1/", "http://localhost:8080/actuator", "http://postgres:5432",
                "http://minio:9000/bucket", "http://[::1]/", "http://10.1.2.3/", "http://192.168.1.1/"}) {
            InvalidFieldException e = assertThrows(InvalidFieldException.class, () -> strict.validateForSave(url), url);
            assertEquals("uri", e.field());
            assertTrue(e.getMessage().contains("knowledge base sources"), e.getMessage());
        }
    }

    @Test
    void nonHttpSchemesAreRejected() {
        for (String url : new String[] {"file:///etc/passwd", "gopher://docs.example.com/", "jar:file:/x!/y", "ftp://docs.example.com/",
                "docs.example.com/no-scheme", "http:///nohost"}) {
            assertThrows(InvalidFieldException.class, () -> strict.validateForSave(url), url);
        }
    }

    @Test
    void flagOnAllowsPrivateHostsButNeverMetadata() {
        assertDoesNotThrow(() -> permissive.validateForSave("http://postgres:5432"));
        assertDoesNotThrow(() -> permissive.validateForSave("http://localhost:8080/"));
        for (String url : new String[] {"http://169.254.169.254/latest/meta-data/", "http://metadata.google.internal/computeMetadata/v1/",
                "http://[::ffff:169.254.169.254]/", "http://100.100.100.200/", "http://[fd00:ec2::254]/", "http://169.254.170.2/v2/credentials"}) {
            assertThrows(InvalidFieldException.class, () -> permissive.validateForSave(url), url);
        }
        assertThrows(BlockedOutboundTargetException.class, () -> permissive.resolveForFetch("169.254.169.254"));
        assertThrows(BlockedOutboundTargetException.class, () -> permissive.resolveForFetch("metadata.google.internal"));
    }

    @Test
    void fetchTimeResolutionRefusesAHostThatRebindsToAPrivateAddress() throws Exception {
        String[] current = {"93.184.216.34"};
        KnowledgeSourceUrlPolicy policy = new KnowledgeSourceUrlPolicy(false, host -> new InetAddress[] {InetAddress.getByName(current[0])});
        assertEquals("https://rebind.example/x", policy.validateForSave("https://rebind.example/x"));
        current[0] = "127.0.0.1";
        assertThrows(BlockedOutboundTargetException.class, () -> policy.resolveForFetch("rebind.example"));
    }

    @Test
    void adminEndpointsMayBePrivateButNeverMetadata() {
        OutboundUrlPolicy.HostResolver resolver = dns(TABLE);
        assertDoesNotThrow(() -> OutboundUrlPolicy.rejectCloudMetadataTarget("http://localhost:11434/v1", "Base URL", resolver));
        assertDoesNotThrow(() -> OutboundUrlPolicy.rejectCloudMetadataTarget("http://postgres:6333", "URL", resolver));
        assertDoesNotThrow(() -> OutboundUrlPolicy.rejectCloudMetadataTarget("http://does-not-resolve:1/", "URL", resolver));
        assertDoesNotThrow(() -> OutboundUrlPolicy.rejectCloudMetadataTarget(null, "URL", resolver));
        assertThrows(IllegalArgumentException.class,
                () -> OutboundUrlPolicy.rejectCloudMetadataTarget("http://169.254.169.254/latest", "Base URL", resolver));
        assertThrows(IllegalArgumentException.class,
                () -> OutboundUrlPolicy.rejectCloudMetadataTarget("http://metadata.google.internal/", "Base URL", resolver));
        assertThrows(IllegalArgumentException.class,
                () -> OutboundUrlPolicy.rejectCloudMetadataTarget("postgresql://169.254.169.254:5432/db", "JDBC URL", resolver));
    }
}
