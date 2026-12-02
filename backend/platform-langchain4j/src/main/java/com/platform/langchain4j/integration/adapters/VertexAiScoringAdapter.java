package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.RerankerSpec;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.model.vertexai.VertexAiScoringModel;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Vertex AI ranking API: {@code projectId}, {@code projectNumber}, {@code location}. Authenticates
 * with the backend's Google Application Default Credentials (LangChain4j's builder takes no key), so
 * no credential is used — set GOOGLE_APPLICATION_CREDENTIALS on the backend.
 */
@Component
public class VertexAiScoringAdapter implements ScoringAdapter {

    @Override
    public RerankerProvider provider() {
        return RerankerProvider.VERTEX_AI;
    }

    @Override
    public String defaultModel() {
        return "semantic-ranker-512@latest";
    }

    @Override
    public boolean needsCredential() {
        return false;
    }

    @Override
    public ScoringModel build(RerankerSpec spec, String model, Duration timeout, int maxRetries) {
        return VertexAiScoringModel.builder()
                .projectId(Endpoints.require(spec.config(), "projectId", "Project id"))
                .projectNumber(Endpoints.require(spec.config(), "projectNumber", "Project number"))
                .location(Endpoints.str(spec.config(), "location", "global"))
                .model(model)
                .build();
    }
}
