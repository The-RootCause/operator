package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.model.voyageai.VoyageAiScoringModel;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Voyage AI rerankers: API key = credential, optional {@code baseUrl}. */
@Component
public class VoyageScoringAdapter implements ScoringAdapter {

    @Override
    public RerankerProvider provider() {
        return RerankerProvider.VOYAGE;
    }

    @Override
    public String defaultModel() {
        return "rerank-2";
    }

    @Override
    public ScoringModel build(RerankerSpec spec, String model, Duration timeout, int maxRetries) {
        var b = VoyageAiScoringModel.builder().apiKey(ScoringAdapter.requireCredential(spec, "API key"))
                .modelName(model).timeout(timeout).maxRetries(maxRetries);
        String baseUrl = Endpoints.str(spec.config(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }
}
