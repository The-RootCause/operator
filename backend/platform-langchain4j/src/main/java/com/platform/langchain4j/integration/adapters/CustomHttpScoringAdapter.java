package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import com.platform.langchain4j.integration.CustomHttpScoringModel;
import dev.langchain4j.model.scoring.ScoringModel;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Custom endpoint: {@code url}; optional Bearer credential. See {@link CustomHttpScoringModel} for the wire contract. */
@Component
public class CustomHttpScoringAdapter implements ScoringAdapter {

    @Override
    public RerankerProvider provider() {
        return RerankerProvider.CUSTOM_HTTP;
    }

    @Override
    public String defaultModel() {
        return null;
    }

    @Override
    public boolean needsCredential() {
        return false;
    }

    @Override
    public ScoringModel build(RerankerSpec spec, String model, Duration timeout, int maxRetries) {
        return new CustomHttpScoringModel(Endpoints.require(spec.config(), "url", "Endpoint URL"), spec.credential(), model, timeout,
                Endpoints.str(spec.config(), "requestFormat", null));
    }
}
