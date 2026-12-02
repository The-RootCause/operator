package com.platform.langchain4j.integration;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import com.platform.langchain4j.integration.adapters.ScoringAdapter;
import dev.langchain4j.model.scoring.ScoringModel;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Generic reranker runtime: dispatches to one {@link ScoringAdapter} bean per provider. Runtime
 * instances are cached per connection id + updatedAt + credential; draft tests get fresh instances
 * with no retries and an 8s timeout.
 */
@Component
public class ScoringModelFactoryImpl implements ScoringModelFactory {

    private static final Duration RUNTIME_TIMEOUT = Duration.ofSeconds(20);

    private record Cached(String version, ScoringModel model) {
    }

    private final Map<RerankerProvider, ScoringAdapter> adapters = new EnumMap<>(RerankerProvider.class);
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();

    public ScoringModelFactoryImpl(List<ScoringAdapter> adapters) {
        adapters.forEach(a -> this.adapters.put(a.provider(), a));
    }

    @Override
    public boolean supports(RerankerProvider provider) {
        return adapters.containsKey(provider);
    }

    @Override
    public String defaultModel(RerankerProvider provider) {
        return adapter(provider).defaultModel();
    }

    @Override
    public boolean needsCredential(RerankerProvider provider) {
        return adapter(provider).needsCredential();
    }

    @Override
    public ScoringModel create(RerankerSpec spec) {
        if (spec.id() == null) {
            return build(spec, RUNTIME_TIMEOUT, 2);
        }
        String version = spec.updatedAt() + "|" + Objects.hashCode(spec.credential());
        return cache.compute(spec.id(), (id, existing) -> existing != null && existing.version().equals(version)
                ? existing : new Cached(version, build(spec, RUNTIME_TIMEOUT, 2))).model();
    }

    @Override
    public ScoringModel createForTest(RerankerSpec spec) {
        return build(spec, ConnectionTests.CLIENT_TIMEOUT, 0);
    }

    private ScoringModel build(RerankerSpec spec, Duration timeout, int maxRetries) {
        ScoringAdapter adapter = adapter(spec.provider());
        String model = spec.model() == null || spec.model().isBlank() ? adapter.defaultModel() : spec.model();
        return adapter.build(spec, model, timeout, maxRetries);
    }

    private ScoringAdapter adapter(RerankerProvider provider) {
        ScoringAdapter adapter = adapters.get(provider);
        if (adapter == null) {
            throw new IllegalArgumentException(label(provider) + " is not available yet");
        }
        return adapter;
    }

    public static String label(RerankerProvider provider) {
        return switch (provider) {
            case COHERE -> "Cohere";
            case JINA -> "Jina";
            case VOYAGE -> "Voyage AI";
            case CUSTOM_HTTP -> "the custom endpoint"; // mid-sentence in every message ("is the custom endpoint running…")
            case ONNX_LOCAL -> "The local cross-encoder";
            case VERTEX_AI -> "Vertex AI";
            case WATSONX -> "watsonx.ai";
            case XINFERENCE -> "Xinference";
        };
    }
}
