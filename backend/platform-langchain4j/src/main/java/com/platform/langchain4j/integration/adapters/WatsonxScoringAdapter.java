package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.model.watsonx.WatsonxScoringModel;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** IBM watsonx.ai rerank: {@code baseUrl} (regional, e.g. https://us-south.ml.cloud.ibm.com), {@code projectId}; IBM Cloud API key = credential. */
@Component
public class WatsonxScoringAdapter implements ScoringAdapter {

    @Override
    public RerankerProvider provider() {
        return RerankerProvider.WATSONX;
    }

    @Override
    public String defaultModel() {
        return "cross-encoder/ms-marco-minilm-l-12-v2";
    }

    @Override
    public ScoringModel build(RerankerSpec spec, String model, Duration timeout, int maxRetries) {
        var builder = WatsonxScoringModel.builder();
        builder.baseUrl(Endpoints.str(spec.config(), "baseUrl", "https://us-south.ml.cloud.ibm.com"));
        builder.apiKey(ScoringAdapter.requireCredential(spec, "IBM Cloud API key"));
        builder.projectId(Endpoints.require(spec.config(), "projectId", "Project id"));
        builder.timeout(timeout);
        return builder.modelName(model).build();
    }
}
