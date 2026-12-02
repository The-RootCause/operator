package com.platform.langchain4j.integration;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import dev.langchain4j.model.scoring.ScoringModel;

/**
 * Builds the {@link ScoringModel} behind a reranker connection for one environment (credential
 * resolved by the caller). Runtime instances are cached per connection id + updatedAt + credential.
 */
public interface ScoringModelFactory {

    ScoringModel create(RerankerSpec spec);

    /** Fresh, uncached instance with test-friendly settings (no retries, 8s timeout) for draft tests. */
    ScoringModel createForTest(RerankerSpec spec);

    boolean supports(RerankerProvider provider);

    /** Model id used when the connection doesn't name one (null for the custom endpoint). */
    String defaultModel(RerankerProvider provider);

    /** False for providers that authenticate without a per-connection secret (custom endpoint, ONNX, Vertex ADC). */
    boolean needsCredential(RerankerProvider provider);
}
