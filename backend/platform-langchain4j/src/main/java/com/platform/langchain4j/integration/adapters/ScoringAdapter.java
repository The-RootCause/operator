package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import dev.langchain4j.model.scoring.ScoringModel;

import java.time.Duration;

/**
 * One small adapter per reranker provider: maps the reranker's fields ({@code spec.config()}, keys =
 * platform-application's {@code RerankerFields}), {@code model} and the environment's credential onto
 * that provider's LangChain4j {@link ScoringModel}.
 */
public interface ScoringAdapter {

    RerankerProvider provider();

    /** Model id when the user didn't pick one. */
    String defaultModel();

    ScoringModel build(RerankerSpec spec, String model, Duration timeout, int maxRetries);

    /** Whether the provider needs a credential (an API key / secret) at all. */
    default boolean needsCredential() {
        return true;
    }

    static String requireCredential(RerankerSpec spec, String what) {
        if (spec.credential() == null || spec.credential().isBlank()) {
            throw new IllegalArgumentException("No " + what + " in this environment");
        }
        return spec.credential();
    }
}
