package com.platform.application.knowledge;

import com.platform.application.config.KnowledgeProperties;
import com.platform.application.outbound.OutboundUrlPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;

/**
 * SSRF guard for {@code URL}-kind knowledge base sources. Before this, ingestion GET any URL a
 * project member saved - {@code http://169.254.169.254/...}, {@code http://backend:8080/actuator},
 * {@code http://postgres:5432}, MinIO, ClickHouse - and indexed the response, making it readable
 * back through retrieval.
 *
 * <p>Same address rules as webhooks (see {@link OutboundUrlPolicy}), its own flag:
 * {@code platform.knowledge.allow-private-sources} (env {@code PLATFORM_KNOWLEDGE_ALLOW_PRIVATE_SOURCES},
 * default {@code false}) lets a self-hosted install index an intranet wiki on a private network.
 * The cloud metadata service stays blocked even with the flag on. Save-time rejections are a 400
 * on field {@code uri}; fetches go through {@link com.platform.application.outbound.PinnedHttpFetcher}.
 */
@Component
public class KnowledgeSourceUrlPolicy extends OutboundUrlPolicy {

    @Autowired
    public KnowledgeSourceUrlPolicy(KnowledgeProperties properties) {
        this(properties.allowPrivateSources(), InetAddress::getAllByName);
    }

    public KnowledgeSourceUrlPolicy(boolean allowPrivateSources, OutboundUrlPolicy.HostResolver resolver) {
        super(allowPrivateSources, resolver, "uri", "knowledge base sources", "https://example.com/docs/page");
    }
}
