package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import dev.langchain4j.model.cohere.CohereScoringModel;
import dev.langchain4j.model.scoring.ScoringModel;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Cohere Rerank: API key = credential, optional {@code baseUrl}. */
@Component
public class CohereScoringAdapter implements ScoringAdapter {

    @Override
    public RerankerProvider provider() {
        return RerankerProvider.COHERE;
    }

    @Override
    public String defaultModel() {
        return "rerank-v3.5";
    }

    @Override
    public ScoringModel build(RerankerSpec spec, String model, Duration timeout, int maxRetries) {
        var b = CohereScoringModel.builder().apiKey(ScoringAdapter.requireCredential(spec, "API key"))
                .modelName(model).timeout(timeout).maxRetries(maxRetries);
        String baseUrl = Endpoints.str(spec.config(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }
}
